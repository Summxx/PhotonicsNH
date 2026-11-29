package obs07.photonics.shader;

import java.util.Locale;

// The pass of the mod that takes the lamp light of the lighting pass to the screen: each screen pixel
// gathers the pixels of the lighting pass around it that lie on its own surface (their stored place and
// normal against the place of the pixel, read from the depth buffer), weighed by distance. With a lighting
// pass at half size this is the way up to the full size; at any size it averages the grain of neighbours
// without crossing an edge. It writes the two targets the pack adds up: the light in one, nothing in the other.
public final class Upsample {

    private Upsample() {}

    // pixels: screen pixels per pixel of the lighting pass along an axis (1 or 2); radius: reach of the
    // average in pixels of the lighting pass (1 = the four nearest, up to 2.5)
    public static String source(int pixels, float radius) {
        return source(pixels, radius, 0f);
    }

    // young: a pixel whose history is short is also averaged with twelve pixels of the pass around it, on its
    // surface, up to this far at one round and no further than the usual reach at twelve; every pixel
    // counts for the rounds it holds, so that what has settled speaks louder than what has just started
    public static String source(int pixels, float radius, float young) {
        float reach = Math.max(1f, Math.min(2.5f, radius));
        int from = reach > 2f ? -2 : -1, to = reach > 2f ? 3 : 2;
        if (pixels == 1 && reach <= 1f) {
            from = 0;
            to = 1;
        }
        return "#version 430\n"
            + "\n"
            + "layout(location = 0) out vec4 direct_frag_out;\n"
            + "layout(location = 1) out vec4 direct_soft_frag_out;\n"
            + "\n"
            + "uniform sampler2D depthtex0;\n"
            + "uniform sampler2D ph_half_position;\n"
            + "uniform sampler2D ph_half_normal;\n"
            + "uniform sampler2D ph_half_direct;\n"
            + "uniform sampler2D ph_half_soft;\n"
            + "uniform mat4 gbufferProjectionInverse;\n"
            + "uniform mat4 gbufferModelViewInverse;\n"
            + "uniform vec3 world_camera_position;\n"
            + "uniform float viewWidth;\n"
            + "uniform float viewHeight;\n"
            + "uniform ivec2 ph_half_offset;\n"
            + "\n"
            + "void main() {\n"
            + "    direct_frag_out = vec4(0.0f);\n"
            + "    direct_soft_frag_out = vec4(0.0f, 0.0f, 0.0f, 1.0f);\n"
            + "    ivec2 pixel = ivec2(gl_FragCoord.xy);\n"
            + "    float depth = texelFetch(depthtex0, pixel, 0).x;\n"
            + "    if (depth > 0.9999f) return;\n"
            + "    vec4 view = gbufferProjectionInverse * vec4(gl_FragCoord.xy / vec2(viewWidth, viewHeight) * 2.0f - 1.0f, depth * 2.0f - 1.0f, 1.0f);\n"
            + "    view /= view.w;\n"
            + "    vec3 eye = mat3(gbufferModelViewInverse) * view.xyz + gbufferModelViewInverse[3].xyz;\n"
            + "    vec3 place = eye + world_camera_position;\n"
            + "    float far = length(eye);\n"
            + "    // where the pixel falls among the pixels of the lighting pass\n"
            + (pixels == 2 ? "    vec2 at = (vec2(pixel) - vec2(ph_half_offset)) * 0.5f;\n" : "    vec2 at = vec2(pixel);\n")
            + "    ivec2 base = ivec2(floor(at));\n"
            + "    vec2 f = at - vec2(base);\n"
            + "    ivec2 last = textureSize(ph_half_soft, 0) - 1;\n"
            + "    vec3 sum = vec3(0.0f);\n"
            + "    float total = 0.0f;\n"
            + "    vec3 nearest = vec3(0.0f);\n"
            + "    float nearestWeight = -1.0f;\n"
            + "    float age = 0.0f, seen = 0.0f;\n"
            + "    for (int y = " + from + "; y <= " + to + "; y++) {\n"
            + "        for (int x = " + from + "; x <= " + to + "; x++) {\n"
            + "            vec2 w2 = max(vec2(0.0f), 1.0f - abs(vec2(x, y) - f) / " + String.format(Locale.ROOT, "%.3f", reach) + "f);\n"
            + "            float w = w2.x * w2.y;\n"
            + "            if (w <= 0.0f) continue;\n"
            + "            ivec2 q = clamp(base + ivec2(x, y), ivec2(0), last);\n"
            + "            vec4 soft = texelFetch(ph_half_soft, q, 0);\n"
            + "            // a pixel of the lighting pass that holds nothing (sky, no history yet)\n"
            + "            if (soft.a <= 0.0f) continue;\n"
            + "            vec3 light = soft.rgb + texelFetch(ph_half_direct, q, 0).rgb;\n"
            + "            if (w > nearestWeight) {\n"
            + "                nearestWeight = w;\n"
            + "                nearest = light;\n"
            + "            }\n"
            + "            // on the surface of the pixel: close to its plane, and facing the same way\n"
            + "            vec3 n = texelFetch(ph_half_normal, q, 0).xyz;\n"
            + "            vec3 d = place - texelFetch(ph_half_position, q, 0).xyz;\n"
            + "            float off = abs(dot(d, n)) / (0.04f + 0.004f * far);\n"
            + "            w *= exp(-off * off);\n"
            + (young > 0f ? "            float rounds = clamp(soft.a * 128.0f, 1.0f, 16.0f);\n"
                + "            age += w * rounds;\n"
                + "            seen += w;\n"
                + "            w *= rounds;\n" : "")
            + "            sum += w * light;\n"
            + "            total += w;\n"
            + "        }\n"
            + "    }\n"
            + (young > 0f ? "    if (seen > 0.0f && age < 12.0f * seen) {\n"
                + "        float wide = " + String.format(Locale.ROOT, "%.3f", young) + "f * (1.0f - (age / seen - 1.0f) / 11.0f);\n"
                + "        float turn = float((pixel.x & 1) + 2 * (pixel.y & 1)) * 0.6f;\n"
                + "        for (int i = 0; i < 12; i++) {\n"
                + "            float a = float(i) * 2.3999632f + turn;\n"
                + "            ivec2 q = ivec2(floor(at + wide * sqrt((float(i) + 0.5f) / 12.0f) * vec2(cos(a), sin(a)) + 0.5f));\n"
                + "            if (q.x < 0 || q.y < 0 || q.x > last.x || q.y > last.y) continue;\n"
                + "            vec4 soft = texelFetch(ph_half_soft, q, 0);\n"
                + "            if (soft.a <= 0.0f) continue;\n"
                + "            vec3 d = place - texelFetch(ph_half_position, q, 0).xyz;\n"
                + "            float off = abs(dot(d, texelFetch(ph_half_normal, q, 0).xyz)) / (0.04f + 0.004f * far);\n"
                + "            float w = exp(-off * off) * clamp(soft.a * 128.0f, 1.0f, 16.0f);\n"
                + "            sum += w * (soft.rgb + texelFetch(ph_half_direct, q, 0).rgb);\n"
                + "            total += w;\n"
                + "        }\n"
                + "    }\n" : "")
            + "    // nothing around lies on this surface (a thin shape): the nearest pixel is better than no light\n"
            + "    vec3 light = total > 0.0001f ? sum / total : nearest;\n"
            + "    direct_soft_frag_out = vec4(max(light, vec3(0.0f)), 1.0f);\n"
            + "}\n";
    }
}
