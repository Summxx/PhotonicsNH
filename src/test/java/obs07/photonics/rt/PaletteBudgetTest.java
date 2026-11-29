package obs07.photonics.rt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

// Looks captured in the world share the palette with the block + metadata states: dedupe, budget,
// eviction, and the fall back to the base state.
class PaletteBudgetTest {

    static final int RED = VoxelColor.pack(200, 20, 30, 127);
    static final int GREEN = VoxelColor.pack(20, 200, 30, 127);

    static float[] f(float... v) {
        return v;
    }

    static void face(Fingerprint fp, float y, int color) {
        fp.quad(f(0, 1, 1, 0), f(y, y, y, y), f(0, 0, 1, 1), f(0, 1, 1, 0), f(0, 0, 1, 1), new int[] { color, color, color, color });
    }

    @Test
    void countersStartAgainWithTheStructure() {
        Variants variants = new Variants(2, 8);
        variants.add(1, 10L, 5);
        variants.add(1, 11L, 6);
        variants.report(2);
        assertFalse(variants.mayCreate(1));
        assertEquals(1, variants.degraded());
        variants.retire(5);
        // a restart of the structure: nothing was refused, made or retired in the new one
        variants.clear();
        assertEquals(0, variants.degraded());
        assertEquals(0, variants.created());
        assertEquals(0, variants.retired());
        assertTrue(variants.mayCreate(1));
    }

    @Test
    void fingerprintIgnoresOrderAndSeesEveryDifference() {
        Fingerprint a = new Fingerprint(), b = new Fingerprint();
        a.begin();
        face(a, 0f, -1);
        face(a, 1f, -1);
        b.begin();
        face(b, 1f, -1);
        face(b, 0f, -1);
        assertEquals(a.value(), b.value());
        assertEquals(2, a.quads());

        // one face less: another look, but a subset (that is what face culling does)
        Fingerprint culled = new Fingerprint();
        culled.begin();
        face(culled, 1f, -1);
        assertFalse(culled.value() == a.value());
        assertTrue(Fingerprint.subset(culled.sortedQuads(), a.sortedQuads()));
        assertFalse(Fingerprint.subset(a.sortedQuads(), culled.sortedQuads()));
        assertTrue(Fingerprint.subset(new long[0], a.sortedQuads()));

        // a colour, a texture coordinate or a position that differs is another look
        Fingerprint tinted = new Fingerprint();
        tinted.begin();
        face(tinted, 0f, -1);
        face(tinted, 1f, 0xff00ff00);
        assertFalse(tinted.value() == a.value());
        assertFalse(Fingerprint.subset(tinted.sortedQuads(), a.sortedQuads()));
        Fingerprint moved = new Fingerprint();
        moved.begin();
        face(moved, 0f, -1);
        face(moved, 0.9375f, -1);
        assertFalse(moved.value() == a.value());
        // float noise far below a sixteenth of a voxel is not
        Fingerprint noisy = new Fingerprint();
        noisy.begin();
        face(noisy, 0.00001f, -1);
        face(noisy, 0.99999f, -1);
        assertEquals(a.value(), noisy.value());

        a.begin();
        assertEquals(0, a.quads());
        assertTrue(a.value() != 0);
    }

    @Test
    void sameLookSameState() {
        Variants variants = new Variants(100, 8);
        assertEquals(0, variants.find(5, 1234L));
        assertTrue(variants.mayCreate(5));
        variants.add(5, 1234L, 40);
        assertEquals(40, variants.find(5, 1234L));
        // the same quads on another block are another look
        assertEquals(0, variants.find(6, 1234L));
        variants.add(6, 1234L, 41);
        assertEquals(41, variants.find(6, 1234L));
        assertEquals(2, variants.live());

        variants.retire(40);
        assertEquals(0, variants.find(5, 1234L));
        assertEquals(41, variants.find(6, 1234L));
        assertEquals(1, variants.retired());
        variants.retire(40);
        assertEquals(1, variants.retired());
    }

