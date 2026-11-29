package obs07.photonics.rt;

import java.util.Random;

// The lamp light of a strip of floor while the view slides over it, as a turning camera makes it slide: the
// history of each pixel is read where the pixel was a frame ago, between two pixels of the frame before
// (ph_get_mixed of the pass, or ph_history of the mod), new pixels come in at the leading edge, and what is
// shown goes through the pass that spreads the light (Upsample). Measures the grain of what is shown.
final class MotionLab {

    final LampLab lab;
    final int width, height;
    // size of a pixel on the floor, in blocks
    final float pixel;
    final double x0, z0, y;
    // the mod's way of carrying a history, pixels counted by their rounds in the spread, reach for short histories
    boolean carry;
    float young;
    // how much a pixel in its first rounds takes from the pixels around the place it had (0: nothing)
    float share;
    private LampLab.History[][] now, before;
    private double shift;
    private int frame = 7000;
    private final Random random = new Random(11);
    private static final float[] UP = { 0f, 1f, 0f };

    MotionLab(LampLab lab, int width, int height, float pixel, double x0, double y, double z0) {
        this.lab = lab;
        this.width = width;
        this.height = height;
        this.pixel = pixel;
        this.x0 = x0;
        this.y = y;
        this.z0 = z0;
        now = new LampLab.History[height][width];
        before = new LampLab.History[height][width];
    }

    private float[] place(int i, int j, double at) {
        return lab.scene.rt(x0 + (i + at) * pixel, y - 0.01, z0 + j * pixel);
    }

    private static boolean held(LampLab.History h) {
        return h != null && h.soft[3] >= 0.004f && h.soft[3] <= 0.75f;
    }

    // one frame; the view moves by this many pixels over the floor first
    void frame(double move) {
        LampLab.History[][] swap = before;
        before = now;
        now = swap;
        double old = shift;
        shift += move;
        for (int j = 0; j < height; j++) {
            for (int i = 0; i < width; i++) {
                float[] p = place(i, j, shift);
                double centre = i + move;
                int base = (int) Math.floor(centre);
                float f = (float) (centre - base);
                LampLab.History a = base >= 0 && base < width ? before[j][base] : null;
                LampLab.History b = base + 1 >= 0 && base + 1 < width ? before[j][base + 1] : null;
                if (!held(a)) a = null;
                if (!held(b)) b = null;
                LampLab.History h = new LampLab.History();
                h.x = i;
                h.y = j;
                if (a != null || b != null) {
                    if (carry) carried(h, a, b, f, p, place(base, j, old), place(base + 1, j, old));
                    else mixed(h, a, b, f);
                    if (share > 0f) shared(h, (int) Math.floor(centre + 0.5), j);
                }
                lab.frame(h, p, UP, random, frame);
                now[j][i] = h;
            }
        }
        frame++;
    }

    // ph_mixNullable4: everything a pixel holds is averaged
    private static void mixed(LampLab.History h, LampLab.History a, LampLab.History b, float f) {
        if (a == null) f = 1f;
        else if (b == null) f = 0f;
        for (int c = 0; c < 4; c++) {
            h.direct[c] = (a == null ? 0f : a.direct[c] * (1f - f)) + (b == null ? 0f : b.direct[c] * f);
            h.soft[c] = (a == null ? 0f : a.soft[c] * (1f - f)) + (b == null ? 0f : b.soft[c] * f);
        }
    }

    // ph_history
    private static void carried(LampLab.History h, LampLab.History a, LampLab.History b, float f, float[] p, float[] pa, float[] pb) {
        float total = 0f, rounds = 0f, seen = 0f, best = 0f;
        float[] mean = new float[3], turn = new float[4];
        for (int i = 0; i < 2; i++) {
            LampLab.History s = i == 0 ? a : b;
            if (s == null) continue;
            float w = 0.0001f + (i == 0 ? 1f - f : f);
            float n = Math.max(1f, Math.min(16f, s.soft[3] * 128f));
            for (int c = 0; c < 3; c++) mean[c] += w * n * (s.soft[c] + s.direct[c]);
            total += w * n;
            rounds += w * s.soft[3];
            seen += w;
            float[] at = i == 0 ? pa : pb;
            boolean same = Math.floor(at[0] / 8f) == Math.floor(p[0] / 8f) && Math.floor(at[1] / 8f) == Math.floor(p[1] / 8f)
                && Math.floor(at[2] / 8f) == Math.floor(p[2] / 8f);
            if (w > best && same) {
                best = w;
                turn = s.direct;
            }
        }
        for (int c = 0; c < 3; c++) {
            h.direct[c] = turn[c];
            h.soft[c] = mean[c] / total - turn[c];
        }
        h.direct[3] = turn[3];
        h.soft[3] = rounds / seen;
    }

