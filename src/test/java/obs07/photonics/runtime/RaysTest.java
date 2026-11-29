package obs07.photonics.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import obs07.photonics.rt.VoxelColor;
import obs07.photonics.shader.Tuning;

// The graphics card is asked only when the settings say so, and given up at the first refusal or error.
class RaysTest {

    private static final class Fake implements RayTracer {

        String refuse;
        boolean throwOnSection, closed;
        long bytes = 100L << 20;
        int models, sections, traces, lastCount = -1, lastBoxes = -1;

        @Override
        public String open(Consumer<String> log) {
            return refuse;
        }

        @Override
        public void clear(int originX, int originY, int originZ) {}

        @Override
        public void model(int state, byte[] boxes, int count) {
            models++;
            lastBoxes = count;
        }

        @Override
        public void forget(int state) {}

        @Override
        public void section(int x, int y, int z, short[] cells, int[] states, int count) {
            if (throwOnSection) throw new IllegalStateException("device lost");
            sections++;
            lastCount = count;
        }

        @Override
        public void lights(int maxLights, int samples) {}

        @Override
        public void lightList(FloatBuffer list) {}

        @Override
        public void lightGrid(long firstInt, IntBuffer ints) {}

        @Override
        public int[] targets(int width, int height) {
            return new int[] { 7, 8, 9 };
        }

        String traceError;

        @Override
        public void trace(int[] ints, float[] floats) {
            if (traceError != null) throw new IllegalStateException(traceError);
            traces++;
        }

        @Override
        public double traceMs() {
            return 1;
        }

        @Override
        public double buildMs() {
            return 0;
        }

        @Override
        public long cardBytes() {
            return bytes;
        }

        @Override
        public boolean busy() {
            return false;
        }

        @Override
        public String status() {
            return "fake";
        }

        @Override
        public void close() {
            closed = true;
        }
    }

    private final List<String> info = new ArrayList<>(), errors = new ArrayList<>();
    private final Fake fake = new Fake();
    private int loads, failures;
    private Rays rays;
    private boolean wasOn;
    private int wasMemory;

    @BeforeEach
    void start() {
        wasOn = Tuning.lampRt;
        wasMemory = Tuning.rtMemory;
        Tuning.lampRt = true;
        Tuning.rtMemory = 400;
        rays = new Rays(() -> {
            loads++;
            return fake;
        }, info::add, errors::add);
        rays.onFailure(() -> failures++);
    }

    @AfterEach
    void restore() {
        Tuning.lampRt = wasOn;
        Tuning.rtMemory = wasMemory;
    }

    @Test
    void offUnlessTheSettingsAskForIt() {
        Tuning.lampRt = false;
        assertFalse(rays.ready(true));
        assertEquals(0, loads);
        assertTrue(info.get(0).contains("traced in software") && info.get(0).contains("lamp.rt is off"));
        // the same answer is not logged twice
        assertFalse(rays.ready(true));
        assertEquals(1, info.size());
        Tuning.lampRt = true;
        assertFalse(rays.ready(false));
        assertTrue(info.get(1).contains("lamp.blend.rays is 0"));
        assertTrue(rays.ready(true));
        assertTrue(info.get(2).contains("traced by the graphics card"));
        assertEquals(1, loads);
    }

    @Test
    void aRefusalIsKeptForTheSession() {
        fake.refuse = "the OpenGL context of the game is not on a graphics card Vulkan knows";
        assertFalse(rays.ready(true));
        assertFalse(rays.ready(true));
        assertEquals(1, loads);
        assertEquals(1, info.size());
        assertTrue(info.get(0).contains("traced in software") && info.get(0).contains(fake.refuse));
        assertFalse(rays.active());
        // nothing is fed, nothing fails
        rays.section(0, 0, 0, new int[4096]);
        assertEquals(0, fake.sections + errors.size() + failures);
    }

    @Test
    void jarsThatCannotBeLoadedAreARefusal() {
        Rays broken = new Rays(() -> {
            throw new RayLoader.Refused("lwjgl-vulkan.jar is not in the jar of the mod", null);
        }, info::add, errors::add);
        assertFalse(broken.ready(true));
        assertTrue(info.get(0).contains("lwjgl-vulkan.jar is not in the jar of the mod"));
        assertTrue(errors.isEmpty());
    }

