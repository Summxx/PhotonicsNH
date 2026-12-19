package obs07.photonics.shader;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// Experimental, off by default: trace_ray through Angelica's TLAS (SDL GPU), the voxel traversal stays the fallback.
// An unused function with a ray query breaks Angelica's transformer, so it is only added when main reaches it.
public final class HwTrace {

    public static final String FILE = "ph_raytracing.glsl";
    public static final String DEFINE = "PH_HW_RT";
    // instance masks of the TLAS: terrain, entities and block entities, tinted glass
    public static final int WORLD = 0x01, ENTITIES = 0x04, TINTED = 0x08;

    // what the mod asked Angelica for, read when a program is preprocessed
    private static volatile int mask = WORLD;
    private static volatile float far;
    private static volatile int candidates = 64;
    // blocks a ray may go per step the Photonics traversal would take (RAY_ITERATION_COUNT), 0 for no limit
    private static volatile float reach;
    // rays the Photonics traversal would give fewer steps (RAY_ITERATION_COUNT) stay on it: short rays are cheap there
    private static volatile int minSteps;

    public static void minSteps(int steps) {
        minSteps = Math.max(0, steps);
    }

    public static void reach(float blocksPerStep) {
        reach = Math.max(0f, blocksPerStep);
    }

    private static final String SOFT = "ph_trace_ray_soft";
    private static final String ON = "#if defined ANGELICA_RT && defined " + DEFINE + "\n";

    private static final String BEFORE = "\n" + ON + "#define trace_ray " + SOFT + "\n#endif\n";

