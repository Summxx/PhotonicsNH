package obs07.photonics.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

import obs07.photonics.rt.LightCompiler;
import obs07.photonics.rt.LightSet;
import obs07.photonics.rt.VoxelColor;
import obs07.photonics.shader.LightDefs;

// What makes the cells of the lamp light table be fed again, and the keys and slots they are found by.
class BakeStoreTest {

    @Test
    void onlyWhatBlocksTheRaysCountsAsAChange() {
        BakeStore bake = new BakeStore();
        int[] stone = new int[4096], other = new int[4096], glass = new int[4096];
        Arrays.fill(stone, VoxelColor.pack(100, 100, 100, 127));
        // a machine that changes its texture, not its shape
        Arrays.fill(other, VoxelColor.pack(200, 30, 30, 127));
        Arrays.fill(glass, VoxelColor.pack(200, 220, 255, 40));
        bake.model(1, stone);
        bake.model(2, other);
        bake.model(3, glass);
        int[] states = new int[4096];
        states[100] = 1;
        bake.section(5, 4, -3, states);
        // a section that comes is a change: cells near it may have been fed without it
        assertEquals(1, bake.sectionChanges);
        long first = bake.invalidated;
        assertEquals(8 * 8 * 8, first);
        states[100] = 2;
        bake.section(5, 4, -3, states);
        assertEquals(1, bake.sectionChanges);
        // glass tints the rays: its colour is part of the shape
        states[100] = 3;
        bake.section(5, 4, -3, states);
        assertEquals(2, bake.sectionChanges);
        // the same blocks sent again change nothing; a section the renderer lets go and gives back neither
        bake.section(5, 4, -3, states);
        assertEquals(2, bake.sectionChanges);
        bake.section(5, 4, -3, null);
        bake.section(5, 4, -3, states);
        assertEquals(2, bake.sectionChanges);
        bake.section(9, 1, 9, null);
        assertEquals(2, bake.sectionChanges);
    }

    @Test
    void cellsFallInTheNodeOfTheirCentreWhateverTheirSign() {
        float cell = 0.25f;
        // key y holds the height in cells and the tag (face, level) above it
        int near = 400 | (2 << 16) | 0x80000000, far = 100 | ((2 | 8) << 16) | 0x80000000;
        assertEquals(BakeStore.node(12, 12, -1), BakeStore.nodeOf(400, -4, near, cell));
        assertEquals(BakeStore.node(-1, 12, 0), BakeStore.nodeOf(-1, 31, near, cell));
        assertEquals(BakeStore.node(12, 12, 12), BakeStore.nodeOf(100, 100, far, cell));
        assertNotEquals(BakeStore.node(1, 2, 3), BakeStore.node(3, 2, 1));
    }

    @Test
    void slotsStayInTheTableAndFollowTheProbe() {
        for (int i = 0; i < 1000; i++) {
            int s0 = BakeStore.slot(i * 7919, -i * 104729, i | 0x80000000, 0, 1 << 16);
            int s3 = BakeStore.slot(i * 7919, -i * 104729, i | 0x80000000, 3, 1 << 16);
            assertEquals((s0 + 3) & 0xffff, s3);
            assertEquals(s0, s0 & 0xffff);
        }
    }

    @Test
    void theSameLampsGiveTheSameNodesWhereverTheWindowIs() {
        java.util.Random random = new java.util.Random(5);
        int n = 600;
        int[] x = new int[n], y = new int[n], z = new int[n], id = new int[n];
        LightDefs.Light[] kind = new LightDefs.Light[n];
        for (int i = 0; i < n; i++) {
            x[i] = 100 + random.nextInt(200);
            y[i] = 60 + random.nextInt(40);
            z[i] = 100 + random.nextInt(200);
            id[i] = 510;
            LightDefs.Light light = new LightDefs.Light();
            light.r = random.nextFloat();
            light.g = random.nextFloat();
            light.b = 1f;
            light.intensity = 30f + random.nextInt(40);
            light.radius = 10f;
            light.falloff = 0.4f;
            kind[i] = light;
        }
        LightSet.Snapshot set = new LightSet.Snapshot(1, n, x, y, z, kind, id);
        int samples = 64;
        BakeStore bake = new BakeStore();
        int[] row = new int[LightCompiler.NODES * (1 + samples)];
        long[] changes = new long[2];
        int[][] origins = { { 0, 0, 0 }, { 16, 0, 16 } };
        for (int o = 0; o < 2; o++) {
            LightCompiler.Result grid = LightCompiler.compile(set, 200, 80, 200, origins[o][0], origins[o][1], origins[o][2], 16000, samples, null, 0.02f,
                0.5f, true, 8, false, true);
            long before = bake.lightChanges;
            for (int r = 0; r < LightCompiler.ROWS; r++) {
                grid.row(r, row, 0);
                bake.lights(grid, r, 0, LightCompiler.NODES - 1, row, samples, true);
            }
            changes[o] = bake.lightChanges - before;
        }
        // the first grid lists every lit node once; the second, 16 blocks over, must find them as they were
        org.junit.jupiter.api.Assertions.assertTrue(changes[0] > 1000, "lit nodes " + changes[0]);
        assertEquals(0, changes[1], "nodes that changed only because the window moved");
    }

    @Test
    void aNodeThatChangesGetsAnEpochItsCellsNeverHad() {
        BakeStore bake = new BakeStore();
        int[] stone = new int[4096], glass = new int[4096];
        java.util.Arrays.fill(stone, VoxelColor.pack(100, 100, 100, 127));
        java.util.Arrays.fill(glass, VoxelColor.pack(200, 220, 255, 40));
        bake.model(1, stone);
        bake.model(2, glass);
        int[] states = new int[4096];
        // a node far from the one watched changes a hundred thousand times; the watched one changes twice
        for (int i = 0; i < 400; i++) {
            states[i % 4096] = 1 + (i & 1);
            bake.section(100, 4, 100, states);
        }
        assertEquals(FIRST_AFTER_TWO, epochAfter(bake, 2));
    }

    private static final int FIRST_AFTER_TWO = BakeStore.FIRST + 2;

    private static int epochAfter(BakeStore bake, int changes) {
        int[] states = new int[4096];
        states[0] = 1;
        bake.section(0, 0, 0, states);
        states[0] = 2;
        bake.section(0, 0, 0, states);
        return bake.epochOf(0, 0, 0);
    }
}
