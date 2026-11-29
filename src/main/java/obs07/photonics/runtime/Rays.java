package obs07.photonics.runtime;

import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.function.Consumer;

import obs07.photonics.rt.BoxMesher;
import obs07.photonics.rt.Layout;
import obs07.photonics.rt.VoxelColor;
import obs07.photonics.shader.Tuning;

// The mod's side of lamp shadows traced by the graphics card: loads the tracer when the settings ask for it,
// feeds it what the structure is fed, and gives it up for the session at the first refusal or error, with
// one line in the log; the lamps are then traced by the lighting pass as before.
public final class Rays {

    public interface Source {

        RayTracer load() throws RayLoader.Refused;
    }

    // thrown to the pass that asked, after the tracer was given up
    public static final class Failed extends RuntimeException {

        Failed(String why) {
            super(why, null, false, false);
        }
    }

    private final Source source;
    private final Consumer<String> info, error;
    private RayTracer tracer;
    // why the graphics card does not trace for the rest of the session, null while it may
    private String refused;
    private String said;
    private Runnable onFailure = () -> {};
    private final BoxMesher mesher = new BoxMesher();
    private final boolean[] solid = new boolean[Layout.NODE_CELLS];
    private final byte[] boxes = new byte[6 * Layout.NODE_CELLS];
    private final short[] cells = new short[Layout.NODE_CELLS];
    private final int[] kept = new int[Layout.NODE_CELLS];
    private final int[] ints = new int[RayTracer.INTS];
    private final float[] floats = new float[RayTracer.FLOATS];
    private long traces;
    private boolean cardFailed;

    // the graphics card itself failed (lost or stopped), not only the mod's use of it
    public boolean cardFailed() {
        return cardFailed;
    }

    public Rays(Source source, Consumer<String> info, Consumer<String> error) {
        this.source = source;
        this.info = info;
        this.error = error;
    }

    void onFailure(Runnable run) {
        onFailure = run;
    }

    private void say(String line) {
        if (line.equals(said)) return;
        said = line;
        info.accept(line);
    }

    // whether the graphics card traces the lamp shadows; opens it the first time. blend: the lamp blend of
    // the mod is on, which the trace is made for
    public boolean ready(boolean blend) {
        if (tracer != null) return true;
        String why = !Tuning.lampRt ? "lamp.rt is off in photonics.properties" : !blend ? "lamp.blend.rays is 0" : refused;
        if (why == null) {
            try {
                RayTracer loaded = source.load();
                why = loaded.open(info);
                if (why == null) tracer = loaded;
            } catch (RayLoader.Refused e) {
                why = e.getMessage();
            } catch (Throwable t) {
                why = "the tracer could not be started (" + t + ")";
            }
            if (why != null) refused = why;
        }
        if (tracer != null) {
            say("Photonics lamp shadows: traced by the graphics card (Vulkan ray queries, at most " + Tuning.rtRays + " rays a pixel, "
                + Tuning.rtMemory + " MiB)");
            return true;
        }
        say("Photonics lamp shadows: traced in software by the lighting pass (" + why + ")");
        return false;
    }

    public boolean active() {
        return tracer != null;
    }

    public String refused() {
        return refused;
    }

    // gives the graphics card up for the session; the passes are built again without it
    public void fail(String what, Throwable t) {
        fail(what, t, true);
    }

    // rebuild: the passes that are in use were built for the trace and must be built again
    public void fail(String what, Throwable t, boolean rebuild) {
        if (tracer == null && refused != null) return;
        refused = "it failed earlier in this session: " + what;
        // the graphics card stopped on our work: the state of the game's own rendering may not have survived
        String cause = String.valueOf(t);
        cardFailed |= cause.contains("did not finish") || cause.contains("VkResult -4");
        error.accept("Photonics lamp shadows go back to the lighting pass: " + what + (t != null ? " (" + t + ")" : ""));
        RayTracer old = tracer;
        tracer = null;
        if (old != null) {
            try {
                old.close();
            } catch (Throwable ignored) {
                // nothing more to release
            }
        }
        if (rebuild) onFailure.run();
    }

    void clear(int x, int y, int z) {
        if (tracer == null) return;
        try {
            tracer.clear(x, y, z);
        } catch (Throwable t) {
            fail("its structures could not be emptied", t);
        }
    }

    // voxels: by x | y << 4 | z << 8, 0 = empty, else a packed colour; only the opaque ones cast a shadow
    void model(int state, int[] voxels) {
        if (tracer == null) return;
        try {
            for (int i = 0; i < Layout.NODE_CELLS; i++) solid[i] = voxels[i] != 0 && VoxelColor.opaque(voxels[i]);
            tracer.model(state, boxes, mesher.mesh(solid, boxes));
        } catch (Throwable t) {
            fail("a model could not be given to it", t);
        }
    }

