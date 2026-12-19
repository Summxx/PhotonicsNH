package obs07.photonics.rt;

// One texel of an animated sprite averaged over its frames. In: ARGB frames, out: ABGR like the atlas readers.
// labPBR emission (alpha 1..254) is averaged with non-emitting frames as 0.
public final class AnimatedTexel {

    private AnimatedTexel() {}

    public static int average(int[][] frames, int at, boolean specular) {
        long a = 0, r = 0, g = 0, b = 0;
        float emission = 0f;
        for (int[] frame : frames) {
            int c = frame[at], alpha = c >>> 24;
            a += alpha;
            r += c >> 16 & 0xff;
            g += c >> 8 & 0xff;
            b += c & 0xff;
            if (alpha > 0 && alpha < 255) emission += alpha / 254f;
        }
        int n = frames.length;
        int alpha = (int) (a / n);
        if (specular) {
            emission /= n;
            alpha = emission > 0f ? Math.max(1, Math.min(254, Math.round(emission * 254f))) : frames[0][at] >>> 24;
        }
        return alpha << 24 | (int) (b / n) << 16 | (int) (g / n) << 8 | (int) (r / n);
    }
}
