package obs07.photonics.shader;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// The shadow ray of a lamp starts just above the drawn surface, along its normal. A model is made of voxels
// of 1/16 block: where the surface follows no axis (slopes, round shapes) its steps stand above the drawn
// surface by up to one voxel across its diagonal, and a ray that starts inside a step is in shadow at once.
// The start is raised by that much on such surfaces; surfaces along an axis keep the distance of Photonics.
public final class SlopeBias {

    // the statement of is_bad_angle that sets the distance, with the name of its normal parameter
    private static final Pattern SCALE = Pattern.compile(
        "(is_bad_angle\\s*\\(\\s*vec3\\s+\\w+\\s*,\\s*vec3\\s+(\\w+)\\s*\\)\\s*\\{[^}]*?"
            + "ray_normal_scale\\s*=\\s*0\\.01f\\s*\\+\\s*\\(\\s*0\\.04f\\s*\\*\\s*resolution\\s*\\)\\s*;)");

    private SlopeBias() {}

    // voxels: how far the start is raised, in voxels across the diagonal; 0 leaves the source alone
    public static String apply(String source, float voxels) {
        if (source == null || !(voxels > 0f)) return source;
        Matcher matcher = SCALE.matcher(source);
        if (!matcher.find()) return source;
        String n = matcher.group(2);
        String raise = String.format(Locale.ROOT, "%.5f", voxels / 16f) + "f";
        String added = " { vec3 ph_slope = abs(" + n + ");"
            + " if (max(ph_slope.x, max(ph_slope.y, ph_slope.z)) < 0.999f)"
            + " ray_normal_scale += " + raise + " * (ph_slope.x + ph_slope.y + ph_slope.z); }";
        StringBuffer out = new StringBuffer(source.length() + added.length());
        matcher.appendReplacement(out, Matcher.quoteReplacement(matcher.group(1) + added));
        matcher.appendTail(out);
        return out.toString();
    }

    public static boolean applies(String source) {
        return source != null && SCALE.matcher(source).find();
    }
}
