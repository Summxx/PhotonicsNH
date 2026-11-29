package obs07.photonics.rt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

// The colour a light takes from the texels of its block, and what counts as an emissive surface.
class GlowTest {

    static int r(int c) {
        return c >> 16 & 0xff;
    }

    static int g(int c) {
        return c >> 8 & 0xff;
    }

    static int b(int c) {
        return c & 0xff;
    }

    @Test
    void aNeonWithAWhiteCoreGivesItsHue() {
        Glow glow = new Glow();
        // a third of the tube is its white core, the rest a blue halo, on a dark housing
        for (int i = 0; i < 30; i++) glow.add(1f, 1f, 1f, 1f, 0f);
        for (int i = 0; i < 70; i++) glow.add(0.15f, 0.35f, 0.95f, 1f, 0f);
        for (int i = 0; i < 100; i++) glow.add(0.08f, 0.08f, 0.1f, 1f, 0f);
        int color = glow.color();
        assertEquals(255, b(color));
        assertTrue(r(color) < 80 && g(color) < 140, Integer.toHexString(color));

        // the mean of its brightest texels, which is what was used before, is close to white
        float meanR = (30 * 1f + 70 * 0.15f) / 100, meanB = (30 * 1f + 70 * 0.95f) / 100;
        assertTrue(meanR / meanB > 0.4f);
    }

    @Test
    void aWhiteLampStaysWhiteAndKeepsItsWarmth() {
        Glow glow = new Glow();
        for (int i = 0; i < 90; i++) glow.add(1f, 0.95f, 0.85f, 1f, 0f);
        // a few coloured texels (a frame, a logo) do not tint it
        for (int i = 0; i < 6; i++) glow.add(0.9f, 0.1f, 0.1f, 1f, 0f);
        int color = glow.color();
        assertEquals(255, r(color));
        assertTrue(g(color) > 215 && b(color) > 190 && b(color) < g(color), Integer.toHexString(color));
    }

    @Test
    void theLargerOfTwoHuesWins() {
        Glow glow = new Glow();
        for (int i = 0; i < 60; i++) glow.add(0.1f, 0.9f, 0.2f, 1f, 0f);
        for (int i = 0; i < 40; i++) glow.add(0.9f, 0.1f, 0.6f, 1f, 0f);
        int color = glow.color();
        assertEquals(255, g(color));
        assertTrue(r(color) < 60 && b(color) < 90, Integer.toHexString(color));
        // a hue next to the wrap of the colour wheel is not split in two
        glow.clear();
        for (int i = 0; i < 50; i++) glow.add(1f, 0.1f, 0.02f, 1f, 0f);
        for (int i = 0; i < 50; i++) glow.add(1f, 0.02f, 0.1f, 1f, 0f);
        for (int i = 0; i < 70; i++) glow.add(0.2f, 0.9f, 0.9f, 0.5f, 0f);
        color = glow.color();
        assertEquals(255, r(color));
        assertTrue(g(color) < 40 && b(color) < 40, Integer.toHexString(color));
    }

    @Test
    void darkTexelsSayNothing() {
        Glow glow = new Glow();
        assertEquals(-1, glow.color());
        for (int i = 0; i < 50; i++) glow.add(0.1f, 0.05f, 0.12f, 1f, 0f);
        assertEquals(-1, glow.color());
        assertEquals(50f, glow.area());
        assertEquals(0f, glow.emissiveShare());
        assertEquals(-1, glow.emissiveColor());
    }

    @Test
    void emissiveSurface() {
        Glow glow = new Glow();
        // a machine face: grey casing, a small cyan display that is emissive
        for (int i = 0; i < 95; i++) glow.add(0.6f, 0.6f, 0.62f, 6f / 100f, 0f);
        for (int i = 0; i < 5; i++) glow.add(0.1f, 0.9f, 0.9f, 6f / 100f, 0.5f);
        assertEquals(6f, glow.area(), 1e-4f);
        assertEquals(0.05f, glow.emissiveShare(), 1e-4f);
        assertEquals(0.3f, glow.emissiveArea(), 1e-4f);
        assertEquals(0.5f, glow.emission(), 1e-4f);
        int emissive = glow.emissiveColor();
        assertTrue(r(emissive) < 40 && g(emissive) == 255 && b(emissive) == 255, Integer.toHexString(emissive));
        // the casing decides the colour of the whole, the display the colour of what glows
        int whole = glow.color();
        assertTrue(r(whole) > 200, Integer.toHexString(whole));

        // a tinted white texture that is emissive all over (a neon block coloured by its metadata)
        glow.clear();
        for (int i = 0; i < 96; i++) glow.add(0.2f * 1f, 1f * 1f, 0.3f * 1f, 6f / 96f, 1f);
        assertEquals(1f, glow.emissiveShare(), 1e-4f);
        assertEquals(1f, glow.emission(), 1e-4f);
        assertEquals(255, g(glow.emissiveColor()));
        assertTrue(r(glow.emissiveColor()) < 60);
    }
}
