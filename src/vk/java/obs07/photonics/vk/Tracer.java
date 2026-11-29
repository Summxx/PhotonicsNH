package obs07.photonics.vk;

import static org.lwjgl.opengl.EXTMemoryObject.*;
import static org.lwjgl.opengl.GL11C.*;
import static org.lwjgl.system.MemoryStack.stackPush;
import static org.lwjgl.vulkan.VK10.*;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GLCapabilities;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;

import obs07.photonics.runtime.RayTracer;

// Lamp shadows through Vulkan ray queries, beside the OpenGL context of the game. One command buffer a
// frame: the structure work, then the trace; the frame before is waited for first, so nothing the
// processor writes or destroys is still being read by the graphics card.
public final class Tracer implements RayTracer {

    private final Vk vk = new Vk();
    private Consumer<String> log = s -> {};
    private boolean open, inFlight, timed;
    private Geometry geometry;
    private Pass pass;
    private VkCommandBuffer cmd;
    private double traceMs, buildMs;
    private long frames;

    @Override
    public String open(Consumer<String> log) {
        this.log = log;
        try {
            GLCapabilities caps = GL.getCapabilities();
            if (!caps.OpenGL45) return "the OpenGL context is older than 4.5";
            if (!caps.GL_EXT_memory_object || !caps.GL_EXT_memory_object_fd) {
                return "the OpenGL driver cannot share memory with Vulkan (GL_EXT_memory_object_fd)";
            }
            if (!caps.GL_EXT_semaphore || !caps.GL_EXT_semaphore_fd) {
                return "the OpenGL driver cannot share semaphores with Vulkan (GL_EXT_semaphore_fd)";
            }
            // an import across two graphics cards kills the process: the ids are compared before anything is shared
            List<byte[]> ids = new ArrayList<>();
            try (MemoryStack st = stackPush()) {
                while (glGetError() != GL_NO_ERROR) {
                    // errors of others are not ours
                }
                int n = glGetInteger(GL_NUM_DEVICE_UUIDS_EXT);
                ByteBuffer u = st.malloc(16);
                for (int i = 0; i < n; i++) {
                    glGetUnsignedBytei_vEXT(GL_DEVICE_UUID_EXT, i, u);
                    byte[] id = new byte[16];
                    u.get(0, id);
                    ids.add(id);
                }
                if (glGetError() != GL_NO_ERROR || ids.isEmpty()) return "the OpenGL driver does not say which graphics card it runs on";
            }
            vk.createInstance();
            String[] why = new String[1];
            if (!vk.pick(ids, why)) {
                close();
                return why[0];
            }
            vk.createDevice();
            cmd = vk.allocCmd();
            geometry = new Geometry(vk);
            geometry.log = log;
            pass = new Pass(vk);
            open = true;
            log.accept("Vulkan device for lamp shadows: " + vk.deviceName + ", the graphics card of the OpenGL context (" + Vk.hex(ids.get(0)) + ")");
            return null;
        } catch (Throwable t) {
            close();
            return "Vulkan could not be set up (" + firstLine(t) + ")";
        }
    }

    private static String firstLine(Throwable t) {
        String s = String.valueOf(t);
        int end = s.indexOf('\n');
        return end < 0 ? s : s.substring(0, end).trim();
    }

    // what was submitted last is done: the processor may write and destroy
    private void settle() {
        if (pass != null) pass.release(0L);
        if (!inFlight) return;
        vk.await();
        inFlight = false;
        if (!timed) return;
        try (MemoryStack st = stackPush()) {
            LongBuffer r = st.mallocLong(3);
            Vk.ck(vkGetQueryPoolResults(vk.dev, vk.tsPool, 0, 3, r, 8, VK_QUERY_RESULT_64_BIT | VK_QUERY_RESULT_WAIT_BIT), "timestamps");
            buildMs = (r.get(1) - r.get(0)) * (double) vk.timestampPeriod / 1e6;
            traceMs = (r.get(2) - r.get(1)) * (double) vk.timestampPeriod / 1e6;
        }
    }

    @Override
    public void clear(int originX, int originY, int originZ) {
        settle();
        geometry.clear(originX, originY, originZ);
        pass.origin(originX, originY, originZ);
    }

    @Override
    public void model(int state, byte[] boxes, int count) {
        geometry.model(state, boxes, count);
    }

    @Override
    public void forget(int state) {
        geometry.forget(state);
    }

    @Override
    public void section(int x, int y, int z, short[] cells, int[] states, int count) {
        geometry.section(x, y, z, cells, states, count);
    }

    @Override
    public void lights(int maxLights, int samples) {
        settle();
        pass.lights(maxLights, samples);
    }

    @Override
    public void lightList(FloatBuffer list) {
        settle();
        pass.lightList(list);
    }

    @Override
    public void lightGrid(long firstInt, IntBuffer ints) {
        settle();
        pass.lightGrid(firstInt, ints);
        // no frame is tracing: the data must not pile up
        if (pass.waiting() < 64L << 20) return;
        vk.begin(cmd);
        pass.recordCopies(cmd);
        vk.submit(cmd, 0, 0);
        inFlight = true;
        timed = false;
    }

    @Override
    public int[] targets(int width, int height) {
        settle();
        return pass.targets(width, height);
    }

    @Override
    public void trace(int[] ints, float[] floats) {
        settle();
        vk.begin(cmd);
        vkCmdResetQueryPool(cmd, vk.tsPool, 0, 3);
        vkCmdWriteTimestamp(cmd, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, vk.tsPool, 0);
        geometry.frame(cmd, System.nanoTime());
        vkCmdWriteTimestamp(cmd, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, vk.tsPool, 1);
        boolean traced = ints != null && pass.ready();
        if (traced) pass.record(cmd, geometry.tlas, geometry.tlasVersion, ints, floats);
        vkCmdWriteTimestamp(cmd, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, vk.tsPool, 2);
        if (traced) pass.submit(cmd);
        else vk.submit(cmd, 0, 0);
        inFlight = timed = true;
        frames++;
    }

    @Override
    public double traceMs() {
        return traceMs;
    }

    @Override
    public double buildMs() {
        return buildMs;
    }

    @Override
    public String status() {
        if (!open) return "closed";
        long heap = vk.heapUsage();
        return String.format(java.util.Locale.ROOT, "%s; %.0f MiB of the graphics card and %.0f MiB of main memory taken through Vulkan%s; lights %s",
            geometry.status(), (vk.allocated - vk.hostBytes) / 1048576.0, vk.hostBytes / 1048576.0, heap >= 0 ? String.format(java.util.Locale.ROOT, " (%.0f MiB in use on it by this process)", heap / 1048576.0) : "",
            pass.status());
    }

    @Override
    public long cardBytes() {
        return vk.allocated - vk.hostBytes;
    }

    @Override
    public boolean busy() {
        return geometry.busy();
    }

    @Override
    public void close() {
        open = false;
        try {
            // memory OpenGL still uses must outlive its work: if it does not finish in time, nothing is freed
            if (pass != null && !pass.releaseGl(3_000_000_000L)) {
                log.accept("Vulkan objects kept: OpenGL has not finished with the textures it shared with them");
                return;
            }
            if (vk.dev != null) {
                vkDeviceWaitIdle(vk.dev);
                if (pass != null) pass.destroy();
                if (geometry != null) geometry.destroy();
            }
            pass = null;
            geometry = null;
            vk.destroyAll();
        } catch (Throwable t) {
            log.accept("Vulkan objects could not be released: " + firstLine(t));
        }
    }
}