    private static final float SHARED = obs07.photonics.shader.LampBlend.SHARED;

    // the end of ph_history: a pixel with few rounds leans on its neighbours of the frame before
    private void shared(LampLab.History h, int x, int y) {
        float rounds = h.soft[3] * 128f;
        if (rounds >= SHARED) return;
        // less and less as the pixel gathers rounds of its own
        float lean = share * Math.min(1f, (SHARED - rounds) / (SHARED - 1f) * 2f);
        float mine = Math.max(1f, rounds), total = mine;
        float[] mean = new float[3];
        for (int c = 0; c < 3; c++) mean[c] = mine * (h.soft[c] + h.direct[c]);
        int reach = 2 + (frame & 1);
        boolean cross = (frame & 2) == 0;
        for (int k = 0; k < 4; k++) {
            int dx = cross ? (k == 0 ? reach : k == 1 ? -reach : 0) : ((k & 1) == 0 ? reach : -reach);
            int dy = cross ? (k == 2 ? reach : k == 3 ? -reach : 0) : (k < 2 ? reach : -reach);
            int qx = x + dx, qy = y + dy;
            if (qx < 0 || qy < 0 || qx >= width || qy >= height) continue;
            LampLab.History s = before[qy][qx];
            if (!held(s)) continue;
            float n = lean * Math.max(1f, Math.min(16f, s.soft[3] * 128f));
            for (int c = 0; c < 3; c++) mean[c] += n * (s.soft[c] + s.direct[c]);
            total += n;
        }
        for (int c = 0; c < 3; c++) h.soft[c] = mean[c] / total - h.direct[c];
    }

    // what the screen shows: the spread pass with a reach of two pixels, and its wider average for short histories
    float[][] shown() {
        float[][] light = new float[height][width];
        float[][] rounds = new float[height][width];
        for (int j = 0; j < height; j++) {
            for (int i = 0; i < width; i++) {
                light[j][i] = LampLab.luminance(LampLab.shown(now[j][i]));
                rounds[j][i] = Math.max(1f, Math.min(16f, now[j][i].soft[3] * 128f));
            }
        }
        float[][] out = new float[height][width];
        for (int j = 0; j < height; j++) {
            for (int i = 0; i < width; i++) {
                float sum = 0f, total = 0f, age = 0f, seen = 0f;
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        int x = Math.max(0, Math.min(width - 1, i + dx)), yy = Math.max(0, Math.min(height - 1, j + dy));
                        float w = (1f - Math.abs(dx) / 2f) * (1f - Math.abs(dy) / 2f);
                        if (young > 0f) {
                            age += w * rounds[yy][x];
                            seen += w;
                            w *= rounds[yy][x];
                        }
                        sum += w * light[yy][x];
                        total += w;
                    }
                }
                if (young > 0f && age < 12f * seen) {
                    float wide = young * (1f - (age / seen - 1f) / 11f);
                    float turn = ((i & 1) + 2 * (j & 1)) * 0.6f;
                    for (int k = 0; k < 12; k++) {
                        double a = k * 2.3999632 + turn, r = wide * Math.sqrt((k + 0.5) / 12.0);
                        int x = (int) Math.floor(i + r * Math.cos(a) + 0.5), yy = (int) Math.floor(j + r * Math.sin(a) + 0.5);
                        if (x < 0 || yy < 0 || x >= width || yy >= height) continue;
                        sum += rounds[yy][x] * light[yy][x];
                        total += rounds[yy][x];
                    }
                }
                out[j][i] = sum / total;
            }
        }
        return out;
    }

    // mean over the picture of the spread of each pixel and its eight neighbours
    static double grain(float[][] image) {
        int h = image.length, w = image[0].length;
        double total = 0;
        int n = 0;
        for (int j = 1; j < h - 1; j++) {
            for (int i = 1; i < w - 1; i++) {
                double sum = 0, squares = 0;
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        double v = image[j + dy][i + dx];
                        sum += v;
                        squares += v * v;
                    }
                }
                total += Math.sqrt(Math.max(0, squares / 9 - sum * sum / 81));
                n++;
            }
        }
        return total / n;
    }
}
