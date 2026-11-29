package obs07.photonics.runtime;

import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.function.Consumer;

// Lamp shadows traced by the graphics card. The class behind it lives in a jar of its own with the Vulkan
// bindings (RayLoader); every call is made on the render thread with the OpenGL context of the game.
public interface RayTracer {

    // values of trace(): ints, then floats
    int FRAME = 0, LIGHTS = 1, SAMPLES = 2, SCALE = 3, OFFSET_X = 4, OFFSET_Y = 5, FULL_X = 6, FULL_Y = 7, RAYS = 8, FIXED = 9,
        FLAGS = 10, INTS = 11;
    int WORLD_X = 0, WORLD_Y = 1, WORLD_Z = 2, DISK = 3, FLOATS = 4;
    int ROWS = 1, SMOOTH = 2, FADE = 4;
    // entries of the list of a place the mask has room for
    int MASK_LAMPS = 60;

    // makes the device on the graphics card of the current OpenGL context: null when ready, else why not
    String open(Consumer<String> log);

    // every model and section is dropped; origin: a block near which the world is traced
    void clear(int originX, int originY, int originZ);

    // the opaque voxels of a model as boxes (BoxMesher), count of them
    void model(int state, byte[] boxes, int count);

    void forget(int state);

    // the blocks of a section: cell x | y << 4 | z << 8 and the model there; count 0 takes the section out
    void section(int x, int y, int z, short[] cells, int[] states, int count);

    // sizes of the light buffers; they start empty
    void lights(int maxLights, int samples);

    void lightList(FloatBuffer list);

    void lightGrid(long firstInt, IntBuffer ints);

    // OpenGL textures at this size: place and face (written by the lighting pass), mask (read by the lamp pass)
    int[] targets(int width, int height);

    // traces the mask from place and face; between the OpenGL pass that writes them and the one that reads it
    void trace(int[] ints, float[] floats);

    // GPU ms of the last trace read back, and of the structure work with it
    double traceMs();

    double buildMs();

    // bytes of the graphics card taken through Vulkan
    long cardBytes();

    // structures are still being made or wait for the next build of the top level
    boolean busy();

    String status();

    void close();
}
