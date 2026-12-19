package obs07.photonics.shader;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// Rules for the virtual /photonics/ include folder.
public final class Includes {

    public static final String PREFIX = "/photonics/";
    private static final String FORWARD = "//#forward";
    private static final Pattern FUNCTION = Pattern.compile("(\\w+\\s+\\w+\\(.*\\))\\s*\\{");

    private Includes() {}

    // path relative to /photonics/, or null for any other pack path
    public static String relative(String packPath) {
        if (!packPath.startsWith(PREFIX) || packPath.length() == PREFIX.length()) return null;
        return packPath.substring(PREFIX.length());
    }

    // these two always come from the mod, a pack only ships placeholders for them
    public static boolean alwaysFromMod(String relative) {
        return "photonics.glsl".equals(relative) || "ph_samplers.glsl".equals(relative);
    }

    // what to serve for a /photonics/ file, null to let the pack's own file (or its absence) through
    public static String resolve(OfficialJar jar, String relative, boolean packHasFile) {
        if (packHasFile && !alwaysFromMod(relative)) return null;
        String source = jar.shader(relative);
        if (source == null) return null;
        if (Tuning.glassFloor && GlassTint.FILE.equals(relative)) source = GlassTint.patch(source);
        source = forward(source);
        return HwTrace.on() ? HwTrace.wrap(relative, source) : source;
    }

    public interface Reader {

        // text of a pack path, null when no such file
        String read(String path) throws java.io.IOException;
    }

    private static final Pattern INCLUDE = Pattern.compile("(?m)^[ \\t]*#[ \\t]*include[ \\t]+\"([^\"]+)\"");

    // follows every #include from a file: the first path that cannot be read, null when all are there
    public static String missing(String start, Reader reader) throws java.io.IOException {
        Set<String> seen = new LinkedHashSet<>();
        java.util.ArrayDeque<String> queue = new java.util.ArrayDeque<>();
        queue.add(start);
        while (!queue.isEmpty()) {
            String path = queue.poll();
            if (!seen.add(path)) continue;
            String source = reader.read(path);
            if (source == null) return path;
            Matcher matcher = INCLUDE.matcher(source);
            while (matcher.find()) queue.add(absolute(path, matcher.group(1)));
        }
        return null;
    }

    // an include as written in a file, as an absolute pack path
    static String absolute(String from, String include) {
        String joined = include.startsWith("/") ? include : from.substring(0, from.lastIndexOf('/') + 1) + include;
        java.util.ArrayDeque<String> parts = new java.util.ArrayDeque<>();
        for (String part : joined.split("/")) {
            if (part.isEmpty() || part.equals(".")) continue;
            if (part.equals("..")) parts.pollLast();
            else parts.add(part);
        }
        return "/" + String.join("/", parts);
    }

    // replaces the //#forward marker by a declaration of every function the file defines
    public static String forward(String source) {
        if (!source.contains(FORWARD)) return source;
        Set<String> declarations = new LinkedHashSet<>();
        Matcher matcher = FUNCTION.matcher(source);
        while (matcher.find()) declarations.add(matcher.group(1) + ";");
        return source.replace(FORWARD, String.join("\n", declarations));
    }
}
