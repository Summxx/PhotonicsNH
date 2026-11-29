package obs07.photonics.vk;

import static org.lwjgl.system.MemoryStack.stackPush;
import static org.lwjgl.system.MemoryUtil.*;
import static org.lwjgl.vulkan.KHRAccelerationStructure.*;
import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.VK12.*;

import java.nio.LongBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import obs07.photonics.rt.BoxMesher;

// What the shadow rays are traced against. One bottom level structure a model (its opaque voxels as boxes),
// built the first time a section uses it and compacted; one instance a block; the full cubes of a section
// together in one small structure of their own. The top level structure over the instances is built again
// at a bounded rate. Nothing here waits for the graphics card: a structure built in one frame is compacted
// in the next and used from the one after, and what is replaced is destroyed once no top level structure
// that may still be traced points at it.
final class Geometry {

    private static final int QUEUED = 1, BUILT = 2, COPIED = 3, READY = 4;
    private static final int BATCH = 1024;
    private static final Blas[] NO_REFS = new Blas[0];

    static final class Blas {

        byte[] boxes;
        int count, stage, users, tag;
        float scale;
        long as, addr, built;
        Arena.Slice slice, temp;
        boolean dead;
    }

    static final class Look {

        byte[] boxes;
        int count;
        boolean cube;
        Blas blas;
    }

    static final class Sec {

        final int x, y, z;
        // as last given
        short[] cells;
        int[] states;
        int count;
        boolean dirty, waiting;
        // what the instances hold, and what they will hold once it is built
        Blas[] refs = NO_REFS, nextRefs = NO_REFS;
        short[] nextCells;
        int refCount, nextCount;
        Blas cubes, nextCubes;
        long first = -1;
        int cap, live;

        Sec(int x, int y, int z) {
            this.x = x;
            this.y = y;
            this.z = z;
        }
    }

    private final Vk vk;
    private final Arena arena;
    private final Map<Integer, Look> looks = new HashMap<>();
    private final Map<Long, Sec> sections = new HashMap<>();
    private final ArrayDeque<Sec> dirty = new ArrayDeque<>();
    private final List<Sec> waiting = new ArrayList<>();
    private final ArrayDeque<Blas> queue = new ArrayDeque<>();
    private final List<Blas> built = new ArrayList<>(), copied = new ArrayList<>(), limbo = new ArrayList<>();
    private final BoxMesher mesher = new BoxMesher();
    private final boolean[] mask = new boolean[4096];
    private final byte[] meshed = new byte[6 * 4096];
    private Blas[] refsScratch = new Blas[4096];
    private final short[] cellsScratch = new short[4096];

    private Vk.Buf vertices, indices, scratch, instances, tlasBuf, tlasScratch;
    private Ranges slots;
    private long sizePool;
    long tlas;
    // changes each time the top level structure is made again: the handle alone may come back with the same value
    long tlasVersion;
    java.util.function.Consumer<String> log;
    private int tlasCapacity;
    private boolean tlasDirty, tlasForce;
    private long lastTlas;
    private int originX, originY, originZ;
    // boxes a frame may send to be built, and the least time between two builds of the top level structure
    int boxBudget = Integer.getInteger("photonics.rt.boxes", 12000);
    long tlasInterval = Long.getLong("photonics.rt.tlasMs", 250L) * 1_000_000L;
    final int tlasFlags = "build".equals(System.getProperty("photonics.rt.tlasPrefer")) ? VK_BUILD_ACCELERATION_STRUCTURE_PREFER_FAST_BUILD_BIT_KHR
        : VK_BUILD_ACCELERATION_STRUCTURE_PREFER_FAST_TRACE_BIT_KHR;

