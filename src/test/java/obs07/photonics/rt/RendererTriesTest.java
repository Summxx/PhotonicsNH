package obs07.photonics.rt;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;

class RendererTriesTest {

    @Test
    void aKindThatShowsNothingIsGivenUpAfterItsTries() {
        RendererTries tries = new RendererTries();
        for (int i = 0; i < RendererTries.TRIES; i++) {
            assertFalse(tries.givenUp(0));
            tries.result(false, 0);
        }
        assertTrue(tries.givenUp(0));
    }

    @Test
    void aKindThatShowedSomethingIsNeverGivenUp() {
        RendererTries tries = new RendererTries();
        tries.result(false, 0);
        tries.result(true, 0);
        for (int i = 0; i < 100; i++) tries.result(false, 0);
        assertFalse(tries.givenUp(0));
        assertFalse(tries.undecided());
    }

    @Test
    void aKindGivenUpGetsOneMoreTryAfterAWaitThatDoubles() {
        long wait = RendererTries.RETRY_NANOS;
        RendererTries tries = new RendererTries();
        for (int i = 0; i < RendererTries.TRIES; i++) tries.result(false, 0);
        assertTrue(tries.givenUp(wait - 1));
        assertFalse(tries.givenUp(wait));
        assertFalse(tries.givenUp(wait));
        tries.result(false, wait);
        assertTrue(tries.givenUp(3 * wait - 1));
        assertFalse(tries.givenUp(3 * wait));
        tries.result(true, 3 * wait);
        assertFalse(tries.givenUp(3 * wait));
        assertFalse(tries.resting());
    }

    @Test
    void theFirstShowDrawsAgainTheBlocksLeftEmpty() {
        RendererTries tries = new RendererTries();
        tries.silent(1);
        tries.silent(2);
        tries.silent(1);
        for (int i = 0; i < RendererTries.TRIES; i++) tries.result(false, 0);
        assertTrue(tries.givenUp(0));
        assertFalse(tries.givenUp(RendererTries.RETRY_NANOS));
        assertArrayEquals(new long[] { 1, 2 }, tries.result(true, RendererTries.RETRY_NANOS));
        tries.silent(3);
        assertNull(tries.result(true, RendererTries.RETRY_NANOS));
    }

    @Test
    void aTryDueAsksForAFewBlocksAtMostOnceASecond() {
        long wait = RendererTries.RETRY_NANOS;
        RendererTries tries = new RendererTries();
        for (long key = 1; key <= 6; key++) tries.silent(key);
        for (int i = 0; i < RendererTries.TRIES; i++) tries.result(false, 0);
        assertNull(tries.due(wait - 1, 4));
        assertArrayEquals(new long[] { 1, 2, 3, 4 }, tries.due(wait, 4));
        assertNull(tries.due(wait + 1, 4));
        // left empty again: back at the end
        tries.silent(1);
        assertArrayEquals(new long[] { 5, 6, 1 }, tries.due(wait + 1_000_000_000L, 4));
    }

    @Test
    void aTryDroppedUnreadLetsAnotherOneThrough() {
        RendererTries tries = new RendererTries();
        for (int i = 0; i < RendererTries.TRIES; i++) tries.sent();
        assertTrue(tries.undecided());
        tries.landed();
        assertFalse(tries.undecided());
    }

    // which captures are drawn when each one is read at once
    private static BitSet atOnce(boolean[] draws) {
        RendererTries tries = new RendererTries();
        BitSet drawn = new BitSet();
        for (int i = 0; i < draws.length; i++) {
            if (tries.givenUp(0)) continue;
            drawn.set(i);
            tries.result(draws[i], 0);
        }
        return drawn;
    }

    // the same blocks, asked in the same order every frame, with reads that come back a few frames later
    private static BitSet later(boolean[] draws, Random random) {
        RendererTries tries = new RendererTries();
        BitSet drawn = new BitSet(), done = new BitSet();
        List<int[]> flying = new ArrayList<>();
        for (int frame = 0; done.cardinality() < draws.length; frame++) {
            for (int i = 0; i < draws.length; i++) {
                if (done.get(i) || drawn.get(i)) continue;
                if (tries.givenUp(0)) {
                    done.set(i);
                } else if (!tries.undecided()) {
                    drawn.set(i);
                    tries.sent();
                    flying.add(new int[] { i, frame + 1 + random.nextInt(4) });
                }
            }
            for (int k = flying.size() - 1; k >= 0; k--) {
                int[] read = flying.get(k);
                if (read[1] > frame) continue;
                flying.remove(k);
                tries.landed();
                tries.result(draws[read[0]], 0);
                done.set(read[0]);
            }
            assertTrue(frame < 10_000);
        }
        return drawn;
    }

    @Test
    void readsThatComeBackLaterDrawTheSameCapturesAsReadsAtOnce() {
        Random random = new Random(7);
        for (int round = 0; round < 2000; round++) {
            boolean[] draws = new boolean[1 + random.nextInt(40)];
            int from = random.nextInt(12);
            for (int i = 0; i < draws.length; i++) draws[i] = i >= from && random.nextInt(3) == 0;
            assertEquals(atOnce(draws), later(draws, random), "round " + round);
        }
    }
}
