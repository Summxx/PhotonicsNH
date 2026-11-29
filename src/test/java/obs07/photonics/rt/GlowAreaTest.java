package obs07.photonics.rt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

// The glowing share of a face, read from the quads of a model, and the light level Tipers's rule gives it.
class GlowAreaTest {

    static final int OPAQUE = 0xff000000;
    static final Voxelizer.Texture WHITE = (u, v) -> 0xffffffff;

    // the specular texture of a sprite of size x size texels over uv 0..1: emission alpha where glows(tx, ty)
    interface Texels {

        boolean glows(int tx, int ty);
    }

    static Voxelizer.Texture specular(int size, int alpha, Texels texels) {
        return (u, v) -> texels.glows(Math.min(size - 1, (int) (u * size)), Math.min(size - 1, (int) (v * size))) ? alpha << 24 : 0;
    }

    // the top face of the block between x0..x1 and z0..z1 (u follows x, v follows z), seen from above or below
    static void top(GlowArea area, float x0, float z0, float x1, float z1, float y, boolean up, Voxelizer.Texture albedo,
        Voxelizer.Texture specular, int size) {
        float[] x = { x0, x0, x1, x1 }, z = { z0, z1, z1, z0 }, ys = { y, y, y, y };
        float[] u = { x0, x0, x1, x1 }, v = { z0, z1, z1, z0 };
        if (!up) {
            x = new float[] { x0, x1, x1, x0 };
            z = new float[] { z0, z0, z1, z1 };
            u = new float[] { x0, x1, x1, x0 };
            v = new float[] { z0, z0, z1, z1 };
        }
        area.quad(x, ys, z, u, v, 0, 1f, 1f, 1f, albedo, specular, size, size);
    }

    static float share(int size, Texels texels) {
        GlowArea area = new GlowArea();
        top(area, 0, 0, 1, 1, 1, true, WHITE, specular(size, 254, texels), size);
        return area.share();
    }

    @Test
    void theShareOfTheFaceThatGlows() {
        assertEquals(1f / 16, share(16, (tx, ty) -> ty == 0), 1e-4f);
        assertEquals(0.5f, share(16, (tx, ty) -> tx < 8), 1e-4f);
        assertEquals(0f, share(16, (tx, ty) -> false), 0f);
        // one row of texels of a 32x texture is half as much as one of a 16x one
        assertEquals(1f / 32, share(32, (tx, ty) -> ty == 5), 1e-4f);
        assertEquals(1f / 64, share(64, (tx, ty) -> tx == 63), 1e-4f);
    }

    @Test
    void weakerEmissionCountsForLess() {
        GlowArea area = new GlowArea();
        top(area, 0, 0, 1, 1, 1, true, WHITE, specular(16, 127, (tx, ty) -> tx < 8), 16);
        assertEquals(0.25f, area.share(), 0.002f);
    }

    @Test
    void clearTexelsDoNotGlow() {
        GlowArea area = new GlowArea();
        top(area, 0, 0, 1, 1, 1, true, (u, v) -> u < 0.5f ? 0x10ffffff : 0xffffffff, specular(16, 254, (tx, ty) -> true), 16);
        assertEquals(0.5f, area.share(), 1e-4f);
    }

    @Test
    void anOverlayOnTheSameSpotCountsOnce() {
        GlowArea area = new GlowArea();
        Voxelizer.Texture strip = specular(16, 254, (tx, ty) -> ty < 2);
        top(area, 0, 0, 1, 1, 1, true, WHITE, strip, 16);
        top(area, 0, 0, 1, 1, 1, true, WHITE, strip, 16);
        assertEquals(1f / 8, area.share(), 1e-4f);
    }

    @Test
    void aFaceSplitInQuartersIsOneFace() {
        GlowArea area = new GlowArea();
        Voxelizer.Texture all = specular(16, 254, (tx, ty) -> true);
        for (int i = 0; i < 4; i++) {
            float x = (i & 1) * 0.5f, z = (i >> 1) * 0.5f;
            top(area, x, z, x + 0.5f, z + 0.5f, 1, true, WHITE, all, 16);
        }
        assertEquals(1f, area.share(), 1e-4f);
    }