    private final VkAccelerationStructureGeometryKHR.Buffer geoms = VkAccelerationStructureGeometryKHR.calloc(BATCH);
    private final VkAccelerationStructureBuildGeometryInfoKHR.Buffer infos = VkAccelerationStructureBuildGeometryInfoKHR.calloc(BATCH);
    private final VkAccelerationStructureBuildRangeInfoKHR.Buffer ranges = VkAccelerationStructureBuildRangeInfoKHR.calloc(BATCH);
    private final PointerBuffer pRanges = memAllocPointer(BATCH);
    private final LongBuffer handles = memAllocLong(BATCH);
    private final VkAccelerationStructureGeometryKHR.Buffer tlasGeom = VkAccelerationStructureGeometryKHR.calloc(1);
    private final VkAccelerationStructureBuildGeometryInfoKHR.Buffer tlasInfo = VkAccelerationStructureBuildGeometryInfoKHR.calloc(1);
    private final VkAccelerationStructureBuildRangeInfoKHR.Buffer tlasRange = VkAccelerationStructureBuildRangeInfoKHR.calloc(1);
    private final PointerBuffer pTlasRange = memAllocPointer(1);

    // counters for the status line
    long tlasBuilds, blasBuilt, blasBoxes, builtBytes, compactBytes, unknownCells, blasFreed;
    int instanceTop, readyLooks;
    long liveInstances, badInstances;

    Geometry(Vk vk) {
        this.vk = vk;
        this.arena = new Arena(vk, 16L << 20);
        int input = VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_BUILD_INPUT_READ_ONLY_BIT_KHR | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT;
        vertices = vk.createBuffer(96L * Math.max(boxBudget, 4096) + 4096, input, Vk.HOST);
        // the twelve triangles of every box a structure can have: the same indices serve them all
        indices = vk.createBuffer(4096L * 36 * 2, input, Vk.HOST);
        int[] tri = { 0, 2, 6, 0, 6, 4, 1, 5, 7, 1, 7, 3, 0, 4, 5, 0, 5, 1, 2, 3, 7, 2, 7, 6, 0, 1, 3, 0, 3, 2, 4, 6, 7, 4, 7, 5 };
        for (int b = 0; b < 4096; b++) for (int i = 0; i < 36; i++) memPutShort(indices.mapped + (b * 36L + i) * 2, (short) (b * 8 + tri[i]));
        scratch = vk.createBuffer(8L << 20, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT, Vk.DEVICE);
        try (MemoryStack st = stackPush()) {
            LongBuffer l = st.mallocLong(1);
            VkQueryPoolCreateInfo qci = VkQueryPoolCreateInfo.calloc(st).sType$Default()
                .queryType(VK_QUERY_TYPE_ACCELERATION_STRUCTURE_COMPACTED_SIZE_KHR).queryCount(BATCH);
            Vk.ck(vkCreateQueryPool(vk.dev, qci, null, l), "vkCreateQueryPool(compacted sizes)");
            sizePool = l.get(0);
        }
        pTlasRange.put(0, tlasRange.address());
        slots = new Ranges(0);
        resizeTlas(16384);
    }

    void clear(int ox, int oy, int oz) {
        for (Look look : looks.values()) destroy(look.blas);
        for (Sec s : sections.values()) {
            destroy(s.cubes);
            destroy(s.nextCubes);
            for (int i = 0; i < s.refCount; i++) destroy(s.refs[i]);
            for (int i = 0; i < s.nextCount; i++) destroy(s.nextRefs[i]);
        }
        for (Blas b : queue) destroy(b);
        for (Blas b : built) destroy(b);
        for (Blas b : copied) destroy(b);
        for (Blas b : limbo) destroy(b);
        looks.clear();
        sections.clear();
        dirty.clear();
        waiting.clear();
        queue.clear();
        built.clear();
        copied.clear();
        limbo.clear();
        slots = new Ranges(tlasCapacity);
        memSet(instances.mapped, 0, instances.size);
        liveInstances = 0;
        originX = ox;
        originY = oy;
        originZ = oz;
        tlasDirty = tlasForce = true;
        readyLooks = 0;
    }

    private void destroy(Blas b) {
        if (b == null) return;
        if (b.built != 0) vkDestroyAccelerationStructureKHR(vk.dev, b.built, null);
        if (b.as != 0) vkDestroyAccelerationStructureKHR(vk.dev, b.as, null);
        if (b.temp != null || b.slice != null) blasFreed++;
        b.built = b.as = 0;
        arena.give(b.temp);
        arena.give(b.slice);
        b.temp = b.slice = null;
        b.dead = true;
        b.stage = 0;
    }

