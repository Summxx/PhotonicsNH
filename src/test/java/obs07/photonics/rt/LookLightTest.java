package obs07.photonics.rt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import obs07.photonics.shader.LightDefs;
import obs07.photonics.shader.Tuning;

// The light of a look worked out from what its capture measured is the one the capture itself gave, also when the
// measure is older than the settings in use or went through a cache file.
class LookLightTest {

    private boolean emissive, byArea;
    private float share;
    private int level;

    @BeforeEach
    void keep() {
        emissive = Tuning.emissiveLights;
        byArea = Tuning.emissiveArea;
        share = Tuning.emissiveShare;
        level = Tuning.emissiveAreaLevel;
    }

    @AfterEach
    void restore() {
        settings(emissive, byArea, share, level);
    }

    @Test
    void microblocksOfLampsCarryTheLampId() {
        // white Lapis Caelestis microblocks: the id the pack shades as that lamp
        assertEquals(10064, LookLight.lampMaterialId(new int[] { 10064 }, new int[] { 15 }));
        // the brightest of several lamps
        assertEquals(169, LookLight.lampMaterialId(new int[] { 153, 169 }, new int[] { 5, 15 }));
        // stone with a lamp strip: the stone must not glow
        assertEquals(-1, LookLight.lampMaterialId(new int[] { 10064, 12 }, new int[] { 15, 0 }));
        // a lamp the pack has no id for
        assertEquals(-1, LookLight.lampMaterialId(new int[] { -1 }, new int[] { 15 }));
    }

    static void settings(boolean emissive, boolean byArea, float share, int level) {
        Tuning.emissiveLights = emissive;
        Tuning.emissiveArea = byArea;
        Tuning.emissiveShare = share;
        Tuning.emissiveAreaLevel = level;
    }

    // every combination of the settings a light of a look depends on
    static final Object[][] SETTINGS = { { false, true, 0.25f, 0 }, { false, false, 0.25f, 0 }, { true, false, 0.25f, 0 },
        { true, false, 0.01f, 0 }, { true, false, 0.9f, 0 }, { true, true, 0.25f, 0 }, { true, true, 0.25f, -3 }, { true, true, 0.25f, 3 } };

    static void settings(Object[] s) {
        settings((Boolean) s[0], (Boolean) s[1], (Float) s[2], (Integer) s[3]);
    }

    // what a capture reads with the settings in use and a specular texture that can or cannot be read (ModelBuilder.measures)
    static int measures(boolean specular) {
        if (!Tuning.emissiveLights || !specular) return 0;
        return (Tuning.emissiveArea ? LookFacts.EMISSION | LookFacts.AREA : LookFacts.EMISSION) | LookFacts.SPECULAR;
    }

    // a look as its capture sees it: texels, and the specular texture of its top face
    interface Look {

        // emits false: the specular texture is not read
        void texels(Glow glow, boolean emits);

        void faces(GlowArea faces);
    }

    static void texels(Glow glow, int count, float r, float g, float b, float emission) {
        for (int i = 0; i < count; i++) glow.add(r, g, b, 6f / 400, emission);
    }

