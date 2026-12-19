package obs07.photonics.shader;

import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// What a pass needs around the split of its image writes by Angelica's extractor (SDL GPU): the drawn
// program without the writes, and the compute program run before it with them.
public final class SplitText {

    private static final Pattern ATOMIC = Pattern.compile("\\bimageAtomic\\w*\\s*\\(");
    private static final Pattern OUTPUT = Pattern.compile("(?m)^[ \\t]*(?:layout\\s*\\([^)]*\\)\\s*)?out\\s+(\\w+)\\s+(\\w+)\\s*;");
    private static final Pattern DECLARATION = Pattern.compile("([^;{}\\n]*?)\\b([iu]?image[0-9A-Z]\\w*)\\s+(\\w+)\\s*;");
    private static final Pattern VERSION = Pattern.compile("(?m)^[ \\t]*#[ \\t]*version\\b[^\\n]*\\n");
    private static final Pattern HEADER = Pattern.compile("(?:[ \\t]*#[ \\t]*(?:version|extension)\\b[^\\n]*\\n)*");

    private SplitText() {}

    // in parentheses, an atomic whose result is not used stays an atomic in the compute program
    public static String keepAtomics(String source) {
        Matcher m = ATOMIC.matcher(source);
        StringBuilder out = null;
        int cursor = 0;
        while (m.find()) {
            if (m.start() < cursor || !startsStatement(source, m.start())) continue;
            int close = closing(source, m.end() - 1);
            if (close < 0) break;
            int next = close + 1;
            while (next < source.length() && Character.isWhitespace(source.charAt(next))) next++;
            if (next >= source.length() || source.charAt(next) != ';') continue;
            if (out == null) out = new StringBuilder(source.length() + 64);
            out.append(source, cursor, m.start()).append('(').append(source, m.start(), close + 1).append(')');
            cursor = close + 1;
        }
        if (out == null) return source;
        return out.append(source, cursor, source.length()).toString();
    }

    // the extensions the fragment shader enables, which the compute program is written without
    public static String copyExtensions(String fragment, String compute) {
        Matcher header = HEADER.matcher(fragment);
        Matcher version = VERSION.matcher(compute);
        if (!header.lookingAt() || !version.find()) return compute;
        StringBuilder extensions = new StringBuilder();
        for (String line : header.group().split("\n")) {
            if (line.trim().matches("#\\s*extension\\b.*") && !compute.contains(line.trim())) extensions.append(line.trim()).append('\n');
        }
        if (extensions.length() == 0) return compute;
        return compute.substring(0, version.end()) + extensions + compute.substring(version.end());
    }

    // the compute program still assigns the outputs of the fragment shader: they become globals there
    public static String declareOutputs(String fragment, String compute) {
        StringBuilder globals = new StringBuilder();
        Matcher m = OUTPUT.matcher(fragment);
        while (m.find()) {
            if (Pattern.compile("\\b" + m.group(1) + "\\s+" + m.group(2) + "\\s*;").matcher(compute).find()) continue;
            globals.append(m.group(1)).append(' ').append(m.group(2)).append(";\n");
        }
        int at = compute.indexOf("local_size_x");
        if (globals.length() == 0 || at < 0 || compute.indexOf('\n', at) < 0) return compute;
        at = compute.indexOf('\n', at) + 1;
        return compute.substring(0, at) + globals + compute.substring(at);
    }

    // the drawn program writes no image: what it still declares is read only, and so is a written image it
    // still names (imageSize), declared there again
    public static String readonlyImages(String fragment, String raster, Set<String> written) {
        StringBuilder declarations = new StringBuilder();
        for (String name : written) {
            if (!Pattern.compile("\\b" + Pattern.quote(name) + "\\b").matcher(raster).find()) continue;
            Matcher m = DECLARATION.matcher(fragment);
            while (m.find()) {
                if (!m.group(3).equals(name) || !declares(m.group(1))) continue;
                String before = m.group(1);
                int comment = before.lastIndexOf("*/");
                before = (comment < 0 ? before : before.substring(comment + 2)).trim();
                if (!before.matches(".*\\breadonly\\b.*")) before += " readonly";
                declarations.append(before).append(' ').append(fragment, m.start(2), m.end()).append('\n');
                break;
            }
        }
        StringBuilder out = new StringBuilder(raster.length() + declarations.length() + 64);
        Matcher header = HEADER.matcher(raster);
        int cursor = header.lookingAt() ? header.end() : 0;
        out.append(raster, 0, cursor).append(declarations);
        Matcher m = DECLARATION.matcher(raster);
        while (m.find()) {
            if (m.start(2) < cursor || !declares(m.group(1)) || m.group(1).matches(".*\\breadonly\\b.*")) continue;
            out.append(raster, cursor, m.start(2)).append("readonly ");
            cursor = m.start(2);
        }
        return out.append(raster, cursor, raster.length()).toString();
    }

    // the text before the type of an image is that of a uniform declaration, not a comment
    private static boolean declares(String before) {
        return !before.contains("//") && before.matches(".*\\buniform\\b.*");
    }

    private static boolean startsStatement(String source, int at) {
        int i = previous(source, at);
        if (i < 0) return true;
        char c = source.charAt(i);
        if (c == ';' || c == '{' || c == '}' || c == ')' || c == ':') return true;
        return i >= 3 && source.startsWith("else", i - 3) && (i < 4 || !Character.isJavaIdentifierPart(source.charAt(i - 4)));
    }

    // index of the last character before at that is neither a space nor in a comment, -1 when there is none
    private static int previous(String source, int at) {
        int i = at - 1;
        while (true) {
            while (i >= 0 && Character.isWhitespace(source.charAt(i))) i--;
            if (i < 0) return -1;
            if (i > 0 && source.charAt(i) == '/' && source.charAt(i - 1) == '*') {
                int open = source.lastIndexOf("/*", i - 2);
                if (open < 0) return i;
                i = open - 1;
                continue;
            }
            int comment = source.indexOf("//", source.lastIndexOf('\n', i) + 1);
            if (comment < 0 || comment >= i) return i;
            i = comment - 1;
        }
    }

    // index of the parenthesis that closes the one at open, -1 when the source ends first
    private static int closing(String source, int open) {
        int depth = 0;
        for (int i = open; i < source.length(); i++) {
            char c = source.charAt(i);
            if (c == '(') depth++;
            else if (c == ')' && --depth == 0) return i;
        }
        return -1;
    }
}
