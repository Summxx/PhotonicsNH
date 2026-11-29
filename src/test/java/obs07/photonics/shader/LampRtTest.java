package obs07.photonics.shader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

// The two passes drawn when the graphics card traces the lamp shadows, on the official lighting pass.
class LampRtTest {

    private static String official(Path gameDir) throws Exception {
        return Literals.normalize(ShaderTextTest.official(gameDir).shader("basic/lighting.fsh"));
    }

    @Test
    void thePassWithoutLampsWritesPlaceAndFace(@TempDir Path gameDir) throws Exception {
        String lighting = official(gameDir);
        assertTrue(LampRt.places(lighting));
        String out = LampRt.place(HalfRes.apply(LampBlend.steady(lighting, true, 2), true));
        assertEquals(1, LampBlendTextTest.count(out, "layout(location = 2) out vec4 ph_rt_place;"));
        assertEquals(1, LampBlendTextTest.count(out, "layout(location = 3) out vec4 ph_rt_face;"));
        // nothing is left unwritten where there is no surface, and the trace starts where the software ray does
        int main = out.indexOf("void main()");
        assertTrue(out.indexOf("ph_rt_place = vec4(0.0f);", main) < out.indexOf("is_in_world()", main));
        int stored = out.indexOf("normal_frag_out = vec4(block_normal,", main);
        assertTrue(stored > 0 && out.indexOf("ph_rt_place = vec4(rt_pos, ray_normal_scale);", stored) > stored);
        assertTrue(out.indexOf("is_bad_angle(world_pos, block_normal)", main) < stored);
        assertTrue(out.contains("ph_rt_face = vec4(block_normal, 1.0f);"));
        // the lamp statements of Photonics stay as they are: this pass never runs them
        assertTrue(out.contains("trace_ray(ray, true);") && out.contains("frag.direct_soft.w++"));
    }

    @Test
    void theLampPassReadsTheMaskInsteadOfTracing(@TempDir Path gameDir) throws Exception {
        String lighting = official(gameDir);
        // the trace is made for the blend of the mod: without it there is no ph_aim to share
        assertFalse(LampRt.reads(lighting));
        assertSame(lighting, LampRt.lamps(lighting, 12, 16));
        String blended = HalfRes.apply(LampBlend.steady(LampBlend.fade(LampBlend.apply(lighting, 3, 16, true, 0, true, true, 1f, 0f), true), true, 2), true);
        assertTrue(LampRt.reads(blended));
        String out = LampRt.lamps(blended, 12, 16);
        assertTrue(out.startsWith("#version") && out.indexOf("uniform usampler2D ph_rt_mask;") < out.indexOf("uniform ivec2 ph_half_offset;"));
        // the mask is read at the pixel of the pass, not at the screen pixel it stands for
        assertTrue(out.contains("texelFetch(ph_rt_mask, ivec2(gl_FragCoord.xy), 0)"));
        // no ray is left in the lamp light, the attenuation of the pack and the fade are
        int sample = out.indexOf("vec3 ph_sample_direct_lighting(");
        String body = out.substring(sample, out.indexOf("\n}", sample));
        assertFalse(body.contains("trace_ray") || body.contains("ray_target") || body.contains("result_tint_color"));
        assertTrue(body.contains("ph_compute_attenuation(") || body.contains("modify_attenuation("));
        assertTrue(body.contains("if (light.index >= 0) {") && body.contains("if (floor(light.position) == floor(position)) return light.color;"));
        assertEquals(1, LampBlendTextTest.count(out, "void ph_process_direct("));
        // the same point of the disk as the trace, the weight of the corners, the turns of the lamps past the fixed ones
        assertTrue(out.contains("ph_aim(light.position, light.blockId, ph_lamp, frameCounter & 1023);"));
        assertTrue(out.contains("float ph_scale = ph_rank < 12 ? 1.0f : float(ph_turns);"));
        assertTrue(out.contains("ph_scale *= ph_w;"));
        assertTrue(out.contains("float(min(ph_rounds, max(16, 2 * ph_turns)))"));
        assertTrue(out.contains("light_count = min(light_count, " + LampRt.LAMPS + ");"));
        // a pixel that starts takes the whole sum at once; what the pack adds up is the mean alone
        assertTrue(out.contains("ph_mean = ph_sum;\n        ph_rounds = 1;"));
        assertTrue(out.contains("frag.direct = vec4(0.0f);\n    frag.direct_soft = vec4(ph_mean, float(ph_rounds) / 128.0f);"));
        // the history of the mod still feeds it, the lamp cache does not
        assertTrue(out.contains("Frag frag = ph_history(center);"));
        assertFalse(out.contains("ph_lamp_cache"));
        // without the smooth grid there is no weight to apply
        String plain = LampRt.lamps(LampBlend.apply(lighting, 3, 16), 4, 8);
        assertFalse(plain.contains("ph_w"));
        assertTrue(plain.contains("ph_rank < 4 ?") && plain.contains("max(8, 2 * ph_turns)"));
    }

    @Test
    void leavesOtherSourcesAlone() {
        String other = "#version 430\nvoid main() {}\n";
        assertSame(other, LampRt.place(other));
        assertSame(other, LampRt.lamps(other, 12, 16));
        assertFalse(LampRt.places(other) || LampRt.reads(other));
    }
}
