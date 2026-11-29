package obs07.photonics.rt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

// Stand-in looks for blocks refused a look of their own, and the room near blocks lend to far ones.
class LookIndexTest {

    static final int GREY = VoxelColor.pack(120, 120, 120, 127), RED = VoxelColor.pack(230, 20, 20, 127);

    static int[] cable(int colour, double from, double to, int axis) {
        double a = 6 / 16.0, b = 10 / 16.0;
        return axis == 0 ? Voxelizer.box(colour, from, a, a, to, b, b) : axis == 1 ? Voxelizer.box(colour, a, from, a, b, to, b)
            : Voxelizer.box(colour, a, a, from, b, b, to);
    }

    @Test
    void shapeAndColourAreRough() {
        long cube = LookIndex.shape(Voxelizer.cube(GREY));
        assertEquals(-1L, cube);
        assertEquals(0xff, LookIndex.octants(cube));
        long rod = LookIndex.shape(cable(GREY, 0, 1, 0));
        // two parts across, four along
        assertEquals(16, Long.bitCount(rod));
        assertEquals(LookIndex.shape(cable(RED, 0, 1, 0)), rod);
        int grey = LookIndex.colour(Voxelizer.cube(GREY)), red = LookIndex.colour(Voxelizer.cube(RED));
        assertEquals(120 / 17, grey & 15);
        assertTrue(LookIndex.colourDistance(grey, red) > 10);
        assertEquals(0L, LookIndex.shape(new int[Layout.NODE_CELLS]));
    }

    @Test
    void theNearestShapeAndColourStandsIn() {
        LookIndex index = new LookIndex();
        index.add(10, 1, LookIndex.shape(cable(GREY, 0, 1, 0)), LookIndex.colour(cable(GREY, 0, 1, 0)));
        index.add(11, 1, LookIndex.shape(cable(GREY, 0, 1, 1)), LookIndex.colour(cable(GREY, 0, 1, 1)));
        index.add(12, 2, LookIndex.shape(cable(RED, 0, 1, 0)), LookIndex.colour(cable(RED, 0, 1, 0)));
        index.add(13, 3, LookIndex.shape(Voxelizer.cube(GREY)), LookIndex.colour(Voxelizer.cube(GREY)));
        // a grey cable along x that stops half way: the grey one along x
        int[] half = cable(GREY, 0, 0.5, 0);
        assertEquals(10, index.nearest(LookIndex.shape(half), LookIndex.colour(half), 1));
        // a red one: the red cable, though of another block
        int[] red = cable(RED, 0, 0.5, 0);
        assertEquals(12, index.nearest(LookIndex.shape(red), LookIndex.colour(red), 5));
        // a slab is far from all of them within the parts, and no look fills the same eighths: none
        int[] slab = Voxelizer.box(GREY, 0, 0, 0, 1, 0.5, 1);
        assertEquals(0, index.nearest(LookIndex.shape(slab), LookIndex.colour(slab), 1));
        // a cube with a notch: the cube
        int[] notched = Voxelizer.box(GREY, 0, 0, 0, 1, 1, 0.75);
        assertEquals(13, index.nearest(LookIndex.shape(notched), LookIndex.colour(notched), 1));
        // removed looks no longer stand in
        index.remove(10);
        assertFalse(index.has(10));
        assertEquals(12, index.nearest(LookIndex.shape(half), LookIndex.colour(half), 1));
        assertEquals(3, index.size());
    }

    @Test
    void sameEighthsStandInWhenNothingIsNear() {
        LookIndex index = new LookIndex();
        int[] slab = Voxelizer.box(GREY, 0, 0, 0, 1, 0.5, 1);
        index.add(20, 4, LookIndex.shape(slab), LookIndex.colour(slab));
        // a thin floor plate: far in parts, same lower eighths
        int[] plate = Voxelizer.box(GREY, 0, 0, 0, 1, 0.1, 1);
        assertTrue(Long.bitCount(LookIndex.shape(slab) ^ LookIndex.shape(plate)) > LookIndex.MAX_DIFFERENCE);
        assertEquals(20, index.nearest(LookIndex.shape(plate), LookIndex.colour(plate), 4));
    }

    @Test
    void farBlocksBorrowTheRoomOfNearOnes() {
        Variants variants = new Variants(2000, 64);
        variants.report(1700);
        assertFalse(variants.mayCreate(1, false, false));
        assertTrue(variants.roomNear());
        variants.lend(true);
        assertTrue(variants.lends());
        assertTrue(variants.mayCreate(1, false, false));
        variants.report(2000 - Variants.NEAR_MARGIN);
        // far ones stop where near ones lose their margin
        assertFalse(variants.mayCreate(1, false, false));
        assertTrue(variants.mayCreate(1, true, false));
        assertFalse(variants.roomNear());
        assertFalse(variants.roomAgain());
        // the limits keep the lending
        variants.limits(4000, 4100);
        variants.report(4000 - Variants.NEAR_MARGIN - 1);
        assertTrue(variants.mayCreate(1, false, false));
        variants.lend(false);
        assertFalse(variants.mayCreate(1, false, false));
    }

    // A look whose pack id glows in the reflections stands only for blocks of its own id; the next nearest serves others.
    @Test
    void aGlowingIdStandsOnlyForItsOwnBlocks() {
        LookIndex index = new LookIndex();
        int[] cable = cable(GREY, 0, 1, 0), near = cable(GREY, 0, 1, 1);
        index.add(10, 1, LookIndex.shape(cable), LookIndex.colour(cable), 150);
        index.add(11, 2, LookIndex.shape(near), LookIndex.colour(near), 40);
        java.util.function.IntPredicate glows = id -> id >= 100 && id <= 281;
        assertEquals(10, index.nearest(LookIndex.shape(cable), LookIndex.colour(cable), 5, -1, null));
        assertEquals(11, index.nearest(LookIndex.shape(cable), LookIndex.colour(cable), 5, -1, glows));
        assertEquals(11, index.nearest(LookIndex.shape(cable), LookIndex.colour(cable), 5, 40, glows));
        assertEquals(10, index.nearest(LookIndex.shape(cable), LookIndex.colour(cable), 5, 150, glows));
    }
}
