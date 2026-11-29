package obs07.photonics.rt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

// What a block without room in the palette is shown as, and the room kept for near blocks.
class PaletteNearTest {

    static final int GREY = VoxelColor.pack(120, 120, 120, 127);

    @Test
    void outerShareTellsCablesAndCoversFromCubes() {
        // the plain box of a block that keeps the default bounds is a full cube
        assertEquals(1f, Voxelizer.outerShare(Voxelizer.box(GREY, 0, 0, 0, 1, 1, 1)), 1e-6f);
        assertEquals(1f, Voxelizer.outerShare(Voxelizer.cube(GREY)), 1e-6f);
        float cable = Voxelizer.outerShare(Voxelizer.box(GREY, 6 / 16.0, 6 / 16.0, 0, 10 / 16.0, 10 / 16.0, 1));
        float cover = Voxelizer.outerShare(Voxelizer.box(GREY, 0, 0, 0, 1, 1, 1 / 16.0));
        float slab = Voxelizer.outerShare(Voxelizer.box(GREY, 0, 0, 0, 1, 0.5, 1));
        assertTrue(cable < 0.05f, "cable " + cable);
        assertTrue(cover < 0.25f, "cover " + cover);
        assertTrue(slab >= 0.5f, "slab " + slab);
    }

    @Test
    void aKindIsThinOnlyOnceEnoughOfItsLooksAre() {
        Variants variants = new Variants(1000, 64);
        for (int i = 0; i < Variants.SHAPES_TO_DECIDE - 1; i++) variants.noteShape(3, true);
        assertFalse(variants.mostlyThin(3));
        variants.noteShape(3, true);
        assertTrue(variants.mostlyThin(3));
        // machines: full looks
        for (int i = 0; i < 10; i++) variants.noteShape(4, false);
        assertFalse(variants.mostlyThin(4));
        // half and half stays a box
        for (int i = 0; i < 5; i++) {
            variants.noteShape(5, true);
            variants.noteShape(5, false);
        }
        assertFalse(variants.mostlyThin(5));
        assertFalse(variants.mostlyThin(999));
        variants.clear();
        assertFalse(variants.mostlyThin(3));
    }

    @Test
    void nearBlocksGetRoomBackBelowTheirLimitWithAMargin() {
        Variants variants = new Variants(2000, 64);
        variants.report(2000 - Variants.NEAR_MARGIN - 1);
        assertTrue(variants.roomNear());
        // far blocks are refused long before
        assertFalse(variants.roomAgain());
        assertFalse(variants.mayCreate(1, false, false));
        assertTrue(variants.mayCreate(1, true, false));
        variants.report(2000 - Variants.NEAR_MARGIN);
        assertFalse(variants.roomNear());
        long before = variants.degraded();
        variants.refuse();
        assertEquals(before + 1, variants.degraded());
    }
}
