package obs07.photonics.shader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

// The statements the lamp blend replaces in the lighting pass, on a stand-in and on the official file.
class LampBlendTextTest {

    static final String SOURCE = "vec3 ph_sample_direct_lighting(vec3 position, vec3 normal, vec3 mapped_normal, Light light) {\n"
        + "    light.color = modify_attenuation(light, to_light, ray.origin, light.position, normal, mapped_normal);\n"
        + "    return light.color;\n}\n"
        + "void ph_process_direct(inout Frag frag, int light_offset, int light_count, int soft_light_count) {\n"
        + "    for (; frag.direct.w < light_count - soft_light_count; frag.direct.w++) { if (a) { b(); } }\n"
        + "}\n"
        + "void sample_direct() {\n"
        + "    if (frag == NULL4 || rand_next_float() > 0.995f) {\n        frag.direct = vec4(0.0f);\n    }\n"
        + "    ph_process_direct(frag, light_offset, light_count, soft_light_count);\n}\n";

    static int count(String text, String part) {
        int n = 0;
        for (int at = text.indexOf(part); at >= 0; at = text.indexOf(part, at + 1)) n++;
        return n;
    }

    @Test
    void replacesTheLoopOverTheLampsAndTheRandomRestart() {
        String out = LampBlend.apply(SOURCE, 3, 16);
        assertTrue(LampBlend.applies(SOURCE));
        // the function is replaced whole, nested braces included, and what follows it is kept
        assertEquals(1, count(out, "void ph_process_direct("));
        assertFalse(out.contains("frag.direct.w++"));
        assertTrue(out.contains("void ph_aim(inout vec3 position, int code, int lamp, int turn)"));
        // the row of a light is only read when rows are made
        assertFalse(out.contains("ph_row"));
        assertTrue(LampBlend.apply(SOURCE, 3, 16, true).contains("centre[(ph_row & 3) - 1] +="));
        assertTrue(out.indexOf("void ph_aim(") < out.indexOf("void ph_process_direct("));
        assertTrue(out.contains("void sample_direct() {\n    if (frag == NULL4) {"));
        assertTrue(out.contains("ph_process_direct(frag, light_offset, light_count, soft_light_count);\n}\n"));
        // the settings: rays per frame, rounds averaged
        assertTrue(out.contains("i < 27 && ph_rays < 3 && ph_place < light_count; i++"));
        assertTrue(out.contains("float(min(ph_rounds - 1, 16))"));
        assertTrue(LampBlend.apply(SOURCE, 40, 500).contains("ph_rays < 16 && ph_place < light_count"));
        assertTrue(LampBlend.apply(SOURCE, 40, 500).contains("float(min(ph_rounds - 1, 32))"));
        // a lamp behind the surface is passed over without a ray; a row reaches further than a single lamp
        assertEquals(2, count(out, "if (dot(light.position - ray.origin, block_normal) < -0.5f) continue;"));
        assertEquals(2, count(LampBlend.apply(SOURCE, 3, 16, true), "block_normal) < -0.5f - ((light.blockId >> 16 & 3) != 0 ?"));
        // the points of a disk follow the rounds of the pixel, which keep turning once the average is full
        assertTrue(out.contains("ph_aim(light.position, light.blockId, ph_lamp, ph_rounds);"));
        assertTrue(out.contains("ph_rounds = ph_rounds >= 64 ? 33 : ph_rounds + 1;"));
        // what the pack adds up must stay the average: direct takes away what direct_soft carries on top of it
        assertTrue(out.contains("frag.direct = vec4(-ph_part * ph_share, float(ph_place));"));
        assertTrue(out.contains("frag.direct_soft = vec4(ph_mean + ph_part * ph_share, float(ph_rounds) / 128.0f);"));
    }

    @Test
    void leavesThePassAloneWhenOffOrNotRecognised() {
        assertSame(SOURCE, LampBlend.apply(SOURCE, 0, 16));
        assertSame(SOURCE, LampBlend.fade(SOURCE, false));
        String other = "void main() {}";
        assertSame(other, LampBlend.apply(other, 3, 16));
        assertSame(other, LampBlend.fade(other, true));
        assertFalse(LampBlend.applies(other) || LampBlend.fades(other));
        // one of the two statements missing: nothing is changed, a pass with half of it would be wrong
        String noRestart = SOURCE.replace(" || rand_next_float() > 0.995f", "");
        assertSame(noRestart, LampBlend.apply(noRestart, 3, 16));
        String open = SOURCE.substring(0, SOURCE.indexOf("frag.direct.w++"));
        assertSame(open, LampBlend.apply(open + "", 3, 16).equals(open) ? open : null);
    }

