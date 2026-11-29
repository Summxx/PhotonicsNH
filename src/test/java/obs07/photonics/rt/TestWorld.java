package obs07.photonics.rt;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

// Small synthetic world: blocks by position, a voxel model per state, a sky light function.
final class TestWorld {

    interface Sky {

        int level(int x, int y, int z);
    }

    final Map<Long, Integer> blocks = new HashMap<>();
    final Map<Integer, int[]> models = new HashMap<>();
    final Map<Integer, Integer> blockIds = new HashMap<>();
    Sky sky = (x, y, z) -> 15;

    static long pos(int x, int y, int z) {
        return ((long) (x + 0x100000) << 42) | ((long) (y + 0x100000) << 21) | (z + 0x100000);
    }

    void model(int state, int blockId, int[] voxels) {
        models.put(state, voxels);
        blockIds.put(state, blockId);
    }

    void set(int x, int y, int z, int state) {
        if (state == 0) blocks.remove(pos(x, y, z));
        else blocks.put(pos(x, y, z), state);
    }

    int get(int x, int y, int z) {
        Integer state = blocks.get(pos(x, y, z));
        return state == null ? 0 : state;
    }

    // packed colour of a voxel in world voxel coordinates, 0 when empty
    int voxel(int vx, int vy, int vz) {
        int state = get(vx >> 4, vy >> 4, vz >> 4);
        if (state == 0) return 0;
        int[] model = models.get(state);
        if (model == null) return 0;
        return model[(vx & 15) | ((vy & 15) << 4) | ((vz & 15) << 8)];
    }

    static int[] cube(int color) {
        int[] v = new int[Layout.NODE_CELLS];
        java.util.Arrays.fill(v, color);
        return v;
    }

    static int[] box(int color, int x1, int y1, int z1, int x2, int y2, int z2) {
        int[] v = new int[Layout.NODE_CELLS];
        for (int z = z1; z < z2; z++) for (int y = y1; y < y2; y++) for (int x = x1; x < x2; x++) {
            v[x | (y << 4) | (z << 8)] = color;
        }
        return v;
    }

    Set<Long> sectionKeys() {
        Set<Long> keys = new HashSet<>();
        for (long p : blocks.keySet()) {
            int x = (int) (p >> 42) - 0x100000, y = (int) ((p >> 21) & 0x1fffff) - 0x100000,
                z = (int) (p & 0x1fffff) - 0x100000;
            keys.add(pos(x >> 4, y >> 4, z >> 4));
        }
        return keys;
    }

    void feedSection(Structure structure, int sx, int sy, int sz) {
        int[] states = new int[Layout.NODE_CELLS];
        byte[] light = new byte[SkyLight.EDGE * SkyLight.EDGE * SkyLight.EDGE];
        for (int z = -1; z <= 16; z++) for (int y = -1; y <= 16; y++) for (int x = -1; x <= 16; x++) {
            int wx = sx * 16 + x, wy = sy * 16 + y, wz = sz * 16 + z;
            light[SkyLight.index(x, y, z)] = (byte) sky.level(wx, wy, wz);
            if (x >= 0 && y >= 0 && z >= 0 && x < 16 && y < 16 && z < 16) {
                states[x | (y << 4) | (z << 8)] = get(wx, wy, wz);
            }
        }
        structure.putSection(sx, sy, sz, states, light);
    }

    void feed(Structure structure) {
        for (Map.Entry<Integer, int[]> e : models.entrySet()) {
            structure.setModel(e.getKey(), blockIds.get(e.getKey()), 0, e.getValue());
        }
        for (long key : sectionKeys()) {
            feedSection(
                structure,
                (int) (key >> 42) - 0x100000,
                (int) ((key >> 21) & 0x1fffff) - 0x100000,
                (int) (key & 0x1fffff) - 0x100000);
        }
    }

    // written out independently of the encoder: -X, +X, -Y, +Y, -Z, +Z, three bits each
    int expectedSky(int x, int y, int z) {
        int self = sky.level(x, y, z) / 2;
        int[] around = { sky.level(x - 1, y, z), sky.level(x + 1, y, z), sky.level(x, y - 1, z),
            sky.level(x, y + 1, z), sky.level(x, y, z - 1), sky.level(x, y, z + 1) };
        int packed = 0;
        for (int face = 0; face < 6; face++) packed |= Math.max(around[face] / 2, self) << (3 * face);
        return packed;
    }

    // exact voxel walk in doubles; returns {vx, vy, vz, t} of the first voxel accepted by the filter, or null
    interface VoxelFilter {

        boolean accept(int vx, int vy, int vz, double tEnter);
    }

    static double[] walk(double[] o, double[] d, double tMax, VoxelFilter filter) {
        int[] v = { (int) Math.floor(o[0]), (int) Math.floor(o[1]), (int) Math.floor(o[2]) };
        int[] step = new int[3];
        double[] tNext = new double[3];
        double[] tDelta = new double[3];
        for (int i = 0; i < 3; i++) {
            step[i] = d[i] > 0 ? 1 : -1;
            double boundary = d[i] > 0 ? v[i] + 1 : v[i];
            tNext[i] = d[i] == 0 ? Double.POSITIVE_INFINITY : (boundary - o[i]) / d[i];
            tDelta[i] = d[i] == 0 ? Double.POSITIVE_INFINITY : Math.abs(1.0 / d[i]);
        }
        double t = 0;
        while (t <= tMax) {
            if (filter.accept(v[0], v[1], v[2], t)) return new double[] { v[0], v[1], v[2], t };
            int axis = tNext[0] < tNext[1] ? (tNext[0] < tNext[2] ? 0 : 2) : (tNext[1] < tNext[2] ? 1 : 2);
            t = tNext[axis];
            tNext[axis] += tDelta[axis];
            v[axis] += step[axis];
        }
        return null;
    }

    // entry distance of a ray into a voxel grown (or shrunk when negative) by margin, NaN on a miss
    static double enter(double[] o, double[] d, int vx, int vy, int vz, double margin) {
        double tEnter = 0, tExit = Double.POSITIVE_INFINITY;
        int[] v = { vx, vy, vz };
        for (int i = 0; i < 3; i++) {
            double lo = v[i] - margin, hi = v[i] + 1 + margin;
            if (d[i] == 0) {
                if (o[i] < lo || o[i] > hi) return Double.NaN;
                continue;
            }
            double a = (lo - o[i]) / d[i], b = (hi - o[i]) / d[i];
            tEnter = Math.max(tEnter, Math.min(a, b));
            tExit = Math.min(tExit, Math.max(a, b));
        }
        return tEnter <= tExit ? tEnter : Double.NaN;
    }
}