    @Test
    void theSideThatGlowsMostCountsNotTheirSum() {
        GlowArea area = new GlowArea();
        Voxelizer.Texture strip = specular(16, 254, (tx, ty) -> ty < 2);
        top(area, 0, 0, 1, 1, 1, true, WHITE, strip, 16);
        top(area, 0, 0, 1, 1, 0, false, WHITE, strip, 16);
        assertEquals(1f / 8, area.share(), 1e-4f);
        area.clear();
        assertEquals(0f, area.share(), 0f);
    }

    @Test
    void aQuadSmallerThanACellCountsForItsSize() {
        GlowArea area = new GlowArea();
        // a tube 1/32 of a block wide along the face, glowing all over
        top(area, 0.5f, 0, 0.5f + 1f / 32, 1, 1, true, WHITE, specular(16, 254, (tx, ty) -> true), 16);
        assertEquals(1f / 32, area.share(), 1e-4f);
    }

    @Test
    void theColourIsTheOneOfTheGlowingTexels() {
        GlowArea area = new GlowArea();
        Voxelizer.Texture albedo = (u, v) -> v < 0.25f ? OPAQUE | 0xff2010 : OPAQUE | 0xffffff;
        top(area, 0, 0, 1, 1, 1, true, albedo, specular(16, 254, (tx, ty) -> ty < 4), 16);
        int color = area.color();
        assertEquals(255, color & 0xff, Integer.toHexString(color));
        assertTrue((color >> 16 & 0xff) < 80, Integer.toHexString(color));
    }

    @Test
    void elevenAtHalfAFaceTwoLessPerHalving() {
        assertEquals(11f, GlowArea.level(0.5f, 0, 0), 1e-4f);
        assertEquals(9f, GlowArea.level(0.25f, 0, 0), 1e-4f);
        assertEquals(7f, GlowArea.level(0.125f, 0, 0), 1e-4f);
        assertEquals(5f, GlowArea.level(1f / 16, 0, 0), 1e-4f);
        assertEquals(1f, GlowArea.level(1f / 64, 0, 0), 1e-4f);
        // a whole face is no more than half of one
        assertEquals(11f, GlowArea.level(1f, 0, 0), 1e-4f);
        // under half a level: no light
        assertEquals(0f, GlowArea.level(0.01f, 0, 0), 0f);
        assertEquals(0f, GlowArea.level(0f, 0, 15), 0f);
    }

    @Test
    void theOffsetMovesTheLevels() {
        assertEquals(8f, GlowArea.level(0.5f, -3, 0), 1e-4f);
        assertEquals(10f, GlowArea.level(1f, -3, 0), 1e-4f);
        assertEquals(13f, GlowArea.level(0.5f, 2, 0), 1e-4f);
        assertEquals(13f, GlowArea.level(1f, 2, 0), 1e-4f);
        assertEquals(11f, GlowArea.level(0.25f, 2, 0), 1e-4f);
        assertEquals(0f, GlowArea.level(0.03f, -3, 0), 0f);
    }

    @Test
    void aLampForTheGameKeepsAFloor() {
        assertEquals(11f, GlowArea.level(0.01f, 0, 15), 1e-4f);
        assertEquals(11f, GlowArea.level(0.01f, 0, 13), 1e-4f);
        assertEquals(9f, GlowArea.level(0.01f, 0, 12), 1e-4f);
        assertEquals(9f, GlowArea.level(0.01f, 0, 10), 1e-4f);
        assertEquals(7f, GlowArea.level(0.01f, 0, 7), 1e-4f);
        assertEquals(0f, GlowArea.level(0.01f, 0, 6), 0f);
        // the floor does not cap what the faces give
        assertEquals(11f, GlowArea.level(0.5f, 0, 7), 1e-4f);
        // below 7 the faces decide, also when that is less than the game's level
        assertEquals(5f, GlowArea.level(1f / 16, 0, 6), 1e-4f);
    }
}
