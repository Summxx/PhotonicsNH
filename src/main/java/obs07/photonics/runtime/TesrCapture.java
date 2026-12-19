package obs07.photonics.runtime;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Locale;

import org.joml.Matrix4f;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL32;
import org.lwjgl.opengl.GLSync;

import com.gtnewhorizons.angelica.api.glstate.GLState;
import com.gtnewhorizons.angelica.glsm.GLSMAttribStack;

import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.texture.TextureMap;
import net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher;
import net.minecraft.client.renderer.tileentity.TileEntitySpecialRenderer;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;
import obs07.photonics.core.Boot;
import obs07.photonics.rt.RendererTries;
import obs07.photonics.rt.SkyLight;
import obs07.photonics.rt.ViewVoxels;
import obs07.photonics.shader.Tuning;

// Voxel model of a block that only a tile entity renderer draws: the renderer is run off screen, in a
// small framebuffer, from the six sides, and colour and depth are read back. The pose is the one of the
// moment, without partial ticks. Any error switches the capture off for good: such blocks are boxes again.
// Reads go through a PBO a few frames later, depth packed into colour first since a depth read still stalls.
final class TesrCapture {

    static final int[] EMPTY = new int[0];
    // drawn, the read is not back: to be asked again in a later frame
    static final int[] WAIT = new int[0];

    private static final boolean ALLOWED = !"false".equalsIgnoreCase(System.getProperty("photonics.tesrCapture"));
    // -Dphotonics.tesrAsync=false, or tesrasync in debug.skip: every capture is read back at once. check, or
    // tesrasynccheck: read both ways, and the two compared
    private static final String ASYNC = System.getProperty("photonics.tesrAsync", "true");
    // -Dphotonics.tesrLog=N: the first N captures of each kind of tile entity go to the log
    private static final int LOGGED = Integer.getInteger("photonics.tesrLog", 0);
    // two pixels per voxel
    private static final int SIZE = 32;
    private static final int WIDTH = ViewVoxels.VIEWS * SIZE;
    // colour, then depth: four bytes a pixel each
    private static final int BYTES = WIDTH * SIZE * 4;
    private static final int SLOTS = 64;
    // frames after which a read is taken without the card saying it is done
    private static final int LATE = 240;
    // frames after which a capture nobody asked for again is forgotten: more than a paid back frame debt lasts
    private static final int STALE = 80;

    // a capture whose read is on its way
    private static final class Slot {

        int buffer;
        GLSync fence;
        boolean busy, back;
        long since, polled;
        TileEntity tile;
        // check: what the read at once gave
        boolean compared;
        int[] expected;
    }

    // a block waiting for a capture: of its own tile entity (face -1) or of the one on a face
    private static final class Pending {

        int face = -1;
        // null: nothing could be drawn yet
        Slot slot;
        // with no slot: the kind of tile entity whose tries are on their way; null: no buffer was free
        RendererTries gate;
        long asked;
    }

    private int framebuffer, colorTexture, depthTexture;
    // where the depth bits are written as colour, and the pass that writes them
    private int packFramebuffer, packTexture, packProgram, packArray;
    private boolean off = !ALLOWED;
    private boolean later, check;
    private final ByteBuffer packed = BufferUtils.createByteBuffer(2 * BYTES);
    private final ByteBuffer pixels = slice(0);
    private final FloatBuffer depths = slice(BYTES).asFloatBuffer();
    private final IntBuffer viewport = BufferUtils.createIntBuffer(16);
    private final FloatBuffer[] views = new FloatBuffer[ViewVoxels.VIEWS];
    private final FloatBuffer modelView = BufferUtils.createFloatBuffer(16), projection = BufferUtils.createFloatBuffer(16);
    private final Matrix4f matrix = new Matrix4f();
    private final int[] rgba = new int[WIDTH * SIZE];
    private final float[] depth = new float[WIDTH * SIZE];
    private final Slot[] slots = new Slot[SLOTS];
    private final HashMap<Long, Pending> pending = new HashMap<>();
    private int busy;
    // blocks that waited for a buffer and may try again in this frame
    private int room;
    private long frame;
    // set by capture() when it returns WAIT: where the read goes; null when nothing could be drawn, for want
    // of a buffer or, with gate, because the tries of the kind are all on their way
    private Slot sent;
    private RendererTries gate;
    long captured, drewNothing;
    private long collected, waitedFrames, forgotten, noBuffer, compared, differed, sendNanos, collectNanos;
    private final Perf perf;