    @Test
    void feedsModelsAsBoxesOfTheirOpaqueVoxelsAndSectionsAsLists() {
        assertTrue(rays.ready(true));
        int[] voxels = new int[4096];
        java.util.Arrays.fill(voxels, VoxelColor.pack(200, 200, 200, 127));
        rays.model(5, voxels);
        assertEquals(1, fake.lastBoxes);
        // glass casts no lamp shadow
        java.util.Arrays.fill(voxels, VoxelColor.pack(200, 200, 255, 40));
        rays.model(6, voxels);
        assertEquals(0, fake.lastBoxes);
        int[] states = new int[4096];
        states[17] = 5;
        states[4000] = 6;
        rays.section(1, 2, 3, states);
        assertEquals(2, fake.lastCount);
        rays.section(1, 2, 3, null);
        assertEquals(0, fake.lastCount);
    }

    @Test
    void anErrorGivesTheGraphicsCardUpOnce() {
        assertTrue(rays.ready(true));
        fake.throwOnSection = true;
        rays.section(0, 0, 0, new int[4096]);
        assertTrue(fake.closed);
        assertFalse(rays.active());
        assertEquals(1, failures);
        assertEquals(1, errors.size());
        assertTrue(errors.get(0).contains("go back to the lighting pass") && errors.get(0).contains("device lost"));
        // later calls do nothing, the passes that still ask are told, and it is not opened again
        rays.section(0, 0, 0, new int[4096]);
        rays.model(1, new int[4096]);
        assertThrows(Rays.Failed.class, () -> rays.trace(1, 1, 2, 0, 0, 1920, 1080, 0f, 0f, 0f));
        assertThrows(Rays.Failed.class, () -> rays.targets(960, 540));
        assertFalse(rays.ready(true));
        assertEquals(1, loads);
        assertEquals(1, failures);
        assertEquals(1, errors.size());
        assertTrue(info.get(info.size() - 1).contains("traced in software") && info.get(info.size() - 1).contains("failed earlier"));
    }

    @Test
    void theSettingThatForcesAFailureGivesItUpAsAnErrorWould() {
        int was = Tuning.rtFail;
        Tuning.rtFail = 3;
        try {
            assertTrue(rays.ready(true));
            rays.trace(0, 1, 2, 0, 0, 1920, 1080, 0f, 0f, 0f);
            rays.trace(1, 1, 2, 0, 0, 1920, 1080, 0f, 0f, 0f);
            assertThrows(Rays.Failed.class, () -> rays.trace(2, 1, 2, 0, 0, 1920, 1080, 0f, 0f, 0f));
            assertEquals(2, fake.traces);
            assertTrue(fake.closed);
            assertEquals(1, failures);
            assertTrue(errors.get(0).contains("lamp.rt.fail"));
        } finally {
            Tuning.rtFail = was;
        }
    }

    @Test
    void aCardThatStoppedIsToldApartFromOtherErrors() {
        assertTrue(rays.ready(true));
        fake.throwOnSection = true;
        rays.section(0, 0, 0, new int[4096]);
        assertFalse(rays.cardFailed());
        Rays other = new Rays(() -> fake, info::add, errors::add);
        fake.closed = false;
        fake.throwOnSection = false;
        fake.traceError = "the graphics card did not finish the last trace (VkResult -4)";
        assertTrue(other.ready(true));
        assertThrows(Rays.Failed.class, () -> other.trace(0, 1, 2, 0, 0, 1920, 1080, 0f, 0f, 0f));
        assertTrue(other.cardFailed());
    }

    @Test
    void tooMuchMemoryOfTheGraphicsCardIsAnError() {
        assertTrue(rays.ready(true));
        fake.bytes = 500L << 20;
        for (int i = 0; i < 63; i++) rays.trace(i, 1, 2, 0, 0, 1920, 1080, 0f, 0f, 0f);
        assertTrue(rays.active());
        assertThrows(Rays.Failed.class, () -> rays.trace(64, 1, 2, 0, 0, 1920, 1080, 0f, 0f, 0f));
        assertTrue(fake.closed);
        assertTrue(errors.get(0).contains("500 MiB") && errors.get(0).contains("lamp.rt.memory"));
        assertEquals(1, failures);
    }
}
