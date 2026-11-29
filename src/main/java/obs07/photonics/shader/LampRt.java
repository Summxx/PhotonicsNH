package obs07.photonics.shader;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

// Lamp shadows traced by the graphics card (runtime/RayTracer). The lighting pass is drawn twice. First
// without lamp light: it then also writes, for the trace, where each pixel is and which way its surface
// faces (place). Then for the lamps alone: instead of tracing a ray to a lamp it reads whether the trace saw
// it, keeps the attenuation of the pack, and averages the sum over a few frames: every lamp that counts is
// traced each frame, so a surface that comes into view is lit right from its first frame.
// Applied last, after HalfRes: what is added here reads the pixel of the pass itself.
public final class LampRt {

    private static final Pattern VERSION = Pattern.compile("(?m)^[ \\t]*#version[^\\n]*\\n(?:[ \\t]*#extension[^\\n]*\\n)*");
    private static final Pattern NORMAL_OUT = Pattern.compile("layout\\s*\\(\\s*location\\s*=\\s*1\\s*\\)\\s*out\\s+vec4\\s+normal_frag_out\\s*;");
    private static final Pattern MAIN = Pattern.compile("void\\s+main\\s*\\(\\s*\\)\\s*\\{");
    private static final Pattern STORED = Pattern.compile("normal_frag_out\\s*=\\s*vec4\\s*\\([^;]*;");
    private static final Pattern PROCESS = Pattern.compile(
        "void\\s+ph_process_direct\\s*\\(\\s*inout\\s+Frag\\s+frag\\s*,\\s*int\\s+light_offset\\s*,\\s*int\\s+light_count\\s*,"
            + "\\s*int\\s+soft_light_count\\s*\\)\\s*\\{");
    private static final Pattern AIM = Pattern.compile("void\\s+ph_aim\\s*\\(");
    private static final Pattern OWNED = Pattern.compile("float\\s+ph_owned\\s*\\(");
    private static final Pattern SAMPLE = Pattern.compile("vec3\\s+ph_sample_direct_lighting\\s*\\(");
    private static final Pattern TRACE = Pattern.compile(
        "ray_target\\s*=\\s*ivec3\\s*\\(\\s*light\\.position\\s*\\)\\s*;.*?light\\.color\\s*\\*=\\s*result_tint_color\\s*;", Pattern.DOTALL);

    // entries of the list of a place the mask of the trace has bits for
    public static final int LAMPS = 60;

    private LampRt() {}

    public static boolean places(String source) {
        return source != null && NORMAL_OUT.matcher(source).find() && MAIN.matcher(source).find() && STORED.matcher(source).find();
    }

    // the pass without lamp light also writes the place and the face of each pixel, at outputs 2 and 3
    public static String place(String source) {
        if (!places(source)) return source;
        Matcher out = NORMAL_OUT.matcher(source);
        out.find();
        String text = source.substring(0, out.end()) + "\nlayout(location = 2) out vec4 ph_rt_place;\nlayout(location = 3) out vec4 ph_rt_face;"
            + source.substring(out.end());
        Matcher main = MAIN.matcher(text);
        main.find();
        text = text.substring(0, main.end()) + "\n    ph_rt_place = vec4(0.0f);\n    ph_rt_face = vec4(0.0f);" + text.substring(main.end());
        Matcher stored = STORED.matcher(text);
        if (!stored.find(main.end())) return source;
        return text.substring(0, stored.end()) + "\n    ph_rt_place = vec4(rt_pos, ray_normal_scale);\n    ph_rt_face = vec4(block_normal, 1.0f);"
            + text.substring(stored.end());
    }

    public static boolean reads(String source) {
        if (source == null || !VERSION.matcher(source).find() || !AIM.matcher(source).find()) return false;
        Matcher process = PROCESS.matcher(source);
        Matcher sample = SAMPLE.matcher(source);
        return process.find() && sample.find() && TRACE.matcher(source).find(sample.end());
    }

