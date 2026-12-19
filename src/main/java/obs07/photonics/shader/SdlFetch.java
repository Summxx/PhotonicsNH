package obs07.photonics.shader;

// SDL GPU gives a stage 16 samplers; Angelica moves a sampler read only through texelFetch/textureSize out of
// that budget. The targets of the lamp light are screen sized, so the pack's programs read them by pixel there.
public final class SdlFetch {

    private static final String[] NAMES = { "radiosity_direct_soft", "radiosity_direct", "radiosity_handheld" };

    private SdlFetch() {}

    public static String apply(String source) {
        if (source.indexOf("radiosity_") < 0) return source;
        StringBuilder out = new StringBuilder(source.length() + 64);
        int i = 0;
        while (i < source.length()) {
            int at = source.indexOf("texture(", i);
            if (at < 0) break;
            String name = at > 0 && isWord(source.charAt(at - 1)) ? null : nameAfter(source, at + 8);
            int comma = name == null ? -1 : source.indexOf(',', at + 8);
            int end = comma < 0 ? -1 : closing(source, comma + 1);
            if (end < 0) {
                out.append(source, i, at + 8);
                i = at + 8;
                continue;
            }
            String coord = source.substring(comma + 1, end).trim();
            out.append(source, i, at)
                .append("texelFetch(").append(name).append(", ivec2((").append(coord).append(") * vec2(textureSize(")
                .append(name).append(", 0))), 0)");
            i = end + 1;
        }
        return out.append(source, i, source.length()).toString();
    }

    // the sampler named right after "texture(", or null for another one
    private static String nameAfter(String source, int from) {
        int start = from;
        while (start < source.length() && source.charAt(start) == ' ') start++;
        for (String name : NAMES) {
            int end = start + name.length();
            if (source.startsWith(name, start) && end < source.length() && !isWord(source.charAt(end))) {
                int next = end;
                while (next < source.length() && source.charAt(next) == ' ') next++;
                return next < source.length() && source.charAt(next) == ',' ? name : null;
            }
        }
        return null;
    }

    // the parenthesis that closes a call whose arguments start at from, -1 when the call has a third argument
    private static int closing(String source, int from) {
        int depth = 0;
        for (int i = from; i < source.length(); i++) {
            char c = source.charAt(i);
            if (c == '(') depth++;
            else if (c == ')') {
                if (depth == 0) return i;
                depth--;
            } else if (c == ',' && depth == 0) return -1;
        }
        return -1;
    }

    private static boolean isWord(char c) {
        return Character.isLetterOrDigit(c) || c == '_';
    }
}
