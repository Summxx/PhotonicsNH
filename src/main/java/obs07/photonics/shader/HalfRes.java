package obs07.photonics.shader;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

// Runs the lighting pass on one pixel out of four: the pass is drawn into targets of half the width and
// height, and every pixel of it stands for one screen pixel of the square of four it covers (always the
// same one, given by ph_half_offset). In the source of the pass the screen position becomes the position of
// that screen pixel, so all it reads (the buffers of the pack, the structure) is read there, and the place
// a pixel had a frame ago is looked up in the half targets. The Upsample pass then spreads the result over
// the screen.
public final class HalfRes {

    private static final Pattern VERSION = Pattern.compile("(?m)^[ \\t]*#version[^\\n]*\\n(?:[ \\t]*#extension[^\\n]*\\n)*");
    private static final Pattern COORD = Pattern.compile("\\bgl_FragCoord\\b");
    private static final Pattern CENTRE = Pattern.compile("center\\s*-=\\s*0\\.5f\\s*;");

    private HalfRes() {}

    public static String apply(String source, boolean on) {
        if (source == null || !on || !applies(source)) return source;
        String out = COORD.matcher(source).replaceAll("ph_screen");
        out = CENTRE.matcher(out).replaceFirst("center = (center - 0.5f - vec2(ph_half_previous)) * 0.5f;");
        Matcher version = VERSION.matcher(out);
        version.find();
        String head = "uniform ivec2 ph_half_offset;\n"
            + "uniform ivec2 ph_half_previous;\n"
            + "uniform ivec2 ph_full_size;\n"
            + "vec4 ph_screen = vec4(min(floor(gl_FragCoord.xy) * 2.0f + vec2(ph_half_offset), vec2(ph_full_size) - 1.0f) + 0.5f, gl_FragCoord.zw);\n";
        return out.substring(0, version.end()) + head + out.substring(version.end());
    }

    public static boolean applies(String source) {
        return source != null && VERSION.matcher(source).find() && CENTRE.matcher(source).find();
    }
}
