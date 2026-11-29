package obs07.photonics.rt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class VoxelizerTest {

    static final float[] NO_SHADE = { 1, 1, 1, 1, 1, 1 };
    static final int WHITE = 0xffffffff;

    // the six faces of a box, wound counter clockwise seen from outside
    static void box(Voxelizer v, float x1, float y1, float z1, float x2, float y2, float z2, int[] faceColor, float[] shade,
        Voxelizer.Texture texture) {
        float[][][] faces = {
            { { x1, y1, z1 }, { x1, y1, z2 }, { x1, y2, z2 }, { x1, y2, z1 } },
            { { x2, y1, z2 }, { x2, y1, z1 }, { x2, y2, z1 }, { x2, y2, z2 } },
            { { x1, y1, z1 }, { x2, y1, z1 }, { x2, y1, z2 }, { x1, y1, z2 } },
            { { x1, y2, z2 }, { x2, y2, z2 }, { x2, y2, z1 }, { x1, y2, z1 } },
            { { x2, y1, z1 }, { x1, y1, z1 }, { x1, y2, z1 }, { x2, y2, z1 } },
            { { x1, y1, z2 }, { x2, y1, z2 }, { x2, y2, z2 }, { x1, y2, z2 } } };
        for (int f = 0; f < 6; f++) {
            float[] x = new float[4], y = new float[4], z = new float[4];
            for (int i = 0; i < 4; i++) {
                x[i] = faces[f][i][0];
                y[i] = faces[f][i][1];
                z[i] = faces[f][i][2];
            }
            int c = faceColor[f];
            v.quad(x, y, z, new float[] { 0, 1, 1, 0 }, new float[] { 0, 0, 1, 1 }, new int[] { c, c, c, c }, shade, texture);
        }
    }

    @Test
    void fullCubeIsAClosedShell() {
        Voxelizer v = new Voxelizer();
        v.begin();
        int[] white = { WHITE, WHITE, WHITE, WHITE, WHITE, WHITE };
        box(v, 0, 0, 0, 1, 1, 1, white, NO_SHADE, (s, t) -> 0xff3060c0);
        int[] model = v.finish();
        for (int z = 0; z < 16; z++) for (int y = 0; y < 16; y++) for (int x = 0; x < 16; x++) {
            boolean surface = x == 0 || y == 0 || z == 0 || x == 15 || y == 15 || z == 15;
            int value = model[x | (y << 4) | (z << 8)];
            assertEquals(surface, value != 0, x + "," + y + "," + z);
            if (surface) assertEquals(VoxelColor.pack(0xc0, 0x60, 0x30, 127), value);
        }
        assertEquals(16 * 16 * 16 - 14 * 14 * 14, v.filled());
    }

    @Test
    void facesAreRecognisedAndUnshaded() {
        float[] shade = { 0.6f, 0.6f, 0.5f, 1f, 0.8f, 0.8f };
        int[] shaded = new int[6];
        for (int f = 0; f < 6; f++) {
            int level = Math.round(255 * shade[f]);
            shaded[f] = 0xff000000 | level | (level << 8) | (level << 16);
        }
        Voxelizer v = new Voxelizer();
        v.begin();
        box(v, 0, 0, 0, 1, 1, 1, shaded, shade, (s, t) -> 0xff808080);
        int[] model = v.finish();
        int[][] centres = { { 0, 8, 8 }, { 15, 8, 8 }, { 8, 0, 8 }, { 8, 15, 8 }, { 8, 8, 0 }, { 8, 8, 15 } };
        for (int[] c : centres) {
            int value = model[c[0] | (c[1] << 4) | (c[2] << 8)];
            // the baked face shading is divided out again, give or take rounding
            assertTrue(Math.abs((value & 0xff) - 0x80) <= 2, Integer.toHexString(value));
        }
        assertEquals(1, Voxelizer.face(1, 0, 0));
        assertEquals(0, Voxelizer.face(-1, 0.2f, 0));
        assertEquals(3, Voxelizer.face(0, 1, 0));
        assertEquals(2, Voxelizer.face(0.1f, -1, 0));
        assertEquals(5, Voxelizer.face(0, 0, 1));
        assertEquals(4, Voxelizer.face(0, 0.3f, -1));
    }

    @Test
    void partialShapesAndAlpha() {
        Voxelizer v = new Voxelizer();
        v.begin();
        int[] white = { WHITE, WHITE, WHITE, WHITE, WHITE, WHITE };
        // bottom slab, with a texture that is transparent on its left half
        box(v, 0, 0, 0, 1, 0.5f, 1, white, NO_SHADE, (s, t) -> s < 0.5f ? 0x00ffffff : 0x80ff0000);
        int[] model = v.finish();
        for (int i = 0; i < model.length; i++) {
            int y = (i >> 4) & 15;
            if (model[i] != 0) {
                assertTrue(y < 8, "nothing above the slab");
                assertEquals(64, VoxelColor.alpha7(model[i]), 1);
                assertTrue((model[i] & 0xff) <= 1 && ((model[i] >> 16) & 0xff) == 255, "blue texel");
            }
        }
        assertTrue(v.filled() > 100);

        // geometry sticking out of the block is clamped or dropped, never wrapped
        v.begin();
        box(v, -0.5f, 0.25f, 0.25f, 1.5f, 0.75f, 0.75f, white, NO_SHADE, (s, t) -> WHITE);
        model = v.finish();
        for (int i = 0; i < model.length; i++) {
            int y = (i >> 4) & 15, z = i >> 8;
            if (model[i] != 0) assertTrue(y >= 4 && y < 12 && z >= 4 && z < 12);
        }

        // fallback boxes
        int[] chest = Voxelizer.box(7, 0.0625, 0, 0.0625, 0.9375, 0.875, 0.9375);
        assertEquals(14 * 14 * 14, java.util.Arrays.stream(chest).filter(c -> c != 0).count());
        assertEquals(0, chest[0]);
        assertEquals(7, chest[1 | (0 << 4) | (1 << 8)]);
        assertEquals(4096, java.util.Arrays.stream(Voxelizer.box(7, 0, 0, 0, 1, 1, 1)).filter(c -> c != 0).count());
        assertEquals(16, java.util.Arrays.stream(Voxelizer.box(7, 0.49, 0, 0.5, 0.51, 1, 0.5)).filter(c -> c != 0).count());

        // a degenerate quad is ignored
        v.begin();
        float[] zero = { 0, 0, 0, 0 };
        v.quad(zero, zero, zero, zero, zero, new int[] { WHITE, WHITE, WHITE, WHITE }, NO_SHADE, (s, t) -> WHITE);
        assertEquals(0, v.filled());
    }
}