    void model(int state, byte[] boxes, int count) {
        Look old = looks.get(state);
        if (old != null && old.count == count && sameBoxes(old.boxes, boxes, count)) return;
        if (old != null) retire(old.blas);
        Look look = new Look();
        look.count = count;
        look.boxes = Arrays.copyOf(boxes, 6 * count);
        look.cube = count == 1 && boxes[0] == 0 && boxes[1] == 0 && boxes[2] == 0 && boxes[3] == 16 && boxes[4] == 16 && boxes[5] == 16;
        looks.put(state, look);
        if (old == null) return;
        // a model that changes under the sections that use it
        for (Sec s : sections.values()) {
            if (s.dirty || s.count == 0) continue;
            s.dirty = true;
            dirty.add(s);
        }
    }

    void forget(int state) {
        Look look = looks.remove(state);
        if (look != null) retire(look.blas);
    }

    private static boolean sameBoxes(byte[] a, byte[] b, int count) {
        for (int i = 0; i < 6 * count; i++) if (a[i] != b[i]) return false;
        return true;
    }

    // no new user will come; it goes once the last one is gone
    private void retire(Blas b) {
        if (b == null) return;
        b.dead = true;
        release(b, 0);
    }

    private void release(Blas b, int users) {
        b.users -= users;
        if (b.dead && b.users <= 0 && b.stage == READY) {
            b.stage = 0;
            b.tag = (int) tlasBuilds;
            limbo.add(b);
        }
    }

    void section(int x, int y, int z, short[] cells, int[] states, int count) {
        long key = key(x, y, z);
        Sec s = sections.get(key);
        if (s == null) {
            if (count <= 0) return;
            sections.put(key, s = new Sec(x, y, z));
        }
        s.count = Math.max(0, count);
        s.cells = count > 0 ? Arrays.copyOf(cells, count) : null;
        s.states = count > 0 ? Arrays.copyOf(states, count) : null;
        if (!s.dirty) {
            s.dirty = true;
            dirty.add(s);
        }
    }

    private static long key(int x, int y, int z) {
        return (x & 0x3FFFFFL) | (z & 0x3FFFFFL) << 22 | (long) (y & 0xFFFFF) << 44;
    }

    boolean busy() {
        return !dirty.isEmpty() || !waiting.isEmpty() || !queue.isEmpty() || !built.isEmpty() || !copied.isEmpty() || tlasDirty;
    }

    // records the structure work of this frame; what was submitted before is done
    void frame(VkCommandBuffer c, long now) {
        finish();
        compact(c);
        for (int n = 0; n < 256 && !dirty.isEmpty(); n++) prepare(dirty.poll());
        build(c);
        for (int i = waiting.size() - 1; i >= 0; i--) {
            Sec s = waiting.get(i);
            if (!ready(s)) continue;
            commit(s);
            s.waiting = false;
            waiting.set(i, waiting.get(waiting.size() - 1));
            waiting.remove(waiting.size() - 1);
        }
        instanceTop = (int) slots.top();
        if (tlasDirty && (tlasForce || now - lastTlas >= tlasInterval)) {
            buildTlas(c);
            lastTlas = now;
        }
    }

    // what was compacted in the frame before is ready, what nothing points at any more goes
    private void finish() {
        for (int i = limbo.size() - 1; i >= 0; i--) {
            Blas b = limbo.get(i);
            if (tlasBuilds <= b.tag && tlasDirty) continue;
            destroy(b);
            limbo.set(i, limbo.get(limbo.size() - 1));
            limbo.remove(limbo.size() - 1);
        }
        for (Blas b : copied) {
            vkDestroyAccelerationStructureKHR(vk.dev, b.built, null);
            b.built = 0;
            arena.give(b.temp);
            b.temp = null;
            b.stage = READY;
            if (b.scale != 1f) readyLooks++;
            release(b, 0);
        }
        copied.clear();
    }

