package obs07.photonics.rt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Random;
import java.util.Set;

import org.junit.jupiter.api.Test;

// Blocks that differ only by where they stand must share one model. The renderers below copy what real
// ones do with the position: a shift from a hash (vanilla tall grass, double plants, the mods that reuse
// the formula), a texture variant picked from the position, a tint taken from the biome at that place.
class CanonicalTest {

    interface World {

        // 0 = air
        int block(int x, int y, int z);

        int biomeColor(int x, int z);
    }

    // the vanilla position hash: nibbles used for the x, y and z shift
    static int[] hash(int x, int y, int z) {
        long i = (long) (x * 3129871) ^ (long) z * 116129781L ^ (long) y;
        i = i * i * 42317861L + i * 11L;
        return new int[] { (int) (i >> 16 & 15L), (int) (i >> 20 & 15L), (int) (i >> 24 & 15L) };
    }

    static float[] f(float... v) {
        return v;
    }

    // crossed squares of a plant, as a renderer draws them at x, y, z (block local quads)
    static long plant(World world, int x, int y, int z) {
        int[] h = hash(x, y, z);
        float dx = (h[0] / 15f - 0.5f) * 0.5f, dy = (h[1] / 15f - 1f) * 0.2f, dz = (h[2] / 15f - 0.5f) * 0.5f;
        // one of four texture variants and the biome tint
        float u = 0.25f * ((x * 31 + z * 17 + y) & 3);
        int tint = world.biomeColor(x, z);
        Fingerprint fp = new Fingerprint();
        fp.begin();
        fp.quad(f(0.05f + dx, 0.95f + dx, 0.95f + dx, 0.05f + dx), f(dy, dy, 1 + dy, 1 + dy), f(0.05f + dz, 0.95f + dz, 0.95f + dz, 0.05f + dz),
            f(u, u + 0.25f, u + 0.25f, u), f(0, 0, 1, 1), new int[] { tint, tint, tint, tint });
        fp.quad(f(0.05f + dx, 0.95f + dx, 0.95f + dx, 0.05f + dx), f(dy, dy, 1 + dy, 1 + dy), f(0.95f + dz, 0.05f + dz, 0.05f + dz, 0.95f + dz),
            f(u, u + 0.25f, u + 0.25f, u), f(0, 0, 1, 1), new int[] { tint, tint, tint, tint });
        return fp.value();
    }

    // a post with an arm towards every neighbour that is not air
    static long fence(World world, int x, int y, int z) {
        Fingerprint fp = new Fingerprint();
        fp.begin();
        int[][] sides = { { -1, 0 }, { 1, 0 }, { 0, -1 }, { 0, 1 } };
        fp.quad(f(0.4f, 0.6f, 0.6f, 0.4f), f(1, 1, 1, 1), f(0.4f, 0.4f, 0.6f, 0.6f), f(0, 1, 1, 0), f(0, 0, 1, 1), new int[] { -1, -1, -1, -1 });
        for (int[] side : sides) {
            if (world.block(x + side[0], y, z + side[1]) == 0) continue;
            float ax = 0.5f + 0.25f * side[0], az = 0.5f + 0.25f * side[1];
            fp.quad(f(ax - 0.1f, ax + 0.1f, ax + 0.1f, ax - 0.1f), f(0.8f, 0.8f, 0.8f, 0.8f), f(az - 0.1f, az - 0.1f, az + 0.1f, az + 0.1f),
                f(0, 1, 1, 0), f(0, 0, 1, 1), new int[] { -1, -1, -1, -1 });
        }
        return fp.value();
    }

    // the world as it is shown to a renderer that draws the block of (rx, ry, rz) at the canonical place
    static World shown(final World world, final int rx, final int ry, final int rz) {
        return new World() {

            @Override
            public int block(int x, int y, int z) {
                return world.block(Canonical.toWorld(x, Canonical.X, rx), Canonical.toWorld(y, Canonical.Y, ry), Canonical.toWorld(z, Canonical.Z, rz));
            }

            @Override
            public int biomeColor(int x, int z) {
                return 0xff48b518;
            }
        };
    }

    static final World NATURE = new World() {

        @Override
        public int block(int x, int y, int z) {
            return ((x * 73856093) ^ (y * 19349663) ^ (z * 83492791)) % 3 == 0 ? 1 : 0;
        }

        @Override
        public int biomeColor(int x, int z) {
            return 0xff000000 | ((x >> 3) * 40503 ^ (z >> 3) * 9973) & 0xffffff;
        }
    };

    @Test
    void theCanonicalPlaceHasNoShift() {
        int[] h = hash(Canonical.X, Canonical.Y, Canonical.Z);
        // tall grass: at most a sixtieth of a block sideways, none in height
        assertTrue(Math.abs((h[0] / 15f - 0.5f) * 0.5f) < 0.02f);
        assertEquals(0f, (h[1] / 15f - 1f) * 0.2f);
        assertTrue(Math.abs((h[2] / 15f - 0.5f) * 0.5f) < 0.02f);
        // double plants use the same hash without the height (Y is 0 here), and 0.3 instead of 0.5
        assertEquals(0, Canonical.Y);
        assertEquals(5, Canonical.toWorld(Canonical.X, Canonical.X, 5));
        assertEquals(-12, Canonical.toWorld(Canonical.X - 1, Canonical.X, -11));
    }

    @Test
    void plantsShareOneLookWhereverTheyStand() {
        Random random = new Random(4);
        Set<Long> atTheirPlace = new HashSet<>(), canonical = new HashSet<>();
        for (int i = 0; i < 3000; i++) {
            int x = random.nextInt(600) - 300, y = 60 + random.nextInt(20), z = random.nextInt(600) - 300;
            atTheirPlace.add(plant(NATURE, x, y, z));
            canonical.add(plant(shown(NATURE, x, y, z), Canonical.X, Canonical.Y, Canonical.Z));
        }
        // what the first version did: a model per shift, texture variant and biome
        assertTrue(atTheirPlace.size() > 1000, "looks at their own place: " + atTheirPlace.size());
        assertEquals(1, canonical.size());
    }

    @Test
    void realDifferencesAreKept() {
        Random random = new Random(5);
        Set<Long> looks = new HashSet<>();
        Set<Integer> masks = new HashSet<>();
        for (int i = 0; i < 3000; i++) {
            int x = random.nextInt(600) - 300, y = 60 + random.nextInt(20), z = random.nextInt(600) - 300;
            long look = fence(shown(NATURE, x, y, z), Canonical.X, Canonical.Y, Canonical.Z);
            // drawn at the canonical place it still sees its own neighbours
            assertEquals(fence(NATURE, x, y, z), look);
            looks.add(look);
            masks.add((NATURE.block(x - 1, y, z) != 0 ? 1 : 0) | (NATURE.block(x + 1, y, z) != 0 ? 2 : 0)
                | (NATURE.block(x, y, z - 1) != 0 ? 4 : 0)
                | (NATURE.block(x, y, z + 1) != 0 ? 8 : 0));
        }
        assertEquals(16, masks.size());
        assertEquals(16, looks.size(), "one look per way of being connected, no more");
    }
}
