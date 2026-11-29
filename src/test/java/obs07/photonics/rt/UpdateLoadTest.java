package obs07.photonics.rt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.management.ManagementFactory;
import java.util.HashMap;
import java.util.Map;
import java.util.Random;

import org.junit.jupiter.api.Test;

// A base full of working machines asks for updates all the time. What that must not cost.
class UpdateLoadTest {

    static float[] f(float... v) {
        return v;
    }

    // the six faces of a machine, with a float error on every coordinate
    static long machine(float noise, float shift, float u, int color, Random random) {
        Fingerprint fp = new Fingerprint();
        fp.begin();
        for (int face = 0; face < 6; face++) {
            float[] x = new float[4], y = new float[4], z = new float[4];
            for (int i = 0; i < 4; i++) {
                float a = (i == 1 || i == 2) ? 1 : 0, b = i >= 2 ? 1 : 0, c = face & 1;
                float[] p = face < 2 ? f(c, a, b) : face < 4 ? f(a, c, b) : f(a, b, c);
                x[i] = p[0] + shift + (random.nextFloat() - 0.5f) * 2 * noise;
                y[i] = p[1] + (random.nextFloat() - 0.5f) * 2 * noise;
                z[i] = p[2] + (random.nextFloat() - 0.5f) * 2 * noise;
            }
            fp.quad(x, y, z, f(u, u + 0.01f, u + 0.01f, u), f(0.5f, 0.5f, 0.51f, 0.51f), new int[] { color, color, color, color });
        }
        return fp.value();
    }

    @Test
    void fingerprintIgnoresNoiseButNotRealDifferences() {
        Random random = new Random(2);
        long reference = machine(0f, 0f, 0.25f, -1, random);
        // the float error of a block drawn tens of thousands of blocks from the origin
        for (int i = 0; i < 200; i++) assertEquals(reference, machine(0.005f, 0f, 0.25f, -1, random));
        // another texture, another paint, a part moved by one or by half a voxel: other machines
        assertTrue(reference != machine(0f, 0f, 0.26f, -1, random));
        assertTrue(reference != machine(0f, 0f, 0.25f, 0xff3080ff, random));
        assertTrue(reference != machine(0f, 1f / 16f, 0.25f, -1, random));
        assertTrue(reference != machine(0f, 1f / 32f, 0.25f, -1, random));
    }

    @Test
    void sameCopyIsNotSentAgain() {
        int[] cells = new int[Layout.NODE_CELLS];
        byte[] sky = new byte[SkyLight.EDGE * SkyLight.EDGE * SkyLight.EDGE];
        Random random = new Random(3);
        for (int i = 0; i < cells.length; i++) cells[i] = random.nextInt(4) == 0 ? 1 + random.nextInt(900) : 0;
        long hash = SectionHash.of(cells, sky);
        // the same blocks copied again: nothing to send
        assertEquals(hash, SectionHash.of(cells.clone(), sky.clone()));
        // one machine got another look, or the sky light of one block changed: sent
        int[] changed = cells.clone();
        changed[777] ^= 5;
        assertTrue(hash != SectionHash.of(changed, sky));
        byte[] lit = sky.clone();
        lit[1234] = 7;
        assertTrue(hash != SectionHash.of(cells, lit));
        // two blocks swapped is a change too
        int[] swapped = cells.clone();
        int a = 0, b = 1;
        while (swapped[a] == swapped[b]) b++;
        int t = swapped[a];
        swapped[a] = swapped[b];
        swapped[b] = t;
        assertTrue(hash != SectionHash.of(swapped, sky));
    }

    @Test
    void sectionsAskedForNothingAreCopiedLessAndLess() {
        long interval = 0;
        long total = 0;
        int copies = 0;
        // a minute of light updates that change nothing in the section
        while (total < 60_000_000_000L) {
            interval = Pace.nextInterval(interval, false);
            total += interval;
            copies++;
        }
        assertTrue(copies <= 14, "copies in a minute: " + copies);
        assertEquals(Pace.MAX_INTERVAL, interval);
        // a real change brings it back to four copies a second at most, never more
        assertEquals(Pace.MIN_INTERVAL, Pace.nextInterval(interval, true));
        assertEquals(Pace.MIN_INTERVAL, Pace.nextInterval(0, false));
        assertEquals(4, 1_000_000_000L / Pace.MIN_INTERVAL);
    }

