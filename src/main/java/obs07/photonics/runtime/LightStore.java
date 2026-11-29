package obs07.photonics.runtime;

import java.nio.FloatBuffer;
import java.nio.IntBuffer;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL43;

import obs07.photonics.core.Boot;
import obs07.photonics.rt.LightCompiler;
import obs07.photonics.rt.LightSet;

// The light buffers of the lighting pass. A thread of its own compiles the list and the binning grid;
// the render thread uploads them, in the frame where the structure they were compiled for is uploaded.
final class LightStore implements Runnable {

    private static final int LIST = 0, MAPPING = 1, REGISTRY = 2;
    private static final long MIN_INTERVAL = 500_000_000L, GATE_TIMEOUT = 2_000_000_000L;
    private static final long FILL_INTERVAL = 2_000_000_000L;
    // the camera must move this far before the lights kept under the cap are chosen again
    private static final double RESELECT_DISTANCE = 8.0;
    private static final int RUN_BYTES = 1 << 20;

    private static final class Request {

        LightSet.Snapshot lights;
        double cameraX, cameraY, cameraZ;
        int originX, originY, originZ;
        int maxLights, samples;
        float cutoff, colourWeight;
        boolean fade, fit, smooth;
        int rows;
        int generation;
        LightCompiler.Result previous;
    }

    final LightSet set;
    private final Object lock = new Object();
    private Request request;
    private LightCompiler.Result done;
    private int doneGeneration;
    private Throwable failure;
    private boolean busy;
    private Thread thread;

    private final int[] buffers = new int[3];
    private boolean created;
    private int maxLights, samples;
    // the list as Photonics makes it, for passes that do not read the grid (RESTIR): no rows of lamps made one
    // light, no fade distance in the records
    private boolean plain;
    // results asked for before the last restart are dropped
    private int generation;
    private LightCompiler.Result onGpu;
    private int count;
    private boolean wanted, mappingStale, gateOff;
    private int wantedX, wantedY, wantedZ;
    private long startedVersion = -1, lastStart, waitingSince;
    private IntBuffer ints;
    private FloatBuffer floats;
    private int[] rows;
    long compiles, uploads, sentBytes, lastNanos;
    // time the light thread spent compiling
    volatile long busyNanos;
    int lastRows;

    LightStore(LightSet set) {
        this.set = set;
    }

    boolean created() {
        return created;
    }

    boolean create(int maxLights, int samples) {
        return create(maxLights, samples, false);
    }