    @Test
    void fadeComesRightAfterTheAttenuation() {
        String out = LampBlend.fade(SOURCE, true);
        assertTrue(LampBlend.fades(SOURCE));
        int attenuation = out.indexOf("mapped_normal);"), added = out.indexOf("if (light.index >= 0) {");
        assertEquals(attenuation + "mapped_normal);".length() + 1, added);
        assertTrue(out.contains("light.block_radius * light.block_radius * ph_k"));
        assertTrue(out.indexOf("return light.color;") > added);
        // an attenuation statement elsewhere, before the function, is not the one
        String before = "void other() { light.color = f(light, to_light, x); }\n" + SOURCE;
        assertEquals(before.indexOf("void other()"), LampBlend.fade(before, true).indexOf("void other() { light.color = f(light, to_light, x); }\n"));
    }

    @Test
    void historyIsKeptByTheSurface(@TempDir Path gameDir) throws Exception {
        OfficialJar jar = ShaderTextTest.official(gameDir);
        String lighting = Literals.normalize(jar.shader("basic/lighting.fsh"));
        assertTrue(LampBlend.steadies(lighting));
        String out = LampBlend.steady(lighting, true, 2);
        // the normal the pass stores and compares is the one of the surface, not of its texture
        assertTrue(out.contains("normal_frag_out = vec4(block_normal, 1.0f);"));
        assertFalse(out.contains("dot(n, normal) < 0.99f"));
        assertTrue(out.contains("dot(n, block_normal) < 0.9f"));
        // the place a frame ago: on the plane of the surface, within a pixel and a half of the pass
        assertFalse(out.contains("dot(d, d) >= 0.1f"));
        assertTrue(out.contains("abs(dot(d, block_normal)) > 0.06f + 0.5f * ph_pixel()"));
        assertTrue(out.contains("return ph_far * 2.0f * 2.0f * gbufferProjectionInverse[1][1] / viewHeight"));
        assertTrue(out.indexOf("float ph_pixel() {") < out.indexOf("Frag ph_get(vec2 uv)"));
        assertEquals(1, count(out, "float ph_pixel() {"));
        assertSame(lighting, LampBlend.steady(lighting, false, 1));
        String other = "void main() {}";
        assertSame(other, LampBlend.steady(other, true, 1));
    }

    @Test
    void theSmallerPassReadsTheScreenPixelItStandsFor(@TempDir Path gameDir) throws Exception {
        OfficialJar jar = ShaderTextTest.official(gameDir);
        String lighting = Literals.normalize(jar.shader("basic/lighting.fsh"));
        String header = Literals.normalize(jar.shader("common/header.glsl"));
        assertTrue(HalfRes.applies(lighting));
        String out = HalfRes.apply(lighting, true);
        assertSame(lighting, HalfRes.apply(lighting, false));
        // the screen position is declared right after the version line, and nothing else reads gl_FragCoord
        assertTrue(out.startsWith("#version 430\nuniform ivec2 ph_half_offset;\nuniform ivec2 ph_half_previous;\nuniform ivec2 ph_full_size;\nvec4 ph_screen = "));
        assertEquals(2, count(out, "gl_FragCoord"));
        // the place of a pixel a frame ago is looked up in the smaller targets
        assertTrue(out.contains("center = (center - 0.5f - vec2(ph_half_previous)) * 0.5f;"));
        assertFalse(out.contains("center -= 0.5f;"));
        // what the pass includes reads the screen through gl_FragCoord too
        assertTrue(header.contains("gl_FragCoord"));
        String whole = "#version 430\n" + header + "void sample_direct() {\n    center -= 0.5f;\n}\n";
        assertEquals(2, count(HalfRes.apply(whole, true), "gl_FragCoord"));
        assertSame(header, HalfRes.apply(header, true));
    }

    @Test
    void theSpreadPassIsOurs() {
        String half = Upsample.source(2, 2f), full = Upsample.source(1, 1.5f), plain = Upsample.source(1, 0f);
        assertTrue(half.startsWith("#version 430\n"));
        // at half size a screen pixel sits between the pixels of the pass, shifted by the pixel they stand for
        assertTrue(half.contains("vec2 at = (vec2(pixel) - vec2(ph_half_offset)) * 0.5f;"));
        assertTrue(full.contains("vec2 at = vec2(pixel);"));
        assertTrue(half.contains("for (int y = -1; y <= 2; y++)") && half.contains("/ 2.000f"));
        assertTrue(Upsample.source(2, 2.5f).contains("for (int y = -2; y <= 3; y++)"));
        assertTrue(Upsample.source(2, 0.2f).contains("/ 1.000f"));
        assertTrue(plain.contains("for (int y = 0; y <= 1; y++)"));
        // the pack adds direct to direct_soft / max(alpha, 1): the light is in one, nothing in the other
        assertTrue(half.contains("direct_frag_out = vec4(0.0f);"));
        assertTrue(half.contains("direct_soft_frag_out = vec4(max(light, vec3(0.0f)), 1.0f);"));
        // nothing of the reference shaders is in it: no include, no function of theirs
        assertFalse(half.contains("#include") || half.contains("trace_ray") || half.contains("load_light"));
    }