    TesrCapture(Perf perf) {
        this.perf = perf;
        for (int view = 0; view < views.length; view++) {
            views[view] = BufferUtils.createFloatBuffer(16);
            views[view].put(ViewVoxels.matrix(view)).flip();
        }
        for (int i = 0; i < slots.length; i++) slots[i] = new Slot();
    }

    private ByteBuffer slice(int from) {
        ByteBuffer part = packed.duplicate();
        part.position(from).limit(from + BYTES);
        return part.slice().order(packed.order());
    }

    boolean off() {
        return off;
    }

    private boolean proven;

    // whether a capture has shown something: only then does an empty one mean "draws nothing"
    boolean proven() {
        return proven;
    }

    // Draws one textured quad through the whole capture path. Creates the framebuffer, makes the state
    // manager build what it needs for such draws, and checks that something really comes back; then the
    // same quad read through a buffer must come back the same, or every capture is read at once.
    void warmUp() {
        if (off) return;
        String mode = Tuning.skip("tesrasynccheck") ? "check" : Tuning.skip("tesrasync") ? "false" : ASYNC;
        later = check = false;
        long before = captured, beforeCollected = collected;
        int[] model = capture(null, null, 0, 0, 0, null);
        captured = before;
        if (off) return;
        if (model == null || model == EMPTY) {
            switchOff(null, "a test quad drawn off screen did not come back", null);
            return;
        }
        proven = true;
        if ("false".equalsIgnoreCase(mode)) {
            Boot.LOG.info("Tile entity renderer captures are read back at once (setting)");
            return;
        }
        // the pass says why when it cannot be made
        if (!pack()) return;
        int[] again = null;
        if (capture(null, null, 0, 0, 0, slots[0]) == WAIT) {
            try {
                GL32.glClientWaitSync(slots[0].fence, GL32.GL_SYNC_FLUSH_COMMANDS_BIT, 2_000_000_000L);
            } catch (Throwable t) {
                // the read below waits for it
            }
            again = collect(slots[0]);
        }
        captured = before;
        collected = beforeCollected;
        sendNanos = collectNanos = 0;
        if (off) return;
        later = again != null && again != EMPTY && Arrays.equals(model, again);
        check = later && "check".equalsIgnoreCase(mode);
        if (!later) {
            Boot.LOG.warn("Tile entity renderer captures are read back at once: the test quad read through a buffer {}",
                again == null || again == EMPTY ? "did not come back" : "came back different");
        }
    }

    // once a frame
    void frame() {
        frame++;
        room = SLOTS - busy;
        if ((frame & 15) != 0) return;
        long now = System.nanoTime();
        for (RendererTries tries : classes.values()) {
            long[] due = tries.due(now, 4);
            if (due != null) for (long key : due) wake(key);
        }
        for (Iterator<Pending> it = pending.values().iterator(); it.hasNext();) {
            Pending p = it.next();
            if (frame - p.asked <= STALE) continue;
            if (p.slot != null) release(p.slot);
            forgotten++;
            it.remove();
        }
    }

    // the blocks waiting for a capture are gone
    void forget() {
        for (Pending p : pending.values()) if (p.slot != null) release(p.slot);
        pending.clear();
    }

    // whether the block at this place waits for a read that is not back, or for other reads to be taken
    boolean waiting(int x, int y, int z) {
        if (pending.isEmpty() || off) return false;
        Pending p = pending.get(key(x, y, z));
        if (p == null) return false;
        p.asked = frame;
        if (p.slot != null) return !back(p.slot);
        if (p.gate != null) return p.gate.undecided();
        if (room <= 0) return true;
        room--;
        return false;
    }

    // whether a capture was already drawn or asked for the block at this place
    boolean asked(int x, int y, int z) {
        return !pending.isEmpty() && !off && pending.containsKey(key(x, y, z));
    }