    private static final String AFTER = "\n" + ON
        + "#undef trace_ray\n"
        + "#ifndef PH_HW_RAYTRACING\n"
        + "#define PH_HW_RAYTRACING\n"
        + "\n"
        + "void trace_ray(inout RayJob job, bool transparency);\n"
        + "void trace_ray(inout RayJob job);\n"
        + "\n"
        + "vec4 ph_hw_tints[4];\n"
        + "int ph_hw_tint_count = 0;\n"
        + "\n"
        + "// colour of the voxel at v (voxels of rt space), 0 when empty; cell: entry of its block, 0 when none\n"
        + "int ph_hw_voxel(vec3 v, out int cell) {\n"
        + "    cell = 0;\n"
        + "    if (!ph_is_inside(v)) return 0;\n"
        + "    ivec3 w = ivec3(v);\n"
        + "    int entry = root_array[ph_get_world_index((w >> 8) & 31)];\n"
        + "    if (entry >= 0) return 0;\n"
        + "    entry = cb_array[-entry + ph_get_index((w >> 4) & 15)];\n"
        + "    if (entry >= 0) return 0;\n"
        + "    cell = -entry;\n"
        + "    entry = cb_array[(cell & 0x1fff) * (ph_byte_size / 4) + 2 + ph_get_index(w & 15)];\n"
        + "    // a block whose model is not built yet stops the rays that ask for it, black\n"
        + "    if (breakOnEmpty && entry == 519536640) return int(0x80000000u);\n"
        + "    return max(-entry, 0);\n"
        + "}\n"
        + "\n"
        + "bool ph_hw_tinting(bool transparency) {\n"
        + "#ifdef PH_USE_TRANSPARENCY\n"
        + "    return transparency;\n"
        + "#else\n"
        + "    return false;\n"
        + "#endif\n"
        + "}\n"
        + "\n"
        + "// any voxel stops a ray, only an opaque one when the ray goes through tinted ones\n"
        + "bool ph_hw_stops(int voxel, bool tinting) {\n"
        + "    return voxel != 0 && (!tinting || (voxel & 0x7f000000) == 0);\n"
        + "}\n"
        + "\n"
        + "// a tinted voxel the ray enters at t, tinting as trace_ray does\n"
        + "void ph_hw_tint(int voxel, vec3 v, float t) {\n"
        + "    vec4 color = ph_unpack_color(voxel);\n"
        + "#ifndef PH_VOXEL_COLOR_MODIFIER_DISABLED\n"
        + "    voxel_color_modifier(color, v, ivec3(v) >> 4);\n"
        + "#endif\n"
        + "#if defined PH_USE_CUSTOM_ALPHA\n"
        + "    vec3 tint = PH_ALPHA_FUNC(color);\n"
        + "#else\n"
        + "    vec3 tint = mix(color.rgb, vec3(step(color.a, 0.5f)), abs((color.a * 2.0f) - 1.0f));\n"
        + "#endif\n"
        + "    for (int i = 0; i < ph_hw_tint_count; i++) {\n"
        + "        // the same face met twice\n"
        + "        if (abs(ph_hw_tints[i].w - t) < 0.01f && ph_hw_tints[i].rgb == tint) return;\n"
        + "    }\n"
        + "    if (ph_hw_tint_count < 4) {\n"
        + "        ph_hw_tints[ph_hw_tint_count++] = vec4(tint, t);\n"
        + "    } else {\n"
        + "        ph_hw_tints[3] = vec4(ph_hw_tints[3].rgb * tint, min(ph_hw_tints[3].w, t));\n"
        + "    }\n"
        + "}\n"
        + "\n"
        + "// product of the tints met before t\n"
        + "vec3 ph_hw_tint_before(float t) {\n"
        + "    vec3 tint = vec3(1.0f);\n"
        + "    for (int i = 0; i < ph_hw_tint_count; i++) {\n"
        + "        if (ph_hw_tints[i].w < t) tint *= ph_hw_tints[i].rgb;\n"
        + "    }\n"
        + "    return tint;\n"
        + "}\n"
        + "\n"
        + "// where a ray enters and leaves a box of voxels, and the axis it enters across\n"
        + "vec2 ph_hw_box(vec3 origin, vec3 direction_inv, vec3 low, float size, out int axis) {\n"
        + "    vec3 ta = (low - origin) * direction_inv;\n"
        + "    vec3 tb = (low + size - origin) * direction_inv;\n"
        + "    vec3 tn = min(ta, tb);\n"
        + "    vec3 tf = max(ta, tb);\n"
        + "    axis = tn.x >= tn.y ? (tn.x >= tn.z ? 0 : 2) : (tn.y >= tn.z ? 1 : 2);\n"
        + "    return vec2(tn[axis], min(min(tf.x, tf.y), tf.z));\n"
        + "}\n"
        + "\n"
        + "// what trace_ray gives for a ray stopped at t (voxels), entering across axis (-1: where it started)\n"
        + "void ph_hw_stop(inout RayJob job, vec3 origin, float t, int axis, int voxel, int cell) {\n"
        + "    vec3 position = origin + t * job.direction;\n"
        + "    if (axis >= 0) {\n"
        + "        float side = sign(job.direction[axis]);\n"
        + "        position[axis] = floor(position[axis] + 0.5f) + 0.001f * side;\n"
        + "        job.result_normal[axis] = -side;\n"
        + "    }\n"
        + "    job.result_hit = true;\n"
        + "    job.result_position = position / 16.0f;\n"
        + "    job.result_color = vec3(voxel & 0xff, (voxel >> 8) & 0xff, (voxel >> 16) & 0xff) / 255.0f;\n"
        + "    lightEmittance = vec3(0.0f);\n"
        + "    if (cell != 0) {\n"
        + "        int record = (cell & 0x1fff) * (ph_byte_size / 4);\n"
        + "        ph_result_sky_brightness = cell >> 13;\n"
        + "        result_block_id = cb_array[record];\n"
        + "        lightEmittance = unpackUnorm4x8(cb_array[record + 1]).xyz;\n"
        + "    }\n"
        + "    ray_target = ivec3(-1);\n"
        + "}\n"
        + "\n"
        + "#endif\n"
        + "#endif\n";

    private static final Pattern PROTOTYPE = Pattern.compile("void\\s+trace_ray\\s*\\(\\s*inout\\s+RayJob\\s+job\\s*,\\s*bool\\s+transparency\\s*\\)\\s*;");
    private static final Pattern VERSION = Pattern.compile("(?m)^[ \\t]*#version[^\\n]*\\n(?:[ \\t]*#extension[^\\n]*\\n)*");
    private static final Pattern CALL = Pattern.compile("\\b([A-Za-z_]\\w*)\\s*\\(");
    private static final Pattern CONSTRAINT = Pattern.compile("\\bray_constraint\\s*=(?!=)");
    // samplers textureSize takes a level for and gives at least two sizes for
    private static final Pattern SAMPLER = Pattern.compile("\\buniform\\s+(?:(?:lowp|mediump|highp)\\s+)?"
        + "(?:[iu]?sampler(?:2D|3D|Cube|2DArray)|sampler(?:2DShadow|CubeShadow|2DArrayShadow))\\s+(\\w+)\\s*;");

