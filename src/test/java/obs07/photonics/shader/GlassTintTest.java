package obs07.photonics.shader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GlassTintTest {

    // the tint of trace_ray as ph_raytracing.glsl 0.3.4 writes it
    static final String TRACE = "int RAY_ITERATION_COUNT = 100;\n"
        + "vec3 result_tint_color = vec3(1f);\n"
        + "void trace_ray(inout RayJob job, bool transparency) {\n"
        + "    result_tint_color = vec3(1f);\n"
        + "                        vec4 color = ph_unpack_color(-entries.z);\n"
        + "                        if (previous_tint != color.rgb) {\n"
        + "                            #if defined PH_USE_CUSTOM_ALPHA\n"
        + "                            result_tint_color*= PH_ALPHA_FUNC(color);\n"
        + "                            #else\n"
        + "                            result_tint_color*= mix(\n"
        + "                                color.rgb,\n"
        + "                                vec3(step(color.a, 0.5)),\n"
        + "                                abs((color.a * 2f) - 1f)\n"
        + "                            );\n"
        + "                            #endif\n"
        + "                            previous_tint = color.rgb;\n"
        + "                        }\n"
        + "}\n";

    @Test
    void bothTintsOfTheTraceAreFloored() {
        String out = GlassTint.patch(TRACE);
        assertTrue(out.contains("result_tint_color*= ph_glass_floor(PH_ALPHA_FUNC(color), color.a);"), out);
        assertTrue(out.contains("result_tint_color*= ph_glass_floor(mix(\n"), out);
        assertTrue(out.contains("abs((color.a * 2f) - 1f)\n                            ), color.a);"), out);
        // defined once, before the trace, and the reset of the tint is left alone
        assertEquals(1, out.split("vec3 ph_glass_floor\\(", -1).length - 1);
        assertTrue(out.indexOf("vec3 ph_glass_floor(") < out.indexOf("void trace_ray("));
        assertTrue(out.contains("    result_tint_color = vec3(1f);\n"));
        assertTrue(out.startsWith("int RAY_ITERATION_COUNT = 100;\nvec3 result_tint_color = vec3(1f);\n"));
        // once is enough
        assertSame(out, GlassTint.patch(out));
        assertTrue(out.contains("float least = 0.500 * (1.0 - clamp(alpha, 0.0, 1.0));"), out);
    }

    @Test
    void anUnknownShapeIsLeftAlone() {
        String noTrace = TRACE.replace("void trace_ray(", "void other(");
        assertSame(noTrace, GlassTint.patch(noTrace));
        String noTint = "void trace_ray(inout RayJob job, bool transparency) {\n    job.result_hit = true;\n}\n";
        assertSame(noTint, GlassTint.patch(noTint));
        String open = "void trace_ray(inout RayJob job, bool transparency) {\n    result_tint_color*= mix(color.rgb, vec3(1.0)\n}\n";
        assertSame(open, GlassTint.patch(open));
    }

    @Test
    void theOfficialTraceIsPatched(@TempDir Path gameDir) throws Exception {
        OfficialJar jar = ShaderTextTest.official(gameDir);
        String raw = jar.shader(GlassTint.FILE);
        String out = GlassTint.patch(raw);
        assertEquals(2, out.split("ph_glass_floor\\(", -1).length - 2);
        boolean was = Tuning.glassFloor;
        try {
            Tuning.glassFloor = true;
            String served = Includes.resolve(jar, GlassTint.FILE, false);
            assertTrue(served.contains("vec3 ph_glass_floor(vec3 tint, float alpha);"), "forward declaration");
            assertTrue(served.contains("ph_glass_floor(PH_ALPHA_FUNC(color), color.a)"));
            Tuning.glassFloor = false;
            assertTrue(!Includes.resolve(jar, GlassTint.FILE, false).contains("ph_glass_floor"));
        } finally {
            Tuning.glassFloor = was;
        }
    }
}
