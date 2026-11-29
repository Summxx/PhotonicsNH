package obs07.photonics.shader;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

// What the mod reads in a pack's block.properties besides what the loader resolves.
public final class PackBlockIds {

    private static final Pattern ENTRY = Pattern.compile("^\\s*block\\.(\\d+)\\s*[=:](.*)$");
    private static final Pattern LIGHT = Pattern.compile("(?:^|\\s)(?:minecraft:)?light:level=(\\d+)(?=\\s|$)");

    private PackBlockIds() {}

    // ids the pack gives to "a light source of level N" (the vanilla light block), index = level, 0 = none.
    // The reflections of a pack decide from the block id whether a voxel glows; emitters the pack does
    // not list borrow these ids.
    public static int[] lightLevelIds(String blockProperties) {
        int[] ids = new int[16];
        if (blockProperties == null) return ids;
        StringBuilder logical = new StringBuilder();
        for (String raw : blockProperties.split("\\r?\\n")) {
            String line = raw.trim();
            if (line.endsWith("\\")) {
                logical.append(line, 0, line.length() - 1).append(' ');
                continue;
            }
            logical.append(line);
            Matcher entry = ENTRY.matcher(logical);
            if (entry.matches()) {
                Matcher light = LIGHT.matcher(entry.group(2));
                while (light.find()) {
                    try {
                        int level = Integer.parseInt(light.group(1));
                        if (level >= 1 && level <= 15 && ids[level] == 0) ids[level] = Integer.parseInt(entry.group(1));
                    } catch (NumberFormatException e) {
                        // not an id
                    }
                }
            }
            logical.setLength(0);
        }
        return ids;
    }

    // the id to write for an emitter of this level that the pack does not know, -1 when it offers none
    public static int forLevel(int[] ids, int level) {
        if (ids == null || level <= 0) return -1;
        int id = ids[Math.min(level, 15)];
        return id != 0 ? id : -1;
    }
}
