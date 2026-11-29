package obs07.photonics.rt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;

import org.junit.jupiter.api.Test;

class StructureTest {

    static final int STONE = 1, RED = 2, SLAB = 3, POST = 4, GLASS = 5, SPECKS = 6, LAMP = 7;
    static final int C_STONE = VoxelColor.pack(125, 125, 125, 127);
    static final int C_RED = VoxelColor.pack(200, 20, 30, 127);
    static final int C_SLAB = VoxelColor.pack(180, 140, 90, 127);
    static final int C_POST = VoxelColor.pack(90, 60, 30, 127);
    static final int C_GLASS = VoxelColor.pack(120, 200, 255, 60);
    static final int C_LAMP = VoxelColor.pack(255, 240, 160, 127);

    static TestWorld newWorld() {
        TestWorld w = new TestWorld();
        w.model(STONE, 1, TestWorld.cube(C_STONE));
        w.model(RED, 504, TestWorld.cube(C_RED));
        w.model(SLAB, 30, TestWorld.box(C_SLAB, 0, 0, 0, 16, 8, 16));
        w.model(POST, 31, TestWorld.box(C_POST, 6, 0, 6, 10, 16, 10));
        w.model(GLASS, 40, TestWorld.cube(C_GLASS));
        int[] specks = new int[Layout.NODE_CELLS];
        Random random = new Random(7);
        for (int i = 0; i < 300; i++) {
            specks[random.nextInt(Layout.NODE_CELLS)] = VoxelColor
                .pack(1 + random.nextInt(255), 1 + random.nextInt(255), 1 + random.nextInt(255), 127);
        }
        w.model(SPECKS, 32, specks);
        w.model(LAMP, 198, TestWorld.box(C_LAMP, 4, 2, 4, 12, 14, 12));
        return w;
    }

    // floor with scattered shapes, spanning negative coordinates and many section borders
    static TestWorld terrain(long seed, int radius, double density) {
        TestWorld w = newWorld();
        Random random = new Random(seed);
        for (int x = -radius; x < radius; x++) {
            for (int z = -radius; z < radius; z++) {
                int height = 60 + (int) (3 * Math.sin(x * 0.3) + 3 * Math.cos(z * 0.2));
                for (int y = 56; y <= height; y++) w.set(x, y, z, STONE);
                for (int y = height + 1; y < 84; y++) {
                    if (random.nextDouble() < density) w.set(x, y, z, 2 + random.nextInt(6));
                }
            }
        }
        w.sky = (x, y, z) -> Math.max(0, Math.min(15, y - 58));
        return w;
    }

    static void randomRays(Scene scene, long seed, int count, int radius, int mask, int mode) {
        Random random = new Random(seed);
        int done = 0;
        while (done < count) {
            double x = (random.nextDouble() * 2 - 1) * (radius + 6);
            double y = 50 + random.nextDouble() * 44;
            double z = (random.nextDouble() * 2 - 1) * (radius + 6);
            // half of the rays start close to a section border
            if (random.nextBoolean()) x = Math.rint(x / 16) * 16 + (random.nextDouble() - 0.5) * 0.4;
            if (random.nextBoolean()) z = Math.rint(z / 16) * 16 + (random.nextDouble() - 0.5) * 0.4;
            if (random.nextInt(4) == 0) y = Math.rint(y / 16) * 16 + (random.nextDouble() - 0.5) * 0.4;
            float[] origin = scene.rt(x, y, z);
            if (scene.worldVoxel((int) (origin[0] * 16f), (int) (origin[1] * 16f), (int) (origin[2] * 16f)) != 0) {
                continue;
            }
            double dx = random.nextGaussian(), dy = random.nextGaussian(), dz = random.nextGaussian();
            double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (Math.abs(dx) < 0.02 * len || Math.abs(dy) < 0.02 * len || Math.abs(dz) < 0.02 * len) continue;
            String error = scene.check(x, y, z, dx, dy, dz, mask, mode, null);
            assertNull(error, "ray from " + x + "," + y + "," + z + " dir " + dx + "," + dy + "," + dz);
            done++;
        }
    }

    @Test
    void mortonOrderMatchesTheShaderTable() {
        for (int i = 0; i < 32; i++) assertEquals(GlslTracer.MORTON[i], Morton.spread(i));
        for (int z = 0; z < 32; z += 3) for (int y = 0; y < 32; y += 5) for (int x = 0; x < 32; x++) {
            assertEquals(GlslTracer.index(x, y, z), Morton.index(x, y, z));
        }
        assertEquals(4095, Morton.index(15, 15, 15));
        assertEquals(32767, Morton.index(31, 31, 31));
    }

