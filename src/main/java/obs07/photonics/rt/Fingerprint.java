package obs07.photonics.rt;

import java.util.Arrays;

// Identity of a captured block model: a hash of its quads that does not depend on their order.
public final class Fingerprint {

    private long[] quads = new long[32];
    private int count;

    public void begin() {
        count = 0;
    }

    public int quads() {
        return count;
    }

    // positions in blocks, colours as the renderer wrote them
    public void quad(float[] x, float[] y, float[] z, float[] u, float[] v, int[] color) {
        long h = 0x9E3779B97F4A7C15L;
        for (int i = 0; i < 4; i++) {
            // to a quarter of a voxel: coarse enough for float noise at large world coordinates,
            // fine enough for anything a 16^3 model can show
            h = mix(h ^ Math.round(x[i] * 64f));
            h = mix(h ^ Math.round(y[i] * 64f));
            h = mix(h ^ Math.round(z[i] * 64f));
            h = mix(h ^ Math.round(u[i] * 32768f));
            h = mix(h ^ Math.round(v[i] * 32768f));
            h = mix(h ^ color[i]);
        }
        if (count == quads.length) quads = Arrays.copyOf(quads, count * 2);
        quads[count++] = h;
    }

    private static long mix(long h) {
        h ^= h >>> 33;
        h *= 0xFF51AFD7ED558CCDL;
        h ^= h >>> 29;
        return h;
    }

    // never 0, so that 0 can mean "nothing captured"
    public long value() {
        long sum = count;
        for (int i = 0; i < count; i++) sum += mix(quads[i] + 0x632BE59BD9B4E019L);
        return sum == 0 ? 1 : sum;
    }

    public long[] sortedQuads() {
        long[] sorted = Arrays.copyOf(quads, count);
        Arrays.sort(sorted);
        return sorted;
    }

    // true when every quad of a is also in b: a is b with some faces culled
    public static boolean subset(long[] a, long[] b) {
        int j = 0;
        for (long quad : a) {
            while (j < b.length && b[j] < quad) j++;
            if (j == b.length || b[j] != quad) return false;
        }
        return true;
    }
}
