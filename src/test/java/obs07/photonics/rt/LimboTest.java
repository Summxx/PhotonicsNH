package obs07.photonics.rt;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Collections;

import org.junit.jupiter.api.Test;

class LimboTest {

    private static final long SECOND = 1_000_000_000L;

    @Test
    void sectionsThatComeBackUntouchedAreKept() {
        Limbo limbo = new Limbo(10 * SECOND);
        limbo.hold(Arrays.asList(1L, 2L, 3L), Collections.<Long>emptyList(), 0);
        assertEquals(3, limbo.size());
        assertEquals(Limbo.UNTOUCHED, limbo.release(1L));
        assertEquals(Limbo.UNTOUCHED, limbo.release(2L));
        // a section the renderer never had before
        assertEquals(Limbo.UNKNOWN, limbo.release(9L));
        // asked twice: the second time it is an ordinary new section
        assertEquals(Limbo.UNKNOWN, limbo.release(1L));
        assertEquals(1, limbo.size());
    }

    @Test
    void changesWhileHeldAreCopiedAgain() {
        Limbo limbo = new Limbo(10 * SECOND);
        // 2 was waiting for a copy when the renderer dropped it
        limbo.hold(Arrays.asList(1L, 2L, 3L), Arrays.asList(2L, 7L), 0);
        assertTrue(limbo.touch(3L));
        assertFalse(limbo.touch(8L));
        assertEquals(Limbo.UNTOUCHED, limbo.release(1L));
        assertEquals(Limbo.CHANGED, limbo.release(2L));
        assertEquals(Limbo.CHANGED, limbo.release(3L));
        // 7 was never held: its wish for a copy is not kept here
        assertEquals(Limbo.UNKNOWN, limbo.release(7L));
    }

    @Test
    void theMissingOnesAreGivenUpAfterTheDelay() {
        Limbo limbo = new Limbo(10 * SECOND);
        limbo.hold(Arrays.asList(1L, 2L, 3L), Collections.<Long>emptyList(), 5 * SECOND);
        limbo.release(2L);
        assertFalse(limbo.expired(14 * SECOND));
        assertTrue(limbo.expired(16 * SECOND));
        long[] gone = limbo.giveUp();
        Arrays.sort(gone);
        assertArrayEquals(new long[] { 1L, 3L }, gone);
        assertEquals(0, limbo.size());
        assertFalse(limbo.expired(60 * SECOND));
        assertEquals(Limbo.UNKNOWN, limbo.release(1L));
    }

    @Test
    void aSecondReloadKeepsWhatTheFirstLearned() {
        Limbo limbo = new Limbo(10 * SECOND);
        limbo.hold(Arrays.asList(1L, 2L), Collections.<Long>emptyList(), 0);
        limbo.touch(1L);
        limbo.release(2L);
        // dropped again before 1 came back; 2 was back and is dropped again
        limbo.hold(Arrays.asList(2L), Collections.<Long>emptyList(), 4 * SECOND);
        assertFalse(limbo.expired(11 * SECOND));
        assertEquals(Limbo.CHANGED, limbo.release(1L));
        assertEquals(Limbo.UNTOUCHED, limbo.release(2L));
    }
}
