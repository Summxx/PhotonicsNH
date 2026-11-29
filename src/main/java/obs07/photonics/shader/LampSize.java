package obs07.photonics.shader;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// Photonics aims the shadow rays of the strongest lamps of a place at a disk of 1/16 block around the
// centre of the lamp, and the rays of all other lamps at the centre itself: every shadow has a hard edge.
// A larger disk gives the lamp a size, so its shadows end in a penumbra and the light of neighbouring lamps
// blends; more lamps aimed that way cost one ray each per pixel and per frame.
public final class LampSize {

    public static final float PHOTONICS_RADIUS = 1f / 16f;
    public static final int PHOTONICS_SOFT = 3;

    private static final Pattern RADIUS = Pattern.compile("(const\\s+float\\s+ph_light_jitter_radius\\s*=\\s*)[^;]+;");
    private static final Pattern SOFT = Pattern.compile("(soft_light_count\\s*=\\s*min\\s*\\(\\s*)3(\\s*,)");

    private LampSize() {}

    // radius in blocks (the disk must stay inside the block of the lamp), soft: lamps of a place aimed at their disk
    public static String apply(String source, float radius, int soft) {
        if (source == null) return null;
        String out = source;
        if (radius != PHOTONICS_RADIUS) {
            Matcher matcher = RADIUS.matcher(out);
            if (matcher.find()) {
                String value = String.format(Locale.ROOT, "%.4f", Math.max(0.01f, Math.min(0.5f, radius))) + "f";
                out = matcher.replaceFirst(Matcher.quoteReplacement(matcher.group(1) + value + ";"));
            }
        }
        if (soft != PHOTONICS_SOFT) {
            Matcher matcher = SOFT.matcher(out);
            if (matcher.find()) {
                out = matcher.replaceFirst(Matcher.quoteReplacement(matcher.group(1) + Math.max(1, Math.min(16, soft)) + matcher.group(2)));
            }
        }
        return out;
    }
}