    // the block at this place no longer wants what was asked for it
    void cancel(int x, int y, int z) {
        if (pending.isEmpty()) return;
        Pending p = pending.remove(key(x, y, z));
        if (p == null || p.slot == null) return;
        release(p.slot);
        forgotten++;
    }

    private static long key(int x, int y, int z) {
        return ((long) x & 0x3ffffff) << 38 | ((long) z & 0x3ffffff) << 12 | (y & 0xfffL);
    }

    // blocks to capture again, handed to the tracker after the frame's work
    private long[] woken = new long[64];
    private int wokenCount;

    private void wake(long key) {
        if (wokenCount == woken.length) woken = Arrays.copyOf(woken, woken.length * 2);
        woken[wokenCount++] = key;
    }

    void wake(SectionTracker tracker) {
        for (int i = 0; i < wokenCount; i++) {
            long key = woken[i];
            int x = (int) (key >> 38), y = (int) (key & 0xfff), z = (int) (key << 26 >> 38);
            tracker.blocksChanged(x, y, z, x, y, z);
        }
        wokenCount = 0;
    }

    // what renderers draw in this block (its own, or a neighbour's like double chests). null: not captured,
    // EMPTY: nothing solid, WAIT: ask again later, else the model indexed x | y << 4 | z << 8
    int[] block(World world, Block block, int x, int y, int z) {
        if (off) return null;
        long key = key(x, y, z);
        Pending p = pending.isEmpty() ? null : pending.get(key);
        int face = p == null ? -1 : p.face;
        for (;;) {
            int dx = face < 0 ? 0 : SkyLight.DX[face], dy = face < 0 ? 0 : SkyLight.DY[face], dz = face < 0 ? 0 : SkyLight.DZ[face];
            if (LOGGED > 0) asking = face < 0 ? null : world.getTileEntity(x, y, z);
            int[] part;
            TileEntity tile;
            if (p != null && p.slot != null) {
                p.asked = frame;
                if (!back(p.slot)) return WAIT;
                Slot slot = p.slot;
                tile = slot.tile;
                p.slot = null;
                if (tile != world.getTileEntity(x + dx, y + dy, z + dz)) {
                    // another tile entity stands there now: drawn again
                    release(slot);
                    forgotten++;
                    continue;
                }
                part = collect(slot);
                note(tile, dx, dy, dz, part);
            } else {
                tile = world.getTileEntity(x + dx, y + dy, z + dz);
                part = capture(tile, dx, dy, dz);
                if (part == WAIT) {
                    if (p == null) pending.put(key, p = new Pending());
                    p.face = face;
                    p.slot = sent;
                    p.gate = gate;
                    p.asked = frame;
                    return WAIT;
                }
            }
            // drawn again if the kind shows something later
            if (part == EMPTY && tile != null) tries(tile.getClass()).silent(key);
            if (part != EMPTY) {
                if (p != null) pending.remove(key);
                // a renderer next to it that cannot be captured ends the search
                return face < 0 || part != null ? part : EMPTY;
            }
            do face++;
            while (face < 6 && world.getBlock(x + SkyLight.DX[face], y + SkyLight.DY[face], z + SkyLight.DZ[face]) != block);
            if (face == 6) {
                if (p != null) pending.remove(key);
                return EMPTY;
            }
        }
    }

    // The offset is where the tile entity stands relative to the block being captured. WAIT: the read
    // goes to the buffer left in sent, or nothing could be drawn yet.
    private int[] capture(TileEntity tile, int offsetX, int offsetY, int offsetZ) {
        sent = null;
        gate = null;
        if (off || tile == null) return null;
        TileEntitySpecialRenderer renderer;
        try {
            renderer = TileEntityRendererDispatcher.instance.getSpecialRenderer(tile);
        } catch (Throwable t) {
            return null;
        }
        if (renderer == null) return null;
        // a kind of tile entity that never drew anything is not rendered again
        RendererTries tries = tries(tile.getClass());
        if (tries.givenUp(System.nanoTime())) {
            skipped++;
            return EMPTY;
        }
        Slot slot = null;
        if (later) {
            if (tries.undecided()) {
                gate = tries;
                return WAIT;
            }
            for (int i = 0; i < slots.length && slot == null; i++) if (!slots[i].busy) slot = slots[i];
            if (slot == null) {
                noBuffer++;
                return WAIT;
            }
        }
        int[] model = capture(renderer, tile, offsetX, offsetY, offsetZ, slot);
        if (model == WAIT) {
            slot.tile = tile;
            tries.sent();
            sent = slot;
            return WAIT;
        }
        note(tile, offsetX, offsetY, offsetZ, model);
        return model;
    }

