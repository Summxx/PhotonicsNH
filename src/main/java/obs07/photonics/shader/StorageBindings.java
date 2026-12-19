package obs07.photonics.shader;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

// SDL GPU takes storage block bindings from the shader only, so the Photonics blocks get theirs written in.
public final class StorageBindings {

    // same order as the binding indices
    public static final String[] BLOCKS = { "root_uniform", "cb_block", "ph_light_list", "ph_light_list_mapping",
        "light_registry_block", "ph_bake_block", "ph_bake_epoch_block" };

    private static final Pattern DECLARATION = Pattern
        .compile("layout\\s*\\(\\s*(std430|std140)\\s*\\)((?:\\s+\\w+)*?\\s+buffer\\s+(\\w+)\\b)");

    private StorageBindings() {}

    public static String apply(String source, int[] indices) {
        if (source.indexOf("buffer") < 0) return source;
        Matcher m = DECLARATION.matcher(source);
        StringBuffer out = null;
        while (m.find()) {
            int block = indexOf(m.group(3));
            if (block < 0 || block >= indices.length) continue;
            if (out == null) out = new StringBuffer(source.length() + 64);
            m.appendReplacement(out, Matcher.quoteReplacement("layout(" + m.group(1) + ", binding = " + indices[block] + ")" + m.group(2)));
        }
        if (out == null) return source;
        m.appendTail(out);
        return out.toString();
    }

    private static int indexOf(String name) {
        for (int i = 0; i < BLOCKS.length; i++) if (BLOCKS[i].equals(name)) return i;
        return -1;
    }
}