    // the lamp pass reads the mask instead of tracing. fixed: lamps the trace takes every frame; frames: how
    // many frames the light is averaged over. The source must have been through LampBlend (ph_aim).
    public static String lamps(String source, int fixed, int frames) {
        if (!reads(source)) return source;
        boolean smooth = OWNED.matcher(source).find();
        Matcher sample = SAMPLE.matcher(source);
        sample.find();
        Matcher trace = TRACE.matcher(source);
        trace.find(sample.end());
        String text = source.substring(0, trace.start()) + source.substring(trace.end());
        Matcher process = PROCESS.matcher(text);
        process.find();
        int end = closing(text, process.end() - 1);
        if (end < 0) return source;
        String body = "void ph_process_direct(inout Frag frag, int light_offset, int light_count, int soft_light_count) {\n"
            + "    if (light_count <= 0) {\n"
            + "        frag.direct = vec4(0.0f);\n"
            + "        frag.direct_soft = vec4(0.0f, 0.0f, 0.0f, 1.0f);\n"
            + "        return;\n"
            + "    }\n"
            + "    light_count = min(light_count, " + LAMPS + ");\n"
            + "    vec3 ph_mean = frag.direct_soft.xyz + frag.direct.xyz;\n"
            + "    int ph_rounds = int(frag.direct_soft.w * 128.0f + 0.5f);\n"
            + "    bool ph_new = frag.direct_soft.w < 0.004f || frag.direct_soft.w > 0.75f;\n"
            + "    ray.origin = rt_pos + block_normal * ray_normal_scale;\n"
            + (smooth ? "    vec3 ph_in = fract(rt_pos / 8.0f);\n" : "")
            + "    uvec4 ph_bits = texelFetch(ph_rt_mask, ivec2(gl_FragCoord.xy), 0);\n"
            + "    int ph_turns = int(ph_bits.g >> 28u) + 1;\n"
            + "    vec3 ph_sum = vec3(0.0f);\n"
            + "    int ph_rank = 0;\n"
            + "    for (int i = 0; i < light_count; i++) {\n"
            + "        uint ph_bit = 1u << uint(i & 31);\n"
            + "        if (((i < 32 ? ph_bits.b : ph_bits.a) & ph_bit) == 0u) continue;\n"
            + "        // lamps past the first ones are traced one frame in ph_turns, and count that many times\n"
            + "        float ph_scale = ph_rank < " + Math.max(0, fixed) + " ? 1.0f : float(ph_turns);\n"
            + "        ph_rank++;\n"
            + "        if (((i < 32 ? ph_bits.r : ph_bits.g) & ph_bit) == 0u) continue;\n"
            + "        int ph_lamp = light_registry_array[light_offset + 1 + i];\n"
            + (smooth ? "        float ph_w = ph_owned(ph_lamp >> 16, ph_in);\n"
                + "        ph_lamp &= 0xffff;\n"
                + "        if (ph_w <= 0.0f) continue;\n"
                + "        ph_scale *= ph_w;\n" : "")
            + "        Light light = load_light(ph_lamp);\n"
            + "        ph_aim(light.position, light.blockId, ph_lamp, frameCounter & 1023);\n"
            + "        ph_sum += ph_scale * ph_sample_direct_lighting(rt_pos, block_normal, normal, light);\n"
            + "    }\n"
            + "    if (ph_new) {\n"
            + "        ph_mean = ph_sum;\n"
            + "        ph_rounds = 1;\n"
            + "    } else {\n"
            + "        ph_rounds = min(ph_rounds + 1, 64);\n"
            + "        ph_mean = max(mix(ph_mean, ph_sum, 1.0f / float(min(ph_rounds, max(" + Math.max(1, frames) + ", 2 * ph_turns)))), vec3(0.0f));\n"
            + "    }\n"
            + "    frag.direct = vec4(0.0f);\n"
            + "    frag.direct_soft = vec4(ph_mean, float(ph_rounds) / 128.0f);\n"
            + "}";
        text = text.substring(0, process.start()) + body + text.substring(end + 1);
        Matcher version = VERSION.matcher(text);
        version.find();
        return text.substring(0, version.end()) + "uniform usampler2D ph_rt_mask;\n" + text.substring(version.end());
    }

    private static int closing(String source, int open) {
        int depth = 0;
        for (int i = open; i < source.length(); i++) {
            char c = source.charAt(i);
            if (c == '{') depth++;
            else if (c == '}' && --depth == 0) return i;
        }
        return -1;
    }
}