    private final java.util.IdentityHashMap<Class<?>, RendererTries> classes = new java.util.IdentityHashMap<>();
    long skipped;

    private RendererTries tries(Class<?> kind) {
        RendererTries tries = classes.get(kind);
        if (tries == null) classes.put(kind, tries = new RendererTries());
        return tries;
    }

    // the tile entity of the block a neighbour is drawn for, for the log
    private TileEntity asking;

    // what a capture of this tile entity showed
    private void note(TileEntity tile, int offsetX, int offsetY, int offsetZ, int[] model) {
        if (tile == null || model == null) return;
        RendererTries tries = tries(tile.getClass());
        long[] again = tries.result(model != EMPTY, System.nanoTime());
        if (again != null) {
            for (long key : again) wake(key);
            Boot.LOG.info("Tile entity renderer of {} showed something after {} captures that showed nothing: {} blocks it left empty are captured again",
                tile.getClass().getName(), tries.results() - 1, again.length);
        }
        if (tries.results() > LOGGED) return;
        int voxels = 0;
        for (int voxel : model) if (voxel != 0) voxels++;
        Boot.LOG.info("Tile entity renderer capture {} of {} at {},{},{} for the block at {},{},{} ({}): {} voxels", tries.results(),
            tile.getClass().getSimpleName(), tile.xCoord, tile.yCoord, tile.zCoord, tile.xCoord - offsetX, tile.yCoord - offsetY,
            tile.zCoord - offsetZ, asking == null ? "its own" : asking.getClass().getSimpleName(), voxels);
    }

    // the tile entity classes given up on
    String silentClasses() {
        StringBuilder out = new StringBuilder();
        int n = 0;
        for (java.util.Map.Entry<Class<?>, RendererTries> e : classes.entrySet()) {
            if (!e.getValue().resting()) continue;
            if (n++ < 6) out.append(n > 1 ? ", " : "").append(e.getKey().getSimpleName());
        }
        return n == 0 ? "none" : n > 6 ? out + " and " + (n - 6) + " more" : out.toString();
    }

    // how the captures are read back
    String reads() {
        if (!later) return "at once";
        String text = String.format(Locale.ROOT, "%d later (after %.1f frames, %d never asked for, %d waits for a buffer; sent in %.0f ms, taken in %.0f ms)",
            collected, collected == 0 ? 0.0 : (double) waitedFrames / collected, forgotten, noBuffer, sendNanos / 1e6, collectNanos / 1e6);
        return check ? text + ", " + compared + " compared with a read at once, " + differed + " differed" : text;
    }

