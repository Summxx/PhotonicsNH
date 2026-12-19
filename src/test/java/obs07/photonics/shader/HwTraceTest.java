package obs07.photonics.shader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

// trace_ray through the TLAS: the wrapper of ph_raytracing.glsl and what is added to a preprocessed program.
class HwTraceTest {

    static final String HEAD = "#version 430 core\n#extension GL_ARB_shader_storage_buffer_object : require\n";
    static final String OFFICIAL = "struct RayJob { vec3 origin; vec3 direction; vec3 result_position; vec3 result_normal;"
        + " vec3 result_color; bool result_hit; };\n"
        + "ivec3 ray_constraint = ivec3(-9999);\n"
        + "void ph_trace_ray_soft(inout RayJob job, bool transparency) {\n    job.result_hit = false;\n}\n"
        + "void trace_ray(inout RayJob job, bool transparency);\n"
        + "void trace_ray(inout RayJob job);\n";

    static String program(String body) {
        return HEAD + "uniform sampler2D colortex0;\nuniform sampler2D depthtex0;\nuniform sampler2DMS colortex9;\n" + OFFICIAL + body;
    }

    static int count(String text, String part) {
        int n = 0;
        for (int i = text.indexOf(part); i >= 0; i = text.indexOf(part, i + 1)) n++;
        return n;
    }

    static final String TRACED = "vec3 voxel_reflection(vec2 uv) {\n"
        + "    RayJob ray = RayJob(vec3(0.0), vec3(0.0, 1.0, 0.0), vec3(0.0), vec3(0.0), vec3(0.0), false);\n"
        + "    trace_ray(ray, true);\n"
        + "    // texture(colortex0, uv) texture(colortex0, uv) texture(colortex0, uv)\n"
        + "    return texture(depthtex0, uv).rgb * texture(depthtex0, uv).r;\n"
        + "}\n"
        + "void main() {\n"
        + "    vec4 c = texture(colortex0, vec2(0.5));\n"
        + "    c.rgb += voxel_reflection(c.xy);\n"
        + "}\n";

    @Test
    void onlyTheTraversalIsWrapped() {
        String core = "int ph_get_index(ivec3 position) { return 0; }\n";
        assertSame(core, HwTrace.wrap("ph_core.glsl", core));
        String wrapped = HwTrace.wrap(HwTrace.FILE, core);
        assertTrue(wrapped.contains(core));
        assertTrue(wrapped.indexOf("#define trace_ray ph_trace_ray_soft") < wrapped.indexOf(core), wrapped);
        assertTrue(wrapped.indexOf("#undef trace_ray") > wrapped.indexOf(core), wrapped);
        assertEquals(2, count(wrapped, "#if defined ANGELICA_RT && defined PH_HW_RT"));
        assertEquals(count(wrapped, "#if"), count(wrapped, "#endif"));
    }

    @Test
    void theOfficialTextIsKeptWhole(@TempDir Path gameDir) throws Exception {
        OfficialJar jar = ShaderTextTest.official(gameDir);
        String served = Includes.resolve(jar, HwTrace.FILE, false);
        String wrapped = HwTrace.wrap(HwTrace.FILE, served);
        assertTrue(wrapped.contains(served));
        assertTrue(served.contains("void trace_ray(inout RayJob job, bool transparency) {"));
    }

    @Test
    void aProgramThatTracesGetsRayQueries() {
        String source = program(TRACED);
        String out = HwTrace.apply(source, HwTrace.WORLD, 0f, 64);
        assertTrue(out.startsWith(HEAD + "#extension GL_EXT_ray_query : require\n#extension GL_ARB_gpu_shader_int64 : require\n"), out);
        assertTrue(out.contains("rayQueryInitializeEXT(query, accelerationStructureEXT(packUint2x32(uvec2(angelica_rtTlas))"
            + " + uint64_t(textureSize(depthtex0, 0).x & 0)), gl_RayFlagsNoneEXT, 0x1u,"), out);
        assertTrue(out.contains("if (++candidates > 64) {"));
        assertEquals(1, count(out, "uniform ivec2 angelica_rtTlas;"));
        assertEquals(1, count(out, "uniform vec3 angelica_rtCamera;"));
        assertFalse(out.contains("angelica_rtRecords"));
        assertFalse(out.contains("buffer_reference"));
        // a second pass changes nothing
        assertSame(out, HwTrace.apply(out, HwTrace.WORLD, 0f, 64));
    }

    @Test
    void uniformsThePackDeclaresAreNotRepeated() {
        String source = program("uniform ivec2 angelica_rtTlas;\nuniform vec3 angelica_rtCamera;\n" + TRACED);
        String out = HwTrace.apply(source, HwTrace.WORLD, 0f, 64);
        assertTrue(out.contains("rayQueryEXT query;"));
        assertEquals(1, count(out, "uniform ivec2 angelica_rtTlas;"));
        assertEquals(1, count(out, "uniform vec3 angelica_rtCamera;"));
    }

