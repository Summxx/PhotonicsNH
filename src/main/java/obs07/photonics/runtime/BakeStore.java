package obs07.photonics.runtime;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.IntBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL43;

import obs07.photonics.core.Boot;
import obs07.photonics.rt.Layout;
import obs07.photonics.rt.LightCompiler;
import obs07.photonics.rt.VoxelColor;

// Lamp light kept by place in the world (lamp.bake). The lighting pass feeds a table of cells of the surfaces
// with whole rounds of its lamps; a cell that has enough of them is shown as it is and no longer traced. The
// table lives on the graphics card with an exact key a cell; here are its buffers and the epochs of the nodes
// of the light grid: a node whose lamps, or the shape of the blocks around it, changed gets a new epoch, and
// its cells are fed again while they still show what they had.
final class BakeStore {

    // ints of an entry of the table: key x, key z, key y | face | level | taken, epoch | kept, kept light (two
    // half floats, one), sums of the rounds gathered (fixed point, 1/1024), rounds gathered, two unused
    static final int ENTRY = 12;
    // a node no cell may be read in, and the bit that drops what the cells of a node hold
    static final int UNKNOWN = 0, DROP = 0x8000, FIRST = 1;
    // nodes of the window of the structure: 64 x 64 x 64 of 8 blocks
    static final int SIDE = 64, NODES = SIDE * SIDE * SIDE;
    // blocks around a changed section whose cells may see it change
    static final int REACH = 24;

    private final int[] buffers = new int[2];
    private boolean created;
    private int entries;
    private final int[] window = new int[NODES];
    private IntBuffer upload;
    private boolean windowDirty;
    private int originX = Integer.MIN_VALUE, originY, originZ;
    // nodes, by their place in the world, whose epoch is not the first one
    private final Map<Long, Integer> epochs = new HashMap<>();
    // shape of each section and of each model, lamps listed in each node, by place in the world
    private final Map<Long, Long> sectionShapes = new HashMap<>();
    // the blocks of each section (cell, state), to say what it is made of from the models as they are known now
    private final Map<Long, int[]> sectionCells = new HashMap<>();
    private final Map<Integer, Long> modelShapes = new HashMap<>();
    private final Map<Long, Integer> nodeLights = new HashMap<>();
    long invalidated, sectionChanges, lightChanges;
    // what the file of the world held, by node, until the node is found as it was (blocks and lamps) or not
    private final Map<Long, Long> pending = new HashMap<>();
    private Path file;
    private boolean loadWanted;
    private long idleSince;
    int savedCells, loadedCells, verifiedNodes, droppedNodes;
    private static final int MAGIC = 0x5048424B, VERSION = 3;
    // what the nodes waiting for their check depend on: blocks, lamps
    private final Map<Long, long[]> pendingParts = new HashMap<>();
    int droppedByBlocks, droppedByLamps;

    boolean created() {
        return created;
    }

    int bytes() {
        return created ? entries * ENTRY * 4 + NODES * 4 : 0;
    }

