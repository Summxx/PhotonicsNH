package obs07.photonics.rt;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;

import org.junit.jupiter.api.Test;

class BoxMesherTest {

    private static boolean[] covered(byte[] boxes, int count) {
        boolean[] covered = new boolean[4096];
        for (int b = 0; b < count; b++) {
            for (int z = boxes[6 * b + 2]; z < boxes[6 * b + 5]; z++) {
                for (int y = boxes[6 * b + 1]; y < boxes[6 * b + 4]; y++) {
                    for (int x = boxes[6 * b]; x < boxes[6 * b + 3]; x++) {
                        int i = x | y << 4 | z << 8;
                        assertTrue(!covered[i], "boxes overlap");
                        covered[i] = true;
                    }
                }
            }
        }
        return covered;
    }

    @Test
    void aFullGridIsOneBox() {
        boolean[] solid = new boolean[4096];
        java.util.Arrays.fill(solid, true);
        byte[] out = new byte[6 * 4096];
        assertEquals(1, new BoxMesher().mesh(solid, out));
        assertArrayEquals(new byte[] { 0, 0, 0, 16, 16, 16 }, java.util.Arrays.copyOf(out, 6));
        assertEquals(0, new BoxMesher().mesh(new boolean[4096], out));
    }

    @Test
    void aSlabAndAPostAreTwoBoxes() {
        boolean[] solid = new boolean[4096];
        for (int z = 0; z < 16; z++) for (int y = 0; y < 8; y++) for (int x = 0; x < 16; x++) solid[x | y << 4 | z << 8] = true;
        for (int y = 8; y < 16; y++) for (int z = 6; z < 10; z++) for (int x = 6; x < 10; x++) solid[x | y << 4 | z << 8] = true;
        byte[] out = new byte[6 * 4096];
        int count = new BoxMesher().mesh(solid, out);
        assertEquals(2, count);
        assertArrayEquals(solid, covered(out, count));
    }

    @Test
    void theBoxesCoverExactlyTheSolidVoxels() {
        Random random = new Random(5);
        BoxMesher mesher = new BoxMesher();
        byte[] out = new byte[6 * 4096];
        for (int round = 0; round < 40; round++) {
            boolean[] solid = new boolean[4096];
            float fill = random.nextFloat();
            for (int i = 0; i < 4096; i++) solid[i] = random.nextFloat() < fill;
            int count = mesher.mesh(solid, out);
            assertArrayEquals(solid, covered(out, count));
        }
    }
}
