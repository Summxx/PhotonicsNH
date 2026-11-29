package obs07.photonics.rt;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.util.Locale;

import org.junit.jupiter.api.Test;

// How the light of a neon tube ends next to the one of another tube: the pass as shipped, then with the
// statements the mod can put in it. Pictures and profiles go to build/lamp-blend.
class LampBlendTest {

    static final float[] UP = { 0f, 1f, 0f };

    static LampLab.Mode shipped() {
        return new LampLab.Mode("photonics");
    }

    // luminance on the floor along x, two blocks in front of the wall
    static float[] floorProfile(LampLab lab, double z, int frames) {
        float[] out = new float[(int) ((116.0 - 90.0) * 8)];
        for (int i = 0; i < out.length; i++) {
            out[i] = LampLab.luminance(lab.light(90.0 + (i + 0.5) / 8.0, 100.0, z, UP, frames, 31L * i));
        }
        return out;
    }

    static float max(float[] v) {
        float m = 0f;
        for (float f : v) m = Math.max(m, f);
        return m;
    }

    // largest change between two neighbours (an eighth of a block apart), as a share of the peak
    static float step(float[] v) {
        float m = 0f;
        for (int i = 1; i < v.length; i++) m = Math.max(m, Math.abs(v[i] - v[i - 1]));
        return m / max(v);
    }

