package obs07.photonics.rt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class FillBudgetTest {

    private static final long MIN = 1_500_000L, CAP = 8_000_000L;

    @Test
    void aShareOfTheFrameWithoutTheModsOwnTime() {
        // 60 fps, the mod took 2 ms of the last frames
        assertEquals(5_145_000L, Pace.fillBudget(0.35f, 16_700_000L, 2_000_000L, MIN, CAP), 1_000L);
        // a slow frame is capped, a fast one keeps the least time a section needs
        assertEquals(CAP, Pace.fillBudget(0.35f, 50_000_000L, 0L, MIN, CAP));
        assertEquals(MIN, Pace.fillBudget(0.35f, 3_000_000L, 0L, MIN, CAP));
        assertEquals(MIN, Pace.fillBudget(0.35f, 3_000_000L, 9_000_000L, MIN, CAP));
        // a cap under the least time does not go under it
        assertEquals(MIN, Pace.fillBudget(0.9f, 50_000_000L, 0L, MIN, 1_000_000L));
    }

    @Test
    void theFramesSettleAtTheShareOfWhatTheGameNeeds() {
        // the game needs 12 ms a frame; the mod spends what it is given
        long game = 12_000_000L, frame = 25_000_000L, mod = 0, budget = 0;
        for (int i = 0; i < 400; i++) {
            budget = Pace.fillBudget(0.35f, frame, mod, MIN, CAP);
            frame += (game + budget - frame) / 16;
            mod += (budget - mod) / 16;
        }
        assertEquals(0.35 * game, budget, 0.02 * game);
        assertTrue(frame < 1.4 * game, "frame of " + frame);
    }
}
