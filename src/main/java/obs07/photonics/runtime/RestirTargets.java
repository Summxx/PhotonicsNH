package obs07.photonics.runtime;

// Which texture each RESTIR pass writes and which one each sampler gives it (see RestirPasses).
public final class RestirTargets {

    // samplers of the programs (RenderHooks): the targets of the basic mode are 0 to 3, position and normal
    // shared with RESTIR, then those of RESTIR and those of its denoiser
    public static final int SAMPLER_POSITION = 0, SAMPLER_NORMAL = 1, SAMPLER_RESERVOIRS = 4, SAMPLER_LIGHTING = 5, SAMPLER_VARIANCE = 6,
        SAMPLER_SAMPLES = 7, SAMPLER_DENOISE_COLOR = 8, SAMPLER_DENOISE_VARIANCE = 9;

    // the targets of a set, by the output location the passes write them at
    static final int P = 0, N = 1, R = 2, L = 3, V = 4, S = 5;
    // the pass being drawn: what some samplers give depends on it
    static final int PACK = 0, SAMPLING = 1, SETUP = 2, REUSE0 = 3, REUSE1 = 4, REUSE2 = 5, LIGHTING = 6, ACCUMULATION = 7,
        INDIRECT = 8, DENOISE = 9;
    // the textures, by what they are to a frame: a target of the set written (0 to 5) or of the previous set
    // (PREVIOUS + 0 to 5), the reservoirs between the reuse passes, the light of the frame, a target of the
    // denoiser written or of the one read (+ 0 for the colour, + 1 for the variance)
    static final int NOTHING = -1, PREVIOUS = 8, BETWEEN = 16, FRAME_LIGHT = 17, DENOISED = 18, DENOISED_PREVIOUS = 20;

    // what a sampler of the programs gives while a pass is drawn
    static int target(int stage, int index, boolean previous) {
        int set = previous ? PREVIOUS : 0;
        switch (index) {
            case SAMPLER_POSITION:
                // every pass asks its size (photonics.glsl); the sampling pass writes it, the size is the same
                return !previous && stage == SAMPLING ? PREVIOUS + P : set + P;
            case SAMPLER_NORMAL:
                return set + N;
            case SAMPLER_RESERVOIRS:
                // the second reuse pass and the lighting pass read what the pass before them wrote
                return !previous && (stage == REUSE1 || stage == LIGHTING) ? BETWEEN : set + R;
            case SAMPLER_LIGHTING:
                return !previous && stage == ACCUMULATION ? FRAME_LIGHT : set + L;
            case SAMPLER_VARIANCE:
                return set + V;
            case SAMPLER_SAMPLES:
                return set + S;
            case SAMPLER_DENOISE_COLOR:
            case SAMPLER_DENOISE_VARIANCE:
                return (previous ? DENOISED_PREVIOUS : DENOISED) + index - SAMPLER_DENOISE_COLOR;
            default:
                return NOTHING;
        }
    }

    // what the framebuffer of a pass holds at each output location of its program
    static int[] outputs(int stage) {
        switch (stage) {
            case SAMPLING:
                return new int[] { P, N, R };
            case SETUP:
                return new int[] { NOTHING, NOTHING, NOTHING, NOTHING, NOTHING, S };
            case REUSE0:
            case REUSE2:
            case INDIRECT:
                return new int[] { NOTHING, NOTHING, BETWEEN };
            case REUSE1:
                return new int[] { NOTHING, NOTHING, R };
            case LIGHTING:
                return new int[] { NOTHING, NOTHING, R, FRAME_LIGHT };
            case ACCUMULATION:
                return new int[] { NOTHING, NOTHING, NOTHING, L, V };
            case DENOISE:
                return new int[] { DENOISED, DENOISED + 1 };
            default:
                return new int[0];
        }
    }

    private RestirTargets() {}
}
