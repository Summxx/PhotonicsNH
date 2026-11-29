package obs07.photonics.shader;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// Turns "//ph_required: uniform <type> a, b;" lines into declarations of the names the source lacks.
// Works on preprocessed text, so it gives the same result whether or not that text came from a cache.
public final class RequiredUniforms {

    public static final String MARKER = "//ph_required:";

    private static final Pattern DECLARATION = Pattern.compile(
        "\\buniform\\s+(?:layout\\s*\\([^)]*\\)\\s*)?(?:(?:highp|mediump|lowp|readonly|writeonly|restrict|coherent|volatile)\\s+)*"
            + "\\w+\\s+([^;{}]*);");
    private static final Pattern REQUIRED = Pattern.compile("^//ph_required:\\s*uniform\\s+(\\S+)\\s+([^;]*);?\\s*$");
    private static final Pattern NAME = Pattern.compile("^\\s*(\\w+)");

    private RequiredUniforms() {}

    public static String apply(String source) {
        if (!source.contains(MARKER)) return source;
        Set<String> declared = declaredUniforms(source);
        String[] lines = source.split("\n", -1);
        boolean changed = false;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (!line.startsWith(MARKER)) continue;
            String text = line.endsWith("\r") ? line.substring(0, line.length() - 1) : line;
            Matcher matcher = REQUIRED.matcher(text);
            if (!matcher.matches()) continue;
            List<String> missing = new ArrayList<>();
            for (String name : matcher.group(2).split(",")) {
                name = name.trim();
                if (!name.isEmpty() && declared.add(name)) missing.add(name);
            }
            if (missing.isEmpty()) continue;
            lines[i] = "uniform " + matcher.group(1) + " " + String.join(", ", missing) + ";";
            changed = true;
        }
        return changed ? String.join("\n", lines) : source;
    }

    static Set<String> declaredUniforms(String source) {
        Set<String> names = new HashSet<>();
        Matcher matcher = DECLARATION.matcher(stripComments(source));
        while (matcher.find()) {
            // commas inside an initialiser do not separate declarators
            String list = matcher.group(1);
            int depth = 0, start = 0;
            for (int i = 0; i <= list.length(); i++) {
                char c = i < list.length() ? list.charAt(i) : ',';
                if (c == '(' || c == '[') depth++;
                else if (c == ')' || c == ']') depth--;
                else if (c == ',' && depth == 0) {
                    Matcher name = NAME.matcher(list.substring(start, i));
                    if (name.find()) names.add(name.group(1));
                    start = i + 1;
                }
            }
        }
        return names;
    }

    static String stripComments(String source) {
        StringBuilder out = new StringBuilder(source.length());
        int i = 0, n = source.length();
        while (i < n) {
            char c = source.charAt(i);
            if (c == '/' && i + 1 < n && source.charAt(i + 1) == '/') {
                while (i < n && source.charAt(i) != '\n') i++;
            } else if (c == '/' && i + 1 < n && source.charAt(i + 1) == '*') {
                int end = source.indexOf("*/", i + 2);
                i = end < 0 ? n : end + 2;
                out.append(' ');
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }
}