    @Test
    void layoutConstants() {
        assertEquals(GlslTracer.PH_BYTE_SIZE / 4, Layout.RECORD_INTS);
        assertEquals(Layout.EMPTY_BLOCK, NodeEncoder.box(0, 0, 0, 16, 16, 16));
        assertEquals(-16, Layout.windowOrigin(0));
        assertEquals(-16, Layout.windowOrigin(15));
        assertEquals(-15, Layout.windowOrigin(16));
        assertEquals(-17, Layout.windowOrigin(-1));
        assertEquals(0, Layout.windowOrigin(256));
        // every index a 12 bit palette pointer can form stays inside the palette region
        assertTrue(0xfff * Layout.RECORD_INTS + Layout.RECORD_INTS <= Layout.paletteInts(Layout.PALETTE_SLOTS));
    }

    @Test
    void emptyBoxesAreValid() {
        Random random = new Random(3);
        for (int size : new int[] { 16, 32 }) {
            int shift = size == 16 ? 4 : 5;
            int cells = size * size * size;
            NodeEncoder encoder = new NodeEncoder(size);
            for (double density : new double[] { 0, 0.0005, 0.01, 0.2, 0.9, 1 }) {
                int[] raw = new int[cells];
                for (int i = 0; i < cells; i++) raw[i] = random.nextDouble() < density ? 1 + random.nextInt(1 << 30) : 0;
                int[] out = new int[cells];
                encoder.encode(raw, out, 0);
                for (int z = 0; z < size; z++) for (int y = 0; y < size; y++) for (int x = 0; x < size; x++) {
                    int payload = raw[NodeEncoder.rawIndex(x, y, z, shift)];
                    int value = out[Morton.index(x, y, z)];
                    if (payload != 0) {
                        assertEquals(-payload, value);
                        continue;
                    }
                    assertTrue(value >= 0);
                    if (value == 0) assertEquals(0, x + y + z);
                    int x1 = value & 31, y1 = (value >> 5) & 31, z1 = (value >> 10) & 31;
                    int x2 = ((value >> 15) & 31) + 1, y2 = ((value >> 20) & 31) + 1, z2 = ((value >> 25) & 31) + 1;
                    assertTrue(x1 <= x && x < x2 && y1 <= y && y < y2 && z1 <= z && z < z2, "box contains its cell");
                    assertTrue(x2 <= size && y2 <= size && z2 <= size, "box inside the node");
                    assertFalse(value == Layout.EMPTY_BLOCK, "the placeholder value is reserved");
                    for (int bz = z1; bz < z2; bz++) for (int by = y1; by < y2; by++) for (int bx = x1; bx < x2; bx++) {
                        assertEquals(0, raw[NodeEncoder.rawIndex(bx, by, bz, shift)], "box holds no data");
                    }
                }
            }
        }
    }

    @Test
    void straightDownOntoTheFloor() {
        TestWorld w = newWorld();
        for (int x = -20; x < 20; x++) for (int z = -20; z < 20; z++) w.set(x, 63, z, STONE);
        // sections above and below, so that the rays start inside the bounds of the structure
        w.set(19, 100, 19, STONE);
        w.set(19, 40, 19, STONE);
        w.sky = (x, y, z) -> y >= 64 ? 15 : 0;
        Scene scene = new Scene(w, 64);
        w.feed(scene.structure);
        scene.upload(0.5, 70, 0.5);

        GlslTracer.Result[] out = new GlslTracer.Result[1];
        assertNull(scene.check(3.3, 70.2, -5.7, 0.001, -1, 0.002, 0xfff, 0, out));
        GlslTracer.Result r = out[0];
        assertTrue(r.hit);
        assertEquals(63 * 16 + 15 - scene.oy * 256, r.voxel[1]);
        assertEquals(1f, r.normal[1]);
        assertEquals(0f, r.normal[0]);
        assertEquals(1, r.blockId);
        // top face sees full sky light, the block itself none
        assertEquals(1f, r.skyLightMap);
        assertEquals(64f, r.position[1] + scene.oy * 16, 0.01f);
        assertEquals(125 / 255f, r.color[0]);

        // from below: bottom face, no sky light
        assertNull(scene.check(3.3, 50.2, -5.7, 0.001, 1, 0.002, 0xfff, 0, out));
        assertTrue(out[0].hit);
        assertEquals(-1f, out[0].normal[1]);
        assertEquals(0f, out[0].skyLightMap);

        // the same rays through trace_ray, axis aligned
        assertNull(scene.check(3.3, 70.2, -5.7, 0, -1, 0, 0x1fff, 2, out));
        assertTrue(out[0].hit);
        assertEquals(1f, out[0].normal[1]);
    }