    static String line(float[] v) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < v.length; i += 2) out.append(String.format(Locale.ROOT, "%.2f ", v[i]));
        return out.toString();
    }

    static LampLab.Mode lampSize() {
        LampLab.Mode mode = new LampLab.Mode("lamp-size");
        mode.jitter = 0.4f;
        return mode;
    }

    static LampLab.Mode blend(int rays, int rounds) {
        // the settings of the test instance when rounds is 16
        LampLab.Mode mode = new LampLab.Mode("blend");
        mode.jitter = 0.4f;
        mode.blend = true;
        mode.rays = rays;
        mode.rounds = rounds;
        mode.fade = true;
        return mode;
    }

    // spread between runs that differ by their random numbers, as a share of the peak: what shows as grain
    static float grain(LampLab lab, double z, int frames) {
        float[] a = floorProfile(lab, z, frames), b = new float[a.length];
        for (int i = 0; i < b.length; i++) {
            b[i] = LampLab.luminance(lab.light(90.0 + (i + 0.5) / 8.0, 100.0, z, UP, frames, 977L * i + 5));
        }
        double sum = 0;
        for (int i = 0; i < a.length; i++) sum += (a[i] - b[i]) * (a[i] - b[i]);
        return (float) Math.sqrt(sum / a.length / 2) / max(a);
    }

    // how much the light of a still pixel moves from frame to frame once its history is full, as a share of the peak
    static float flicker(LampLab lab, double x, double z, float peak) {
        float[] p = lab.scene.rt(x, 100.0 - 0.01, z);
        LampLab.History h = new LampLab.History();
        java.util.Random random = new java.util.Random(99);
        double sum = 0, squares = 0;
        int warm = 1200, measured = 400;
        h.x = 311;
        h.y = 127;
        for (int f = 0; f < warm + measured; f++) {
            lab.frame(h, p, UP, random, 5000 + f);
            if (f < warm) continue;
            float v = LampLab.luminance(LampLab.shown(h));
            sum += v;
            squares += v * v;
        }
        double mean = sum / measured;
        return (float) Math.sqrt(Math.max(0, squares / measured - mean * mean)) / peak;
    }

    @Test
    void picturesBeforeAndAfter() throws Exception {
        LampLab lab = new LampLab();
        File dir = new File("build/lamp-blend");
        int frames = Integer.getInteger("lab.frames", 150);
        LampLab.Mode after = blend(3, 16);
        after.samples = 40;
        for (LampLab.Mode mode : new LampLab.Mode[] { shipped(), lampSize(), blend(3, 16), after }) {
            lab.use(mode);
            lab.picture(new File(dir, mode.name + "-" + mode.samples + ".png"), 300, 190, frames);
            long rays = lab.rays;
            float[] floor = floorProfile(lab, 107.5, frames);
            System.out.println(mode.name + " " + mode.samples + ": floor at z=107.5 " + line(floor));
            System.out.println(String.format(Locale.ROOT, "%s %d: largest step %.3f of the peak, grain %.4f, %.2f rays per pixel and frame in the picture",
                mode.name, mode.samples, step(floor), grain(lab, 107.5, frames), rays / (300.0 * 190.0 * frames)));
        }
    }

    @Test
    void theLightOfATubeEndsInAGradient() {
        LampLab lab = new LampLab();
        lab.use(shipped());
        float[] before = floorProfile(lab, 107.5, 60);
        // as shipped the wedge of light of a tube ends on a line: most of the peak is lost in an eighth of a block
        assertTrue(step(before) > 0.5f, "step " + step(before));
        // a lamp size for the three strongest lamps alone leaves it there: a tube is many lamps
        lab.use(lampSize());
        assertTrue(step(floorProfile(lab, 107.5, 60)) > 0.5f);

        LampLab.Mode mode = blend(3, 16);
        mode.samples = 40;
        lab.use(mode);
        float[] after = floorProfile(lab, 107.5, 300);
        float peak = max(after);
        assertTrue(step(after) < 0.12f, "step " + step(after));
        // the same light arrives, it is only spread: the peak of the wedge is kept
        assertTrue(Math.abs(peak - max(before)) < 0.1f * max(before), peak + " against " + max(before));
        // the green and the blue tube now share a stretch of floor instead of leaving a dark band between them
        // (only the green lamp has red in its light, only the blue one that much blue)
        int shared = 0, sharedBefore = 0;
        for (int i = 0; i < after.length; i++) {
            float[] c = lab.light(90.0 + (i + 0.5) / 8.0, 100.0, 107.5, UP, 300, 31L * i);
            if (c[0] > 0.01f && c[2] > 0.02f) shared++;
        }
        lab.use(shipped());
        for (int i = 0; i < after.length; i++) {
            float[] c = lab.light(90.0 + (i + 0.5) / 8.0, 100.0, 107.5, UP, 60, 31L * i);
            if (c[0] > 0.01f && c[2] > 0.02f) sharedBefore++;
        }
        assertTrue(sharedBefore == 0 && shared >= 12, shared + " eighths of a block shared, " + sharedBefore + " before");
    }

    @Test
    void aTubeLightsAlongItsWholeLength() {
        LampLab lab = new LampLab();
        LampLab.Mode mode = blend(3, 16);
        mode.samples = 40;
        lab.use(mode);
        // the wall that comes back towards the viewer, facing the green tube, from its foot to its top
        float[] west = { -1f, 0f, 0f };
        float low = LampLab.luminance(lab.light(113.0, 100.6, 106.5, west, 300, 1));
        float mid = LampLab.luminance(lab.light(113.0, 107.0, 106.5, west, 300, 2));
        float high = LampLab.luminance(lab.light(113.0, 113.4, 106.5, west, 300, 3));
        assertTrue(mid > 0.02f, "middle " + mid);
        assertTrue(low > 0.4f * mid && high > 0.4f * mid, low + " / " + mid + " / " + high);
    }

    @Test
    void costAndGrain() {
        LampLab lab = new LampLab();
        // rays per pixel and frame once the history is there, on the lit floor
        lab.use(shipped());
        floorProfile(lab, 107.5, 400);
        double shipped = lab.rays / 208.0 / 400.0;
        float peak = 0.4f;
        System.out.println(String.format(Locale.ROOT, "photonics: %.2f rays per pixel and frame, flicker %.4f", shipped, flicker(lab, 102.2, 107.5, peak)));
        for (int samples : new int[] { 20, 40 }) {
            for (int rounds : new int[] { 4, 8, 16, 32 }) {
                LampLab.Mode mode = blend(3, rounds);
                mode.samples = samples;
                lab.use(mode);
                float[] floor = floorProfile(lab, 107.5, 1200);
                double rays = lab.rays / 208.0 / 1200.0;
                float grain = grain(lab, 107.5, 1200), flicker = flicker(lab, 102.2, 107.5, max(floor));
                System.out.println(String.format(Locale.ROOT,
                    "blend, %d lamps per node, %d rounds: %.2f rays per pixel and frame, grain %.4f of the peak, flicker %.4f, step %.3f", samples,
                    rounds, rays, grain, flicker, step(floor)));
                assertTrue(rays <= shipped + 0.05, rays + " rays against " + shipped);
                if (rounds >= 16) assertTrue(grain < 0.01f && flicker < 0.01f, grain + " / " + flicker);
            }
        }
    }
}
