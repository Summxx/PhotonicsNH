package obs07.photonics.rt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;

import org.junit.jupiter.api.Test;

// With the palette masks of the shaders widened to 13 bits the structure addresses 8191 models.
class WidePaletteTest {

    static final int STATES = 6000;

    static Scene scene(int paletteSlots) {
        return scene(paletteSlots, STATES);
    }

    static Scene scene(int paletteSlots, int states) {
        TestWorld w = new TestWorld();
        Random random = new Random(21);
        for (int state = 1; state <= states; state++) {
            int color = VoxelColor.pack(1 + random.nextInt(255), 1 + random.nextInt(255), 1 + random.nextInt(255), 127);
            w.model(state, 10000 + state, TestWorld.box(color, 2, 0, 2, 14, 16, 14));
        }
        // a floor of 6000 different blocks
        int state = 1;
        for (int x = -40; x < 40 && state <= states; x++) {
            for (int z = -40; z < 40 && state <= states; z++) w.set(x, 64, z, state++);
        }
        Scene scene = new Scene(w, 512, paletteSlots);
        w.feed(scene.structure);
        scene.upload(0.5, 70, 0.5);
        return scene;
    }

    @Test
    void everyModelIsReachedWithThirteenBits() {
        Scene scene = scene(Layout.PALETTE_SLOTS_WIDE);
        assertEquals(0, scene.structure.paletteOverflows());
        assertTrue(scene.structure.paletteCount() >= STATES, "palette " + scene.structure.paletteCount());
        StructureTest.randomRays(scene, 4, 20000, 40, 0x1fff, 0);
        StructureTest.randomRays(scene, 5, 5000, 40, 0x1fff, 2);
        assertTrue(scene.hits > 3000, "hits " + scene.hits);
        // get_block_pointer with the widened mask finds the id of every block
        int state = 1;
        for (int x = -40; x < 40 && state <= STATES; x++) {
            for (int z = -40; z < 40 && state <= STATES; z++, state++) {
                assertEquals(10000 + state, scene.tracer.blockId(scene.rt(x + 0.5, 64.5, z + 0.5), 0x1fff), "block " + state);
            }
        }
    }

    @Test
    void twelveBitMasksCannotReadAWidePalette() {
        // why the palette only grows when both masks were found and widened
        Scene scene = scene(Layout.PALETTE_SLOTS_WIDE);
        int wrong = 0, state = 1;
        for (int x = -40; x < 40 && state <= STATES; x++) {
            for (int z = -40; z < 40 && state <= STATES; z++, state++) {
                if (scene.tracer.blockId(scene.rt(x + 0.5, 64.5, z + 0.5), 0xfff) != 10000 + state) wrong++;
            }
        }
        assertTrue(wrong > 1000, "wrong ids with a 12 bit mask: " + wrong);
    }

    @Test
    void narrowPaletteStaysReadableWithWidenedMasks() {
        // the masks are widened when the sources load, the palette may still be the narrow one
        Scene scene = scene(Layout.PALETTE_SLOTS, 3000);
        assertEquals(0, scene.structure.paletteOverflows());
        StructureTest.randomRays(scene, 6, 5000, 40, 0x1fff, 0);
        StructureTest.randomRays(scene, 7, 5000, 40, 0xfff, 0);
        // and a narrow palette never hands out more than its 4095 entries
        Scene crowded = scene(Layout.PALETTE_SLOTS);
        assertTrue(crowded.structure.paletteOverflows() > 0);
        assertTrue(crowded.structure.paletteCount() <= Layout.PALETTE_SLOTS - 1);
    }

    @Test
    void nearBlocksAndReplacementsGetTheLastEntries() {
        Variants variants = new Variants(100, 1000);
        variants.limits(100, 120);
        assertEquals(80, 100 * 4 / 5);
        int state = 1000;
        for (int i = 0; i < 79; i++) variants.add(1, i + 10, state++);
        assertTrue(variants.mayCreate(1, false, false));
        variants.add(1, 500, state++);
        // 80 in use: far blocks are refused, near ones are not
        assertTrue(!variants.mayCreate(1, false, false));
        assertTrue(variants.mayCreate(1, true, false));
        assertTrue(!variants.roomAgain());
        for (int i = 0; i < 20; i++) variants.add(1, i + 600, state++);
        assertTrue(variants.full());
        assertTrue(!variants.mayCreate(1, true, false));
        // a block that gives a look back may still take one
        assertTrue(variants.mayCreate(1, true, true));
        for (int i = 0; i < 20; i++) variants.add(1, i + 700, state++);
        assertTrue(!variants.mayCreate(1, true, true));
        assertEquals(3, variants.degraded());
        // the structure reports fewer entries in use: room again
        variants.report(50);
        assertTrue(variants.roomAgain());
        assertTrue(variants.mayCreate(1, false, false));
        assertNotEquals(0, variants.find(1, 500));
    }
}