    @Test
    void softLimitStopsNewLooks() {
        Variants variants = new Variants(10, 100);
        variants.report(7);
        int made = 0;
        for (int i = 0; i < 20; i++) {
            if (variants.mayCreate(1)) {
                variants.add(1, i, 100 + i);
                made++;
            }
        }
        // three until the structure reports again
        assertEquals(3, made);
        assertEquals(17, variants.degraded());
        // known looks are still found
        assertEquals(100, variants.find(1, 0));
        // the structure evicted entries: room again
        variants.report(4);
        assertTrue(variants.mayCreate(1));

        // one block cannot take the palette for itself
        Variants perBlock = new Variants(1000, 4);
        for (int i = 0; i < 10; i++) if (perBlock.mayCreate(9)) perBlock.add(9, i, 200 + i);
        assertEquals(4, perBlock.live());
        assertTrue(perBlock.mayCreate(10));
        perBlock.retire(200);
        assertTrue(perBlock.mayCreate(9));
    }

    static int[] states(int... pairs) {
        int[] cells = new int[Layout.NODE_CELLS];
        for (int i = 0; i < pairs.length; i += 2) cells[pairs[i]] = pairs[i + 1];
        return cells;
    }

    static byte[] sky() {
        return new byte[SkyLight.EDGE * SkyLight.EDGE * SkyLight.EDGE];
    }

    static final class Arrays2 implements Structure.Sink {

        final int[] cb = new int[Layout.paletteInts(Layout.PALETTE_SLOTS) + 64 * Layout.NODE_CELLS];
        final int[] root = new int[Layout.ROOT_CELLS];

        @Override
        public void cb(int intOffset, int[] data) {
            System.arraycopy(data, 0, cb, intOffset, data.length);
        }

        @Override
        public void root(int[] data) {
            System.arraycopy(data, 0, root, 0, data.length);
        }

        // block id of the palette record the cell (x, y, z) of the first section points at, -1 for an empty cell
        int blockId(Structure s, int x, int y, int z) {
            int entry = root[Morton.index(0, 0, 0)];
            if (entry >= 0) return -1;
            int cell = cb[-entry + Morton.index(x, y, z)];
            if (cell >= 0) return -1;
            int slot = -cell & 0xfff;
            assertEquals(-cell & 0x1fff, slot, "index fits in twelve bits");
            return cb[slot * Layout.RECORD_INTS];
        }
    }

    @Test
    void lookFallsBackToItsBlockWhenThePaletteIsFull() {
        Structure s = new Structure(64);
        Arrays2 out = new Arrays2();
        s.setOrigin(0, 0, 0);
        // base state 1 (a machine drawn alone), block id 100
        s.setModel(1, 100, 0, TestWorld.cube(RED));
        // fill the palette with other blocks, each used by a section
        int next = 10;
        for (int section = 1; section <= 2; section++) {
            int[] cells = new int[Layout.NODE_CELLS];
            for (int i = 0; i < 2047; i++) {
                s.setModel(next, next, 0, TestWorld.cube(GREEN));
                cells[i] = next++;
            }
            s.putSection(section, 0, 0, cells, sky());
        }
        s.flush(out);
        assertEquals(4094, s.paletteCount());

        // two looks of the machine: only one entry is left, the base takes it
        s.setVariant(5000, 1);
        s.setModel(5000, 100, 0, TestWorld.box(RED, 0, 0, 0, 16, 8, 16));
        s.setVariant(5001, 1);
        s.setModel(5001, 100, 0, TestWorld.box(RED, 0, 8, 0, 16, 16, 16));
        s.putSection(0, 0, 0, states(0, 5000, 1, 5001, 2, 1), sky());
        s.flush(out);
        assertEquals(4095, s.paletteCount());
        assertEquals(0, s.paletteOverflows(), "nothing is left out");
        // the first look took the last entry, the second one and the plain block share the base... or all three do
        assertEquals(100, out.blockId(s, 0, 0, 0));
        assertEquals(100, out.blockId(s, 1, 0, 0));
        assertEquals(100, out.blockId(s, 2, 0, 0));
        assertTrue(s.paletteFallbacks() >= 1);
        int[] retired = s.takeRetired();
        assertTrue(retired.length >= 1);
        for (int id : retired) assertTrue(id == 5000 || id == 5001);

        // a block that is not a look of anything has nowhere to fall back to: left out, never an overflow of the index
        s.setModel(6000, 600, 0, TestWorld.cube(GREEN));
        s.setModel(6001, 601, 0, TestWorld.cube(GREEN));
        s.putSection(0, 1, 0, states(0, 6000, 1, 6001), sky());
        s.flush(out);
        assertEquals(4095, s.paletteCount());
        assertTrue(s.paletteOverflows() >= 1);
        for (int i = Layout.paletteInts(Layout.PALETTE_SLOTS); i < out.cb.length; i++) {
            if (out.cb[i] < 0) assertTrue((-out.cb[i] & 0x1fff) < Layout.PALETTE_SLOTS);
        }
    }

