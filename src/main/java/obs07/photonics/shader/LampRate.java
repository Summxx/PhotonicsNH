package obs07.photonics.shader;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

// lamp.rate: lamps and indirect rays traced one frame out of rate, 8 px tiles in turn, the others keep their history.
// New histories trace every frame; off-turn pixels only add rays to cells that had few.
public final class LampRate {

    // rounds of a history traced every frame whatever the turn
    public static final int YOUNG = 3;
    // count below which a cell of the indirect light takes rays from pixels off their turn
    public static final int FRESH = 64;

    private static final Pattern PROCESS = Pattern.compile("void\\s+ph_process_direct\\s*\\(");
    private static final Pattern MAIN = Pattern.compile("void\\s+main\\s*\\(");
    private static final Pattern ROUND = Pattern.compile(
        "for\\s*\\(\\s*int\\s+i\\s*=\\s*0\\s*,\\s*ph_rays\\s*=\\s*0\\s*;\\s*i\\s*<\\s*\\d+\\s*&&\\s*ph_rays\\s*<\\s*\\d+\\s*&&\\s*ph_place\\s*<\\s*light_count\\s*;");
    private static final Pattern INDIRECT = Pattern.compile("void\\s+sample_indirect\\s*\\(\\s*\\)\\s*\\{");
    private static final Pattern CALL = Pattern.compile("if\\s*\\(\\s*!\\s*onEdge\\s*\\)\\s*sample_indirect\\s*\\(\\s*\\)\\s*;");
    private static final Pattern CAP = Pattern.compile("\\bw\\s*<\\s*2048u?\\b");

    private LampRate() {}

    // rate: frames between two traces of a pixel (1 leaves the pass as it is); the lamp blend must be applied
    public static String apply(String source, int rate) {
        return apply(source, rate, true, true);
    }

    // indirect: the indirect rays also go by turns (false: every frame, as before)
    public static String apply(String source, int rate, boolean indirect) {
        return apply(source, rate, true, indirect);
    }

    // lamps, indirect: which of the two go by turns, each only where its statements are found
    public static String apply(String source, int rate, boolean lamps, boolean indirect) {
        if (source == null || rate <= 1) return source;
        lamps &= ROUND.matcher(source).find();
        indirect &= indirects(source);
        if (!lamps && !indirect) return source;
        Matcher at = PROCESS.matcher(source);
        if (!at.find()) {
            at = MAIN.matcher(source);
            if (!at.find()) return source;
        }
        String due = "bool ph_due() {\n"
            + "    uvec2 t = uvec2(gl_FragCoord.xy) >> 3u;\n"
            + "    uint h = t.x * 0x8da6b343u ^ t.y * 0xd8163841u;\n"
            + "    h ^= h >> 16u;\n"
            + "    h *= 0x7feb352du;\n"
            + "    h ^= h >> 15u;\n"
            + "    return (h + uint(frameCounter)) % " + rate + "u == 0u;\n"
            + "}\n\n";
        String out = source.substring(0, at.start()) + due + source.substring(at.start());
        if (lamps) {
            Matcher round = ROUND.matcher(out);
            round.find();
            out = out.substring(0, round.start()) + "if (ph_rounds < " + YOUNG + " || ph_due()) " + out.substring(round.start());
        }
        return indirect ? indirect(out) : out;
    }

    // the indirect rays: a copy of sample_indirect for the pixels off their turn, rays only into fresh cells
    private static String indirect(String source) {
        Matcher def = INDIRECT.matcher(source);
        def.find();
        int end = closing(source, def.end() - 1);
        String body = source.substring(def.end(), end + 1);
        Matcher cap = CAP.matcher(body);
        cap.find();
        String touch = "\n\nbool ph_fresh() {\n"
            + "    ivec3 read = ph_read(world_pos, block_normal, previous_modelview_projection, previous_world_camera_position);\n"
            + "    return imageLoad(gi_w, read).x < " + FRESH + "u;\n"
            + "}\n\n"
            + "void ph_touch_indirect() {" + body.substring(0, cap.end()) + " && ph_fresh()" + body.substring(cap.end());
        String out = source.substring(0, end + 1) + touch + source.substring(end + 1);
        return CALL.matcher(out).replaceFirst("if (!onEdge) { if (ph_due()) sample_indirect(); else ph_touch_indirect(); }");
    }

    public static boolean applies(String source) {
        return source != null && PROCESS.matcher(source).find() && ROUND.matcher(source).find();
    }

    // the call and the function of the indirect rays, with the cap of a cell
    public static boolean indirects(String source) {
        if (source == null || !CALL.matcher(source).find()) return false;
        Matcher def = INDIRECT.matcher(source);
        if (!def.find()) return false;
        int end = closing(source, def.end() - 1);
        return end > 0 && CAP.matcher(source.substring(def.end(), end + 1)).find();
    }

    // true when the indirect rays also go by turns
    public static boolean slowsIndirect(String source) {
        return source != null && source.contains("ph_touch_indirect();");
    }

    private static int closing(String source, int open) {
        int depth = 0;
        for (int i = open; i < source.length(); i++) {
            char c = source.charAt(i);
            if (c == '{') depth++;
            else if (c == '}' && --depth == 0) return i;
        }
        return -1;
    }
}
