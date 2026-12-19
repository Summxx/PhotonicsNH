package obs07.photonics.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class PerfTest {

    @Test
    void stepsAddUpByKind() {
        Perf perf = new Perf();
        perf.step("tile capture", "a", 2_000_000_000L);
        perf.step("tile capture", "b", 500_000_000L);
        perf.count("tesr read", 250_000_000L);
        perf.step("section copy", null, 10_000_000L);
        assertEquals("tile capture 2 (2.50 s), section copy 1 (0.01 s), tesr read 1 (0.25 s)", perf.kinds());
        // the longest step is still the one named in the log
        assertEquals("tile capture a 2000.0 ms", perf.slowestStep());
    }

    @Test
    void moreTimeForAStepDoesNotCountItAgain() {
        Perf perf = new Perf();
        perf.count("tesr read", 250_000_000L);
        perf.more("tesr read", 750_000_000L);
        perf.more("something else", 1_000_000L);
        assertEquals("tesr read 1 (1.00 s)", perf.kinds());
    }

    @Test
    void aStepOfAnUnknownKindIsOnlyTheSlowest() {
        Perf perf = new Perf();
        perf.step("something else", null, 1_000_000L);
        assertEquals("none", perf.kinds());
        assertEquals("something else  1.0 ms", perf.slowestStep());
    }

    @Test
    void aNewStructureStartsFromNothing() {
        Perf perf = new Perf();
        perf.step("simple", null, 1_000_000L);
        perf.reset();
        assertEquals("none", perf.kinds());
    }
}