    // reads that use the sampler state
    private static final Pattern SAMPLING = Pattern.compile(
        "\\b(texture(?!Size\\b|QueryLevels\\b)\\w*|shadow2D\\w*)\\s*\\(\\s*([A-Za-z_]\\w*)\\s*[,)]");

    private HwTrace() {}

    // mask: TLAS instance masks; far: blocks past the structure (0: none); limit: cutout candidates per ray
    public static void configure(int instanceMask, float pastStructure, int limit) {
        mask = (instanceMask & (WORLD | ENTITIES | TINTED)) | WORLD;
        far = Math.max(0f, pastStructure);
        candidates = Math.max(1, limit);
    }

    // ph_raytracing.glsl as served from the official jar, between the rename and the helpers
    // hw.trace asked and SDL GPU: the only backend with ray queries
    public static boolean on() {
        return Tuning.hwTrace && com.gtnewhorizons.angelica.glsm.backend.BackendManager.RENDER_BACKEND.isSDLGPU();
    }

    private static volatile java.lang.reflect.Method request;

    // asks Angelica for the TLAS and its uniforms as if the pack traced rays itself (RtPack.requestForPack, VkRt.PACK_TRACES)
    private static volatile boolean asked;

    public static void request(boolean wanted) {
        if (!wanted && !asked) return;
        asked = wanted;
        try {
            java.lang.reflect.Method m = request;
            if (m == null) {
                m = Class.forName("com.gtnewhorizons.angelica.rendering.celeritas.RtPack").getMethod("requestForPack", int.class);
                request = m;
            }
            m.invoke(null, wanted ? 2 : 0);
        } catch (ReflectiveOperationException | LinkageError e) {
            if (wanted) obs07.photonics.core.Boot.LOG.warn("hw.trace: this Angelica has no RtPack.requestForPack, rays stay on the voxel traversal ({})", e.toString());
        }
    }

    public static String wrap(String relative, String source) {
        if (source == null || !FILE.equals(relative)) return source;
        return BEFORE + source + AFTER;
    }

    public static String apply(String source) {
        return apply(source, mask, far, candidates);
    }

    // a preprocessed program: the source itself when ph_raytracing.glsl was not wrapped in it
    public static String apply(String source, int instanceMask, float pastStructure, int limit) {
        if (source == null || !source.contains(SOFT) || !PROTOTYPE.matcher(source).find()) return source;
        String text = RequiredUniforms.stripComments(source);
        Map<String, List<int[]>> functions = functions(text);
        if (functions.containsKey("trace_ray")) return source;
        Set<String> reached = reached(text, functions);
        String anchor = null;
        if (reached.contains("trace_ray") && !assigns(text, functions, reached)) anchor = anchor(text, functions, reached);
        Matcher version = VERSION.matcher(source);
        if (anchor == null || !version.find()) return source + "\n" + soft();
        Set<String> declared = RequiredUniforms.declaredUniforms(source);
        boolean records = pastStructure > 0f;
        String extensions = "#extension GL_EXT_ray_query : require\n#extension GL_ARB_gpu_shader_int64 : require\n"
            + (records ? "#extension GL_EXT_buffer_reference : require\n" : "");
        StringBuilder out = new StringBuilder(source.length() + 8192);
        out.append(source, 0, version.end()).append(extensions).append(source, version.end(), source.length()).append('\n');
        if (!declared.contains("angelica_rtTlas")) out.append("uniform ivec2 angelica_rtTlas;\n");
        if (!declared.contains("angelica_rtCamera")) out.append("uniform vec3 angelica_rtCamera;\n");
        if (records && !declared.contains("angelica_rtRecords")) out.append("uniform ivec2 angelica_rtRecords;\n");
        out.append(hardware(anchor, (instanceMask & (WORLD | ENTITIES | TINTED)) | WORLD, pastStructure, Math.max(1, limit)));
        return out.toString();
    }

    // a wrapped program left on the voxel traversal: the renamed official trace_ray under its own name again
    public static String applySoft(String source) {
        if (source == null || !source.contains(SOFT) || !PROTOTYPE.matcher(source).find()) return source;
        if (functions(RequiredUniforms.stripComments(source)).containsKey("trace_ray")) return source;
        return source + "\n" + soft();
    }

