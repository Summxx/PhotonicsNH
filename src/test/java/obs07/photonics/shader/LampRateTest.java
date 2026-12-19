package obs07.photonics.shader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

// The lamps and indirect rays of a pixel traced one frame out of rate, on a stand-in and on the official pass.
class LampRateTest {

    static final String INDIRECT = "void sample_indirect() {\n"
        + "    uint w = imageAtomicAdd(gi_w, write, uint(1));\n"
        + "    if (w == 0) {\n        copy();\n    } else if (w < 2048) {\n        add(trace());\n"
        + "    } else {\n        imageAtomicAdd(gi_w, write, uint(-1));\n    }\n}\n";
    static final String MAIN = "void main() {\n    bool onEdge = false;\n    if (!onEdge) sample_indirect();\n    sample_direct();\n}\n";

    static String blended() {
        return LampBlend.apply(LampBlendTextTest.SOURCE, 3, 16);
    }

    @Test
    void offOrUnknownLeavesThePassAlone() {
        String blended = INDIRECT + blended() + MAIN;
        assertSame(blended, LampRate.apply(blended, 1));
        assertSame(blended, LampRate.apply(blended, 0));
        // without the lamp blend there is no round to slow down, only the indirect rays
        String plain = INDIRECT + LampBlendTextTest.SOURCE + MAIN;
        assertFalse(LampRate.applies(plain));
        String indirectOnly = LampRate.apply(plain, 2);
        assertTrue(LampRate.slowsIndirect(indirectOnly) && !indirectOnly.contains("ph_due()) for"));
        String neither = LampBlendTextTest.SOURCE + MAIN.replace("sample_indirect", "other");
        assertSame(neither, LampRate.apply(neither, 2));
    }

    @Test
    void theLampsOfASettledPixelWaitForItsTurn() {
        String out = LampRate.apply(INDIRECT + blended() + MAIN, 3);
        assertTrue(out.indexOf("bool ph_due() {") < out.indexOf("void ph_process_direct("));
        assertTrue(out.contains("return (h + uint(frameCounter)) % 3u == 0u;"));
        assertTrue(out.contains("uvec2 t = uvec2(gl_FragCoord.xy) >> 3u;"));
        // only the loop of a round under way waits: a history that starts traces its first lamps at once
        assertEquals(1, LampBlendTextTest.count(out, "ph_due()) for"));
        assertTrue(out.contains("if (ph_rounds < " + LampRate.YOUNG + " || ph_due()) for (int i = 0, ph_rays = 0; i < 27 && ph_rays < 3"));
        assertTrue(out.contains("for (int i = 0, ph_rays = 0; i < ph_first && ph_rays < 16; i++)"));
        assertFalse(out.contains("ph_due()) for (int i = 0, ph_rays = 0; i < ph_first"));
    }

    @Test
    void indirectRaysOffTheirTurnOnlyFeedAYoungCell() {
        String out = LampRate.apply(INDIRECT + blended() + MAIN, 2);
        assertTrue(LampRate.slowsIndirect(out));
        assertTrue(out.contains("if (!onEdge) { if (ph_due()) sample_indirect(); else ph_touch_indirect(); }"));
        // the copy keeps the carry of the first pixel and the take back of the count, with a lower cap
        int touch = out.indexOf("void ph_touch_indirect() {");
        assertTrue(touch > out.indexOf("void sample_indirect() {"));
        String copy = out.substring(touch);
        assertTrue(copy.contains("} else if (w < 2048 && ph_fresh()) {"));
        assertTrue(out.indexOf("bool ph_fresh() {") < touch);
        assertTrue(out.contains("return imageLoad(gi_w, read).x < " + LampRate.FRESH + "u;"));
        assertTrue(copy.contains("copy();") && copy.contains("imageAtomicAdd(gi_w, write, uint(-1));"));
        assertEquals(2, LampBlendTextTest.count(out, "} else if (w < 2048"));
        // the pass of the indirect rays alone: no lamp loop, the turn function goes before main
        String alone = LampRate.apply(INDIRECT + MAIN, 2, false, true);
        assertTrue(LampRate.slowsIndirect(alone) && alone.indexOf("bool ph_due() {") < alone.indexOf("void main() {"));
        assertSame(INDIRECT + MAIN, LampRate.apply(INDIRECT + MAIN, 2, true, false));
        // no indirect rays: the lamps alone
        String lampsOnly = LampRate.apply(blended(), 2);
        assertTrue(lampsOnly.contains("ph_due()) for") && !LampRate.slowsIndirect(lampsOnly));
    }

    @Test
    void findsTheStatementsInTheOfficialPass(@TempDir Path gameDir) throws Exception {
        OfficialJar jar = ShaderTextTest.official(gameDir);
        String lighting = jar.shader("basic/lighting.fsh").replace("#include \"/photonics/common/ph_lighting_common.glsl\"",
            jar.shader("common/ph_lighting_common.glsl"));
        lighting = Literals.normalize(lighting);
        String blended = HalfRes.apply(LampBlend.steady(LampBlend.fade(LampBlend.apply(lighting, 3, 16, true, 0, true, true, 1f, 0.25f), true), true, 2), true);
        assertTrue(LampRate.applies(blended));
        String out = LampRate.apply(blended, 2);
        assertTrue(LampRate.slowsIndirect(out));
        assertEquals(1, LampBlendTextTest.count(out, "ph_due()) for"));
        assertEquals(1, LampBlendTextTest.count(out, "void ph_touch_indirect() {"));
        // the pass at a smaller size: the turn goes by pixels of the pass, the rest reads the screen pixel
        assertTrue(out.contains("uvec2(gl_FragCoord.xy) >> 3u"));
        assertTrue(out.contains("vec4 ph_screen = vec4("));
    }
}