    @Test
    void skyLightPerFace() {
        TestWorld w = newWorld();
        w.set(5, 69, 5, RED);
        // a different level on each side of the block
        w.sky = (x, y, z) -> {
            if (x == 4) return 2;
            if (x == 6) return 4;
            if (y == 68) return 6;
            if (y == 70) return 15;
            if (z == 4) return 10;
            if (z == 6) return 12;
            return 0;
        };
        Scene scene = new Scene(w, 8);
        w.feed(scene.structure);
        scene.upload(0, 64, 0);
        double[][] from = { { 2, 69.5, 5.5 }, { 9, 69.5, 5.5 }, { 5.5, 66, 5.5 }, { 5.5, 73, 5.5 }, { 5.5, 69.5, 2 },
            { 5.5, 69.5, 9 } };
        int[] level = { 2, 4, 6, 15, 10, 12 };
        GlslTracer.Result[] out = new GlslTracer.Result[1];
        for (int face = 0; face < 6; face++) {
            double[] o = from[face];
            assertNull(
                scene.check(o[0], o[1], o[2], 5.5 - o[0] + 0.01, 69.5 - o[1] + 0.013, 5.5 - o[2] + 0.017, 0xfff, 0, out));
            assertTrue(out[0].hit);
            int expected = level[face] / 2;
            assertEquals((int) ((expected / 7f) * 15f) / 15f, out[0].skyLightMap, "face " + face);
            assertEquals(504, out[0].blockId);
        }
    }

    @Test
    void randomRaysAgainstExactWalk() {
        TestWorld dense = terrain(11, 40, 0.02);
        Scene scene = new Scene(dense, 512);
        dense.feed(scene.structure);
        scene.upload(0.5, 70, 0.5);
        randomRays(scene, 1, 20000, 40, 0xfff, 0);
        randomRays(scene, 2, 5000, 40, 0x1fff, 2);
        randomRays(scene, 3, 5000, 40, 0x1fff, 1);
        System.out.println("terrain: " + scene.rays + " rays, " + scene.hits + " hits, " + scene.misses + " misses, " + scene.bounded + " stopped by the iteration bound");
        assertTrue(scene.hits > 8000, "hits " + scene.hits);
        assertTrue(scene.misses > 300, "misses " + scene.misses);
        assertTrue(scene.bounded < scene.rays / 20, "rays stopped by the iteration bound: " + scene.bounded);
    }

    @Test
    void randomRaysInASparseWorld() {
        TestWorld sparse = newWorld();
        Random random = new Random(5);
        for (int i = 0; i < 60; i++) {
            sparse.set(random.nextInt(120) - 60, 50 + random.nextInt(44), random.nextInt(120) - 60, 1 + random.nextInt(7));
        }
        sparse.sky = (x, y, z) -> (x + y + z) & 15;
        Scene scene = new Scene(sparse, 256);
        sparse.feed(scene.structure);
        scene.upload(-3.2, 71, 9.9);
        randomRays(scene, 4, 20000, 60, 0xfff, 0);
        System.out.println("sparse: " + scene.rays + " rays, " + scene.hits + " hits, " + scene.misses + " misses, " + scene.bounded + " stopped by the iteration bound");
        assertTrue(scene.hits > 50, "hits " + scene.hits);
        assertEquals(0, scene.bounded);
    }

