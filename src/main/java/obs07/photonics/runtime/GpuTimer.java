package obs07.photonics.runtime;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL33;

import obs07.photonics.core.Boot;

// GPU time of each pass: a timestamp is queried before, between and after them, and read back a few
// frames later, when the graphics card has it.
final class GpuTimer {

    private static final int SLOTS = 4;

    private final int passes;
    private final int[][] queries;
    private final boolean[] pending = new boolean[SLOTS];
    private final long[] sum;
    private final double[] last;
    private int slot = -1, cursor, frames;
    private boolean off;

    GpuTimer(int passes) {
        this.passes = passes;
        this.queries = new int[SLOTS][passes + 1];
        this.sum = new long[passes];
        this.last = new double[passes];
        while (GL11.glGetError() != GL11.GL_NO_ERROR) {
            // start from a clean error state
        }
        for (int[] frame : queries) for (int i = 0; i < frame.length; i++) frame[i] = GL15.glGenQueries();
        GL33.glQueryCounter(queries[0][0], GL33.GL_TIMESTAMP);
        int error = GL11.glGetError();
        if (error != GL11.GL_NO_ERROR) {
            off = true;
            Boot.LOG.warn("GPU time of the Photonics passes is not measured: OpenGL error 0x{}", Integer.toHexString(error));
        }
    }

    // before the first pass
    void begin() {
        slot = -1;
        if (off) return;
        collect();
        for (int i = 0; i < SLOTS; i++) {
            if (!pending[i]) {
                slot = i;
                break;
            }
        }
        cursor = 0;
        mark();
    }

    // after each pass
    void mark() {
        if (slot < 0 || cursor > passes) return;
        GL33.glQueryCounter(queries[slot][cursor++], GL33.GL_TIMESTAMP);
        if (cursor > passes) pending[slot] = true;
    }

    private void collect() {
        for (int i = 0; i < SLOTS; i++) {
            if (!pending[i]) continue;
            if (GL15.glGetQueryObjecti(queries[i][passes], GL15.GL_QUERY_RESULT_AVAILABLE) == 0) continue;
            long previous = GL33.glGetQueryObjectui64(queries[i][0], GL15.GL_QUERY_RESULT);
            for (int p = 0; p < passes; p++) {
                long now = GL33.glGetQueryObjectui64(queries[i][p + 1], GL15.GL_QUERY_RESULT);
                sum[p] += Math.max(0, now - previous);
                previous = now;
            }
            frames++;
            pending[i] = false;
        }
    }

    // closes the reporting window; ms() gives its averages until the next call
    void roll() {
        for (int p = 0; p < passes; p++) {
            last[p] = frames == 0 ? 0 : sum[p] / 1e6 / frames;
            sum[p] = 0;
        }
        frames = 0;
    }

    double ms(int pass) {
        return last[pass];
    }

    boolean off() {
        return off;
    }

    void destroy() {
        for (int[] frame : queries) {
            for (int i = 0; i < frame.length; i++) {
                if (frame[i] != 0) GL15.glDeleteQueries(frame[i]);
                frame[i] = 0;
            }
        }
        off = true;
    }
}
