package obs07.photonics.rt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

// The parts of the "captured in the world" path that do not need the game: which blocks take it,
// and what is captured again when the world changes.
class WorldContextTest {

    @Test
    void whichPathABlockTakes() {
        // plain cube, cross, torch, log: drawn alone
        for (int type : new int[] { 0, 1, 2, 31, 39 }) assertEquals(Classifier.SIMPLE, Classifier.initial(type, false));
        // fence, pane, wall, stairs, redstone wire, double plant: their neighbours matter
        for (int type : new int[] { 11, 18, 41, 32, 10, 5, 40 }) assertEquals(Classifier.CONTEXT, Classifier.initial(type, false));
        // anything with a tile entity is captured where it stands, whatever draws it
        assertEquals(Classifier.TILE, Classifier.initial(0, true));
        assertEquals(Classifier.TILE, Classifier.initial(11, true));
        assertEquals(Classifier.TILE, Classifier.initial(1234, true));
        // custom renderer without tile entity: probed
        assertEquals(Classifier.PROBE, Classifier.initial(42, false));
        assertEquals(Classifier.PROBE, Classifier.initial(-2, false));
        // nothing but a tile entity renderer
        assertEquals(Classifier.BOX, Classifier.initial(-1, true));

        assertEquals(Classifier.CONTEXT, Classifier.afterAloneFailed(Classifier.SIMPLE));
        assertEquals(Classifier.CONTEXT, Classifier.afterAloneFailed(Classifier.PROBE));
        assertEquals(Classifier.TILE, Classifier.afterAloneFailed(Classifier.TILE));
        assertEquals(Classifier.BOX, Classifier.afterAloneFailed(Classifier.BOX));
    }

    @Test
    void customRendererIsProbedBeforeItIsTrusted() {
        // three captures next to the same block that agree with the model drawn alone: simple
        Classifier.Probes probes = new Classifier.Probes();
        assertEquals(Classifier.PROBE, Classifier.afterProbe(probes, true, true));
        assertEquals(Classifier.PROBE, Classifier.afterProbe(probes, true, false));
        assertEquals(Classifier.PROBE, Classifier.afterProbe(probes, true, true));
        assertEquals(Classifier.SIMPLE, Classifier.afterProbe(probes, true, true));

        // never next to itself: trusted after twelve
        probes = new Classifier.Probes();
        for (int i = 0; i < 11; i++) assertEquals(Classifier.PROBE, Classifier.afterProbe(probes, true, false));
        assertEquals(Classifier.SIMPLE, Classifier.afterProbe(probes, true, false));

        // one capture that shows something else (connected texture, joined shape): captured in place from then on
        probes = new Classifier.Probes();
        assertEquals(Classifier.PROBE, Classifier.afterProbe(probes, true, true));
        assertEquals(Classifier.CONTEXT, Classifier.afterProbe(probes, false, true));
    }

    @Test
    void tileEntityBlockThatConnectsWhenDrawn() {
        Classifier.Probes probes = new Classifier.Probes();
        for (int i = 0; i < 4; i++) {
            assertTrue(Classifier.tileNeedsProbe(probes));
            assertEquals(Classifier.TILE, Classifier.afterTileProbe(probes, true));
        }
        assertFalse(Classifier.tileNeedsProbe(probes));
        assertEquals(Classifier.CONTEXT, Classifier.afterTileProbe(new Classifier.Probes(), false));
    }

    @Test
    void blockUpdateMarksOnlyWhatItTouches() {
        // a machine changes at (17, 70, -3): the renderer is told about the block and its neighbours
        int x1 = 16, y1 = 69, z1 = -4, x2 = 18, y2 = 71, z2 = -2;
        assertFalse(DirtyCells.whole(x1, y1, z1, x2, y2, z2));
        DirtyCells cells = new DirtyCells();
        cells.mark(1, 4, -1, x1, y1, z1, x2, y2, z2);
        assertEquals(27, cells.count());
        assertTrue(cells.contains((17 & 15) | ((70 & 15) << 4) | ((-3 & 15) << 8)));
        assertFalse(cells.contains(0));
        // nothing of it lies in the section next door
        DirtyCells other = new DirtyCells();
        other.mark(0, 4, -1, x1, y1, z1, x2, y2, z2);
        assertEquals(0, other.count());

        // an update on a section border reaches both sections
        DirtyCells left = new DirtyCells(), right = new DirtyCells();
        left.mark(0, 4, 0, 14, 64, 0, 16, 66, 2);
        right.mark(1, 4, 0, 14, 64, 0, 16, 66, 2);
        assertEquals(18, left.count());
        assertEquals(9, right.count());
        assertTrue(left.contains(15 | (1 << 4) | (1 << 8)));
        assertTrue(right.contains(0 | (1 << 4) | (1 << 8)));

        // a whole chunk reloaded: everything
        assertTrue(DirtyCells.whole(0, 0, 0, 15, 255, 15));
        DirtyCells all = new DirtyCells();
        all.markAll();
        assertTrue(all.contains(4095));
        assertEquals(4096, all.count());
    }

    @Test
    void onlyChangedBlocksAreCapturedAgain() {
        // three captured blocks in a section: cells 5, 300 and 4000, states 71, 72, 73 of bases 7, 7, 8
        int[] index = { 5, 300, 4000 }, base = { 7, 7, 8 }, state = { 71, 72, 73 };
        DirtyCells none = null;
        ResolvedCells kept = new ResolvedCells(index, base, state);
        assertEquals(71, kept.reuse(5, 7, none, 0));
        assertEquals(0, kept.reuse(6, 7, none, 0), "a new block");
        assertEquals(72, kept.reuse(300, 7, none, 0));
        assertEquals(73, kept.reuse(4000, 8, none, 0));

        // the block at 300 was updated, the one at 4000 was replaced by another block
        DirtyCells dirty = new DirtyCells();
        dirty.mark(0, 0, 0, 12, 2, 1, 12, 2, 1);
        assertTrue(dirty.contains(300));
        kept = new ResolvedCells(index, base, state);
        assertEquals(71, kept.reuse(5, 7, dirty, 0));
        assertEquals(0, kept.reuse(300, 7, dirty, 0));
        assertEquals(0, kept.reuse(4000, 9, dirty, 0));

        // a job that was interrupted keeps what it had resolved
        kept = new ResolvedCells(index, base, new int[] { 71, 0, 0 });
        assertEquals(71, kept.reuse(5, 7, none, 0));
        assertEquals(0, kept.reuse(300, 7, none, 0));
        assertEquals(3, kept.size());
    }
}