    // renderer null: the warm up quad. slot null: read at once, else WAIT and the read is in the slot
    private int[] capture(TileEntitySpecialRenderer renderer, TileEntity tile, int offsetX, int offsetY, int offsetZ, Slot slot) {
        if (framebuffer == 0 && !create()) return null;

        for (int i = 0; i < 16 && GL11.glGetError() != GL11.GL_NO_ERROR; i++) {
            // errors left by somebody else are not ours
        }
        // everything the renderer may touch is saved through the state manager and put back below
        int previousFramebuffer = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        int previousReadFramebuffer = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        int matrixMode = GL11.glGetInteger(GL11.GL_MATRIX_MODE);
        int activeTexture = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        int attribDepth = GLSMAttribStack.getAttribDepth();
        viewport.clear();
        GL11.glGetInteger(GL11.GL_VIEWPORT, viewport);
        GLState.getModelViewMatrix(matrix).get(modelView);
        GLState.getProjectionMatrix(matrix).get(projection);
        Throwable failure = null;
        boolean atOnce = slot == null;

        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();
        GL11.glOrtho(0, 1, 0, 1, 0, 1);
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPushMatrix();
        try {
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, framebuffer);
            GL11.glViewport(0, 0, WIDTH, SIZE);
            GL11.glDisable(GL11.GL_SCISSOR_TEST);
            GL11.glColorMask(true, true, true, true);
            GL11.glDepthMask(true);
            GL11.glClearColor(0f, 0f, 0f, 0f);
            GL11.glClearDepth(1.0);
            GL11.glClear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT);
            // unlit: what is read back is the texture times the colour the renderer sets
            GL11.glEnable(GL11.GL_DEPTH_TEST);
            GL11.glDepthFunc(GL11.GL_LEQUAL);
            GL11.glEnable(GL11.GL_ALPHA_TEST);
            GL11.glAlphaFunc(GL11.GL_GREATER, 0.1f);
            GL11.glDisable(GL11.GL_BLEND);
            GL11.glDisable(GL11.GL_LIGHTING);
            GL11.glDisable(GL11.GL_FOG);
            GL11.glEnable(GL11.GL_CULL_FACE);
            OpenGlHelper.setActiveTexture(OpenGlHelper.lightmapTexUnit);
            GL11.glDisable(GL11.GL_TEXTURE_2D);
            OpenGlHelper.setActiveTexture(OpenGlHelper.defaultTexUnit);
            GL11.glEnable(GL11.GL_TEXTURE_2D);
            for (int view = 0; view < views.length; view++) {
                GL11.glViewport(view * SIZE, 0, SIZE, SIZE);
                GL11.glMatrixMode(GL11.GL_MODELVIEW);
                GL11.glLoadMatrix(views[view]);
                GL11.glColor4f(1f, 1f, 1f, 1f);
                if (renderer != null) renderer.renderTileEntityAt(tile, offsetX, offsetY, offsetZ, 0f);
                else testQuad();
            }
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, framebuffer);
            long start = System.nanoTime();
            int previousPack = GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
            if (!atOnce && !send(slot)) atOnce = true;
            if (!atOnce) sendNanos += System.nanoTime() - start;
            if (atOnce || check) {
                // the first read waits for the graphics card to draw everything it was sent
                if (previousPack != 0) GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, 0);
                pixels.clear();
                GL11.glReadPixels(0, 0, WIDTH, SIZE, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, pixels);
                depths.clear();
                GL11.glReadPixels(0, 0, WIDTH, SIZE, GL11.GL_DEPTH_COMPONENT, GL11.GL_FLOAT, depths);
            }
            if (previousPack != 0) GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, previousPack);
            perf.count("tesr read", System.nanoTime() - start);
        } catch (Throwable t) {
            failure = t;
        } finally {
            try {
                GL11.glMatrixMode(GL11.GL_MODELVIEW);
                GL11.glPopMatrix();
                GL11.glLoadMatrix(modelView);
                GL11.glMatrixMode(GL11.GL_PROJECTION);
                GL11.glPopMatrix();
                GL11.glLoadMatrix(projection);
                GL11.glMatrixMode(matrixMode);
                // also what a renderer pushed and did not pop
                for (int i = 0; i < 64 && GLSMAttribStack.getAttribDepth() > attribDepth; i++) GL11.glPopAttrib();
                GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, previousFramebuffer);
                GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, previousReadFramebuffer);
                GL11.glViewport(viewport.get(0), viewport.get(1), viewport.get(2), viewport.get(3));
                OpenGlHelper.setActiveTexture(activeTexture);
            } catch (Throwable t) {
                if (failure == null) failure = t;
            }
        }
        int error = GL11.glGetError();
        if (failure != null || error != GL11.GL_NO_ERROR) {
            if (!atOnce) release(slot);
            switchOff(tile, failure != null ? failure.toString() : "OpenGL error 0x" + Integer.toHexString(error), failure);
            return null;
        }
        if (!atOnce) {
            slot.busy = true;
            slot.back = false;
            slot.since = frame;
            slot.polled = -1;
            slot.compared = check;
            slot.expected = check ? decode(false) : null;
            busy++;
            return WAIT;
        }
        return result(decode(false));
    }

    // Asks for colour and depth bits in the buffer of the slot, with a fence behind them. false: not possible
    // here, and every capture is read at once from now on.
    private boolean send(Slot slot) {
        try {
            if (slot.buffer == 0) {
                slot.buffer = GL15.glGenBuffers();
                GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, slot.buffer);
                GL15.glBufferData(GL21.GL_PIXEL_PACK_BUFFER, 2L * BYTES, GL15.GL_STREAM_READ);
            } else {
                GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, slot.buffer);
            }
            // BGRA is how the card keeps colour: no conversion that would make the driver wait
            GL11.glReadPixels(0, 0, WIDTH, SIZE, GL12.GL_BGRA, GL11.GL_UNSIGNED_BYTE, 0L);
            packDepth();
            GL11.glReadPixels(0, 0, WIDTH, SIZE, GL12.GL_BGRA, GL11.GL_UNSIGNED_BYTE, (long) BYTES);
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, 0);
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, framebuffer);
            slot.fence = GL32.glFenceSync(GL32.GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
            return true;
        } catch (Throwable t) {
            later = check = false;
            try {
                GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, 0);
                GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, framebuffer);
            } catch (Throwable ignored) {
                // read at once below
            }
            for (int i = 0; i < 16 && GL11.glGetError() != GL11.GL_NO_ERROR; i++) {
                // what the failed calls left
            }
            forget();
            Boot.LOG.warn("Tile entity renderer captures are read back at once from now on ({})", t.toString());
            return false;
        }
    }

    // The bits of each depth of the capture written as colour in the pack framebuffer, left bound: unlike depth,
    // colour comes back through a buffer without waiting. Called inside the state saved by capture().
    private void packDepth() {
        int previousProgram = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
        int previousArray = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING);
        int previousUnit = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        int previousTexture = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        try {
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, packFramebuffer);
            GL11.glViewport(0, 0, WIDTH, SIZE);
            GL11.glDisable(GL11.GL_DEPTH_TEST);
            GL11.glDisable(GL11.GL_ALPHA_TEST);
            GL11.glDisable(GL11.GL_BLEND);
            GL11.glDisable(GL11.GL_CULL_FACE);
            GL11.glDisable(GL11.GL_SCISSOR_TEST);
            GL11.glColorMask(true, true, true, true);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, depthTexture);
            GL20.glUseProgram(packProgram);
            GL30.glBindVertexArray(packArray);
            // one triangle over the whole target, made from the vertex index
            GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);
        } finally {
            GL30.glBindVertexArray(previousArray);
            GL20.glUseProgram(previousProgram);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, previousTexture);
            GL13.glActiveTexture(previousUnit);
        }
    }

    private static final String PACK_VERTEX = "#version 330 core\nvoid main() {\n"
        + "    vec2 corner = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));\n"
        + "    gl_Position = vec4(corner * 2.0 - 1.0, 0.0, 1.0);\n}\n";
    private static final String PACK_FRAGMENT = "#version 330 core\nuniform sampler2D depth;\nout vec4 color;\nvoid main() {\n"
        + "    uint bits = floatBitsToUint(texelFetch(depth, ivec2(gl_FragCoord.xy), 0).r);\n"
        + "    color = vec4(uvec4(bits, bits >> 8u, bits >> 16u, bits >> 24u) & 255u) / 255.0;\n}\n";

    // the pack framebuffer and pass; false when they cannot be made, and every capture is read at once
    private boolean pack() {
        if (packProgram != 0) return true;
        int vertex = 0, fragment = 0, program = 0;
        try {
            vertex = shader(GL20.GL_VERTEX_SHADER, PACK_VERTEX);
            fragment = shader(GL20.GL_FRAGMENT_SHADER, PACK_FRAGMENT);
            program = GL20.glCreateProgram();
            GL20.glAttachShader(program, vertex);
            GL20.glAttachShader(program, fragment);
            GL20.glLinkProgram(program);
            if (GL20.glGetProgrami(program, GL20.GL_LINK_STATUS) == GL11.GL_FALSE) {
                throw new IllegalStateException("link: " + GL20.glGetProgramInfoLog(program, 4096));
            }
            int previousProgram = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
            GL20.glUseProgram(program);
            GL20.glUniform1i(GL20.glGetUniformLocation(program, "depth"), 0);
            GL20.glUseProgram(previousProgram);
            int previousTexture = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
            int previousFramebuffer = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
            int previousReadFramebuffer = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
            packTexture = texture(GL11.GL_RGBA8, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, previousTexture);
            packFramebuffer = GL30.glGenFramebuffers();
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, packFramebuffer);
            GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, packTexture, 0);
            int status = GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER);
            GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, previousFramebuffer);
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, previousReadFramebuffer);
            if (status != GL30.GL_FRAMEBUFFER_COMPLETE) throw new IllegalStateException("framebuffer status 0x" + Integer.toHexString(status));
            packArray = GL30.glGenVertexArrays();
            packProgram = program;
            return true;
        } catch (Throwable t) {
            Boot.LOG.warn("Tile entity renderer captures are read back at once: no pass to read depth through a buffer ({})", t.toString());
            if (program != 0) GL20.glDeleteProgram(program);
            return false;
        } finally {
            if (vertex != 0) GL20.glDeleteShader(vertex);
            if (fragment != 0) GL20.glDeleteShader(fragment);
        }
    }

    private static int shader(int type, String source) {
        int shader = GL20.glCreateShader(type);
        GL20.glShaderSource(shader, source);
        GL20.glCompileShader(shader);
        if (GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE) {
            String log = GL20.glGetShaderInfoLog(shader, 4096);
            GL20.glDeleteShader(shader);
            throw new IllegalStateException("compile: " + log);
        }
        return shader;
    }

    // a texture of the size of a capture, bound to the current unit
    private static int texture(int internal, int format, int type) {
        int texture = GL11.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, internal, WIDTH, SIZE, 0, format, type, (ByteBuffer) null);
        return texture;
    }

    private boolean back(Slot slot) {
        if (slot.back) return true;
        if (slot.polled == frame) return false;
        slot.polled = frame;
        if (frame - slot.since > LATE) return slot.back = true;
        try {
            return slot.back = GL32.glClientWaitSync(slot.fence, 0, 0L) != GL32.GL_TIMEOUT_EXPIRED;
        } catch (Throwable t) {
            return slot.back = true;
        }
    }

    // what the slot holds; the slot is free again
    private int[] collect(Slot slot) {
        long start = System.nanoTime();
        boolean checked = slot.compared;
        int[] expected = slot.expected;
        TileEntity tile = slot.tile;
        waitedFrames += frame - slot.since;
        try {
            int previousPack = GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, slot.buffer);
            packed.clear();
            GL15.glGetBufferSubData(GL21.GL_PIXEL_PACK_BUFFER, 0L, packed);
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, previousPack);
        } catch (Throwable t) {
            try {
                GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, 0);
            } catch (Throwable ignored) {
                // switched off below
            }
            release(slot);
            switchOff(tile, t.toString(), t);
            return null;
        }
        perf.more("tesr read", System.nanoTime() - start);
        collectNanos += System.nanoTime() - start;
        release(slot);
        collected++;
        int[] voxels = decode(true);
        if (checked) {
            compared++;
            if (!Arrays.equals(expected, voxels)) {
                if (differed++ < 10) {
                    Boot.LOG.warn("Tile entity renderer capture of {} read later differs from the read at once",
                        tile == null ? "the test quad" : tile.getClass().getName());
                }
            }
        }
        return result(voxels);
    }

    private void release(Slot slot) {
        if (slot.fence != null) {
            try {
                GL32.glDeleteSync(slot.fence);
            } catch (Throwable t) {
                // nothing more to free
            }
        }
        slot.fence = null;
        if (slot.busy) {
            busy--;
            if (slot.tile != null) tries(slot.tile.getClass()).landed();
        }
        slot.tile = null;
        slot.expected = null;
        slot.busy = false;
    }

    // The voxels of what was read, null when nothing solid was drawn. stored: colour and depth bits in BGRA, as
    // a read later takes them; else RGBA and float depths.
    private int[] decode(boolean stored) {
        int red = stored ? 2 : 0, blue = stored ? 0 : 2;
        for (int i = 0; i < rgba.length; i++) {
            int o = i * 4;
            rgba[i] = (packed.get(o + red) & 0xff) | (packed.get(o + 1) & 0xff) << 8 | (packed.get(o + blue) & 0xff) << 16
                | (packed.get(o + 3) & 0xff) << 24;
            depth[i] = stored ? Float.intBitsToFloat((packed.get(BYTES + o + 2) & 0xff) | (packed.get(BYTES + o + 1) & 0xff) << 8
                | (packed.get(BYTES + o) & 0xff) << 16 | (packed.get(BYTES + o + 3) & 0xff) << 24) : packed.getFloat(BYTES + o);
        }
        return ViewVoxels.fill(SIZE, rgba, depth);
    }

    private int[] result(int[] model) {
        if (model == null) {
            drewNothing++;
            // nothing ever shown: the capture probably does not work here
            if (!proven && drewNothing >= 50) {
                switchOff(null, "nothing was ever drawn in " + drewNothing + " captures", null);
                return null;
            }
            return EMPTY;
        }
        captured++;
        proven = true;
        return model;
    }

    // a square across the middle of the block, facing +Z, with the block atlas on it
    private static void testQuad() {
        Minecraft.getMinecraft().getTextureManager().bindTexture(TextureMap.locationBlocksTexture);
        Tessellator tessellator = Tessellator.instance;
        tessellator.startDrawingQuads();
        tessellator.addVertexWithUV(0.0, 0.0, 0.5, 0.0, 1.0);
        tessellator.addVertexWithUV(1.0, 0.0, 0.5, 1.0, 1.0);
        tessellator.addVertexWithUV(1.0, 1.0, 0.5, 1.0, 0.0);
        tessellator.addVertexWithUV(0.0, 1.0, 0.5, 0.0, 0.0);
        tessellator.draw();
    }

    private boolean create() {
        try {
            int previousTexture = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
            int previousFramebuffer = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
            int previousReadFramebuffer = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
            colorTexture = texture(GL11.GL_RGBA8, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE);
            // a texture, for the pass that turns depth into colour
            depthTexture = texture(GL14.GL_DEPTH_COMPONENT24, GL11.GL_DEPTH_COMPONENT, GL11.GL_UNSIGNED_INT);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, previousTexture);
            framebuffer = GL30.glGenFramebuffers();
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, framebuffer);
            GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, colorTexture, 0);
            GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_DEPTH_ATTACHMENT, GL11.GL_TEXTURE_2D, depthTexture, 0);
            int status = GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER);
            GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, previousFramebuffer);
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, previousReadFramebuffer);
            if (status != GL30.GL_FRAMEBUFFER_COMPLETE) {
                switchOff(null, "framebuffer status 0x" + Integer.toHexString(status), null);
                return false;
            }
            return true;
        } catch (Throwable t) {
            switchOff(null, t.toString(), t);
            return false;
        }
    }

    private void switchOff(TileEntity tile, String why, Throwable failure) {
        off = true;
        String what = tile == null ? "" : " while drawing " + tile.getClass().getName();
        Boot.LOG.warn(
            "Tile entity renderer capture switched off" + what + " (" + why + "): blocks drawn only by such renderers are plain boxes from now on",
            failure);
    }

    void destroy() {
        forget();
        try {
            for (Slot slot : slots) {
                if (slot.buffer != 0) GL15.glDeleteBuffers(slot.buffer);
                slot.buffer = 0;
            }
            if (framebuffer != 0) GL30.glDeleteFramebuffers(framebuffer);
            if (depthTexture != 0) GL11.glDeleteTextures(depthTexture);
            if (colorTexture != 0) GL11.glDeleteTextures(colorTexture);
            if (packFramebuffer != 0) GL30.glDeleteFramebuffers(packFramebuffer);
            if (packTexture != 0) GL11.glDeleteTextures(packTexture);
            if (packProgram != 0) GL20.glDeleteProgram(packProgram);
            if (packArray != 0) GL30.glDeleteVertexArrays(packArray);
        } catch (Throwable t) {
            // nothing more to free
        }
        framebuffer = depthTexture = colorTexture = packFramebuffer = packTexture = packProgram = packArray = 0;
    }
}