    // trace_ray when no ray query can be added: the official traversal
    static String soft() {
        return "void trace_ray(inout RayJob job, bool transparency) {\n"
            + "    " + SOFT + "(job, transparency);\n"
            + "}\n"
            + "\n"
            + "void trace_ray(inout RayJob job) {\n"
            + "    " + SOFT + "(job, false);\n"
            + "}\n";
    }

    // the sampler read keeps glslang's relaxed Vulkan rules from turning the TLAS into an unbound variable
    static String hardware(String anchor, int instanceMask, float pastStructure, int limit) {
        String tlas = "accelerationStructureEXT(packUint2x32(uvec2(angelica_rtTlas)) + uint64_t(textureSize(" + anchor + ", 0).x & 0))";
        String mask = "0x" + Integer.toHexString(instanceMask) + "u";
        StringBuilder out = new StringBuilder(8192);
        if (pastStructure > 0f) out.append(FAR);
        out.append("void trace_ray(inout RayJob job, bool transparency) {\n"
            + "    if ((angelica_rtTlas.x | angelica_rtTlas.y) == 0 || ray_constraint != ivec3(-9999)"
            + (minSteps > 0 ? " || RAY_ITERATION_COUNT < " + minSteps : "") + ") {\n"
            + "        " + SOFT + "(job, transparency);\n"
            + "        return;\n"
            + "    }\n"
            + "    job.direction = normalize(ph_signed_nudge(job.direction));\n"
            + "    vec3 direction_inv = 1.0f / job.direction;\n"
            + "    vec3 origin = 16.0f * job.origin;\n"
            + "    float t0 = ph_intersects_world(direction_inv, origin);\n"
            + "    if (t0 == -1.0f) {\n"
            + "        job.result_position = vec3(47823934.0f) - world_offset;\n"
            + "        return;\n"
            + "    }\n"
            + "    result_tint_color = vec3(1.0f);\n"
            + "    result_block_id = -1;\n"
            + "    ph_result_sky_brightness = 0;\n"
            + "    ray_iteration_bound_reached = false;\n"
            + "    ph_hw_tint_count = 0;\n"
            + "\n"
            + "    // the first voxel the official traversal reads\n"
            + "    float t_start = t0 + 0.03f;\n"
            + "    vec3 first = origin + t_start * job.direction;\n"
            + "    if (!ph_is_inside(first)) return;\n"
            + "    job.result_hit = false;\n"
            + "    bool tinting = ph_hw_tinting(transparency);\n"
            + "    int cell;\n"
            + "    int voxel = ph_hw_voxel(first, cell);\n"
            + "    if (ivec3(first) >> 4 == ray_target) {\n"
            + "        ph_hw_stop(job, origin, t_start, -1, 0, 0);\n"
            + "        return;\n"
            + "    }\n"
            + "    if (ph_hw_stops(voxel, tinting)) {\n"
            + "        ph_hw_stop(job, origin, t_start, -1, voxel, cell);\n"
            + "        return;\n"
            + "    }\n"
            + "    if (voxel != 0) ph_hw_tint(voxel, first, t_start);\n"
            + "\n"
            + "    vec3 bottom = direction_inv * (world_min_voxel - origin);\n"
            + "    vec3 top = direction_inv * (world_max_voxel - origin);\n"
            + "    vec3 exits = max(bottom, top);\n"
            + "    float t_exit = min(min(exits.x, exits.y), exits.z);\n"
            + "    float t_end = t_exit;\n"
            + (reach > 0f ? "    t_end = min(t_end, t_start + float(RAY_ITERATION_COUNT) * " + (reach * 16f) + ");\n" : "")
            + "    int target_axis = -1;\n"
            + "    if (all(greaterThanEqual(ray_target, ivec3(0)))) {\n"
            + "        vec2 span = ph_hw_box(origin, direction_inv, vec3(ray_target) * 16.0f, 16.0f, target_axis);\n"
            + "        if (span.y > span.x && span.x > t_start && span.x < t_end) t_end = span.x;\n"
            + "        else target_axis = -1;\n"
            + "    }\n"
            + "\n"
            + "    // the TLAS is in blocks, its camera where rt_camera_position is in the structure\n"
            + "    vec3 tlas_origin = job.origin - rt_camera_position + angelica_rtCamera;\n"
            + "    float t_from = t_start;\n"
            + "    float t_stop = 0.0f;\n"
            + "    int stop_axis = -1;\n"
            + "    int candidates = 0;\n"
            + "    // 0 looking, 1 stopped by a voxel, 2 nothing before t_end, 3 out of candidates or tries\n"
            + "    int state = 0;\n"
            + "    for (int pass = 0; state == 0; pass++) {\n"
            + "        if (pass == 4) {\n"
            + "            state = 3;\n"
            + "            break;\n"
            + "        }\n"
            + "        if (t_from >= t_end) {\n"
            + "            state = 2;\n"
            + "            break;\n"
            + "        }\n"
            + "        rayQueryEXT query;\n"
            + "        rayQueryInitializeEXT(query, " + tlas + ", gl_RayFlagsNoneEXT, " + mask
            + ", tlas_origin, t_from / 16.0f, job.direction, t_end / 16.0f);\n"
            + "        while (rayQueryProceedEXT(query)) {\n"
            + "            if (++candidates > " + limit + ") {\n"
            + "                state = 3;\n"
            + "                rayQueryTerminateEXT(query);\n"
            + "                break;\n"
            + "            }\n"
            + "            // a cutout face counts where the structure has a voxel behind it, before it, or on it (plants)\n"
            + "            float t = 16.0f * rayQueryGetIntersectionTEXT(query, false);\n"
            + "            vec3 hit = origin + t * job.direction;\n"
            + "            int after_cell;\n"
            + "            int after = ph_hw_voxel(hit + 0.5f * job.direction, after_cell);\n"
            + "            if (ph_hw_stops(after, tinting)) {\n"
            + "                rayQueryConfirmIntersectionEXT(query);\n"
            + "                continue;\n"
            + "            }\n"
            + "            int before_cell;\n"
            + "            int before = ph_hw_voxel(hit - 0.5f * job.direction, before_cell);\n"
            + "            int on_cell;\n"
            + "            if (ph_hw_stops(before, tinting) || ph_hw_stops(ph_hw_voxel(hit, on_cell), tinting)) {\n"
            + "                rayQueryConfirmIntersectionEXT(query);\n"
            + "            } else if (after != 0 && after != before) {\n"
            + "                ph_hw_tint(after, hit + 0.5f * job.direction, t);\n"
            + "            }\n"
            + "        }\n"
            + "        if (state == 3) break;\n"
            + "        if (rayQueryGetIntersectionTypeEXT(query, true) == gl_RayQueryCommittedIntersectionNoneEXT) {\n"
            + "            state = 2;\n"
            + "            break;\n"
            + "        }\n"
            + "        float t = 16.0f * rayQueryGetIntersectionTEXT(query, true);\n"
            + "        vec3 hit = origin + t * job.direction;\n"
            + "        vec3 inside = hit - 0.5f * job.direction;\n"
            + "        voxel = ph_hw_voxel(inside, cell);\n"
            + "        if (!ph_hw_stops(voxel, tinting)) {\n"
            + "            int before = voxel;\n"
            + "            inside = hit + 0.5f * job.direction;\n"
            + "            voxel = ph_hw_voxel(inside, cell);\n"
            + "            if (!ph_hw_stops(voxel, tinting)) {\n"
            + "                int after = voxel;\n"
            + "                voxel = ph_hw_voxel(hit, cell);\n"
            + "                if (!ph_hw_stops(voxel, tinting)) {\n"
            + "                    // nothing in the structure there (lava, a block changed since): the ray goes on\n"
            + "                    if (after != 0 && after != before) ph_hw_tint(after, inside, t);\n"
            + "                    t_from = t + 0.5f;\n"
            + "                    continue;\n"
            + "                }\n"
            + "                inside = hit;\n"
            + "            }\n"
            + "        }\n"
            + "        t_stop = ph_hw_box(origin, direction_inv, floor(inside), 1.0f, stop_axis).x;\n"
            + "        state = 1;\n"
            + "    }\n"
            + "\n"
            + "    if (state == 1) {\n"
            + "        ph_hw_stop(job, origin, t_stop, stop_axis, voxel, cell);\n"
            + "        result_tint_color = ph_hw_tint_before(t_stop);\n"
            + "    } else if (state == 3) {\n"
            + "        ray_iteration_bound_reached = true;\n"
            + "        job.result_position = vec3(47823934.0f) - world_offset;\n"
            + "        lightEmittance = vec3(0.0f);\n"
            + "        result_tint_color = ph_hw_tint_before(t_exit);\n"
            + "        ray_target = ivec3(-1);\n"
            + "    } else if (target_axis >= 0) {\n"
            + "        ph_hw_stop(job, origin, t_end, target_axis, 0, 0);\n"
            + "        result_tint_color = ph_hw_tint_before(t_end);\n"
            + "    } else {\n"
            + "        result_tint_color = ph_hw_tint_before(t_exit);\n");
        if (pastStructure > 0f) {
            out.append("        // past the structure: what the TLAS holds, opaque faces only\n"
                + "        rayQueryEXT beyond;\n"
                + "        rayQueryInitializeEXT(beyond, " + tlas + ", gl_RayFlagsOpaqueEXT, 0x01u, tlas_origin, t_exit / 16.0f, job.direction, t_exit / 16.0f + "
                + number(pastStructure) + ");\n"
                + "        while (rayQueryProceedEXT(beyond)) {}\n"
                + "        if (rayQueryGetIntersectionTypeEXT(beyond, true) == gl_RayQueryCommittedIntersectionTriangleEXT) {\n"
                + "            ph_hw_far(job, rayQueryGetIntersectionTEXT(beyond, true),\n"
                + "                (rayQueryGetIntersectionInstanceCustomIndexEXT(beyond, true) & 0x3fffff) * 2 + rayQueryGetIntersectionGeometryIndexEXT(beyond, true),\n"
                + "                rayQueryGetIntersectionPrimitiveIndexEXT(beyond, true), rayQueryGetIntersectionBarycentricsEXT(beyond, true));\n"
                + "        }\n");
        }
        out.append("    }\n"
            + "}\n"
            + "\n"
            + "void trace_ray(inout RayJob job) {\n"
            + "    trace_ray(job, false);\n"
            + "}\n");
        return out.toString();
    }