    // what was built in the frame before is copied to a structure of the size it really needs
    private void compact(VkCommandBuffer c) {
        int n = built.size();
        if (n == 0) return;
        try (MemoryStack st = stackPush()) {
            LongBuffer sizes = st.mallocLong(n), l = st.mallocLong(1);
            Vk.ck(vkGetQueryPoolResults(vk.dev, sizePool, 0, n, sizes, 8, VK_QUERY_RESULT_64_BIT | VK_QUERY_RESULT_WAIT_BIT), "compacted sizes");
            VkAccelerationStructureCreateInfoKHR ci = VkAccelerationStructureCreateInfoKHR.calloc(st).sType$Default()
                .type(VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR);
            VkAccelerationStructureDeviceAddressInfoKHR ai = VkAccelerationStructureDeviceAddressInfoKHR.calloc(st).sType$Default();
            VkCopyAccelerationStructureInfoKHR copy = VkCopyAccelerationStructureInfoKHR.calloc(st).sType$Default()
                .mode(VK_COPY_ACCELERATION_STRUCTURE_MODE_COMPACT_KHR);
            for (int i = 0; i < n; i++) {
                Blas b = built.get(i);
                b.slice = arena.take(sizes.get(i));
                ci.buffer(b.slice.chunk.buf.buf).offset(b.slice.offset).size(b.slice.size);
                Vk.ck(vkCreateAccelerationStructureKHR(vk.dev, ci, null, l), "vkCreateAccelerationStructureKHR(compact)");
                b.as = l.get(0);
                b.addr = vkGetAccelerationStructureDeviceAddressKHR(vk.dev, ai.accelerationStructure(b.as));
                vkCmdCopyAccelerationStructureKHR(c, copy.src(b.built).dst(b.as));
                b.stage = COPIED;
                compactBytes += b.slice.size;
                copied.add(b);
            }
        }
        built.clear();
    }

    // works out what the section needs: the structures of its models, the boxes of its full cubes
    private void prepare(Sec s) {
        s.dirty = false;
        int n = 0;
        boolean cubes = false;
        Arrays.fill(mask, false);
        for (int i = 0; i < s.count; i++) {
            Look look = looks.get(s.states[i]);
            if (look == null) {
                unknownCells++;
                continue;
            }
            if (look.count == 0) continue;
            if (look.cube) {
                mask[s.cells[i] & 0xfff] = true;
                cubes = true;
                continue;
            }
            if (look.blas == null) queue.add(look.blas = blas(look.boxes, look.count, 1f / 16f));
            cellsScratch[n] = s.cells[i];
            refsScratch[n++] = look.blas;
        }
        Blas target = s.nextCubes;
        if (!cubes) {
            target = null;
        } else {
            int count = mesher.mesh(mask, meshed);
            if (target == null || target.count != count || !sameBoxes(target.boxes, meshed, count)) {
                queue.add(target = blas(Arrays.copyOf(meshed, 6 * count), count, 1f));
            }
        }
        // the new users first: a structure both lists share must not look unused in between
        for (int i = 0; i < n; i++) refsScratch[i].users++;
        if (target != null) target.users++;
        for (int i = 0; i < s.nextCount; i++) release(s.nextRefs[i], 1);
        if (s.nextCubes != null) {
            if (s.nextCubes != target) s.nextCubes.dead = true;
            release(s.nextCubes, 1);
        }
        s.nextRefs = Arrays.copyOf(refsScratch, n);
        s.nextCells = Arrays.copyOf(cellsScratch, n);
        s.nextCount = n;
        s.nextCubes = target;
        if (!s.waiting) {
            s.waiting = true;
            waiting.add(s);
        }
    }

    private static Blas blas(byte[] boxes, int count, float scale) {
        Blas b = new Blas();
        b.boxes = boxes;
        b.count = count;
        b.scale = scale;
        b.stage = QUEUED;
        return b;
    }

    private static boolean ready(Sec s) {
        if (s.dirty) return false;
        if (s.nextCubes != null && s.nextCubes.stage != READY) return false;
        for (int i = 0; i < s.nextCount; i++) if (s.nextRefs[i].stage != READY) return false;
        return true;
    }