    @Test
    void blockThatKeepsChangingItsLookIsFrozen() {
        // a machine switching on and off: its two looks exist after the first cycle, no strike ever
        int strikes = 0;
        for (int i = 0; i < 1000; i++) strikes = Pace.strikes(strikes, false);
        assertEquals(0, Pace.freezeSeconds(strikes));
        // one new look now and then (a cover put on, a cable connected) is forgotten by quiet captures
        strikes = Pace.strikes(0, true);
        assertEquals(0, Pace.freezeSeconds(strikes));
        for (int i = 0; i < 4; i++) strikes = Pace.strikes(strikes, false);
        assertEquals(0, strikes);
        // a new look at each of three captures in a row: frozen for half a minute
        strikes = 0;
        for (int i = 0; i < 3; i++) strikes = Pace.strikes(strikes, true);
        assertEquals(30, Pace.freezeSeconds(strikes));
        // still changing after that: left alone for five minutes at a time
        for (int i = 0; i < 3; i++) strikes = Pace.strikes(strikes, true);
        assertEquals(300, Pace.freezeSeconds(strikes));
        for (int i = 0; i < 1000; i++) strikes = Pace.strikes(strikes, true);
        assertTrue(strikes <= 127);

        // a frozen block keeps its look even when an update marks it
        DirtyCells dirty = new DirtyCells();
        dirty.markAll();
        ResolvedCells cells = new ResolvedCells(new int[] { 9, 40 }, new int[] { 3, 3 }, new int[] { 31, 32 }, new byte[] { 12, 0 },
            new int[] { 100, 0 });
        assertEquals(31, cells.reuse(9, 3, dirty, 99));
        assertEquals(31, cells.previousState());
        assertEquals(12, cells.previousStrikes());
        assertEquals(0, cells.reuse(40, 3, dirty, 99), "not frozen: captured again");
        assertEquals(32, cells.previousState(), "but its last look is known, to see whether the capture changes it");
        cells.rewind();
        assertEquals(0, cells.reuse(9, 3, dirty, 100), "thawed");
        assertEquals(0, cells.reuse(10, 3, dirty, 100));
        assertEquals(0, cells.previousState());
    }

    @Test
    void mostLooksPerBlock() {
        Variants variants = new Variants(100000, 100000);
        int state = 1000;
        int[] made = { 0, 5, 300, 12, 0, 77, 1, 300, 2 };
        for (int base = 1; base < made.length; base++) for (int i = 0; i < made[base]; i++) variants.add(base, i, state++);
        int[] top = variants.top(5);
        assertEquals(5, top.length);
        assertEquals(300, variants.created(top[0]));
        assertEquals(300, variants.created(top[1]));
        assertEquals(5, top[2]);
        assertEquals(3, top[3]);
        assertEquals(1, top[4]);
        assertEquals(2, variants.top(2).length);
        // retiring keeps what was made, lowers what lives
        for (int i = 0; i < 70; i++) variants.retire(1000 + made[1] + made[2] + made[3] + i);
        assertEquals(77, variants.created(5));
        assertEquals(7, variants.live(5));
        assertEquals(0, new Variants(10, 10).top(5).length);
    }

    @Test
    void longIntMap() {
        LongIntMap map = new LongIntMap();
        Map<Long, Integer> reference = new HashMap<>();
        Random random = new Random(6);
        for (int i = 0; i < 200000; i++) {
            long key = random.nextInt(3000) * 0x9E3779B97F4A7C15L;
            if (random.nextInt(3) == 0) {
                map.remove(key);
                reference.remove(key);
            } else {
                int value = 1 + random.nextInt(1000);
                map.put(key, value);
                reference.put(key, value);
            }
            if ((i & 1023) == 0) {
                assertEquals(reference.size(), map.size());
                for (int probe = 0; probe < 3000; probe += 7) {
                    long k = probe * 0x9E3779B97F4A7C15L;
                    Integer expected = reference.get(k);
                    assertEquals(expected == null ? 0 : expected, map.get(k));
                }
            }
        }
        map.clear();
        assertEquals(0, map.size());
        assertEquals(0, map.get(42));
    }

    static long allocated() {
        return ((com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean())
            .getThreadAllocatedBytes(Thread.currentThread().getId());
    }

    @Test
    void capturesThatFindAKnownLookAllocateNothing() {
        Variants variants = new Variants(100000, 100000);
        Fingerprint fp = new Fingerprint();
        float[] x = f(0, 1, 1, 0), y = f(0, 0, 1, 1), z = f(0, 0, 0, 0), u = f(0, 1, 1, 0), v = f(0, 0, 1, 1);
        int[] color = { -1, -1, -1, -1 };
        DirtyCells dirty = new DirtyCells();
        dirty.mark(0, 0, 0, 0, 0, 0, 3, 3, 3);
        int[] index = new int[64], base = new int[64], state = new int[64];
        for (int i = 0; i < 64; i++) {
            index[i] = i * 3;
            base[i] = 5;
            state[i] = 50 + i;
        }
        ResolvedCells cells = new ResolvedCells(index, base, state);
        int[] section = new int[Layout.NODE_CELLS];
        byte[] sky = new byte[SkyLight.EDGE * SkyLight.EDGE * SkyLight.EDGE];
        long sink = 0;
        long measured = 0;
        for (int round = 0; round < 4; round++) {
            long before = allocated();
            for (int capture = 0; capture < 20000; capture++) {
                // a capture: 24 quads fingerprinted, the look looked up
                fp.begin();
                for (int q = 0; q < 24; q++) {
                    z[0] = z[1] = z[2] = z[3] = q / 32f;
                    fp.quad(x, y, z, u, v, color);
                }
                long value = fp.value() + (capture & 255);
                int found = variants.find(5, value);
                if (found == 0 && variants.mayCreate(5) && round == 0) variants.add(5, value, 1000 + (capture & 255));
                sink += found;
            }
            // a section copy: what is kept, what is dirty, whether it changed
            for (int copy = 0; copy < 200; copy++) {
                cells.rewind();
                for (int cell = 0; cell < 192; cell++) sink += cells.reuse(cell, 5, dirty, copy);
                sink += SectionHash.of(section, sky);
            }
            measured = allocated() - before;
        }
        assertTrue(sink != 0);
        System.out.println("20000 captures and 200 section checks: " + measured + " bytes allocated");
        assertTrue(measured < 4096, "bytes allocated: " + measured);
        assertFalse(variants.live() == 0);
    }
}