    static Look look(int kind) {
        switch (kind) {
            case 0:
                // plain stone
                return new Look() {

                    public void texels(Glow glow, boolean emits) {
                        LookLightTest.texels(glow, 400, 0.5f, 0.5f, 0.5f, 0f);
                    }

                    public void faces(GlowArea faces) {}
                };
            case 1:
                // a neon with a white core: a third of its top glows
                return new Look() {

                    public void texels(Glow glow, boolean emits) {
                        LookLightTest.texels(glow, 30, 1f, 1f, 1f, emits ? 1f : 0f);
                        LookLightTest.texels(glow, 70, 0.15f, 0.35f, 0.95f, emits ? 0.6f : 0f);
                        LookLightTest.texels(glow, 300, 0.08f, 0.08f, 0.1f, 0f);
                    }

                    public void faces(GlowArea faces) {
                        Voxelizer.Texture albedo = (u, v) -> v < 0.33f ? GlowAreaTest.OPAQUE | 0xf25926 : GlowAreaTest.OPAQUE | 0x191414;
                        GlowAreaTest.top(faces, 0, 0, 1, 1, 1, true, albedo, GlowAreaTest.specular(16, 200, (tx, ty) -> ty < 5), 16);
                    }
                };
            case 2:
                // a machine with a small status light
                return new Look() {

                    public void texels(Glow glow, boolean emits) {
                        LookLightTest.texels(glow, 8, 0.1f, 0.9f, 0.2f, emits ? 1f : 0f);
                        LookLightTest.texels(glow, 392, 0.4f, 0.4f, 0.45f, 0f);
                    }

                    public void faces(GlowArea faces) {
                        Voxelizer.Texture albedo = (u, v) -> GlowAreaTest.OPAQUE | 0x33e61a;
                        GlowAreaTest.top(faces, 0, 0, 1, 1, 1, true, albedo, GlowAreaTest.specular(16, 254, (tx, ty) -> tx < 2 && ty < 2), 16);
                    }
                };
            case 3:
                // a thin lamp that glows all over, dark texels: its emissive texels have no colour
                return new Look() {

                    public void texels(Glow glow, boolean emits) {
                        LookLightTest.texels(glow, 40, 0.1f, 0.1f, 0.1f, emits ? 0.8f : 0f);
                    }

                    public void faces(GlowArea faces) {
                        Voxelizer.Texture albedo = (u, v) -> GlowAreaTest.OPAQUE | 0x191919;
                        GlowAreaTest.top(faces, 0, 0, 1, 0.25f, 1, true, albedo, GlowAreaTest.specular(16, 204, (tx, ty) -> true), 16);
                    }
                };
            default:
                // a full lamp, warm white
                return new Look() {

                    public void texels(Glow glow, boolean emits) {
                        LookLightTest.texels(glow, 400, 1f, 0.95f, 0.85f, emits ? 1f : 0f);
                    }

                    public void faces(GlowArea faces) {
                        Voxelizer.Texture albedo = (u, v) -> GlowAreaTest.OPAQUE | 0xd9f2ff;
                        GlowAreaTest.top(faces, 0, 0, 1, 1, 1, true, albedo, GlowAreaTest.specular(16, 254, (tx, ty) -> true), 16);
                    }
                };
        }
    }

    static final int LOOKS = 5;

    // reads a capture the way ModelBuilder.glow() does
    static void capture(Look look, int measures, Glow glow, GlowArea faces) {
        glow.clear();
        faces.clear();
        look.texels(glow, (measures & LookFacts.EMISSION) != 0);
        if ((measures & LookFacts.AREA) != 0) look.faces(faces);
    }

    // the rules as they were when the light of a look was worked out from its capture alone, never kept
    static final class Before {

        int glow = -1;
        float scale = 1f;
        LightDefs.Light light;
        float share;
        int shareColor = 0xffffff;
        boolean material, emissive;

        static float sizeFactor(float area) {
            return (float) Math.sqrt(Math.max(0.01f, Math.min(1f, area / 6f)));
        }

        static LightDefs.Light emissiveLight(Glow glow) {
            if (!Tuning.emissiveLights || glow.emissiveShare() < Tuning.emissiveShare) return null;
            int color = glow.emissiveColor();
            if (color < 0) return null;
            return LightDefs.scaled(LightDefs.fromLevel(15, color), glow.emission() * sizeFactor(glow.emissiveArea()));
        }

        static LightDefs.Light areaLight(float share, int color, int level) {
            float at = GlowArea.level(share, Tuning.emissiveAreaLevel, level);
            return at > 0f ? LightDefs.fromLevel(at, color) : null;
        }

        static Before analyse(Glow glow, GlowArea faces, LightDefs.Light strongest, boolean packLight) {
            Before found = new Before();
            found.glow = glow.color();
            found.scale = sizeFactor(glow.area());
            if (strongest != null) {
                found.light = LightDefs.scaled(strongest, found.scale);
                found.material = true;
            } else if (Tuning.emissiveLights && Tuning.emissiveArea) {
                if (!packLight) {
                    found.share = faces.share();
                    int color = faces.color();
                    found.shareColor = color < 0 ? 0xffffff : color;
                    found.light = areaLight(found.share, found.shareColor, 0);
                    if (found.share > 0f) found.emissive = true;
                }
            } else {
                found.light = emissiveLight(glow);
                if (found.light != null) found.emissive = true;
            }
            return found;
        }
    }

