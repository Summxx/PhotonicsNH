package obs07.photonics.shader;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

// Keeps the lamp count read outside the light grid in bounds (garbage there without robust access).
public final class LightBounds {

    private static final Pattern COUNT = Pattern
        .compile("int\\s+light_count\\s*=\\s*light_registry_array\\s*\\[\\s*light_offset\\s*\\]\\s*;");

    // a reprojected history texel off screen (or NaN) counts as no history
    private static final Pattern GET = Pattern.compile("Frag\\s+ph_get\\s*\\(\\s*vec2\\s+uv\\s*\\)\\s*\\{");

    private LightBounds() {}

    public static String history(String source) {
        Matcher m = GET.matcher(source);
        if (!m.find()) return source;
        return m.replaceFirst(Matcher.quoteReplacement("Frag ph_get(vec2 uv) {\n"
            + "    if (any(isnan(uv)) || any(lessThan(uv, vec2(0.0))) || any(greaterThanEqual(ivec2(uv), textureSize(prev_radiosity_position, 0)))) return NULL4;"));
    }

    public static String apply(String source, int maxSamples) {
        Matcher m = COUNT.matcher(source);
        if (!m.find()) return source;
        return m.replaceAll(Matcher.quoteReplacement("int light_count = light_offset >= 0 && light_offset < light_registry_array.length()"
            + " ? clamp(light_registry_array[light_offset], 0, " + Math.max(1, maxSamples) + ") : 0;"));
    }
}
