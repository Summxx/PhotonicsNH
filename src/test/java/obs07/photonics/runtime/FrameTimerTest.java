package obs07.photonics.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class FrameTimerTest {

    @Test
    void emptyComputePassesOfAStageShareOneName() {
        assertEquals("begin compute", FrameTimer.label("iris_begin_compute92"));
        assertEquals("begin compute", FrameTimer.label("iris_begin_compute0"));
        assertEquals("composite compute", FrameTimer.label("iris_composite_compute7"));
    }

    @Test
    void passesOfThePackKeepTheirName() {
        assertEquals("composite5", FrameTimer.label("iris_composite5"));
        assertEquals("deferred12", FrameTimer.label("iris_deferred12"));
        // a named compute program is a pass of its own
        assertEquals("composite3_a", FrameTimer.label("iris_composite3_a"));
        assertEquals("begin_compute_blur", FrameTimer.label("iris_begin_compute_blur"));
        assertEquals("shadow", FrameTimer.label("shadow"));
        assertEquals("ph lighting", FrameTimer.label("ph lighting"));
    }
}
