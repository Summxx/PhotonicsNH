package obs07.photonics.shader;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

// The Photonics shaders (and the packs' Photonics code) write floats like "1f", which only lenient drivers
// accept. Angelica parses every source before compiling it and its parser does not: give them a decimal point.
public final class Literals {

    // a block name every source that includes photonics.glsl contains
    public static final String PHOTONICS_MARKER = "root_uniform";
    private static final Pattern INTEGER_WITH_SUFFIX = Pattern.compile("(?<![\\w.])(\\d+)[fF]\\b");

    private Literals() {}

    public static String normalize(String source) {
        Matcher matcher = INTEGER_WITH_SUFFIX.matcher(source);
        if (!matcher.find()) return source;
        return matcher.replaceAll("$1.0f");
    }
}
