package obs07.photonics.runtime;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL33;

import obs07.photonics.core.Boot;

// Where a whole frame goes on the graphics card: a timestamp is queried each time the frame enters a new
// part (the passes of the pack by name, the shadow map, the world, the passes of the mod, the screen), and
// the time between two of them belongs to the part that began at the first. The stamps are in the order
// the graphics card runs the commands, so the parts add up to the frame; a part where the processor is the
// slower one shows the time the graphics card waited for it. The loader announces about a hundred empty
// compute passes per stage: they count as one part, and a part announced twice in a row is one part.
public final class FrameTimer {

    private static final int SLOTS = 8, MARKS = 256;
    // the parts the mod announces itself, in frame order
    private static final String[] FIXED = { "shadow", "world", "hand", "translucent", "composites", "final", "screen" };

    private final int[][] queries = new int[SLOTS][MARKS];
    private final int[][] parts = new int[SLOTS][MARKS];
    private final int[] counts = new int[SLOTS];
    private final boolean[] pending = new boolean[SLOTS];
    private final List<String> names = new ArrayList<>();
    // by the name a part is announced with, and by the name it is shown with
    private final HashMap<String, Integer> ids = new HashMap<>(), shown = new HashMap<>();
    private long[] sum = new long[64];
    private int frames, slot = -1, current = -1, measured;
    private long dropped;
    private boolean created, off, listed;
    private String last = "not measured yet";

    // the start of a frame, on the render thread: the frame before it ends here
    void begin(String part) {
        if (off) return;
        if (!created) create();
        if (off) return;
        if (slot >= 0) {
            // closes the last part of the frame before
            GL33.glQueryCounter(queries[slot][counts[slot]++], GL33.GL_TIMESTAMP);
            pending[slot] = true;
        }
        collect();
        slot = -1;
        for (int i = 0; i < SLOTS; i++) {
            if (!pending[i]) {
                slot = i;
                counts[i] = 0;
                break;
            }
        }
        current = -1;
        mark(part);
    }

    // from here on the frame is in this part
    public void mark(String part) {
        if (slot < 0) return;
        Integer id = ids.get(part);
        if (id == null) id = register(part);
        if (id == current) return;
        if (counts[slot] >= MARKS - 1) {
            dropped++;
            return;
        }
        current = id;
        parts[slot][counts[slot]] = id;
        GL33.glQueryCounter(queries[slot][counts[slot]++], GL33.GL_TIMESTAMP);
    }

    private Integer register(String part) {
        String name = label(part);
        Integer id = shown.get(name);
        if (id == null) {
            shown.put(name, id = names.size());
            names.add(name);
            if (names.size() > sum.length) sum = java.util.Arrays.copyOf(sum, sum.length * 2);
        }
        ids.put(part, id);
        return id;
    }

    // the name a part is shown with: iris_begin_compute92 is "begin compute", iris_composite5 is "composite5"
    static String label(String part) {
        String name = part.startsWith("iris_") ? part.substring(5) : part;
        int at = name.lastIndexOf("_compute");
        if (at > 0) {
            int digits = at + 8;
            while (digits < name.length() && Character.isDigit(name.charAt(digits))) digits++;
            if (digits == name.length()) name = name.substring(0, at) + " compute";
        }
        return name;
    }

    private void create() {
        created = true;
        while (GL11.glGetError() != GL11.GL_NO_ERROR) {
            // start from a clean error state
        }
        for (int[] frame : queries) for (int i = 0; i < frame.length; i++) frame[i] = GL15.glGenQueries();
        GL33.glQueryCounter(queries[0][0], GL33.GL_TIMESTAMP);
        int error = GL11.glGetError();
        if (error != GL11.GL_NO_ERROR) {
            off = true;
            last = "not measured";
            Boot.LOG.warn("The parts of a frame are not measured: OpenGL error 0x{}", Integer.toHexString(error));
        }
    }

    private void collect() {
        for (int i = 0; i < SLOTS; i++) {
            if (!pending[i]) continue;
            int n = counts[i];
            if (GL15.glGetQueryObjecti(queries[i][n - 1], GL15.GL_QUERY_RESULT_AVAILABLE) == 0) continue;
            long previous = GL33.glGetQueryObjectui64(queries[i][0], GL15.GL_QUERY_RESULT);
            for (int m = 1; m < n; m++) {
                long now = GL33.glGetQueryObjectui64(queries[i][m], GL15.GL_QUERY_RESULT);
                sum[parts[i][m - 1]] += Math.max(0, now - previous);
                previous = now;
            }
            frames++;
            measured++;
            pending[i] = false;
        }
    }

    // closes the window: the mean time of each part per frame since the last call, in the order they come
    void roll() {
        if (off || frames == 0) return;
        double total = 0;
        for (int i = 0; i < names.size(); i++) total += sum[i];
        StringBuilder out = new StringBuilder(String.format(Locale.ROOT, "%.1f ms (%.0f fps):", total / 1e6 / frames, frames * 1e9 / Math.max(total, 1)));
        for (int i = 0; i < names.size(); i++) {
            double ms = sum[i] / 1e6 / frames;
            if (ms >= 0.05) out.append(String.format(Locale.ROOT, " %s %.2f", names.get(i), ms));
            sum[i] = 0;
        }
        if (dropped > 0) out.append(" (").append(dropped).append(" parts too many to time)");
        frames = 0;
        last = out.toString();
        if (!listed && measured >= 120) {
            listed = true;
            StringBuilder missing = new StringBuilder();
            for (String part : FIXED) if (!shown.containsKey(part)) missing.append(missing.length() > 0 ? ", " : "").append(part);
            Boot.LOG.info(
                "Frame parts timed: {}; never reached: {}; {} left out for want of room",
                String.join(", ", names),
                missing.length() > 0 ? missing : "none",
                dropped);
        }
    }

    String report() {
        return last;
    }

    // the context is going away or the pipeline changed: nothing pending is read any more
    void reset() {
        java.util.Arrays.fill(pending, false);
        slot = -1;
        current = -1;
        measured = 0;
        listed = false;
    }
}