    @Test
    void cameraFarFromTheOrigin() {
        TestWorld w = newWorld();
        Random random = new Random(9);
        int cx = -900000, cz = 800000;
        for (int i = 0; i < 4000; i++) {
            w.set(cx + random.nextInt(80) - 40, 60 + random.nextInt(30), cz + random.nextInt(80) - 40, 1 + random.nextInt(7));
        }
        Scene scene = new Scene(w, 256);
        w.feed(scene.structure);
        scene.upload(cx + 0.5, 70, cz + 0.5);
        Random rays = new Random(10);
        int done = 0;
        while (done < 5000) {
            double x = cx + rays.nextDouble() * 80 - 40, y = 58 + rays.nextDouble() * 34, z = cz + rays.nextDouble() * 80 - 40;
            float[] origin = scene.rt(x, y, z);
            if (scene.worldVoxel((int) (origin[0] * 16f), (int) (origin[1] * 16f), (int) (origin[2] * 16f)) != 0) continue;
            double dx = rays.nextGaussian(), dy = rays.nextGaussian(), dz = rays.nextGaussian();
            if (Math.abs(dx) < 0.05 || Math.abs(dy) < 0.05 || Math.abs(dz) < 0.05) continue;
            assertNull(scene.check(x, y, z, dx, dy, dz, 0xfff, 0, null));
            done++;
        }
        System.out.println("far camera: " + scene.rays + " rays, " + scene.hits + " hits, " + scene.misses + " misses, " + scene.bounded + " stopped by the iteration bound");
        assertTrue(scene.hits > 500, "hits " + scene.hits);
    }

    @Test
    void updateUnloadAndRecentre() {
        TestWorld w = newWorld();
        for (int x = -8; x < 8; x++) for (int z = -8; z < 8; z++) w.set(x, 63, z, STONE);
        w.set(2, 66, 2, RED);
        Scene scene = new Scene(w, 64);
        w.feed(scene.structure);
        scene.upload(0, 70, 0);
        GlslTracer.Result[] out = new GlslTracer.Result[1];
        // towards the red block
        assertNull(scene.check(2.4, 70, 2.6, 0.01, -1, 0.02, 0xfff, 0, out));
        assertEquals(504, out[0].blockId);

        // block removed: the ray reaches the floor
        w.set(2, 66, 2, 0);
        w.feedSection(scene.structure, 0, 4, 0);
        scene.upload(0, 70, 0);
        assertNull(scene.check(2.4, 70, 2.6, 0.01, -1, 0.02, 0xfff, 0, out));
        assertEquals(1, out[0].blockId);
        assertEquals(1, scene.structure.sectionCount() - 3, "the emptied section is gone");

        // the window follows the camera, world hits do not move
        float worldY = out[0].position[1] + scene.oy * 16;
        scene.upload(200, 120, -180);
        assertTrue(scene.ox != -16);
        assertNull(scene.check(2.4, 70, 2.6, 0.01, -1, 0.02, 0xfff, 0, out));
        assertTrue(out[0].hit);
        assertEquals(worldY, out[0].position[1] + scene.oy * 16, 0.01f);

        // sections leaving the window are no longer referenced
        scene.upload(2000, 70, 0);
        assertNull(scene.check(2.4, 70, 2.6, 0.01, -1, 0.02, 0xfff, 0, out));
        assertFalse(out[0].hit);

        // unload everything
        scene.upload(0, 70, 0);
        assertNull(scene.check(2.4, 70, 2.6, 0.01, -1, 0.02, 0xfff, 0, out));
        assertTrue(out[0].hit);
        scene.structure.removeSection(0, 3, 0);
        scene.upload(0, 70, 0);
        assertFalse(scene.tracer.trace(scene.rt(2.4, 70, 2.6), new float[] { 0.01f, -1f, 0.02f }, 0xfff, 0).hit);
        scene.structure.clearSections();
        scene.upload(0, 70, 0);
        assertEquals(0, scene.structure.sectionCount());
        for (int value : scene.root) assertTrue(value >= 0);
    }

    @Test
    void modelArrivingLater() {
        TestWorld w = newWorld();
        w.set(0, 64, 0, RED);
        w.set(0, 60, 0, STONE);
        Scene scene = new Scene(w, 8);
        // sections first, the red model is not built yet
        scene.structure.setModel(STONE, 1, 0, w.models.get(STONE));
        w.feedSection(scene.structure, 0, 4, 0);
        w.feedSection(scene.structure, 0, 3, 0);
        scene.upload(0, 64, 0);
        GlslTracer.Result[] out = new GlslTracer.Result[1];
        GlslTracer.Result r = scene.tracer.trace(scene.rt(0.4, 70, 0.6), new float[] { 0.01f, -1f, 0.02f }, 0xfff, 0);
        assertTrue(r.hit);
        assertEquals(1, r.blockId, "the placeholder lets the ray through");

        scene.structure.setModel(RED, 504, 0, w.models.get(RED));
        int before = scene.uploads;
        scene.upload(0, 64, 0);
        assertEquals(1, scene.uploads - before, "only the palette record is sent again");
        assertNull(scene.check(0.4, 70, 0.6, 0.01, -1, 0.02, 0xfff, 0, out));
        assertEquals(504, out[0].blockId);
    }