    boolean create(int maxLights, int samples, boolean plain) {
        this.maxLights = maxLights;
        this.samples = samples;
        this.plain = plain;
        long registryBytes = 4L * LightCompiler.ROWS * LightCompiler.NODES * (1 + samples);
        int previous = GL11.glGetInteger(GL43.GL_SHADER_STORAGE_BUFFER_BINDING);
        while (GL11.glGetError() != GL11.GL_NO_ERROR) {
            // start from a clean error state
        }
        long[] sizes = { 4L * LightCompiler.FLOATS * maxLights + 16, 4L * maxLights, registryBytes };
        int rowInts = LightCompiler.NODES * (1 + samples);
        int runRows = Math.max(1, RUN_BYTES / (4 * rowInts));
        ints = BufferUtils.createIntBuffer(Math.max(runRows * rowInts, maxLights));
        floats = BufferUtils.createFloatBuffer(LightCompiler.FLOATS * maxLights);
        rows = new int[runRows * rowInts];
        for (int i = 0; i < 3; i++) {
            buffers[i] = GL15.glGenBuffers();
            GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, buffers[i]);
            GL15.glBufferData(GL43.GL_SHADER_STORAGE_BUFFER, sizes[i], GL15.GL_DYNAMIC_DRAW);
            // a new buffer holds anything: no light, an identity mapping, empty nodes
            for (long at = 0; at < sizes[i]; at += 4L * ints.capacity()) {
                ints.clear();
                int n = (int) Math.min(ints.capacity(), (sizes[i] - at) / 4);
                for (int k = 0; k < n; k++) ints.put(i == MAPPING ? (int) (at / 4) + k : 0);
                ints.flip();
                GL15.glBufferSubData(GL43.GL_SHADER_STORAGE_BUFFER, at, ints);
            }
        }
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, previous);
        Engine.INSTANCE.rays.lights(maxLights, samples);
        created = true;
        int error = GL11.glGetError();
        if (error != GL11.GL_NO_ERROR) {
            Boot.LOG.error("OpenGL error 0x{} while allocating the light buffers", Integer.toHexString(error));
            destroy();
            return false;
        }
        onGpu = null;
        count = 0;
        wanted = mappingStale = gateOff = false;
        startedVersion = -1;
        waitingSince = 0;
        lastStart = System.nanoTime() - MIN_INTERVAL;
        synchronized (lock) {
            generation++;
            request = null;
            done = null;
            failure = null;
            if (thread == null) {
                thread = new Thread(this, "Photonics lights");
                thread.setDaemon(true);
                thread.setPriority(Thread.NORM_PRIORITY - 1);
                thread.start();
            }
        }
        Boot.LOG.info(
            "Light buffers allocated: up to {} lights, {}, {} MiB",
            maxLights,
            plain ? "drawn from the whole list (RESTIR)" : samples + " per node of 8 blocks",
            (sizes[0] + sizes[1] + sizes[2]) >> 20);
        return true;
    }

    void destroy() {
        if (!created) return;
        for (int i = 0; i < 3; i++) {
            if (buffers[i] != 0) GL15.glDeleteBuffers(buffers[i]);
            buffers[i] = 0;
        }
        created = false;
        onGpu = null;
        count = 0;
        synchronized (lock) {
            generation++;
            request = null;
            done = null;
        }
    }

    // the structure starts again: nothing is lit until the lights of the new one are compiled
    void restart() {
        count = 0;
        wanted = false;
        waitingSince = 0;
        startedVersion = -1;
        synchronized (lock) {
            generation++;
            request = null;
            done = null;
        }
    }

    // nothing being compiled or waiting, and the grid on the graphics card made from the lights as they are
    boolean idle() {
        if (!created || onGpu == null || set.version() != startedVersion) return false;
        synchronized (lock) {
            return !busy && request == null && done == null;
        }
    }

    // lights the passes may use this frame
    int count() {
        return created ? count : 0;
    }

    int known() {
        return onGpu != null ? onGpu.known : 0;
    }

    void bind(int[] indices) {
        if (!created) return;
        int previous = GL11.glGetInteger(GL43.GL_SHADER_STORAGE_BUFFER_BINDING);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, indices[2], buffers[LIST]);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, indices[3], buffers[MAPPING]);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, indices[4], buffers[REGISTRY]);
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, previous);
    }

    // Asked before a structure batch with this window origin (in blocks) is uploaded. False: the batch
    // must wait, the grid for that origin is being compiled. frame() must follow in the same frame.
    boolean ready(int originX, int originY, int originZ, long now) {
        if (!wanted || wantedX != originX || wantedY != originY || wantedZ != originZ) {
            wanted = true;
            wantedX = originX;
            wantedY = originY;
            wantedZ = originZ;
            waitingSince = now;
        }
        if (!created || gateOff) return true;
        if (onGpu != null && onGpu.at(originX, originY, originZ)) return true;
        synchronized (lock) {
            if (done != null && done.at(originX, originY, originZ)) return true;
        }
        if (now - waitingSince > GATE_TIMEOUT) {
            gateOff = true;
            Boot.LOG.warn("The light grid is late: the structure no longer waits for it when the window moves");
            return true;
        }
        return false;
    }

    // uploads what the thread finished and gives it its next work; throws when the lights cannot go on
    // filling: sections are still being copied, so the lights keep coming: the grid is made less often
    void frame(double cameraX, double cameraY, double cameraZ, long now, boolean filling) {
        if (!created) return;
        LightCompiler.Result result;
        boolean idle;
        synchronized (lock) {
            if (failure != null) throw new IllegalStateException("the light compiler failed", failure);
            result = doneGeneration == generation ? done : null;
            done = null;
            idle = !busy && request == null;
        }
        boolean uploaded = false;
        if (result != null) {
            if (wanted && result.at(wantedX, wantedY, wantedZ) && result.samples == samples) {
                upload(result);
                uploaded = true;
            } else {
                startedVersion = -1;
            }
        }
        if (mappingStale && !uploaded) {
            identityMapping();
            mappingStale = false;
        }
        if (!wanted || !idle) return;
        boolean moved = onGpu == null || !onGpu.at(wantedX, wantedY, wantedZ);
        boolean changed = set.version() != startedVersion;
        boolean reselect = false;
        if (onGpu != null && onGpu.known > maxLights) {
            double dx = cameraX - onGpu.cameraX, dy = cameraY - onGpu.cameraY, dz = cameraZ - onGpu.cameraZ;
            reselect = dx * dx + dy * dy + dz * dz > RESELECT_DISTANCE * RESELECT_DISTANCE;
        }
        if (!moved && !changed && !reselect) return;
        if (!moved && now - lastStart < (filling ? FILL_INTERVAL : MIN_INTERVAL)) return;
        Request next = new Request();
        next.lights = set.snapshot();
        next.cameraX = cameraX;
        next.cameraY = cameraY;
        next.cameraZ = cameraZ;
        next.originX = wantedX;
        next.originY = wantedY;
        next.originZ = wantedZ;
        next.maxLights = maxLights;
        next.samples = samples;
        next.cutoff = obs07.photonics.shader.Tuning.gridCutoff;
        next.colourWeight = obs07.photonics.shader.Tuning.colourWeight;
        next.fade = !plain && obs07.photonics.shader.Tuning.lampFade;
        next.fit = !plain && obs07.photonics.shader.Tuning.lampFit;
        next.smooth = !plain && obs07.photonics.shader.Tuning.smooth();
        next.rows = plain ? 0 : obs07.photonics.shader.Tuning.rows();
        next.previous = onGpu;
        startedVersion = next.lights.version;
        lastStart = now;
        synchronized (lock) {
            next.generation = generation;
            request = next;
            lock.notifyAll();
        }
    }

    private void upload(LightCompiler.Result result) {
        int previous = GL11.glGetInteger(GL43.GL_SHADER_STORAGE_BUFFER_BINDING);
        while (GL11.glGetError() != GL11.GL_NO_ERROR) {
            // errors of others are not ours
        }
        long sent = 0;
        if (result.count > 0) {
            floats.clear();
            floats.put(result.list, 0, result.count * LightCompiler.FLOATS);
            floats.flip();
            GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, buffers[LIST]);
            GL15.glBufferSubData(GL43.GL_SHADER_STORAGE_BUFFER, 0L, floats);
            Engine.INSTANCE.rays.lightList(floats);
            sent += 4L * result.count * LightCompiler.FLOATS;
        }
        // where each light of the list the passes used last frame is now
        ints.clear();
        for (int i = 0; i < maxLights; i++) ints.put(i < result.mapping.length ? result.mapping[i] : i);
        ints.flip();
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, buffers[MAPPING]);
        GL15.glBufferSubData(GL43.GL_SHADER_STORAGE_BUFFER, 0L, ints);
        sent += 4L * maxLights;

        // of each row of the grid, the stretch of nodes that is not what the buffer holds
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, buffers[REGISTRY]);
        int rowInts = result.rowInts(), stride = 1 + result.samples, changedRows = 0;
        // the thread compared the grid with the one it was given: still the one the buffer holds, unless the buffers are new
        int[] known = result.against == onGpu ? result.changedSpans : null;
        for (int row = 0; row < LightCompiler.ROWS; row++) {
            int span = known != null ? known[row] : result.span(onGpu, row);
            if (span < 0) continue;
            int first = span & 0xff, last = span >> 8 & 0xff;
            result.row(row, rows, 0);
            ints.clear();
            ints.put(rows, first * stride, (last - first + 1) * stride);
            ints.flip();
            GL15.glBufferSubData(GL43.GL_SHADER_STORAGE_BUFFER, 4L * (row * rowInts + first * stride), ints);
            if (Engine.INSTANCE.bake.created()) Engine.INSTANCE.bake.lights(result, row, first, last, rows, result.samples, obs07.photonics.shader.Tuning.smooth());
            Engine.INSTANCE.rays.lightGrid((long) row * rowInts + first * stride, ints);
            sent += 4L * (last - first + 1) * stride;
            changedRows++;
        }
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, previous);
        int error = GL11.glGetError();
        if (error != GL11.GL_NO_ERROR) throw new IllegalStateException("OpenGL error 0x" + Integer.toHexString(error) + " while sending the lights");
        // the comparison is used up, and must not keep every earlier grid alive
        result.against = null;
        result.changedSpans = null;
        onGpu = result;
        count = result.count;
        mappingStale = true;
        uploads++;
        sentBytes += sent;
        lastRows = changedRows;
        lastNanos = result.nanos;
    }

    // one frame after an upload the previous list is the current one
    private void identityMapping() {
        int previous = GL11.glGetInteger(GL43.GL_SHADER_STORAGE_BUFFER_BINDING);
        ints.clear();
        for (int i = 0; i < maxLights; i++) ints.put(i);
        ints.flip();
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, buffers[MAPPING]);
        GL15.glBufferSubData(GL43.GL_SHADER_STORAGE_BUFFER, 0L, ints);
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, previous);
    }

    String status() {
        if (!created) return "off";
        return String.format(
            java.util.Locale.ROOT,
            "%d of %d traced (cap %d) for %d lamp blocks, %d nodes lit (%d full, %d lamps end sooner), %d compiles (last %.1f ms), %d uploads, %d KiB sent, last %d rows",
            count,
            onGpu != null ? onGpu.known : set.total(),
            maxLights,
            onGpu != null ? onGpu.blocks : 0,
            onGpu != null ? onGpu.litNodes : 0,
            onGpu != null ? onGpu.fullNodes : 0,
            onGpu != null ? onGpu.shortened : 0,
            compiles,
            lastNanos / 1e6,
            uploads,
            sentBytes >> 10,
            lastRows);
    }

    @Override
    public void run() {
        while (true) {
            Request work;
            synchronized (lock) {
                while (request == null) {
                    try {
                        lock.wait();
                    } catch (InterruptedException e) {
                        return;
                    }
                }
                work = request;
                request = null;
                busy = true;
            }
            long began = System.nanoTime();
            LightCompiler.Result result = null;
            Throwable problem = null;
            try {
                result = LightCompiler.compile(
                    work.lights,
                    work.cameraX,
                    work.cameraY,
                    work.cameraZ,
                    work.originX,
                    work.originY,
                    work.originZ,
                    work.maxLights,
                    work.samples,
                    work.previous,
                    work.cutoff,
                    work.colourWeight,
                    work.fade,
                    work.rows,
                    work.fit,
                    work.smooth);
            } catch (Throwable t) {
                problem = t;
            }
            synchronized (lock) {
                busy = false;
                compiles++;
                busyNanos += System.nanoTime() - began;
                if (problem != null) failure = problem;
                else {
                    done = result;
                    doneGeneration = work.generation;
                }
            }
        }
    }
}