    @Test
    void findsTheStatementsInTheOfficialShaders(@TempDir Path gameDir) throws Exception {
        OfficialJar jar = ShaderTextTest.official(gameDir);
        String lighting = Literals.normalize(jar.shader("basic/lighting.fsh"));
        assertTrue(LampBlend.applies(lighting) && LampBlend.fades(lighting));
        String out = LampBlend.fade(LampBlend.apply(lighting, 3, 16), true);
        assertEquals(1, count(out, "void ph_process_direct("));
        assertFalse(out.contains("rand_next_float() > 0.995f"));
        assertFalse(out.contains("frag.direct_soft.w++"));
        assertTrue(out.contains("ph_aim(light.position, light.blockId, ph_lamp, ph_rounds);"));
        assertEquals(1, count(out, "if (light.index >= 0) {"));
        // the rest of the pass is untouched
        assertTrue(out.contains("void sample_direct() {") && out.contains("void main() {"));
        assertTrue(out.contains("int soft_light_count = min(3, light_count);"));
        // the restir pass has none of it
        String restir = Literals.normalize(jar.shader("restir/lighting.fsh"));
        assertSame(restir, LampBlend.apply(restir, 3, 16));
    }

    @Test
    void carriesSharesAndKeepsOnlyWhenAsked() {
        String source = SOURCE.replace("    if (frag == NULL4 ||", "    Frag frag = ph_get_mixed(center);\n    if (frag == NULL4 ||");
        assertTrue(LampBlend.carries(source));
        // nothing of it by default
        String plain = LampBlend.apply(source, 3, 16, true, 0, true);
        assertEquals(plain, LampBlend.apply(source, 3, 16, true, 0, true, false, 0f, 0f));
        assertFalse(plain.contains("ph_history") || plain.contains("ph_lamp_cache"));
        assertTrue(plain.contains("Frag frag = ph_get_mixed(center);"));
        // the history of a pixel that moved: read by the mod, the round under way from one pixel only
        String carried = LampBlend.apply(source, 3, 16, true, 0, true, true, 0f, 0f);
        assertTrue(carried.contains("Frag ph_get(vec2 uv);\n\nFrag ph_history(vec2 center) {"));
        assertTrue(carried.contains("    Frag frag = ph_history(center);\n    if (frag == NULL4) {"));
        assertFalse(carried.contains("ph_get_mixed"));
        assertTrue(carried.contains("return Frag(turn, vec4(mean - turn.xyz, rounds / seen));"));
        assertFalse(carried.contains("float lean"));
        // without the statement that reads the history nothing is carried
        assertFalse(LampBlend.apply(SOURCE, 3, 16, true, 0, true, true, 1f, 0f).contains("ph_history"));
        // sharing in the first rounds
        String shared = LampBlend.apply(source, 3, 16, true, 0, true, true, 0.5f, 0f);
        assertTrue(shared.contains("if (held < 8.0f) {\n        float lean = 0.500f * min(1.0f, (8.0f - held) / 7.0f * 2.0f);"));
        // the cache: read when a history starts, fed when a round ends
        String kept = LampBlend.apply(source, 3, 16, true, 0, true, true, 1f, 0.25f);
        assertTrue(kept.contains("layout(rgba32ui) uniform uimage2D ph_lamp_cache;"));
        assertTrue(kept.contains("/ (0.2500f * float(1 << level));"));
        assertTrue(kept.contains("if (ph_recall(light_count, ph_kept, ph_fed)) {\n            ph_mean = ph_kept;\n"
            + "            ph_rounds = 1 + int(min(ph_fed, 7.0f));\n            ph_first = 0;"));
        assertEquals(1, count(kept, "            ph_remember(light_count, ph_mean);\n"));
        assertTrue(kept.indexOf("void ph_remember(") < kept.indexOf("void ph_process_direct("));
    }

    @Test
    void theSpreadPassCountsPixelsByTheirRoundsOnlyWhenAsked() {
        assertEquals(Upsample.source(2, 2f), Upsample.source(2, 2f, 0f));
        assertFalse(Upsample.source(2, 2f).contains("rounds"));
        String young = Upsample.source(2, 2f, 6f);
        assertTrue(young.contains("float wide = 6.000f * (1.0f - (age / seen - 1.0f) / 11.0f);"));
        assertTrue(young.contains("w *= rounds;"));
    }
}