    // sends queued structures to be built, within the budget of a frame
    private void build(VkCommandBuffer c) {
        if (queue.isEmpty()) return;
        int n = 0;
        long boxes = 0, scratchAt = 0, vertexAt = 0;
        try (MemoryStack st = stackPush()) {
            VkAccelerationStructureBuildSizesInfoKHR sz = VkAccelerationStructureBuildSizesInfoKHR.calloc(st).sType$Default();
            VkAccelerationStructureCreateInfoKHR ci = VkAccelerationStructureCreateInfoKHR.calloc(st).sType$Default()
                .type(VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR);
            LongBuffer l = st.mallocLong(1);
            java.nio.IntBuffer primitives = st.mallocInt(1);
            while (n < BATCH && !queue.isEmpty()) {
                Blas b = queue.peek();
                if (b.dead && b.users <= 0) {
                    queue.poll();
                    continue;
                }
                if (n > 0 && boxes + b.count > boxBudget) break;
                if (vertexAt + 96L * b.count > vertices.size) {
                    if (n > 0) break;
                    vk.destroy(vertices);
                    vertices = vk.createBuffer(96L * b.count + 4096, VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_BUILD_INPUT_READ_ONLY_BIT_KHR
                        | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT, Vk.HOST);
                }
                VkAccelerationStructureGeometryKHR g = geoms.get(n);
                g.sType$Default().geometryType(VK_GEOMETRY_TYPE_TRIANGLES_KHR).flags(VK_GEOMETRY_OPAQUE_BIT_KHR);
                VkAccelerationStructureGeometryTrianglesDataKHR t = g.geometry().triangles();
                t.sType$Default().vertexFormat(VK_FORMAT_R32G32B32_SFLOAT).vertexStride(12).maxVertex(8 * b.count - 1).indexType(VK_INDEX_TYPE_UINT16);
                t.vertexData().deviceAddress(vertices.addr + vertexAt);
                t.indexData().deviceAddress(indices.addr);
                VkAccelerationStructureBuildGeometryInfoKHR info = infos.get(n);
                info.sType$Default().type(VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR)
                    .flags(VK_BUILD_ACCELERATION_STRUCTURE_ALLOW_COMPACTION_BIT_KHR | VK_BUILD_ACCELERATION_STRUCTURE_PREFER_FAST_TRACE_BIT_KHR)
                    .mode(VK_BUILD_ACCELERATION_STRUCTURE_MODE_BUILD_KHR).pGeometries(VkAccelerationStructureGeometryKHR.create(g.address(), 1))
                    .geometryCount(1).srcAccelerationStructure(VK_NULL_HANDLE);
                vkGetAccelerationStructureBuildSizesKHR(vk.dev, VK_ACCELERATION_STRUCTURE_BUILD_TYPE_DEVICE_KHR, info, primitives.put(0, 12 * b.count), sz);
                long at = (scratchAt + vk.scratchAlign - 1) / vk.scratchAlign * vk.scratchAlign;
                if (at + sz.buildScratchSize() > scratch.size) {
                    if (n > 0) break;
                    vk.destroy(scratch);
                    scratch = vk.createBuffer(sz.buildScratchSize() + 4096, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT, Vk.DEVICE);
                    at = 0;
                }
                queue.poll();
                b.temp = arena.take(sz.accelerationStructureSize());
                ci.buffer(b.temp.chunk.buf.buf).offset(b.temp.offset).size(b.temp.size);
                Vk.ck(vkCreateAccelerationStructureKHR(vk.dev, ci, null, l), "vkCreateAccelerationStructureKHR");
                b.built = l.get(0);
                info.dstAccelerationStructure(b.built);
                info.scratchData().deviceAddress(scratch.addr + at);
                scratchAt = at + sz.buildScratchSize();
                long v = vertices.mapped + vertexAt;
                for (int k = 0; k < b.count; k++) {
                    for (int corner = 0; corner < 8; corner++) {
                        memPutFloat(v, b.boxes[6 * k + ((corner & 1) != 0 ? 3 : 0)] * b.scale);
                        memPutFloat(v + 4, b.boxes[6 * k + ((corner & 2) != 0 ? 4 : 1)] * b.scale);
                        memPutFloat(v + 8, b.boxes[6 * k + ((corner & 4) != 0 ? 5 : 2)] * b.scale);
                        v += 12;
                    }
                }
                vertexAt += 96L * b.count;
                ranges.get(n).primitiveCount(12 * b.count).primitiveOffset(0).firstVertex(0).transformOffset(0);
                pRanges.put(n, ranges.address(n));
                handles.put(n, b.built);
                b.stage = BUILT;
                built.add(b);
                boxes += b.count;
                builtBytes += b.temp.size;
                n++;
            }
            if (n == 0) return;
            blasBuilt += n;
            blasBoxes += boxes;
            vkCmdBuildAccelerationStructuresKHR(c, VkAccelerationStructureBuildGeometryInfoKHR.create(infos.address(), n), memPointerBuffer(pRanges.address(), n));
            VkMemoryBarrier.Buffer mb = VkMemoryBarrier.calloc(1, st).sType$Default().srcAccessMask(VK_ACCESS_ACCELERATION_STRUCTURE_WRITE_BIT_KHR)
                .dstAccessMask(VK_ACCESS_ACCELERATION_STRUCTURE_READ_BIT_KHR);
            vkCmdPipelineBarrier(c, VK_PIPELINE_STAGE_ACCELERATION_STRUCTURE_BUILD_BIT_KHR, VK_PIPELINE_STAGE_ACCELERATION_STRUCTURE_BUILD_BIT_KHR, 0, mb, null, null);
            vkCmdResetQueryPool(c, sizePool, 0, n);
            vkCmdWriteAccelerationStructuresPropertiesKHR(c, memLongBuffer(memAddress(handles), n), VK_QUERY_TYPE_ACCELERATION_STRUCTURE_COMPACTED_SIZE_KHR, sizePool, 0);
        }
    }