    @Test
    void untracedOrConstrainedProgramsStayInTheStructure() {
        String unreached = program("vec3 unused(vec2 uv) {\n    RayJob ray;\n    trace_ray(ray);\n    return texture(depthtex0, uv).rgb;\n}\n"
            + "void main() {\n    vec4 c = texture(colortex0, vec2(0.5));\n}\n");
        String out = HwTrace.apply(unreached, HwTrace.WORLD, 0f, 64);
        assertTrue(out.startsWith(unreached));
        assertTrue(out.endsWith(HwTrace.soft()));
        assertFalse(out.contains("rayQuery"));

        String constrained = program("void main() {\n    RayJob ray;\n    ray_constraint = ivec3(ray.origin);\n    trace_ray(ray);\n"
            + "    vec4 c = texture(colortex0, vec2(0.5));\n}\n");
        assertFalse(HwTrace.apply(constrained, HwTrace.WORLD, 0f, 64).contains("rayQuery"));

        // nothing to anchor the TLAS to: no ray query either
        String blind = HEAD + OFFICIAL + "void main() {\n    RayJob ray;\n    trace_ray(ray, false);\n}\n";
        assertTrue(HwTrace.apply(blind, HwTrace.WORLD, 0f, 64).endsWith(HwTrace.soft()));
    }

    @Test
    void raysPastTheStructureReadTheRecords() {
        String out = HwTrace.apply(program(TRACED), HwTrace.WORLD | HwTrace.ENTITIES, 1024f, 32);
        assertTrue(out.contains("#extension GL_EXT_buffer_reference : require\n"));
        assertEquals(1, count(out, "uniform ivec2 angelica_rtRecords;"));
        assertTrue(out.contains("gl_RayFlagsNoneEXT, 0x5u,"), out);
        assertTrue(out.contains("t_exit / 16.0f + 1024.0000f"), out);
        assertTrue(out.contains("if (++candidates > 32) {"));
        assertTrue(out.indexOf("void ph_hw_far(") < out.indexOf("void trace_ray(inout RayJob job, bool transparency) {"));
        // masks Angelica has no instances for are dropped, the terrain always stays
        assertTrue(HwTrace.apply(program(TRACED), 0x40, 0f, 64).contains("gl_RayFlagsNoneEXT, 0x1u,"));
    }

    @Test
    void theAnchorIsASampledSampler() {
        String source = program("vec3 voxel_reflection(vec2 uv) {\n    RayJob ray;\n    trace_ray(ray, true);\n"
            + "    return texelFetch(depthtex0, ivec2(uv), 0).rgb + texelFetch(depthtex0, ivec2(uv), 0).rgb + texelFetch(depthtex0, ivec2(uv), 0).rgb;\n}\n"
            + "void main() {\n    vec4 c = texture(colortex0, vec2(0.5));\n    c.rgb += voxel_reflection(c.xy);\n}\n");
        assertTrue(HwTrace.apply(source, HwTrace.WORLD, 0f, 64).contains("textureSize(colortex0, 0).x & 0"));
    }

    @Test
    void retriesNeverStartPastTheEnd() {
        String out = HwTrace.apply(program(TRACED), HwTrace.WORLD, 0f, 64);
        assertTrue(out.indexOf("if (t_from >= t_end) {") < out.indexOf("rayQueryInitializeEXT(query"));
    }

    @Test
    void otherSourcesAreLeftAlone() {
        String plain = HEAD + "uniform sampler2D colortex0;\nvoid main() {\n    vec4 c = texture(colortex0, vec2(0.5));\n}\n";
        assertSame(plain, HwTrace.apply(plain, HwTrace.WORLD, 0f, 64));
        assertSame(null, HwTrace.apply(null, HwTrace.WORLD, 0f, 64));
    }

    @Test
    void functionsAndWhatMainReaches() {
        String text = RequiredUniforms.stripComments("struct S { int a; };\nlayout(std430) buffer B { int b[]; };\n"
            + "int f(int x) { if (x > 0) { return g(x); } return 0; }\nint f(float x) { return h(); }\nint g(int x) { return x; }\n"
            + "int h() { return 1; }\nint lone() { return 2; }\nvoid main() { /* lone() */ f(1); }\n");
        Map<String, List<int[]>> functions = HwTrace.functions(text);
        assertEquals(new java.util.HashSet<>(java.util.Arrays.asList("f", "g", "h", "lone", "main")), functions.keySet());
        assertEquals(2, functions.get("f").size());
        Set<String> reached = HwTrace.reached(text, functions);
        assertTrue(reached.containsAll(java.util.Arrays.asList("main", "f", "g", "h")));
        assertFalse(reached.contains("lone"));
    }
}
