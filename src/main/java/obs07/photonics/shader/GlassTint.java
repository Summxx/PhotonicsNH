package obs07.photonics.shader;

// trace_ray's tint makes dark half-alpha glass stop all light. glass.floor keeps at least
// glass.floor.level x (1 - alpha) of it, in the pack's hue.
public final class GlassTint {

    public static final String FILE = "ph_raytracing.glsl";
    static final String FUNCTION = "ph_glass_floor";

    private static final String TARGET = "result_tint_color";
    private static final String TRACE = "void trace_ray(";

    static String definition(float level) {
        return "\n// glass never stops more light than the screen hides behind it\n"
        + "vec3 " + FUNCTION + "(vec3 tint, float alpha) {\n"
        + "    float least = " + String.format(java.util.Locale.ROOT, "%.3f", level) + " * (1.0 - clamp(alpha, 0.0, 1.0));\n"
        + "    float lum = dot(max(tint, vec3(0.0)), vec3(0.2126, 0.7152, 0.0722));\n"
        + "    if (lum >= least) return tint;\n"
        + "    if (lum < 0.001) return vec3(least);\n"
        + "    return min(tint * (least / lum), vec3(1.0));\n"
        + "}\n\n";
    }

    private GlassTint() {}

    // the source of ph_raytracing.glsl with every tint of trace_ray floored; unchanged when its shape is not known
    public static String patch(String source) {
        if (source == null || source.contains(FUNCTION)) return source;
        int trace = source.indexOf(TRACE);
        if (trace < 0) return source;
        StringBuilder out = new StringBuilder(source.length() + 512);
        int from = trace, copied = 0, wrapped = 0;
        while (true) {
            int at = source.indexOf(TARGET, from);
            if (at < 0) break;
            int op = skipSpace(source, at + TARGET.length());
            if (!source.startsWith("*=", op)) {
                from = at + TARGET.length();
                continue;
            }
            int start = skipSpace(source, op + 2);
            int end = statementEnd(source, start);
            if (end < 0) return source;
            out.append(source, copied, start).append(FUNCTION).append('(').append(source, start, end).append(", color.a)");
            copied = end;
            from = end;
            wrapped++;
        }
        if (wrapped == 0) return source;
        out.append(source, copied, source.length());
        out.insert(trace, definition(Tuning.glassFloorLevel));
        return out.toString();
    }

    private static int skipSpace(String s, int i) {
        while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++;
        return i;
    }

    // index of the ';' that ends an expression starting at start, -1 when parentheses do not close first
    private static int statementEnd(String s, int start) {
        int depth = 0;
        for (int i = start; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '(') depth++;
            else if (c == ')' && --depth < 0) return -1;
            else if (c == ';' && depth == 0) return i;
            else if ((c == '{' || c == '}') && depth == 0) return -1;
        }
        return -1;
    }
}
