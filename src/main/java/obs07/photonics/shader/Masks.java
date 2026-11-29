package obs07.photonics.shader;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

// The palette index of a block has 13 bits in the structure, but two places mask it with 12:
// get_block_pointer in the Photonics shaders and the reflection tracer of the pack. Widening both in the
// loaded sources (never on disk) doubles the palette. Only the exact known statements are touched; any
// other 0xfff in a source that reads the structure means the pack cannot be trusted with more entries.
public final class Masks {

    private static final Pattern KNOWN = Pattern.compile("((?:block_data|-\\s*index)\\s*&\\s*)0xfff\\b");
    private static final Pattern ANY = Pattern.compile("\\b0[xX]0*[fF]{3}\\b");

    public static final class Result {

        public final String source;
        // statements widened, and 12 bit masks left that are not known
        public final int widened, unknown;

        Result(String source, int widened, int unknown) {
            this.source = source;
            this.widened = widened;
            this.unknown = unknown;
        }
    }

    private Masks() {}

    public static Result widen(String source) {
        Matcher known = KNOWN.matcher(source);
        int widened = 0;
        StringBuffer out = null;
        while (known.find()) {
            if (out == null) out = new StringBuffer(source.length() + 16);
            known.appendReplacement(out, Matcher.quoteReplacement(known.group(1) + "0x1fff"));
            widened++;
        }
        String result = source;
        if (out != null) {
            known.appendTail(out);
            result = out.toString();
        }
        int unknown = 0;
        Matcher any = ANY.matcher(result);
        while (any.find()) unknown++;
        return new Result(result, widened, unknown);
    }
}
