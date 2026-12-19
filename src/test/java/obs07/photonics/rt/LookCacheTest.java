package obs07.photonics.rt;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.DataOutputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Random;
import java.util.zip.CRC32;
import java.util.zip.CheckedOutputStream;
import java.util.zip.DeflaterOutputStream;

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

    // what a capture measured, with and without emissive texels and materials
    static LookFacts facts(long seed) {
        Random random = new Random(seed);
        int measured = random.nextInt(8);
        boolean materials = random.nextInt(3) == 0;
        return new LookFacts(measured, random.nextBoolean() ? -1 : random.nextInt(0x1000000), random.nextFloat() * 6f, random.nextFloat(),
            random.nextFloat() * 6f, random.nextFloat(), random.nextBoolean() ? -1 : random.nextInt(0x1000000), random.nextFloat(),
            random.nextBoolean() ? -1 : random.nextInt(0x1000000), materials ? new String[] { "minecraft:glowstone", "mod:lamp" + seed } : null,
            materials ? new int[] { 0, (int) seed } : null);
    }

    static LookCache filled() {
        LookCache cache = new LookCache(100000, 1 << 24);
        for (int i = 0; i < 50; i++) cache.putLook(1000 + i % 5, LookCache.key(i), model(i));
        // the last looks were not measured
        for (int i = 0; i < 40; i++) cache.putFacts(1000 + i % 5, LookCache.key(i), facts(i), 1);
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
        CacheFile.write(file, 42L, cache.snapshot(1));
        assertFalse(Files.exists(dir.resolve("sub").resolve("DIM0.phc.tmp")));
        CacheFile.Result result = CacheFile.read(file, 42L);
        assertNull(result.problem);
        assertEquals(20, result.snapshot.sections.size());
        assertEquals(50, result.snapshot.looks.size());
        assertEquals(40, result.snapshot.facts.size());

        LookCache again = new LookCache(100000, 1 << 24);
        again.merge(result.snapshot, 7);
        for (int i = 0; i < 50; i++) assertArrayEquals(model(i), again.look(1000 + i % 5, LookCache.key(i)), "model " + i);
        // what the captures measured comes back for the textures the file was accepted for
        for (int i = 0; i < 50; i++) {
            LookFacts read = again.facts(1000 + i % 5, LookCache.key(i), 7);
            if (i < 40) assertEquals(facts(i), read, "facts " + i);
            else assertNull(read);
            assertNull(again.facts(1000 + i % 5, LookCache.key(i), 8));
        }
        assertEquals(40, again.facts());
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
        busy.merge(CacheFile.read(file, 42L).snapshot, 7);
        assertEquals(5, busy.take(Structure.key(0, 4, 0)).blocks);
    }

    @Test
    void factsHoldForOneStateOfTheTextures() {
        LookCache cache = new LookCache(1000, 1 << 24);
        cache.putLook(7, 100, model(1));
        cache.putLook(7, 101, model(2));
        assertNull(cache.facts(7, 100, 1));
        cache.putFacts(7, 100, facts(1), 1);
        cache.putFacts(7, 101, facts(2), 1);
        assertEquals(facts(1), cache.facts(7, 100, 1));
        assertNull(cache.facts(8, 100, 1));
        // other textures: nothing measured before counts, and the first new measure drops the old ones
        assertNull(cache.facts(7, 100, 2));
        assertEquals(0, cache.snapshot(2).facts.size());
        assertEquals(2, cache.snapshot(1).facts.size());
        cache.putFacts(7, 101, facts(3), 2);
        assertNull(cache.facts(7, 100, 2));
        assertNull(cache.facts(7, 100, 1));
        assertEquals(facts(3), cache.facts(7, 101, 2));
        assertEquals(1, cache.facts());
        // textures that are not known keep nothing
        cache.putFacts(7, 100, facts(1), 0);
        assertNull(cache.facts(7, 100, 0));
        assertEquals(0, cache.snapshot(0).facts.size());
        assertEquals(1, cache.facts());

        // a file accepted before the textures changed does not replace what was measured since
        LookCache.Snapshot file = filled().snapshot(1);
        cache.merge(file, 1);
        assertEquals(facts(3), cache.facts(7, 101, 2));
        assertNull(cache.facts(1000, LookCache.key(0), 1));
        assertNull(cache.facts(1000, LookCache.key(0), 2));
        // the models of the file are taken all the same
        assertTrue(cache.hasLook(1000, LookCache.key(0)));
        // and what is known wins over the file
        LookCache busy = new LookCache(100000, 1 << 24);
        busy.putLook(1000, LookCache.key(0), model(0));
        busy.putFacts(1000, LookCache.key(0), facts(99), 5);
        busy.merge(file, 5);
        assertEquals(facts(99), busy.facts(1000, LookCache.key(0), 5));
        assertEquals(facts(1), busy.facts(1001, LookCache.key(1), 5));
        busy.clear();
        assertEquals(0, busy.facts());
        assertNull(busy.facts(1001, LookCache.key(1), 5));
    }

    @Test
    void factsLeaveWithTheirModel() {
        LookCache cache = new LookCache(100, 20000);
        for (int i = 0; i < 200; i++) {
            cache.putLook(1, LookCache.key(i + 10), model(i));
            cache.putFacts(1, LookCache.key(i + 10), facts(i), 1);
        }
        assertTrue(cache.looks() < 200);
        assertTrue(cache.facts() <= cache.looks(), cache.facts() + " facts for " + cache.looks() + " looks");
        assertNull(cache.facts(1, LookCache.key(10), 1));
        assertEquals(facts(199), cache.facts(1, LookCache.key(209), 1));
    }

    // the layout of format 1: no facts
    static void writeFormat1(Path file, long signature, LookCache.Snapshot snapshot) throws Exception {
        try (OutputStream raw = Files.newOutputStream(file)) {
            DataOutputStream head = new DataOutputStream(raw);
            head.writeInt(CacheFile.MAGIC);
            head.writeInt(1);
            head.writeLong(signature);
            head.flush();
            CRC32 crc = new CRC32();
            DeflaterOutputStream packed = new DeflaterOutputStream(raw);
            DataOutputStream out = new DataOutputStream(new CheckedOutputStream(packed, crc));
            out.writeInt(snapshot.looks.size());
            out.writeInt(snapshot.sections.size());
            for (Map.Entry<Long, byte[]> e : snapshot.looks.entrySet()) {
                out.writeLong(e.getKey());
                out.writeInt(e.getValue().length);
                out.write(e.getValue());
            }
            for (Map.Entry<Long, LookCache.Section> e : snapshot.sections.entrySet()) {
                LookCache.Section s = e.getValue();
                out.writeLong(e.getKey());
                out.writeLong(s.blocks);
                out.writeInt(s.size());
                for (int i = 0; i < s.size(); i++) out.writeShort(s.index[i]);
                for (int i = 0; i < s.size(); i++) out.writeLong(s.stable[i]);
                for (int i = 0; i < s.size(); i++) out.writeLong(s.look[i]);
                out.write(s.flags, 0, s.size());
            }
            out.flush();
            long sum = crc.getValue();
            out.writeLong(sum);
            out.flush();
            packed.finish();
        }
    }

    @Test
    void filesOfTheFormatBeforeAreIgnored(@TempDir Path dir) throws Exception {
        assertEquals(4, CacheFile.VERSION);
        Path file = dir.resolve("DIM0.phc");
        // a file of format 3 has looks whose edges came from covered faces
        CacheFile.write(file, 42L, filled().snapshot(1));
        byte[] three = Files.readAllBytes(file);
        three[7] = 3;
        Files.write(file, three);
        CacheFile.Result before = CacheFile.read(file, 42L);
        assertNull(before.snapshot);
        assertTrue(before.problem.contains("format 3"), before.problem);
        writeFormat1(file, 42L, filled().snapshot(1));
        CacheFile.Result old = CacheFile.read(file, 42L);
        assertNull(old.snapshot);
        assertTrue(old.problem.contains("format 1"), old.problem);
        // the same content under the number of the new format is not taken for a file of that format
        byte[] bytes = Files.readAllBytes(file);
        bytes[7] = (byte) CacheFile.VERSION;
        Files.write(file, bytes);
        CacheFile.Result disguised = CacheFile.read(file, 42L);
        assertNull(disguised.snapshot);
        assertNotNull(disguised.problem);
        // the next save replaces it
        CacheFile.write(file, 42L, filled().snapshot(1));
        assertEquals(40, CacheFile.read(file, 42L).snapshot.facts.size());
    }

    @Test
    void factsOutOfRangeAreRefused(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("DIM0.phc");
        LookFacts[] bad = {
            new LookFacts(8, -1, 1f, 0f, 0f, 0f, -1, 0f, -1, null, null),
            new LookFacts(0, -1, Float.NaN, 0f, 0f, 0f, -1, 0f, -1, null, null),
            new LookFacts(3, -1, 1f, 0f, 0f, -1f, -1, 0f, -1, null, null) };
        for (LookFacts facts : bad) {
            LookCache cache = new LookCache(1000, 1 << 24);
            cache.putLook(7, 100, model(1));
            cache.put(1, section(5, 3, 1));
            cache.putFacts(7, 100, facts, 1);
            CacheFile.write(file, 42L, cache.snapshot(1));
            CacheFile.Result result = CacheFile.read(file, 42L);
            assertNull(result.snapshot);
            assertTrue(result.problem.contains("look facts"), result.problem);
        }
    }

    @Test
    void otherSignatureOrVersionIsIgnored(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("DIM0.phc");
        CacheFile.write(file, 42L, filled().snapshot(1));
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
        CacheFile.write(file, 42L, filled().snapshot(1));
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