    // grey of a face past the structure, times its vertex colour (tint and shading, no texture)
    static final float FAR_ALBEDO = 0.5f;

    // hit records of VkRtTerrain: two addresses per instance custom index, twelve words per quad
    private static final String FAR = "layout(buffer_reference, std430, buffer_reference_align = 8) readonly buffer PhHwTable { uint64_t quads[]; };\n"
        + "layout(buffer_reference, std430, buffer_reference_align = 4) readonly buffer PhHwQuads { uint w[]; };\n"
        + "\n"
        + "// a face past the structure, from its record: vertex colour, block id, sky light on every side\n"
        + "void ph_hw_far(inout RayJob job, float t, int slot, int primitive, vec2 bary) {\n"
        + "    PhHwQuads quads = PhHwQuads(PhHwTable(packUint2x32(uvec2(angelica_rtRecords))).quads[slot]);\n"
        + "    int base = (primitive >> 1) * 12;\n"
        + "    ivec3 corner = (primitive & 1) == 0 ? ivec3(0, 1, 2) : ivec3(0, 2, 3);\n"
        + "    vec3 weight = vec3(1.0f - bary.x - bary.y, bary.x, bary.y);\n"
        + "    vec3 color = unpackUnorm4x8(quads.w[base + 4 + corner.x]).rgb * weight.x\n"
        + "        + unpackUnorm4x8(quads.w[base + 4 + corner.y]).rgb * weight.y\n"
        + "        + unpackUnorm4x8(quads.w[base + 4 + corner.z]).rgb * weight.z;\n"
        + "    uvec2 light = uvec2(quads.w[base + 8], quads.w[base + 9]);\n"
        + "    uvec2 sky = max((light >> 8u) & 0xffu, light >> 24u);\n"
        + "    vec3 normal = abs(unpackSnorm4x8(quads.w[base + 10]).xyz);\n"
        + "    int axis = normal.x >= normal.y ? (normal.x >= normal.z ? 0 : 2) : (normal.y >= normal.z ? 1 : 2);\n"
        + "    uint id = quads.w[base + 11] & 0xffffu;\n"
        + "    job.result_hit = true;\n"
        + "    job.result_position = job.origin + (t + 0.0001f) * job.direction;\n"
        + "    job.result_normal[axis] = -sign(job.direction[axis]);\n"
        + "    job.result_color = " + number(FAR_ALBEDO) + " * color;\n"
        + "    result_block_id = id == 0xffffu ? -1 : int(id);\n"
        + "    ph_result_sky_brightness = int(max(sky.x, sky.y) >> 5u) * 0x9249;\n"
        + "    lightEmittance = vec3(0.0f);\n"
        + "    ray_target = ivec3(-1);\n"
        + "}\n"
        + "\n";