    // the instances of the section become what was prepared
    private void commit(Sec s) {
        int needed = s.nextCount + (s.nextCubes != null ? 1 : 0);
        if (needed > s.cap || needed == 0) {
            if (s.first >= 0) {
                memSet(instances.mapped + 64 * s.first, 0, 64L * s.cap);
                slots.give(s.first, s.cap);
            }
            s.first = -1;
            s.cap = 0;
            if (needed > 0) {
                int cap = (needed + 7) & ~7;
                long at = slots.take(cap);
                if (at < 0) {
                    resizeTlas((int) Math.max(tlasCapacity * 3L / 2, slots.top() + cap + 4096));
                    at = slots.take(cap);
                }
                s.first = at;
                s.cap = cap;
            }
        }
        long p = s.first >= 0 ? instances.mapped + 64 * s.first : 0;
        float bx = s.x * 16 - originX, by = s.y * 16 - originY, bz = s.z * 16 - originZ;
        for (int i = 0; i < s.nextCount; i++, p += 64) {
            int cell = s.nextCells[i] & 0xfff;
            instance(p, bx + (cell & 15), by + (cell >> 4 & 15), bz + (cell >> 8), s.nextRefs[i].addr);
        }
        if (s.nextCubes != null) {
            instance(p, bx, by, bz, s.nextCubes.addr);
            p += 64;
        }
        if (s.cap > needed) memSet(p, 0, 64L * (s.cap - needed));
        // the prepared list is now also the one in use
        for (int i = 0; i < s.nextCount; i++) s.nextRefs[i].users++;
        if (s.nextCubes != null) s.nextCubes.users++;
        for (int i = 0; i < s.refCount; i++) release(s.refs[i], 1);
        if (s.cubes != null) {
            if (s.cubes != s.nextCubes) s.cubes.dead = true;
            release(s.cubes, 1);
        }
        s.refs = s.nextRefs;
        s.refCount = s.nextCount;
        s.cubes = s.nextCubes;
        tlasDirty = true;
        liveInstances += needed - s.live;
        s.live = needed;
        if (needed == 0 && s.count == 0) sections.remove(key(s.x, s.y, s.z));
    }