    static void assertSame(Before before, LookLight now, String what) {
        assertEquals(before.glow, now.glow, what);
        assertEquals(Float.floatToIntBits(before.scale), Float.floatToIntBits(now.scale), what);
        assertEquals(Float.floatToIntBits(before.share), Float.floatToIntBits(now.share), what);
        assertEquals(before.shareColor, now.shareColor, what);
        assertEquals(before.material, now.material, what);
        assertEquals(before.emissive, now.emissive, what);
        if (before.light == null) {
            assertNull(now.light, what);
        } else {
            assertNotNull(now.light, what);
            assertTrue(before.light.same(now.light) && before.light.traced == now.light.traced, what);
        }
    }

    static LightDefs.Light material() {
        LightDefs.Light light = new LightDefs.Light();
        light.r = 1f;
        light.g = 0.6f;
        light.b = 0.2f;
        light.intensity = 300f;
        light.radius = 4f;
        light.falloff = 0.5f;
        light.traced = false;
        return light;
    }

    static String name(int setting, int look, boolean specular, boolean packLight, boolean material) {
        return "settings " + setting + ", look " + look + (specular ? "" : ", no specular texture") + (packLight ? ", light of the pack" : "")
            + (material ? ", material with a light" : "");
    }

    @Test
    void aCaptureGivesTheLightItGaveBefore() {
        Glow glow = new Glow();
        GlowArea faces = new GlowArea();
        int lights = 0, emissives = 0;
        for (int s = 0; s < SETTINGS.length; s++) {
            settings(SETTINGS[s]);
            for (int k = 0; k < LOOKS; k++) {
                for (int variant = 0; variant < 8; variant++) {
                    boolean specular = (variant & 1) == 0, packLight = (variant & 2) != 0, material = (variant & 4) != 0;
                    int measures = measures(specular);
                    capture(look(k), measures, glow, faces);
                    Before before = Before.analyse(glow, faces, material ? material() : null, packLight);
                    LookFacts facts = LookFacts.of(glow, faces, measures, null, null);
                    LookLight now = LookLight.of(facts, facts.measured, material ? material() : null, packLight);
                    assertSame(before, now, name(s, k, specular, packLight, material));
                    if (now.light != null) lights++;
                    if (now.emissive) emissives++;
                }
            }
        }
        // the looks do give lights of every kind
        assertTrue(lights > 60 && emissives > 20, lights + " lights, " + emissives + " emissive");
    }

    @Test
    void aMeasureKeptThroughOtherSettingsGivesTheLightOfACaptureNow() {
        Glow glow = new Glow(), fresh = new Glow();
        GlowArea faces = new GlowArea(), freshFaces = new GlowArea();
        int reused = 0, refused = 0;
        for (int then = 0; then < SETTINGS.length; then++) {
            for (int k = 0; k < LOOKS; k++) {
                for (int specularThen = 0; specularThen < 2; specularThen++) {
                    settings(SETTINGS[then]);
                    capture(look(k), measures(specularThen == 0), glow, faces);
                    LookFacts facts = LookFacts.of(glow, faces, measures(specularThen == 0), null, null);
                    for (int s = 0; s < SETTINGS.length; s++) {
                        settings(SETTINGS[s]);
                        for (int variant = 0; variant < 8; variant++) {
                            boolean specular = (variant & 1) == 0, packLight = (variant & 2) != 0, material = (variant & 4) != 0;
                            int measures = measures(specular);
                            // a measure that lacks what a capture reads now is not used: the look is captured again
                            if (!facts.covers(measures)) {
                                refused++;
                                continue;
                            }
                            capture(look(k), measures, fresh, freshFaces);
                            Before before = Before.analyse(fresh, freshFaces, material ? material() : null, packLight);
                            LookLight now = LookLight.of(facts, measures, material ? material() : null, packLight);
                            assertSame(before, now, "measured with settings " + then + ", " + name(s, k, specular, packLight, material));
                            reused++;
                        }
                    }
                }
            }
        }
        assertTrue(reused > 1000 && refused > 500, reused + " reused, " + refused + " refused");
    }