    private static String number(float value) {
        return String.format(Locale.ROOT, "%.4ff", value);
    }

    // body ranges of the functions a comment free source defines, by name
    static Map<String, List<int[]>> functions(String text) {
        Map<String, List<int[]>> out = new HashMap<>();
        int depth = 0, start = -1;
        String name = null;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '{') {
                if (depth == 0) {
                    name = nameBefore(text, i);
                    start = name == null ? -1 : i;
                }
                depth++;
            } else if (c == '}' && depth > 0) {
                depth--;
                if (depth == 0 && start >= 0) {
                    out.computeIfAbsent(name, k -> new ArrayList<>()).add(new int[] { start + 1, i });
                    start = -1;
                }
            }
        }
        return out;
    }

    // the name of a function whose body opens at brace, null when what opens there is not a function body
    private static String nameBefore(String text, int brace) {
        int i = brace - 1;
        while (i >= 0 && Character.isWhitespace(text.charAt(i))) i--;
        if (i < 0 || text.charAt(i) != ')') return null;
        int depth = 0;
        for (; i >= 0; i--) {
            char c = text.charAt(i);
            if (c == ')') depth++;
            else if (c == '(' && --depth == 0) break;
        }
        i--;
        while (i >= 0 && Character.isWhitespace(text.charAt(i))) i--;
        int end = i + 1;
        while (i >= 0 && (Character.isLetterOrDigit(text.charAt(i)) || text.charAt(i) == '_')) i--;
        return end > i + 1 ? text.substring(i + 1, end) : null;
    }

    // names of the functions main calls, directly or not, main included
    static Set<String> reached(String text, Map<String, List<int[]>> functions) {
        Set<String> seen = new HashSet<>();
        ArrayDeque<String> queue = new ArrayDeque<>();
        queue.add("main");
        while (!queue.isEmpty()) {
            String name = queue.poll();
            if (!seen.add(name)) continue;
            List<int[]> bodies = functions.get(name);
            if (bodies == null) continue;
            for (int[] body : bodies) {
                Matcher call = CALL.matcher(text).region(body[0], body[1]);
                while (call.find()) if (!seen.contains(call.group(1))) queue.add(call.group(1));
            }
        }
        return seen;
    }

    // a program that sets ray_constraint (rays kept in one block) traces in the structure: no ray query in it
    private static boolean assigns(String text, Map<String, List<int[]>> functions, Set<String> reached) {
        for (String name : reached) {
            List<int[]> bodies = functions.get(name);
            if (bodies == null) continue;
            for (int[] body : bodies) if (CONSTRAINT.matcher(text).region(body[0], body[1]).find()) return true;
        }
        return false;
    }

    // the sampler main samples the most (one read only by texelFetch may leave the sampler slots on SDL GPU),
    // else the one it names the most; null when it reads none
    static String anchor(String text, Map<String, List<int[]>> functions, Set<String> reached) {
        Map<String, Integer> sampled = new HashMap<>();
        for (String name : reached) {
            List<int[]> bodies = functions.get(name);
            if (bodies == null) continue;
            for (int[] body : bodies) {
                Matcher m = SAMPLING.matcher(text).region(body[0], body[1]);
                while (m.find()) sampled.merge(m.group(2), 1, Integer::sum);
            }
        }
        String best = null;
        long most = 0;
        Matcher sampler = SAMPLER.matcher(text);
        while (sampler.find()) {
            Pattern use = Pattern.compile("\\b" + Pattern.quote(sampler.group(1)) + "\\b");
            int uses = 0;
            for (String name : reached) {
                List<int[]> bodies = functions.get(name);
                if (bodies == null) continue;
                for (int[] body : bodies) {
                    Matcher m = use.matcher(text).region(body[0], body[1]);
                    while (m.find()) uses++;
                }
            }
            long score = (long) sampled.getOrDefault(sampler.group(1), 0) << 32 | uses;
            if (uses > 0 && score > most) {
                most = score;
                best = sampler.group(1);
            }
        }
        return best;
    }
}