    private static void instance(long p, float x, float y, float z, long blas) {
        memPutFloat(p, 1f);
        memPutFloat(p + 4, 0f);
        memPutFloat(p + 8, 0f);
        memPutFloat(p + 12, x);
        memPutFloat(p + 16, 0f);
        memPutFloat(p + 20, 1f);
        memPutFloat(p + 24, 0f);
        memPutFloat(p + 28, y);
        memPutFloat(p + 32, 0f);
        memPutFloat(p + 36, 0f);
        memPutFloat(p + 40, 1f);
        memPutFloat(p + 44, z);
        memPutInt(p + 48, 0xFF << 24);
        memPutInt(p + 52, (VK_GEOMETRY_INSTANCE_TRIANGLE_FACING_CULL_DISABLE_BIT_KHR | VK_GEOMETRY_INSTANCE_FORCE_OPAQUE_BIT_KHR) << 24);
        memPutLong(p + 56, blas);
    }

    // room for this many instances; nothing may be in flight
    private void resizeTlas(int capacity) {
        long before = tlas;
        int input = VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_BUILD_INPUT_READ_ONLY_BIT_KHR | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT;
        Vk.Buf grown = vk.createBuffer(64L * capacity, input, Vk.HOST);
        memSet(grown.mapped, 0, grown.size);
        if (instances != null) {
            memCopy(instances.mapped, grown.mapped, Math.min(instances.size, grown.size));
            vk.destroy(instances);
        }
        instances = grown;
        slots.grow(capacity);
        tlasCapacity = capacity;
        if (tlas != 0) vkDestroyAccelerationStructureKHR(vk.dev, tlas, null);
        vk.destroy(tlasBuf);
        vk.destroy(tlasScratch);
        tlasGeom.sType$Default().geometryType(VK_GEOMETRY_TYPE_INSTANCES_KHR).flags(VK_GEOMETRY_OPAQUE_BIT_KHR);
        tlasGeom.geometry().instances().sType$Default().arrayOfPointers(false).data().deviceAddress(instances.addr);
        tlasInfo.sType$Default().type(VK_ACCELERATION_STRUCTURE_TYPE_TOP_LEVEL_KHR).flags(tlasFlags).mode(VK_BUILD_ACCELERATION_STRUCTURE_MODE_BUILD_KHR)
            .pGeometries(tlasGeom).geometryCount(1).srcAccelerationStructure(VK_NULL_HANDLE);
        try (MemoryStack st = stackPush()) {
            VkAccelerationStructureBuildSizesInfoKHR sz = VkAccelerationStructureBuildSizesInfoKHR.calloc(st).sType$Default();
            vkGetAccelerationStructureBuildSizesKHR(vk.dev, VK_ACCELERATION_STRUCTURE_BUILD_TYPE_DEVICE_KHR, tlasInfo.get(0), st.ints(capacity), sz);
            int storage = VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_STORAGE_BIT_KHR | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT;
            tlasBuf = vk.createBuffer(sz.accelerationStructureSize(), storage, Vk.DEVICE);
            tlasScratch = vk.createBuffer(sz.buildScratchSize() + vk.scratchAlign, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT, Vk.DEVICE);
            LongBuffer l = st.mallocLong(1);
            VkAccelerationStructureCreateInfoKHR ci = VkAccelerationStructureCreateInfoKHR.calloc(st).sType$Default().buffer(tlasBuf.buf)
                .size(sz.accelerationStructureSize()).type(VK_ACCELERATION_STRUCTURE_TYPE_TOP_LEVEL_KHR);
            Vk.ck(vkCreateAccelerationStructureKHR(vk.dev, ci, null, l), "vkCreateAccelerationStructureKHR(top)");
            tlas = l.get(0);
        }
        tlasInfo.dstAccelerationStructure(tlas);
        tlasVersion++;
        if (log != null) log.accept("Lamp shadows: top level structure made for " + capacity + " instances (handle 0x" + Long.toHexString(before) + " -> 0x"
            + Long.toHexString(tlas) + (before == tlas ? ", the same value" : "") + ")");
        tlasInfo.scratchData().deviceAddress((tlasScratch.addr + vk.scratchAlign - 1) / vk.scratchAlign * vk.scratchAlign);
        tlasDirty = tlasForce = true;
    }

