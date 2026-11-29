package obs07.photonics.rt;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Locale;

import org.junit.jupiter.api.Test;

// What a turn of the camera does to the lamp light on a floor, with the pass as it was and with each of the
// three things the mod adds, on the scene of LampLab. The figures are printed; the test holds the ones that
// say the additions do their job.
class MotionTest {

    private static final int WIDTH = 480, HEIGHT = 9, SWEEP = 60, STILL = 70;
    private static final double SPEED = 6.65;

    private static final class Run {

        double rest, restThere, moving, stopped, back, backStopped;
        // how far the picture is from the settled one, as a share of its light: one frame and 17 frames after the turn back
        double offAtOnce, offLater;
        String note = "";
    }

    private static double excess(double grain, double rest) {
        return Math.sqrt(Math.max(0, grain * grain - rest * rest));
    }

    private static Run run(boolean carry, float young, boolean cache, float share) {
        LampLab lab = new LampLab();
        LampLab.Mode mode = new LampLab.Mode("turn");
        mode.jitter = 0.4f;
        mode.blend = true;
        mode.rays = 3;
        mode.rounds = 16;
        mode.fade = true;
        lab.use(mode);
        lab.kept = cache ? new LampLab.Kept(0.25f) : null;
        MotionLab view = new MotionLab(lab, WIDTH, HEIGHT, 0.04f, 85.0, 100.0, 107.0);
        view.carry = carry;
        view.young = young;
        view.share = share;
        Run run = new Run();
        // what the place the turn ends at looks like once settled, without the cache knowing of it
        LampLab.Kept kept = lab.kept;
        lab.kept = null;
        MotionLab there = new MotionLab(lab, WIDTH, HEIGHT, 0.04f, 85.0 + SWEEP * SPEED * 0.04, 100.0, 107.0);
        there.carry = carry;
        there.young = young;
        there.share = share;
        for (int f = 0; f < 220; f++) there.frame(0);
        run.restThere = MotionLab.grain(there.shown());
        lab.kept = kept;
        for (int f = 0; f < 220; f++) view.frame(0);
        float[][] settled = view.shown();
        run.rest = MotionLab.grain(settled);
        // a turn to places never seen, a stop, the turn back to places seen before, a stop
        for (int f = 0; f < SWEEP; f++) {
            view.frame(SPEED);
            if (f >= SWEEP / 2) run.moving += MotionLab.grain(view.shown()) / (SWEEP - SWEEP / 2);
        }
        for (int f = 0; f < STILL; f++) {
            view.frame(0);
            if (f == 16) run.stopped = MotionLab.grain(view.shown());
        }
        for (int f = 0; f < SWEEP; f++) {
            view.frame(-SPEED);
            if (f >= SWEEP / 2) run.back += MotionLab.grain(view.shown()) / (SWEEP - SWEEP / 2);
        }
        for (int f = 0; f < STILL; f++) {
            view.frame(0);
            if (f == 16) run.backStopped = MotionLab.grain(view.shown());
            if (f == 0) run.offAtOnce = off(view.shown(), settled);
            if (f == 16) run.offLater = off(view.shown(), settled);
        }
        if (kept != null) run.note = " | cache: " + kept.hits + " pixels started from it, " + kept.misses + " did not";
        return run;
    }

    // over the part of the picture that came back with the turn
    private static double off(float[][] image, float[][] settled) {
        double difference = 0, light = 0;
        for (int j = 0; j < image.length; j++) {
            for (int i = 0; i < 380; i++) {
                difference += Math.abs(image[j][i] - settled[j][i]);
                light += settled[j][i];
            }
        }
        return difference / light;
    }

    private static void print(String name, Run r) {
        // while turning the view is between the two places: their settled grains are averaged
        double between = (r.rest + r.restThere) / 2;
        System.out.println(String.format(Locale.ROOT,
            "%-24s settled %.5f / %.5f | turning to new places %+.0f%% (noise %.5f) | 17 frames after the stop %+.0f%% (noise %.5f) | "
                + "turning back %+.0f%% (noise %.5f) | 17 frames after %+.0f%% (noise %.5f), off the settled light by %.1f%% at once and %.1f%% then%s",
            name, r.rest, r.restThere, 100 * (r.moving / between - 1), excess(r.moving, between), 100 * (r.stopped / r.restThere - 1),
            excess(r.stopped, r.restThere), 100 * (r.back / between - 1), excess(r.back, between), 100 * (r.backStopped / r.rest - 1),
            excess(r.backStopped, r.rest), 100 * r.offAtOnce, 100 * r.offLater, r.note));
    }

    @Test
    void aTurnOfTheCameraShowsLessGrain() {
        long start = System.nanoTime();
        Run before = run(false, 0f, false, 0f);
        print("as it was", before);
        print("carry", run(true, 0f, false, 0f));
        Run shared = run(true, 0f, false, 1f);
        print("carry, share", shared);
        Run all = run(true, 0f, true, 1f);
        print("carry, share, cache", all);
        print("the same and young 4", run(true, 4f, true, 1f));
        System.out.println("motion bench: " + (System.nanoTime() - start) / 1_000_000 + " ms");
        double between = (before.rest + before.restThere) / 2;
        // places never seen: less than half the noise while turning, settled half a second after the stop
        assertTrue(excess(shared.moving, between) < 0.5 * excess(before.moving, between), "turning over places never seen");
        assertTrue(shared.stopped < 1.05 * shared.restThere, "after a turn to places never seen");
        // places seen before: the cache gives them back
        assertTrue(excess(all.back, between) < 0.45 * excess(before.back, between), "turning back over places seen before");
        assertTrue(all.backStopped < 1.05 * all.rest, "after the turn back");
        assertTrue(all.offAtOnce < 0.6 * before.offAtOnce, "the light of places seen before is the right one at once");
        // and nothing is lost at rest
        assertTrue(all.rest > 0.93 * before.rest && all.rest < 1.05 * before.rest, "the settled picture");
    }
}
