package obs07.photonics.rt;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

// The look cache in memory and its file: round trip, bounds, validation, damaged files.
class LookCacheTest {

    static int[] model(long seed) {
        int[] model = TestWorld.box(VoxelColor.pack(40, 90, 200, 127), 3, 0, 3, 13, 16, 13);
        Random random = new Random(seed);
        for (int i = 0; i < 400; i++) {
            model[random.nextInt(model.length)] = VoxelColor.pack(1 + random.nextInt(255), 1 + random.nextInt(255), 1 + random.nextInt(255), 127);
        }
        return model;
    }

    static LookCache.Section section(long blocks, int cells, long seed) {
        Random random = new Random(seed);
        short[] index = new short[cells];
        long[] stable = new long[cells], look = new long[cells];
        byte[] flags = new byte[cells];
        for (int i = 0; i < cells; i++) {
            index[i] = (short) (i * 3 + 1);
            stable[i] = 1000 + random.nextInt(5);
            look[i] = LookCache.key(random.nextLong());
            flags[i] = (byte) (random.nextBoolean() ? ResolvedCells.LIT : 0);
        }
        return new LookCache.Section(blocks, index, stable, look, flags, true);
    }

    static LookCache filled() {
        LookCache cache = new LookCache(100000, 1 << 24);
        for (int i = 0; i < 50; i++) cache.putLook(1000 + i % 5, LookCache.key(i), model(i));
        for (int i = 0; i < 20; i++) cache.put(Structure.key(i, 4, -i), section(77 + i, 30 + i, i));
        return cache;
    }

    @Test
    void lookNamesAvoidTheReservedOnes() {
        for (long fingerprint : new long[] { 0, 1, 2 }) {
            long key = LookCache.key(fingerprint);
            assertTrue(key != LookCache.NONE && key != LookCache.BASE && key != LookCache.EMPTY);
        }
        assertEquals(12345L, LookCache.key(12345L));
    }

    @Test
    void modelsComeBackAsTheyWere() {
        LookCache cache = new LookCache(1000, 1 << 24);
        int[] a = model(1), b = model(2);
        cache.putLook(7, 100, a);
        cache.putLook(8, 100, b);
        assertArrayEquals(a, cache.look(7, 100));
        assertArrayEquals(b, cache.look(8, 100));
        assertNull(cache.look(7, 101));
        assertTrue(cache.hasLook(8, 100));
        assertFalse(cache.hasLook(9, 100));
        // far smaller than the 16 KiB of a model
        System.out.println("look cache: " + cache.lookBytes() / 2 + " bytes per model kept");
        assertTrue(cache.lookBytes() < 2 * 6000, "bytes " + cache.lookBytes());
        // an empty and a full model
        cache.putLook(9, 1, new int[Layout.NODE_CELLS]);
        cache.putLook(9, 2, TestWorld.cube(VoxelColor.pack(1, 2, 3, 127)));
        assertArrayEquals(new int[Layout.NODE_CELLS], cache.look(9, 1));
        assertArrayEquals(TestWorld.cube(VoxelColor.pack(1, 2, 3, 127)), cache.look(9, 2));
    }

    @Test
    void sizeIsBounded() {
        LookCache cache = new LookCache(100, 20000);
        for (int i = 0; i < 40; i++) cache.put(i, section(i, 10, i));
        assertTrue(cache.cells() <= 100);
        assertEquals(10, cache.sections());
        // the most recent ones stay
        assertTrue(cache.has(39));
        assertFalse(cache.has(0));
        for (int i = 0; i < 200; i++) cache.putLook(1, LookCache.key(i + 10), model(i));
        assertTrue(cache.lookBytes() <= 20000, "bytes " + cache.lookBytes());
        assertTrue(cache.looks() < 200);
        assertTrue(cache.hasLook(1, LookCache.key(209)));
        // taking a section removes it
        assertNotNull(cache.take(39));
        assertNull(cache.take(39));
        assertEquals(90, cache.cells());
    }

    @Test
    void changedCellsAreComparedAgain() {
        int[] index = { 5, 9, 300 }, base = { 2, 2, 3 }, state = { 40, 41, 42 };
        ResolvedCells cells = new ResolvedCells(index, base, state, new byte[3], new int[3],
            new byte[] { ResolvedCells.LIT, ResolvedCells.DEGRADED, ResolvedCells.RECHECK }, new long[] { 111, 222, 333 },
            new long[] { 7, 7, 8 }, 99);
        DirtyCells dirty = new DirtyCells();
        dirty.mark(0, 0, 0, 9, 0, 0, 9, 0, 0);
        LookCache.Section section = LookCache.Section.of(cells, dirty, true);
        assertEquals(99, section.blocks);
        assertArrayEquals(new long[] { 111, 222, 333 }, section.look);
        assertArrayEquals(new long[] { 7, 7, 8 }, section.stable);
        // the degraded mark is not kept, the two others are; the changed cell is compared again
        assertArrayEquals(new byte[] { ResolvedCells.LIT, ResolvedCells.RECHECK, ResolvedCells.RECHECK }, section.flags);

        LookCache cache = new LookCache(1000, 1 << 20);
        cache.put(1, section);
        DirtyCells later = new DirtyCells();
        later.mark(0, 0, 0, 5, 0, 0, 5, 0, 0);
        cache.release(1, later, true);
        assertTrue(cache.take(1).observed);
        cache.put(1, section);
        cache.release(1, null, false);
        LookCache.Section taken = cache.take(1);
        assertFalse(taken.observed);
        assertArrayEquals(new long[] { 111, 222, 333 }, taken.look);
        assertEquals(ResolvedCells.LIT | ResolvedCells.RECHECK, taken.flags[0]);
    }

