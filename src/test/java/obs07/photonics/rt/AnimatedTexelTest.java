package obs07.photonics.rt;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class AnimatedTexelTest {

    private static int argb(int a, int r, int g, int b) {
        return a << 24 | r << 16 | g << 8 | b;
    }

    @Test
    void colourIsTheAverageOfTheFrames() {
        int[][] frames = { { argb(255, 200, 100, 0) }, { argb(255, 0, 100, 200) }, { argb(0, 100, 100, 100) } };
        // A B G R from the high byte down
        assertEquals(170 << 24 | 100 << 16 | 100 << 8 | 100, AnimatedTexel.average(frames, 0, false));
    }

    @Test
    void emissionIsAveragedAsEmission() {
        // two frames that glow fully, one that does not (255: no emission)
        int[][] frames = { { argb(254, 0, 0, 0) }, { argb(254, 0, 0, 0) }, { argb(255, 0, 0, 0) } };
        assertEquals(169, AnimatedTexel.average(frames, 0, true) >>> 24);
        // a glow in one frame of four stays a glow, a quarter as strong
        int[][] once = { { argb(0, 0, 0, 0) }, { argb(200, 0, 0, 0) }, { argb(0, 0, 0, 0) }, { argb(0, 0, 0, 0) } };
        assertEquals(50, AnimatedTexel.average(once, 0, true) >>> 24);
    }

    @Test
    void noEmissionKeepsTheFirstFrame() {
        int[][] opaque = { { argb(255, 1, 2, 3) }, { argb(0, 1, 2, 3) } };
        assertEquals(255, AnimatedTexel.average(opaque, 0, true) >>> 24);
        int[][] none = { { argb(0, 1, 2, 3) }, { argb(255, 1, 2, 3) } };
        assertEquals(0, AnimatedTexel.average(none, 0, true) >>> 24);
    }

    @Test
    void theTexelOfThePlaceIsRead() {
        int[][] frames = { { 0, argb(255, 10, 20, 30) }, { 0, argb(255, 30, 40, 50) } };
        assertEquals(255 << 24 | 40 << 16 | 30 << 8 | 20, AnimatedTexel.average(frames, 1, false));
    }
}