    @Test
    void translucentVoxels() {
        TestWorld w = newWorld();
        w.set(0, 66, 0, GLASS);
        w.set(0, 62, 0, STONE);
        Scene scene = new Scene(w, 8);
        w.feed(scene.structure);
        scene.upload(0, 64, 0);
        GlslTracer.Result[] out = new GlslTracer.Result[1];
        assertNull(scene.check(0.4, 70, 0.6, 0.01, -1, 0.02, 0xfff, 0, out));
        assertEquals(40, out[0].blockId);
        assertEquals(60 / 127f, GlslTracer.unpackColor(-out[0].entry)[3]);
        assertNull(scene.check(0.4, 70, 0.6, 0.01, -1, 0.02, 0x1fff, 2, out));
        assertEquals(40, out[0].blockId);
        assertNull(scene.check(0.4, 70, 0.6, 0.01, -1, 0.02, 0x1fff, 1, out));
        assertEquals(1, out[0].blockId);
        assertTrue(out[0].tint[0] < 1f);
    }

    @Test
    void blockIdLookup() {
        TestWorld w = terrain(21, 12, 0.05);
        Scene scene = new Scene(w, 64);
        w.feed(scene.structure);
        scene.upload(0, 70, 0);
        for (int x = -12; x < 12; x++) for (int y = 50; y < 90; y++) for (int z = -12; z < 12; z++) {
            int state = w.get(x, y, z);
            float[] p = scene.rt(x + 0.5, y + 0.5, z + 0.5);
            assertEquals(state == 0 ? -1 : (int) w.blockIds.get(state), scene.tracer.blockId(p));
        }
    }

    @Test
    void paletteStaysBelowTwelveBits() {
        TestWorld w = new TestWorld();
        int states = 5000;
        for (int s = 1; s <= states; s++) w.model(s, s, TestWorld.box(VoxelColor.pack(s & 255, s >> 8, 9, 127), 0, 0, 0, 2, 2, 2));
        // two sections worth of distinct states in each of several sections
        int s = 1;
        for (int section = 0; section < 3; section++) {
            for (int i = 0; i < 1700 && s <= states; i++, s++) {
                w.set(section * 16 + (i & 15), 64 + ((i >> 4) & 15), i >> 8, s);
            }
        }
        Scene scene = new Scene(w, 64);
        w.feed(scene.structure);
        scene.upload(0, 70, 0);
        assertTrue(scene.structure.paletteOverflows() > 0);
        assertEquals(Layout.PALETTE_SLOTS - 1, scene.structure.paletteCount());
        int data = 0;
        for (int i = Layout.paletteInts(Layout.PALETTE_SLOTS); i < scene.cb.length; i++) {
            int value = scene.cb[i];
            if (value >= 0) continue;
            int slot = -value & 0x1fff;
            assertTrue(slot >= 1 && slot < Layout.PALETTE_SLOTS);
            data++;
        }
        assertEquals(Layout.PALETTE_SLOTS - 1, data);

        // unused entries are recycled once their sections are gone
        long overflows = scene.structure.paletteOverflows();
        scene.structure.removeSection(0, 4, 0);
        scene.structure.removeSection(1, 4, 0);
        TestWorld fresh = new TestWorld();
        for (int i = 0; i < 1500; i++) {
            fresh.set(64 + (i & 15), 64 + ((i >> 4) & 15), i >> 8, 6000 + i);
            scene.structure.setModel(6000 + i, 6000 + i, 0, TestWorld.cube(C_RED));
        }
        fresh.feedSection(scene.structure, 4, 4, 0);
        assertEquals(overflows, scene.structure.paletteOverflows());
        scene.upload(0, 70, 0);
        float[] p = scene.rt(64.5, 64.5, 0.5);
        assertEquals(6000, scene.tracer.blockId(p));
    }

    @Test
    void sectionSlotsRunOutCleanly() {
        TestWorld w = newWorld();
        for (int i = 0; i < 6; i++) w.set(i * 16, 64, 0, STONE);
        Scene scene = new Scene(w, 4);
        w.feed(scene.structure);
        scene.upload(0, 70, 0);
        assertEquals(4, scene.structure.sectionCount());
        assertEquals(2, scene.structure.droppedSections());
    }
}