    @Test
    void fileRoundTrip(@TempDir Path dir) throws Exception {
        LookCache cache = filled();
        Path file = dir.resolve("sub").resolve("DIM0.phc");
        CacheFile.write(file, 42L, cache.snapshot());
        assertFalse(Files.exists(dir.resolve("sub").resolve("DIM0.phc.tmp")));
        CacheFile.Result result = CacheFile.read(file, 42L);
        assertNull(result.problem);
        assertEquals(20, result.snapshot.sections.size());
        assertEquals(50, result.snapshot.looks.size());

        LookCache again = new LookCache(100000, 1 << 24);
        again.merge(result.snapshot);
        for (int i = 0; i < 50; i++) assertArrayEquals(model(i), again.look(1000 + i % 5, LookCache.key(i)), "model " + i);
        for (int i = 0; i < 20; i++) {
            LookCache.Section expected = section(77 + i, 30 + i, i), read = again.take(Structure.key(i, 4, -i));
            assertEquals(expected.blocks, read.blocks);
            assertArrayEquals(expected.index, read.index);
            assertArrayEquals(expected.stable, read.stable);
            assertArrayEquals(expected.look, read.look);
            assertArrayEquals(expected.flags, read.flags);
            // nobody followed the section while it was in a file
            assertFalse(read.observed);
        }
        // what is already known wins over the file
        LookCache busy = new LookCache(100000, 1 << 24);
        LookCache.Section mine = section(5, 3, 99);
        busy.put(Structure.key(0, 4, 0), mine);
        busy.merge(CacheFile.read(file, 42L).snapshot);
        assertEquals(5, busy.take(Structure.key(0, 4, 0)).blocks);
    }

    @Test
    void otherSignatureOrVersionIsIgnored(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("DIM0.phc");
        CacheFile.write(file, 42L, filled().snapshot());
        CacheFile.Result other = CacheFile.read(file, 43L);
        assertNull(other.snapshot);
        assertTrue(other.problem.contains("other mods"), other.problem);
        byte[] bytes = Files.readAllBytes(file);
        bytes[7] = (byte) (CacheFile.VERSION + 1);
        Files.write(file, bytes);
        CacheFile.Result old = CacheFile.read(file, 42L);
        assertNull(old.snapshot);
        assertTrue(old.problem.contains("format"), old.problem);
        // no file at all is not a problem
        CacheFile.Result none = CacheFile.read(dir.resolve("DIM7.phc"), 42L);
        assertNull(none.snapshot);
        assertNull(none.problem);
    }

    @Test
    void damagedFilesAreIgnored(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("DIM0.phc");
        CacheFile.write(file, 42L, filled().snapshot());
        byte[] good = Files.readAllBytes(file);
        Random random = new Random(8);
        int refused = 0;
        // a flipped byte anywhere, a cut anywhere
        for (int round = 0; round < 300; round++) {
            byte[] bad = good.clone();
            int at = round < 16 ? round : random.nextInt(bad.length);
            bad[at] ^= (byte) (1 + random.nextInt(255));
            Files.write(file, bad);
            CacheFile.Result result = CacheFile.read(file, 42L);
            assertNull(result.snapshot, "flipped byte " + at + " went through");
            assertNotNull(result.problem);
            refused++;
        }
        for (int round = 0; round < 100; round++) {
            byte[] cut = java.util.Arrays.copyOf(good, random.nextInt(good.length));
            Files.write(file, cut);
            CacheFile.Result result = CacheFile.read(file, 42L);
            assertNull(result.snapshot, "file cut at " + cut.length + " went through");
            assertNotNull(result.problem);
            refused++;
        }
        byte[] noise = new byte[5000];
        random.nextBytes(noise);
        Files.write(file, noise);
        assertNull(CacheFile.read(file, 42L).snapshot);
        Files.write(file, new byte[0]);
        assertNull(CacheFile.read(file, 42L).snapshot);
        assertEquals(400, refused);
        // and the good file still reads
        Files.write(file, good);
        assertNotNull(CacheFile.read(file, 42L).snapshot);
    }

    @Test
    void cachedLooksNeedTheSameBlock() {
        // a cell is reused only where the cache holds the very block that is there now
        int[] index = { 5, 9 }, base = { 2, 3 }, state = { 40, 41 };
        ResolvedCells cells = new ResolvedCells(index, base, state, new byte[2], new int[2], new byte[2], new long[] { 111, 222 },
            new long[] { 7, 8 }, 99);
        assertEquals(40, cells.reuse(5, 2, null, 0));
        assertEquals(111, cells.previousLook());
        assertEquals(0, cells.reuse(9, 2, null, 0));
        cells.rewind();
        // degraded cells are tried again when asked to
        cells.flags[1] = ResolvedCells.DEGRADED;
        assertEquals(41, cells.reuse(9, 3, null, 0, false));
        cells.rewind();
        assertEquals(0, cells.reuse(9, 3, null, 0, true));
        assertEquals(ResolvedCells.DEGRADED, cells.previousFlags());
        assertEquals(1, cells.count(ResolvedCells.DEGRADED));
    }
}
