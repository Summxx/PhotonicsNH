package obs07.photonics.runtime;

// The full screen passes of a lighting mode (BASIC or RESTIR), drawn before the pack's deferred programs.
interface Passes {

    org.joml.Vector2i NONE = new org.joml.Vector2i();

    boolean gi();

    boolean lamps();

    // the graphics card traces the lamp shadows (BASIC only)
    default boolean rt() {
        return false;
    }

    boolean restir();

    // true when the size of the view changed: the gi images must follow
    boolean prepare();

    void render();

    int width();

    int height();

    void destroy();

    GpuTimer timer();

    // names of the parts the timer measures, in order
    String[] names();

    // a target for the samplers of the programs (see RenderHooks.SAMPLERS), 0 when there is none
    int texture(int index, boolean previous);

    default int passTarget(int index) {
        return 0;
    }

    default int mask() {
        return 0;
    }

    default org.joml.Vector2i offset() {
        return NONE;
    }

    default org.joml.Vector2i previousOffset() {
        return NONE;
    }

    default org.joml.Vector2i fullSize() {
        return NONE;
    }
}