    void forget(int[] states) {
        if (tracer == null || states == null) return;
        try {
            for (int state : states) tracer.forget(state);
        } catch (Throwable t) {
            fail("a model could not be taken from it", t);
        }
    }

    // states: by x | y << 4 | z << 8, 0 = nothing; null takes the section out
    void section(int x, int y, int z, int[] states) {
        if (tracer == null) return;
        try {
            int n = 0;
            if (states != null) {
                for (int i = 0; i < Layout.NODE_CELLS; i++) {
                    if (states[i] == 0) continue;
                    cells[n] = (short) i;
                    kept[n++] = states[i];
                }
            }
            tracer.section(x, y, z, cells, kept, n);
        } catch (Throwable t) {
            fail("a section could not be given to it", t);
        }
    }

    void lights(int maxLights, int samples) {
        if (tracer == null) return;
        try {
            tracer.lights(maxLights, samples);
        } catch (Throwable t) {
            fail("its light buffers could not be made", t);
        }
    }

    void lightList(FloatBuffer list) {
        if (tracer == null) return;
        try {
            tracer.lightList(list);
        } catch (Throwable t) {
            fail("the lights could not be sent to it", t);
        }
    }

    void lightGrid(long firstInt, IntBuffer data) {
        if (tracer == null) return;
        try {
            tracer.lightGrid(firstInt, data);
        } catch (Throwable t) {
            fail("the light grid could not be sent to it", t);
        }
    }

    // the textures the passes share with the trace: place, face, mask
    int[] targets(int width, int height) {
        if (tracer == null) throw new Failed("the graphics card no longer traces");
        try {
            int[] textures = tracer.targets(width, height);
            if (textures == null || textures.length < 3) throw new IllegalStateException("no shared textures");
            return textures;
        } catch (Throwable t) {
            fail("the textures shared with OpenGL could not be made", t);
            throw new Failed(refused);
        }
    }

    // between the pass that writes place and face and the pass that reads the mask
    void trace(int frame, int lights, int scale, int offsetX, int offsetY, int fullX, int fullY, float worldX, float worldY, float worldZ) {
        if (tracer == null) throw new Failed("the graphics card no longer traces");
        try {
            ints[RayTracer.FRAME] = frame;
            ints[RayTracer.LIGHTS] = lights;
            ints[RayTracer.SCALE] = scale;
            ints[RayTracer.OFFSET_X] = offsetX;
            ints[RayTracer.OFFSET_Y] = offsetY;
            ints[RayTracer.FULL_X] = fullX;
            ints[RayTracer.FULL_Y] = fullY;
            ints[RayTracer.RAYS] = Tuning.rtRays;
            ints[RayTracer.FIXED] = Tuning.rtFixed;
            ints[RayTracer.FLAGS] = (Tuning.rows() > 1 ? RayTracer.ROWS : 0) | (Tuning.smooth() ? RayTracer.SMOOTH : 0)
                | (Tuning.lampFade ? RayTracer.FADE : 0);
            floats[RayTracer.WORLD_X] = worldX;
            floats[RayTracer.WORLD_Y] = worldY;
            floats[RayTracer.WORLD_Z] = worldZ;
            floats[RayTracer.DISK] = Math.max(0.01f, Math.min(0.5f, Tuning.lampSize));
            if (Tuning.rtFail > 0 && traces + 1 >= Tuning.rtFail) throw new IllegalStateException("asked by lamp.rt.fail after " + Tuning.rtFail + " traces");
            tracer.trace(ints, floats);
            if ((++traces & 63) == 0 && tracer.cardBytes() > (long) Tuning.rtMemory << 20) {
                throw new IllegalStateException("it takes " + (tracer.cardBytes() >> 20) + " MiB of the graphics card, more than lamp.rt.memory");
            }
        } catch (Throwable t) {
            fail("the trace failed", t);
            throw new Failed(refused);
        }
    }

    public double traceMs() {
        return tracer != null ? tracer.traceMs() : 0;
    }

    public double buildMs() {
        return tracer != null ? tracer.buildMs() : 0;
    }

    public String status() {
        if (tracer == null) return refused != null ? "off (" + refused + ")" : "off";
        try {
            return String.format(java.util.Locale.ROOT, "trace %.2f ms, structures %.2f ms; %s", tracer.traceMs(), tracer.buildMs(), tracer.status());
        } catch (Throwable t) {
            return "no status (" + t + ")";
        }
    }
}