    @Test
    void unusedLooksAreEvictedAndForgotten() {
        Structure s = new Structure(64);
        Arrays2 out = new Arrays2();
        s.setOrigin(0, 0, 0);
        s.setModel(1, 100, 0, TestWorld.cube(RED));
        // 3200 looks of block 1 in two sections: above the eviction threshold once they are unused
        int look = 1000;
        for (int section = 1; section <= 2; section++) {
            int[] cells = new int[Layout.NODE_CELLS];
            for (int i = 0; i < 1600; i++) {
                s.setVariant(look, 1);
                s.setModel(look, 100, 0, TestWorld.box(GREEN, 0, 0, 0, 1 + (i & 7), 1, 1));
                cells[i] = look++;
            }
            s.putSection(section, 0, 0, cells, sky());
        }
        s.flush(out);
        // the looks and the entry of their block, which they keep alive
        assertEquals(3201, s.paletteCount());
        assertEquals(0, s.takeRetired().length);

        // the sections go away: at the next flush their looks leave the palette and are reported
        s.removeSection(1, 0, 0);
        s.removeSection(2, 0, 0);
        s.putSection(0, 0, 0, states(0, 1), sky());
        s.flush(out);
        assertEquals(1, s.paletteCount());
        int[] retired = s.takeRetired();
        assertEquals(3200, retired.length);
        Arrays.sort(retired);
        assertEquals(1000, retired[0]);
        assertEquals(4199, retired[3199]);

        // a retired look that a late section still names is its base state
        s.putSection(3, 0, 0, states(7, 1500), sky());
        s.flush(out);
        assertEquals(1, s.paletteCount());
        assertEquals(100, out.blockId(s, 0, 0, 0));
        assertEquals(0, s.paletteOverflows());

        // base states are never forgotten: used again, they come back with their model
        s.setModel(2, 200, 0, TestWorld.cube(GREEN));
        s.putSection(0, 0, 0, states(0, 2), sky());
        s.removeSection(3, 0, 0);
        s.flush(out);
        assertEquals(200, out.blockId(s, 0, 0, 0));
        s.putSection(0, 0, 0, states(0, 1), sky());
        s.flush(out);
        assertEquals(100, out.blockId(s, 0, 0, 0));
    }

    @Test
    void lookKeepsItsOwnModelWhileThereIsRoom() {
        Structure s = new Structure(8);
        Arrays2 out = new Arrays2();
        s.setOrigin(0, 0, 0);
        s.setModel(1, 100, 0, TestWorld.cube(RED));
        s.setVariant(50, 1);
        s.setModel(50, 100, 7, TestWorld.box(GREEN, 0, 0, 0, 16, 8, 16));
        s.putSection(0, 0, 0, states(0, 1, 1, 50), sky());
        s.flush(out);
        assertEquals(2, s.paletteCount());
        int entry = out.root[0];
        int plain = -out.cb[-entry + Morton.index(0, 0, 0)] & 0xfff, own = -out.cb[-entry + Morton.index(1, 0, 0)] & 0xfff;
        assertTrue(plain != own);
        assertEquals(7, out.cb[own * Layout.RECORD_INTS + 1], "emission of the look");
        assertEquals(0, out.cb[plain * Layout.RECORD_INTS + 1]);
        // top voxel of the look is empty, of the plain block it is not
        assertTrue(out.cb[own * Layout.RECORD_INTS + 2 + Morton.index(0, 15, 0)] >= 0);
        assertTrue(out.cb[plain * Layout.RECORD_INTS + 2 + Morton.index(0, 15, 0)] < 0);
        assertEquals(0, s.paletteFallbacks());
    }
}