    // an instance that points at a structure that is not there would fault the graphics card, and with it the
    // game: every one is checked against what it should hold, and switched off when it does not
    private void check() {
        for (Sec s : sections.values()) {
            if (s.first < 0) continue;
            long p = instances.mapped + 64 * s.first;
            for (int i = 0; i < s.refCount; i++, p += 64) p = checked(p, s.refs[i], s);
            if (s.cubes != null) checked(p, s.cubes, s);
        }
    }

    private long checked(long p, Blas b, Sec s) {
        long ref = memGetLong(p + 56);
        if (ref == 0) return p;
        if (b == null || b.stage != READY || b.as == 0 || b.addr != ref) {
            memPutLong(p + 56, 0L);
            badInstances++;
            if (log != null && badInstances <= 4) {
                log.accept("Lamp shadows: an instance of section " + s.x + " " + s.y + " " + s.z + " pointed at a structure that is not there; switched off");
            }
        }
        return p;
    }

    private void buildTlas(VkCommandBuffer c) {
        check();
        tlasRange.primitiveCount(instanceTop).primitiveOffset(0).firstVertex(0).transformOffset(0);
        try (MemoryStack st = stackPush()) {
            VkMemoryBarrier.Buffer mb = VkMemoryBarrier.calloc(1, st).sType$Default().srcAccessMask(VK_ACCESS_ACCELERATION_STRUCTURE_WRITE_BIT_KHR)
                .dstAccessMask(VK_ACCESS_ACCELERATION_STRUCTURE_READ_BIT_KHR);
            vkCmdPipelineBarrier(c, VK_PIPELINE_STAGE_ACCELERATION_STRUCTURE_BUILD_BIT_KHR, VK_PIPELINE_STAGE_ACCELERATION_STRUCTURE_BUILD_BIT_KHR, 0, mb, null, null);
            vkCmdBuildAccelerationStructuresKHR(c, tlasInfo, pTlasRange);
            mb.dstAccessMask(VK_ACCESS_ACCELERATION_STRUCTURE_READ_BIT_KHR | VK_ACCESS_SHADER_READ_BIT);
            vkCmdPipelineBarrier(c, VK_PIPELINE_STAGE_ACCELERATION_STRUCTURE_BUILD_BIT_KHR, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0, mb, null, null);
        }
        tlasBuilds++;
        tlasDirty = tlasForce = false;
    }

    // on the graphics card: the structure and the room it is built in
    long tlasBytes() {
        return tlasBuf.alloc + tlasScratch.alloc;
    }

    String status() {
        return String.format(java.util.Locale.ROOT,
            "%d sections, %d instances (%d slots used, room for %d), %d models ready, %d structures built (%d boxes), %.1f MiB in use of %.1f reserved (%.1f as built, %.1f compacted), top level %.1f + %.1f MiB (0x%x), %d builds, %d waiting, %d instances switched off",
            sections.size(), liveInstances, instanceTop, tlasCapacity, readyLooks, blasBuilt, blasBoxes, arena.used / 1048576.0, arena.reserved() / 1048576.0,
            builtBytes / 1048576.0, compactBytes / 1048576.0, tlasBuf.alloc / 1048576.0, tlasScratch.alloc / 1048576.0, tlas, tlasBuilds, waiting.size() + dirty.size() + queue.size(), badInstances);
    }

    void destroy() {
        clear(0, 0, 0);
        if (tlas != 0) vkDestroyAccelerationStructureKHR(vk.dev, tlas, null);
        tlas = 0;
        if (sizePool != 0) vkDestroyQueryPool(vk.dev, sizePool, null);
        vk.destroy(tlasBuf);
        vk.destroy(tlasScratch);
        vk.destroy(instances);
        vk.destroy(vertices);
        vk.destroy(indices);
        vk.destroy(scratch);
        arena.destroy();
        geoms.free();
        infos.free();
        ranges.free();
        tlasGeom.free();
        tlasInfo.free();
        tlasRange.free();
        memFree(pRanges);
        memFree(handles);
        memFree(pTlasRange);
    }
}
