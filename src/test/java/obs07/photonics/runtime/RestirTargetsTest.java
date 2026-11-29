package obs07.photonics.runtime;

import static obs07.photonics.runtime.RestirTargets.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.util.HashSet;
import java.util.Set;

import org.junit.jupiter.api.Test;

// No RESTIR pass reads a texture its framebuffer holds, and each pass reads what the one before it wrote.
class RestirTargetsTest {

    // the samplers each pass file of Photonics 0.3.4 reads with Eclipse ({index, 1 for prev_}): the active
    // uniforms glslang reports for each program. Every pass asks the size of radiosity_position
    private static int[][] reads(int stage) {
        switch (stage) {
            case SAMPLING:
                return new int[][] { { SAMPLER_POSITION, 0 }, { SAMPLER_POSITION, 1 }, { SAMPLER_NORMAL, 1 }, { SAMPLER_RESERVOIRS, 1 } };
            case SETUP:
                return new int[][] { { SAMPLER_POSITION, 0 }, { SAMPLER_POSITION, 1 }, { SAMPLER_NORMAL, 1 }, { SAMPLER_LIGHTING, 1 },
                    { SAMPLER_VARIANCE, 1 } };
            case REUSE0:
            case REUSE1:
            case REUSE2:
                return new int[][] { { SAMPLER_POSITION, 0 }, { SAMPLER_NORMAL, 0 }, { SAMPLER_RESERVOIRS, 0 }, { SAMPLER_SAMPLES, 0 } };
            case LIGHTING:
                return new int[][] { { SAMPLER_POSITION, 0 }, { SAMPLER_RESERVOIRS, 0 } };
            case ACCUMULATION:
                return new int[][] { { SAMPLER_POSITION, 0 }, { SAMPLER_LIGHTING, 0 }, { SAMPLER_POSITION, 1 }, { SAMPLER_NORMAL, 1 },
                    { SAMPLER_LIGHTING, 1 }, { SAMPLER_VARIANCE, 1 } };
            case INDIRECT:
                return new int[][] { { SAMPLER_POSITION, 0 } };
            case DENOISE:
                return new int[][] { { SAMPLER_POSITION, 0 }, { SAMPLER_LIGHTING, 0 }, { SAMPLER_VARIANCE, 0 }, { SAMPLER_NORMAL, 0 },
                    { SAMPLER_DENOISE_COLOR, 1 }, { SAMPLER_DENOISE_VARIANCE, 1 } };
            default:
                return new int[0][];
        }
    }

    private static Set<Integer> held(int stage) {
        Set<Integer> out = new HashSet<>();
        for (int target : outputs(stage)) if (target != NOTHING) out.add(target);
        return out;
    }

    @Test
    void noPassReadsWhatItWrites() {
        for (int stage = SAMPLING; stage <= DENOISE; stage++) {
            for (int[] read : reads(stage)) {
                int target = target(stage, read[0], read[1] == 1);
                assertNotEquals(NOTHING, target, "stage " + stage + " sampler " + read[0]);
                assertFalse(held(stage).contains(target), "stage " + stage + " reads target " + target + " its framebuffer holds");
            }
        }
    }

    @Test
    void eachPassReadsWhatTheOneBeforeWrote() {
        // output locations as the pass files declare them
        assertEquals(R, outputs(SAMPLING)[2]);
        assertEquals(S, outputs(SETUP)[5]);
        assertEquals(target(REUSE0, SAMPLER_RESERVOIRS, false), outputs(SAMPLING)[2]);
        assertEquals(target(REUSE1, SAMPLER_RESERVOIRS, false), outputs(REUSE0)[2]);
        assertEquals(target(REUSE2, SAMPLER_RESERVOIRS, false), outputs(REUSE1)[2]);
        assertEquals(target(LIGHTING, SAMPLER_RESERVOIRS, false), outputs(REUSE2)[2]);
        assertEquals(target(REUSE0, SAMPLER_SAMPLES, false), outputs(SETUP)[5]);
        assertEquals(target(ACCUMULATION, SAMPLER_LIGHTING, false), outputs(LIGHTING)[3]);
        assertEquals(target(DENOISE, SAMPLER_LIGHTING, false), outputs(ACCUMULATION)[3]);
        assertEquals(target(DENOISE, SAMPLER_VARIANCE, false), outputs(ACCUMULATION)[4]);
        // the pack gets what the frame ends with
        assertEquals(target(PACK, SAMPLER_RESERVOIRS, false), outputs(LIGHTING)[2]);
        assertEquals(target(PACK, SAMPLER_LIGHTING, false), outputs(ACCUMULATION)[3]);
        assertEquals(target(PACK, SAMPLER_DENOISE_COLOR, false), outputs(DENOISE)[0]);
        assertEquals(target(PACK, SAMPLER_POSITION, false), outputs(SAMPLING)[0]);
        // the next frame reads this one as the previous set
        assertEquals(PREVIOUS + outputs(LIGHTING)[2], target(SAMPLING, SAMPLER_RESERVOIRS, true));
        assertEquals(PREVIOUS + outputs(ACCUMULATION)[3], target(SETUP, SAMPLER_LIGHTING, true));
        // a draw of the denoiser reads the draw before it
        assertEquals(DENOISED_PREVIOUS, target(DENOISE, SAMPLER_DENOISE_COLOR, true));
        assertEquals(DENOISED, outputs(DENOISE)[0]);
        // the samplers of the basic mode give nothing
        assertEquals(NOTHING, target(PACK, 2, false));
        assertEquals(NOTHING, target(PACK, 3, true));
    }
}