    // mib: room of the table on the graphics card
    boolean create(int mib) {
        destroy();
        int count = Integer.highestOneBit(Math.max(1 << 16, (int) Math.min(1L << 26, ((long) mib << 20) / (ENTRY * 4))));
        int previous = GL11.glGetInteger(GL43.GL_SHADER_STORAGE_BUFFER_BINDING);
        while (GL11.glGetError() != GL11.GL_NO_ERROR) {
            // errors of others are not ours
        }
        buffers[0] = GL15.glGenBuffers();
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, buffers[0]);
        GL15.glBufferData(GL43.GL_SHADER_STORAGE_BUFFER, (long) count * ENTRY * 4, GL15.GL_DYNAMIC_DRAW);
        clear(count);
        buffers[1] = GL15.glGenBuffers();
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, buffers[1]);
        GL15.glBufferData(GL43.GL_SHADER_STORAGE_BUFFER, (long) NODES * 4, GL15.GL_DYNAMIC_DRAW);
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, previous);
        int error = GL11.glGetError();
        if (error != GL11.GL_NO_ERROR) {
            Boot.LOG.error("OpenGL error 0x{} while allocating the lamp light table", Integer.toHexString(error));
            destroy();
            return false;
        }
        entries = count;
        created = true;
        originX = Integer.MIN_VALUE;
        Boot.LOG.info("Lamp light table: {} cells, {} MiB", count, ((long) count * ENTRY * 4 + NODES * 4) >> 20);
        return true;
    }

    // the table empty: buffers[0] must be bound
    private void clear(int count) {
        IntBuffer zero = BufferUtils.createIntBuffer(1 << 18);
        for (long at = 0; at < (long) count * ENTRY; at += zero.capacity()) {
            zero.clear();
            zero.limit((int) Math.min(zero.capacity(), (long) count * ENTRY - at));
            GL15.glBufferSubData(GL43.GL_SHADER_STORAGE_BUFFER, 4L * at, zero);
        }
    }

    // what was learnt of the world goes: a new structure; what had settled is written first, and read again
    void restart() {
        if (created && file != null) save();
        pending.clear();
        pendingParts.clear();
        loadWanted = file != null;
        epochs.clear();
        sectionShapes.clear();
        sectionCells.clear();
        nodeLights.clear();
        if (!created) return;
        int previous = GL11.glGetInteger(GL43.GL_SHADER_STORAGE_BUFFER_BINDING);
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, buffers[0]);
        clear(entries);
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, previous);
        originX = Integer.MIN_VALUE;
    }

    void destroy() {
        for (int i = 0; i < 2; i++) {
            if (buffers[i] != 0) GL15.glDeleteBuffers(buffers[i]);
            buffers[i] = 0;
        }
        created = false;
        entries = 0;
    }

    void bind(int table, int epochIndex) {
        if (!created) return;
        int previous = GL11.glGetInteger(GL43.GL_SHADER_STORAGE_BUFFER_BINDING);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, table, buffers[0]);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, epochIndex, buffers[1]);
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, previous);
    }

    static long node(int x, int y, int z) {
        return ((long) (x & 0xFFFFFF) << 40) | ((long) (z & 0xFFFFFF) << 16) | (y & 0xFFFF);
    }

    // origin of the window in blocks; the epochs follow it and are sent when they changed
    void frame(int x, int y, int z) {
        if (!created) return;
        if (x != originX || y != originY || z != originZ) {
            originX = x;
            originY = y;
            originZ = z;
            for (int i = 0; i < NODES; i++) window[i] = FIRST;
            int nx = Math.floorDiv(x, 8), ny = Math.floorDiv(y, 8), nz = Math.floorDiv(z, 8);
            for (Map.Entry<Long, Integer> e : epochs.entrySet()) {
                long k = e.getKey();
                int ax = (int) (k << 0 >> 40), az = (int) (k << 24 >> 40), ay = (int) (short) k;
                int wx = ax - nx, wy = ay - ny, wz = az - nz;
                if (wx < 0 || wy < 0 || wz < 0 || wx >= SIDE || wy >= SIDE || wz >= SIDE) continue;
                window[(wy * SIDE + wz) * SIDE + wx] = e.getValue();
            }
            windowDirty = true;
        }
        if (!windowDirty) return;
        windowDirty = false;
        if (upload == null) upload = BufferUtils.createIntBuffer(NODES);
        upload.clear();
        upload.put(window).flip();
        int previous = GL11.glGetInteger(GL43.GL_SHADER_STORAGE_BUFFER_BINDING);
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, buffers[1]);
        GL15.glBufferSubData(GL43.GL_SHADER_STORAGE_BUFFER, 0L, upload);
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, previous);
    }

    // the cells of a node are fed again; what they show stays until the new light is gathered
    private void invalidate(int ax, int ay, int az, boolean drop) {
        long key = node(ax, ay, az);
        if (pending.containsKey(key)) return;
        // each node counts its own changes: a count shared by all would come back to a value the cells of a
        // node still hold long before that node changed as often
        Integer was = epochs.get(key);
        int last = was == null || (was & 0x7fff) == UNKNOWN ? FIRST : was & 0x7fff;
        int epoch = last >= 0x7fff ? FIRST + 1 : last + 1;
        if (drop) epoch |= DROP;
        epochs.put(key, epoch);
        invalidated++;
        if (originX == Integer.MIN_VALUE) return;
        int wx = ax - Math.floorDiv(originX, 8), wy = ay - Math.floorDiv(originY, 8), wz = az - Math.floorDiv(originZ, 8);
        if (wx < 0 || wy < 0 || wz < 0 || wx >= SIDE || wy >= SIDE || wz >= SIDE) return;
        window[(wy * SIDE + wz) * SIDE + wx] = epoch;
        windowDirty = true;
    }

    int epochOf(int ax, int ay, int az) {
        Integer epoch = epochs.get(node(ax, ay, az));
        return epoch == null ? FIRST : epoch;
    }

    // what blocks the rays: the opaque voxels, and the colour of the others, which tint them
    void model(int state, int[] voxels) {
        long h = 0x9E3779B97F4A7C15L;
        for (int i = 0; i < Layout.NODE_CELLS; i++) {
            int v = voxels[i];
            if (v == 0) continue;
            long bit = VoxelColor.opaque(v) ? 1 : (v & 0xffffffffL) << 1;
            h = (h ^ (i * 0x100000001B3L + bit)) * 0xff51afd7ed558ccdL;
        }
        modelShapes.put(state, h);
    }

    // a section as the structure gets it (null: gone); when what blocks the rays changed, the nodes around it.
    // A section that goes is most often one the renderer let go: the world did not change, so its shape is
    // kept and the cells around it with it; it comes back the same
    void section(int sx, int sy, int sz, int[] states) {
        if (states == null) return;
        long h = 0;
        int n = 0;
        for (int i = 0; i < Layout.NODE_CELLS; i++) if (states[i] != 0) n++;
        int[] cells = new int[2 * n];
        for (int i = 0, k = 0; i < Layout.NODE_CELLS; i++) {
            int s = states[i];
            if (s == 0) continue;
            cells[k++] = i;
            cells[k++] = s;
            Long m = modelShapes.get(s);
            long v = m != null ? m : s * 0x9E3779B97F4A7C15L;
            h += (v ^ (i * 0xC2B2AE3D27D4EB4FL)) * 0x165667B19E3779F9L;
        }
        if (n > 0) sectionCells.put(node(sx, sy, sz), cells);
        else sectionCells.remove(node(sx, sy, sz));
        long key = node(sx, sy, sz);
        Long before = h == 0 ? sectionShapes.remove(key) : sectionShapes.put(key, h);
        // a section that comes is a change too: cells near it may have been fed before it was there
        if (before == null ? h == 0 : before == h) return;
        sectionChanges++;
        int r = (REACH + 7) / 8;
        for (int ny = sy * 2 - r; ny <= sy * 2 + 1 + r; ny++) {
            for (int nz = sz * 2 - r; nz <= sz * 2 + 1 + r; nz++) {
                for (int nx = sx * 2 - r; nx <= sx * 2 + 1 + r; nx++) invalidate(nx, ny, nz, false);
            }
        }
    }

    // the light grid for the window at this origin (blocks): its nodes in [first, last] of a row are new
    void lights(LightCompiler.Result result, int row, int first, int last, int[] rowInts, int samples, boolean smooth) {
        int stride = 1 + samples;
        int bx = Math.floorDiv(result.originX, 8), by = Math.floorDiv(result.originY, 8), bz = Math.floorDiv(result.originZ, 8);
        int y = row / SIDE, z = row % SIDE;
        for (int x = first; x <= last; x++) {
            int at = x * stride, n = rowInts[at], h = 0;
            for (int i = 0; i < n; i++) {
                int entry = rowInts[at + 1 + i];
                int light = smooth ? entry & 0xffff : entry;
                int e = 0x27d4eb2d * (entry >>> 16) + 1;
                for (int k = 0; k < LightCompiler.FLOATS && light * LightCompiler.FLOATS + k < result.list.length; k++) {
                    e = (e ^ Float.floatToRawIntBits(result.list[light * LightCompiler.FLOATS + k])) * 0x01000193;
                }
                h += e;
            }
            long key = node(bx + x, by + y, bz + z);
            Integer before = h == 0 ? nodeLights.remove(key) : nodeLights.put(key, h);
            if ((before == null ? 0 : before) == h) continue;
            lightChanges++;
            invalidate(bx + x, by + y, bz + z, false);
        }
    }

    String status() {
        if (!created) return "off";
        return String.format(java.util.Locale.ROOT,
            "%d cells (%d MiB), %d node changes (%d by blocks, %d by lamps); file: %d cells read, %d nodes found as they were, %d not, %d waiting, %d cells written",
            entries, bytes() >> 20, invalidated, sectionChanges, lightChanges, loadedCells, verifiedNodes, droppedNodes, pending.size(), savedCells);
    }

    // the file of the world the player is in (null: none), every frame; it is read once the table is there
    void useFile(Path now) {
        if (now == null ? file == null : now.equals(file)) {
            if (loadWanted && created) load();
            return;
        }
        file = now;
        pending.clear();
        pendingParts.clear();
        loadWanted = now != null;
        if (loadWanted && created) load();
    }

    // the world goes: what settled is written
    void close() {
        if (created && file != null) save();
        file = null;
        loadWanted = false;
        pending.clear();
        pendingParts.clear();
    }

    // slot of a key in the table, as the lighting pass finds it
    static int slot(int kx, int kz, int ky, int i, int count) {
        int h = kx * 0x8da6b343 ^ kz * 0xcb1ab31f ^ ky * 0xd8163841;
        h ^= h >>> 16;
        h *= 0x7feb352d;
        h ^= h >>> 15;
        h *= 0x846ca68b;
        h ^= h >>> 16;
        return (h + i) & (count - 1);
    }

    // the node of the light grid a cell of the table is in, by place in the world
    static long nodeOf(int kx, int kz, int ky, float cell) {
        int tag = ky >>> 16 & 0x7fff;
        float size = cell * ((tag >> 3 & 1) != 0 ? 4f : 1f);
        int y = (short) (ky & 0xffff);
        return node((int) Math.floor((kx + 0.5f) * size / 8f), (int) Math.floor((y + 0.5f) * size / 8f), (int) Math.floor((kz + 0.5f) * size / 8f));
    }

    // what a section is made of, from the models only (state ids differ from one session to the next); 0 for
    // none, UNSURE while one of its models is not known yet: what it is made of cannot be told then
    static final long UNSURE = 0x7FF8DEADBEEF0001L;

    private long content(long section) {
        int[] cells = sectionCells.get(section);
        if (cells == null) return 0;
        long h = 1;
        for (int k = 0; k < cells.length; k += 2) {
            Long m = modelShapes.get(cells[k + 1]);
            if (m == null) return UNSURE;
            h += (m ^ (cells[k] * 0xC2B2AE3D27D4EB4FL)) * 0x165667B19E3779F9L;
        }
        return h;
    }

    // what a node depends on: the blocks of the sections within reach
    private long shapes(long node) {
        int nx = (int) (node >> 40), nz = (int) (node << 24 >> 40), ny = (short) node;
        int sx = Math.floorDiv(nx, 2), sy = Math.floorDiv(ny, 2), sz = Math.floorDiv(nz, 2);
        long h = 0x84222325CBF29CE4L;
        for (int dy = -1; dy <= 1; dy++) {
            for (int dz = -1; dz <= 1; dz++) {
                for (int dx = -1; dx <= 1; dx++) {
                    long c = content(node(sx + dx, sy + dy, sz + dz));
                    if (c == UNSURE) return UNSURE;
                    h = (h ^ c + (dx + 3) * 49 + (dy + 3) * 7 + dz) * 0x100000001B3L;
                }
            }
        }
        return h;
    }

    // and the lamps it lists
    private long lightsOf(long node) {
        Integer lights = nodeLights.get(node);
        return lights == null ? 0 : lights;
    }

    private String header() {
        String pack = "";
        try {
            pack = net.coderbot.iris.Iris.getIrisConfig().getShaderPackName().orElse("");
        } catch (Throwable ignored) {
            // no name: the file still holds for an unnamed pack
        }
        return pack + "|" + obs07.photonics.shader.Tuning.bakeCell + "|" + obs07.photonics.shader.LampBlend.BAKE_FAR;
    }

    // the settled cells, with what their node depends on
    private void save() {
        long start = System.nanoTime();
        IntBuffer table = BufferUtils.createIntBuffer(entries * ENTRY);
        int previous = GL11.glGetInteger(GL43.GL_SHADER_STORAGE_BUFFER_BINDING);
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, buffers[0]);
        GL15.glGetBufferSubData(GL43.GL_SHADER_STORAGE_BUFFER, 0L, table);
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, previous);
        int rounds = obs07.photonics.shader.Tuning.bakeRounds;
        float cell = obs07.photonics.shader.Tuning.bakeCell;
        List<int[]> cells = new ArrayList<>();
        Map<Long, long[]> contexts = new HashMap<>();
        for (int i = 0; i < entries; i++) {
            int at = i * ENTRY, ky = table.get(at + 2);
            if (ky == 0 || table.get(at + 9) < rounds) continue;
            int kx = table.get(at), kz = table.get(at + 1);
            long node = nodeOf(kx, kz, ky, cell);
            Integer epoch = epochs.get(node);
            // a node of the file not checked yet holds its cells as they were read: written again as they are
            int now = epoch == null || pending.containsKey(node) ? FIRST : epoch;
            if ((table.get(at + 3) & 0x7fff) != (now & 0x7fff) || (now & DROP) != 0) continue;
            long[] parts = pendingParts.get(node);
            if (parts == null && now == UNKNOWN) continue;
            if (!contexts.containsKey(node)) {
                long[] made = parts != null ? parts : new long[] { shapes(node), lightsOf(node) };
                contexts.put(node, made[0] == UNSURE ? null : made);
            }
            if (contexts.get(node) == null) continue;
            cells.add(new int[] { kx, kz, ky, table.get(at + 6), table.get(at + 7), table.get(at + 8) });
        }
        if (cells.isEmpty()) return;
        try {
            Files.createDirectories(file.getParent());
            Path temp = file.resolveSibling(file.getFileName() + ".tmp");
            try (OutputStream raw = Files.newOutputStream(temp)) {
                DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new DeflaterOutputStream(raw), 1 << 16));
                out.writeInt(MAGIC);
                out.writeInt(VERSION);
                out.writeUTF(header());
                out.writeInt(rounds);
                out.writeInt(cells.size());
                for (int[] c : cells) for (int v : c) out.writeInt(v);
                contexts.values().removeIf(v -> v == null);
                out.writeInt(contexts.size());
                for (Map.Entry<Long, long[]> e : contexts.entrySet()) {
                    out.writeLong(e.getKey());
                    out.writeLong(e.getValue()[0]);
                    out.writeLong(e.getValue()[1]);
                }
                out.flush();
                out.close();
            }
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
            savedCells = cells.size();
            Boot.LOG.info("Lamp light table written: {} settled cells in {} nodes, {} KiB, {} ms", cells.size(), contexts.size(), Files.size(file) >> 10,
                (System.nanoTime() - start) / 1_000_000L);
        } catch (Throwable t) {
            Boot.LOG.warn("Lamp light table {} cannot be written: {}", file, t.toString());
        }
    }

    // the settled cells of the file go into the table; their nodes wait for their check
    private void load() {
        loadWanted = false;
        if (file == null || !Files.isRegularFile(file)) return;
        long start = System.nanoTime();
        int rounds = obs07.photonics.shader.Tuning.bakeRounds;
        float cell = obs07.photonics.shader.Tuning.bakeCell;
        IntBuffer table = BufferUtils.createIntBuffer(entries * ENTRY);
        int placed = 0;
        Map<Long, long[]> contexts = new HashMap<>();
        try (InputStream raw = new BufferedInputStream(Files.newInputStream(file), 1 << 16)) {
            DataInputStream in = new DataInputStream(new InflaterInputStream(raw));
            if (in.readInt() != MAGIC || in.readInt() != VERSION) throw new IllegalStateException("not a lamp light table");
            String header = in.readUTF();
            if (!header.equals(header())) {
                Boot.LOG.info("Lamp light table {} not used: made for {}, now {}", file, header, header());
                return;
            }
            int fileRounds = in.readInt(), count = in.readInt();
            if (count < 0 || count > entries || fileRounds <= 0) throw new IllegalStateException("damaged");
            for (int c = 0; c < count; c++) {
                int kx = in.readInt(), kz = in.readInt(), ky = in.readInt();
                long r = in.readInt() & 0xffffffffL, g = in.readInt() & 0xffffffffL, b = in.readInt() & 0xffffffffL;
                if (ky == 0) continue;
                for (int i = 0; i < 8; i++) {
                    int at = slot(kx, kz, ky, i, entries) * ENTRY;
                    if (table.get(at + 2) != 0) continue;
                    table.put(at, kx).put(at + 1, kz).put(at + 2, ky).put(at + 3, FIRST);
                    table.put(at + 6, (int) (r * rounds / fileRounds)).put(at + 7, (int) (g * rounds / fileRounds)).put(at + 8, (int) (b * rounds / fileRounds));
                    table.put(at + 9, rounds);
                    placed++;
                    break;
                }
            }
            int nodes = in.readInt();
            if (nodes < 0 || nodes > NODES * 64) throw new IllegalStateException("damaged");
            for (int i = 0; i < nodes; i++) contexts.put(in.readLong(), new long[] { in.readLong(), in.readLong() });
        } catch (Throwable t) {
            Boot.LOG.warn("Lamp light table {} not used: {}", file, t.toString());
            return;
        }
        int previous = GL11.glGetInteger(GL43.GL_SHADER_STORAGE_BUFFER_BINDING);
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, buffers[0]);
        GL15.glBufferSubData(GL43.GL_SHADER_STORAGE_BUFFER, 0L, table);
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, previous);
        pending.clear();
        pendingParts.clear();
        for (Map.Entry<Long, long[]> e : contexts.entrySet()) {
            pending.put(e.getKey(), 0L);
            pendingParts.put(e.getKey(), e.getValue());
            epochs.put(e.getKey(), UNKNOWN);
        }
        originX = Integer.MIN_VALUE;
        loadedCells = placed;
        Boot.LOG.info("Lamp light table read: {} settled cells in {} nodes, kept unread until their blocks and lamps are found as they were ({} ms)", placed,
            contexts.size(), (System.nanoTime() - start) / 1_000_000L);
    }

    // once the sections and the light grid are all there, each node the file held is found as it was, or dropped
    void check(boolean idle, long now) {
        if (pending.isEmpty() || originX == Integer.MIN_VALUE) return;
        if (!idle) {
            idleSince = 0;
            return;
        }
        if (idleSince == 0) idleSince = now;
        if (now - idleSince < 3_000_000_000L) return;
        int bx = Math.floorDiv(originX, 8), by = Math.floorDiv(originY, 8), bz = Math.floorDiv(originZ, 8);
        int found = 0, lost = 0;
        for (Long node : new ArrayList<>(pending.keySet())) {
            int nx = (int) (node >> 40), nz = (int) (node << 24 >> 40), ny = (short) (long) node;
            // the sections within reach must be in the window too
            if (nx - bx < 4 || ny - by < 4 || nz - bz < 4 || nx - bx >= SIDE - 4 || ny - by >= SIDE - 4 || nz - bz >= SIDE - 4) continue;
            long shape = shapes(node);
            if (shape == UNSURE) continue;
            pending.remove(node);
            long[] saved = pendingParts.remove(node);
            boolean blocks = saved[0] == shape, lamps = saved[1] == lightsOf(node);
            if (!blocks) droppedByBlocks++;
            if (!lamps) droppedByLamps++;
            if (blocks && lamps) {
                epochs.remove(node);
                int wx = nx - bx, wy = ny - by, wz = nz - bz;
                window[(wy * SIDE + wz) * SIDE + wx] = FIRST;
                windowDirty = true;
                found++;
            } else {
                epochs.remove(node);
                invalidate(nx, ny, nz, true);
                lost++;
            }
        }
        verifiedNodes += found;
        droppedNodes += lost;
        if (found + lost > 0) {
            Boot.LOG.info("Lamp light table: {} nodes found as they were, {} changed since ({} by their blocks, {} by their lamps; {} still waiting)", found,
                lost, droppedByBlocks, droppedByLamps, pending.size());
        }
    }
}