    @Test
    void whatAMeasureLacksIsKnown() {
        LookFacts plain = new LookFacts(0, -1, 1f, 0f, 0f, 0f, -1, 0f, -1, null, null);
        LookFacts emission = new LookFacts(LookFacts.EMISSION, -1, 1f, 0f, 0f, 0f, -1, 0f, -1, null, null);
        LookFacts all = new LookFacts(LookFacts.EMISSION | LookFacts.AREA, -1, 1f, 0f, 0f, 0f, -1, 0f, -1, null, null);
        assertTrue(plain.covers(0));
        assertFalse(plain.covers(LookFacts.EMISSION));
        assertTrue(emission.covers(0) && emission.covers(LookFacts.EMISSION));
        assertFalse(emission.covers(LookFacts.EMISSION | LookFacts.AREA));
        assertTrue(all.covers(0) && all.covers(LookFacts.EMISSION) && all.covers(LookFacts.EMISSION | LookFacts.AREA));
        // emission read from the blank texture the loader hands out does not stand for emission read from a real atlas
        assertFalse(all.covers(LookFacts.EMISSION | LookFacts.AREA | LookFacts.SPECULAR));
        LookFacts real = new LookFacts(7, -1, 1f, 0f, 0f, 0f, -1, 0f, -1, null, null);
        assertTrue(real.covers(7) && real.covers(LookFacts.EMISSION | LookFacts.AREA) && real.covers(0));
    }

    @Test
    void twoCapturesOfALookCompareByWhatShows() {
        String[] ab = { "mod:a", "mod:b" }, ba = { "mod:b", "mod:a" };
        LookFacts first = new LookFacts(7, 0x80ff80, 3.125f, 0.2f, 0.625f, 0.5f, 0x20ff, 0.046229083f, 0x2cffff, ab, new int[] { 1, 2 });
        // the parts of a tile entity in another order, a sum that ends on another digit
        LookFacts again = new LookFacts(7, 0x80ff80, 3.125f, 0.2f, 0.625f, 0.5f, 0x20ff, 0.046229087f, 0x2cffff, ba, new int[] { 2, 1 });
        assertTrue(first.near(again) && again.near(first));
        assertFalse(first.equals(again));
        // another frame of an animated texture, another material
        assertFalse(first.near(new LookFacts(7, 0x80ff80, 3.125f, 0.2f, 0.625f, 0.54f, 0x20ff, 0.046229083f, 0x2cffff, ab, new int[] { 1, 2 })));
        assertFalse(first.near(new LookFacts(7, 0xff80ff, 3.125f, 0.2f, 0.625f, 0.5f, 0x20ff, 0.046229083f, 0x2cffff, ab, new int[] { 1, 2 })));
        assertFalse(first.near(new LookFacts(7, 0x80ff80, 3.125f, 0.2f, 0.625f, 0.5f, 0x20ff, 0.046229083f, 0x2cffff, ab, new int[] { 1, 3 })));
        assertFalse(first.near(new LookFacts(7, 0x80ff80, 3f, 0.2f, 0.625f, 0.5f, 0x20ff, 0f, -1, null, null)));
    }

    @Test
    void aMeasureReadFromAFileGivesTheSameLight(@TempDir Path dir) throws Exception {
        Glow glow = new Glow();
        GlowArea faces = new GlowArea();
        settings(true, true, 0.25f, 0);
        int full = LookFacts.EMISSION | LookFacts.AREA | LookFacts.SPECULAR;
        LookCache cache = new LookCache(1000, 1 << 24);
        cache.put(1, LookCacheTest.section(5, 3, 1));
        for (int k = 0; k < LOOKS; k++) {
            capture(look(k), full, glow, faces);
            cache.putLook(7, 100 + k, LookCacheTest.model(k));
            cache.putFacts(7, 100 + k, LookFacts.of(glow, faces, full, k == 1 ? new String[] { "minecraft:glowstone" } : null,
                k == 1 ? new int[] { 3 } : null), 1);
        }
        Path file = dir.resolve("DIM0.phc");
        CacheFile.write(file, 42L, cache.snapshot(1));
        LookCache again = new LookCache(1000, 1 << 24);
        again.merge(CacheFile.read(file, 42L).snapshot, 9);
        for (int s = 0; s < SETTINGS.length; s++) {
            settings(SETTINGS[s]);
            for (int k = 0; k < LOOKS; k++) {
                LookFacts read = again.facts(7, 100 + k, 9);
                assertEquals(cache.facts(7, 100 + k, 1), read);
                assertEquals(k == 1 ? 1 : 0, read.materials.length);
                capture(look(k), measures(true), glow, faces);
                assertSame(Before.analyse(glow, faces, null, false), LookLight.of(read, measures(true), null, false), "settings " + s + ", look " + k);
            }
        }
        assertEquals("minecraft:glowstone", again.facts(7, 101, 9).materials[0]);
        assertEquals(3, again.facts(7, 101, 9).materialMetas[0]);
    }
}
