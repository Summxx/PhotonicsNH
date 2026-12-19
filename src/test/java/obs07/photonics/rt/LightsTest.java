package obs07.photonics.rt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import org.junit.jupiter.api.Test;

import obs07.photonics.shader.LightDefs;

// The light buffers against a transcription of what the shaders read from them (photonics.glsl,
// ph_core.glsl, basic/lighting.fsh, common/impl/attenuation.glsl), then the cap, the order and updates.
class LightsTest {

    // the buffers as the lighting pass sees them
    static final class Glsl {

        final float[] ph_lights_array;
        final int[] light_registry_array;
        final int samples;
        final float[] world_offset;

        Glsl(LightCompiler.Result result, int[] registry) {
            this.ph_lights_array = result.list;
            this.light_registry_array = registry;
            this.samples = result.samples;
            this.world_offset = new float[] { result.originX, result.originY, result.originZ };
        }

        // load_light: three vec4 per light; the position is made relative to the structure
        float[] position(int index) {
            int at = index * 3 * 4;
            return new float[] { ph_lights_array[at] - world_offset[0], ph_lights_array[at + 1] - world_offset[1],
                ph_lights_array[at + 2] - world_offset[2] };
        }

        int blockId(int index) {
            return Float.floatToRawIntBits(ph_lights_array[index * 12 + 3]);
        }

        float blockRadius(int index) {
            return ph_lights_array[index * 12 + 11];
        }

        // load_light_offset
        int offset(float x, float y, float z) {
            float ox = (float) Math.floor(x / 8.0f), oy = (float) Math.floor(y / 8.0f), oz = (float) Math.floor(z / 8.0f);
            return (1 + samples) * (int) (oy * 64 * 64 + oz * 64 + ox);
        }

        // luminance of ph_compute_attenuation without its normal term
        double luminance(int index, double x, double y, double z) {
            int at = index * 12;
            float[] p = position(index);
            double dx = p[0] - x, dy = p[1] - y, dz = p[2] - z;
            double distanceSquared = dx * dx + dy * dy + dz * dz;
            double att = 1.0 / (distanceSquared * ph_lights_array[at + 10] * ph_lights_array[at + 9] + ph_lights_array[at + 8]);
            return att * (0.2126 * ph_lights_array[at + 4] + 0.7152 * ph_lights_array[at + 5] + 0.0722 * ph_lights_array[at + 6]);
        }
    }

    static LightDefs.Light light(float r, float g, float b, float intensity, float radius, float falloff) {
        LightDefs.Light l = new LightDefs.Light();
        l.r = r;
        l.g = g;
        l.b = b;
        l.intensity = intensity;
        l.radius = radius;
        l.falloff = falloff;
        return l;
    }

    static final LightDefs.Light[] KINDS = { light(1f, 0.5f, 0.25f, 40f, 6.5f, 0.6f), light(0.747f, 0.594f, 0.326f, 45f, 4.5f, 0.4f),
        light(0.1f, 0.6f, 1f, 30f, 4.25f, 0.4f), light(0.1f, 0.2f, 0.12f, 50f, 1.5f, 0.45f), light(1f, 1f, 1f, 9f, 0.9f, 0.4f) };

    static final class World {

        final List<int[]> at = new ArrayList<>();
        final List<LightDefs.Light> kind = new ArrayList<>();
        final List<Integer> id = new ArrayList<>();

        void add(int x, int y, int z, LightDefs.Light l, int blockId) {
            at.add(new int[] { x, y, z });
            kind.add(l);
            id.add(blockId);
        }

        LightSet.Snapshot snapshot(long version) {
            int n = at.size();
            int[] x = new int[n], y = new int[n], z = new int[n], ids = new int[n];
            for (int i = 0; i < n; i++) {
                x[i] = at.get(i)[0];
                y[i] = at.get(i)[1];
                z[i] = at.get(i)[2];
                ids[i] = id.get(i);
            }
            return new LightSet.Snapshot(version, n, x, y, z, kind.toArray(new LightDefs.Light[0]), ids);
        }
    }

    static World random(Random random, int count, int originX, int originY, int originZ, int spread) {
        World world = new World();
        java.util.HashSet<Long> taken = new java.util.HashSet<>();
        while (world.at.size() < count) {
            int x = originX + 256 + random.nextInt(2 * spread) - spread, y = originY + 256 + random.nextInt(120) - 60;
            int z = originZ + 256 + random.nextInt(2 * spread) - spread;
            if (!taken.add(LightCompiler.position(x, y, z))) continue;
            world.add(x, y, z, KINDS[random.nextInt(KINDS.length)], random.nextInt(8) == 0 ? -1 : 100 + random.nextInt(200));
        }
        return world;
    }

    // the whole registry buffer, written row by row over what it held
    static int[] write(LightCompiler.Result result, LightCompiler.Result onGpu, int[] buffer, int[] rowsWritten) {
        int rowInts = result.rowInts();
        if (buffer == null) buffer = new int[LightCompiler.ROWS * rowInts];
        for (int row = 0; row < LightCompiler.ROWS; row++) {
            if (!result.rowChanged(onGpu, row)) continue;
            result.row(row, buffer, row * rowInts);
            if (rowsWritten != null) rowsWritten[0]++;
        }
        return buffer;
    }

    @Test
    void buffersAsTheShaderReadsThem() {
        Random random = new Random(7);
        int ox = -1024, oy = -192, oz = 4096, samples = 6;
        World world = random(random, 400, ox, oy, oz, 270);
        LightCompiler.Result result = LightCompiler.compile(world.snapshot(1), ox + 256, oy + 256, oz + 256, ox, oy, oz, 1000, samples, null);
        assertEquals(400, result.count);
        assertEquals(400 * 12, result.list.length);
        Glsl glsl = new Glsl(result, write(result, null, null, null));

        // every light is in the list once, at the centre of its block, with its pack id
        Map<Long, Integer> where = new HashMap<>();
        for (int i = 0; i < result.count; i++) {
            float[] p = glsl.position(i);
            long key = LightCompiler.position((int) Math.floor(p[0]) + ox, (int) Math.floor(p[1]) + oy, (int) Math.floor(p[2]) + oz);
            assertEquals(null, where.put(key, i));
            assertEquals(0.5f, p[0] - (float) Math.floor(p[0]));
            assertEquals(0.5f, p[1] - (float) Math.floor(p[1]));
            assertEquals(0.5f, p[2] - (float) Math.floor(p[2]));
            // the fourth float of the third vector: where the light falls under the threshold
            double edge = glsl.luminance(i, p[0] + glsl.blockRadius(i), p[1], p[2]);
            assertEquals(0.001, edge, 0.00002);
            assertEquals(0.9f, result.list[i * 12 + 8]);
        }
        for (int i = 0; i < world.at.size(); i++) {
            int[] at = world.at.get(i);
            Integer index = where.get(LightCompiler.position(at[0], at[1], at[2]));
            assertTrue(index != null);
            assertEquals((int) world.id.get(i), glsl.blockId(index));
            LightDefs.Light kind = world.kind.get(i);
            assertEquals(kind.r * (kind.intensity / 100f), result.list[index * 12 + 4]);
            assertEquals(kind.intensity / 100f, result.list[index * 12 + 7]);
            assertEquals(1f / kind.radius, result.list[index * 12 + 9]);
            assertEquals(kind.falloff, result.list[index * 12 + 10]);
        }

        // the grid: what sample_direct finds at a point is the brightest lights at the centre of its node
        int checked = 0, full = 0, lit = 0;
        for (int n = 0; n < 6000; n++) {
            float x = random.nextFloat() * 511.9f, y = 160 + random.nextFloat() * 190, z = random.nextFloat() * 511.9f;
            int offset = glsl.offset(x, y, z);
            int count = glsl.light_registry_array[offset];
            assertTrue(count >= 0 && count <= samples);
            double cx = Math.floor(x / 8) * 8 + 4, cy = Math.floor(y / 8) * 8 + 4, cz = Math.floor(z / 8) * 8 + 4;
            boolean[] listed = new boolean[result.count];
            double previous = Double.MAX_VALUE, weakest = Double.MAX_VALUE;
            for (int k = 0; k < count; k++) {
                int index = glsl.light_registry_array[offset + 1 + k];
                assertTrue(index >= 0 && index < result.count);
                assertFalse(listed[index], "a light listed twice");
                listed[index] = true;
                double value = glsl.luminance(index, cx, cy, cz);
                assertTrue(value > 0.001 * 0.999, "a light under the threshold is listed");
                assertTrue(value <= previous * 1.00001, "brightest first");
                previous = value;
                weakest = value;
            }
            for (int index = 0; index < result.count; index++) {
                if (listed[index]) continue;
                double value = glsl.luminance(index, cx, cy, cz);
                if (count < samples) assertTrue(value < 0.001 * 1.001, "a light above the threshold is missing");
                else assertTrue(value <= weakest * 1.00001, "a brighter light was left out");
            }
            checked++;
            if (count == samples) full++;
            if (count > 0) lit++;
        }
        assertEquals(6000, checked);
        assertTrue(full > 100 && lit > full, "the scene must exercise full and partial nodes: " + full + " / " + lit);
    }

    @Test
    void aHigherCutoffShortensTheGridNotTheLights() {
        Random random = new Random(21);
        World world = random(random, 300, 0, 0, 0, 150);
        LightCompiler.Result contract = LightCompiler.compile(world.snapshot(1), 256, 256, 256, 0, 0, 0, 1000, 20, null);
        LightCompiler.Result cut = LightCompiler.compile(world.snapshot(1), 256, 256, 256, 0, 0, 0, 1000, 20, null, 0.004f, 0f);
        // the light records are the same, with the reach of the contract
        assertTrue(Arrays.equals(contract.list, cut.list));
        assertTrue(cut.litNodes < contract.litNodes / 2, cut.litNodes + " of " + contract.litNodes);
        Glsl glsl = new Glsl(cut, write(cut, null, null, null));
        int listed = 0;
        for (int n = 0; n < 3000; n++) {
            float x = random.nextFloat() * 511.9f, y = 180 + random.nextFloat() * 150, z = random.nextFloat() * 511.9f;
            int offset = glsl.offset(x, y, z);
            int count = glsl.light_registry_array[offset];
            double cx = Math.floor(x / 8) * 8 + 4, cy = Math.floor(y / 8) * 8 + 4, cz = Math.floor(z / 8) * 8 + 4;
            boolean[] in = new boolean[cut.count];
            for (int k = 0; k < count; k++) {
                int index = glsl.light_registry_array[offset + 1 + k];
                in[index] = true;
                assertTrue(glsl.luminance(index, cx, cy, cz) > 0.004 * 0.999);
                listed++;
            }
            if (count < 20) for (int index = 0; index < cut.count; index++) {
                if (!in[index]) assertTrue(glsl.luminance(index, cx, cy, cz) < 0.004 * 1.001);
            }
        }
        assertTrue(listed > 200, "lights listed: " + listed);
    }

    @Test
    void colourWeightLetsSaturatedLampsCompete() {
        LightDefs.Light white = light(1f, 1f, 1f, 25f, 12f, 0.4f), blue = light(0f, 0.259f, 1f, 45f, 12f, 0.4f);
        // by luminance the blue lamp is far behind a dimmer white one, with the weight it is ahead
        assertTrue(LightCompiler.strength(blue, 0f) < LightCompiler.strength(white, 0f) / 2);
        assertEquals(blue.luminance(), LightCompiler.strength(blue, 0f));
        assertTrue(LightCompiler.strength(blue, 0.5f) > LightCompiler.strength(white, 0.5f));
        assertEquals(LightCompiler.strength(white, 0f), LightCompiler.strength(white, 0.5f), 1e-6f);

        // a node next to one blue lamp and three white ones, room for two: the blue one is kept only with the weight
        World world = new World();
        world.add(260, 260, 260, blue, 117);
        world.add(261, 262, 260, white, 169);
        world.add(259, 262, 261, white, 169);
        world.add(262, 261, 259, white, 169);
        for (float weight : new float[] { 0f, 0.5f }) {
            LightCompiler.Result result = LightCompiler.compile(world.snapshot(1), 256, 256, 256, 0, 0, 0, 1000, 2, null, 0.001f, weight);
            Glsl glsl = new Glsl(result, write(result, null, null, null));
            int offset = glsl.offset(260.5f, 260.5f, 260.5f);
            assertEquals(2, glsl.light_registry_array[offset]);
            boolean hasBlue = false;
            for (int k = 0; k < 2; k++) hasBlue |= glsl.blockId(glsl.light_registry_array[offset + 1 + k]) == 117;
            assertEquals(weight > 0f, hasBlue);
        }
    }

    // what the pass adds up at a point with the smooth grid: every listed light, faded to its distance and
    // weighed by the corners of the node that kept it
    static double smoothSum(Glsl glsl, float cutoff, float x, float y, float z) {
        int offset = glsl.offset(x, y, z);
        double fx = x / 8.0 - Math.floor(x / 8.0), fy = y / 8.0 - Math.floor(y / 8.0), fz = z / 8.0 - Math.floor(z / 8.0), sum = 0;
        for (int k = 0; k < glsl.light_registry_array[offset]; k++) {
            int entry = glsl.light_registry_array[offset + 1 + k], i = entry & 0xffff, corners = entry >> LightCompiler.CORNER;
            double w = 0;
            for (int c = 0; c < 8; c++) {
                if ((corners >> c & 1) == 0) continue;
                w += ((c & 1) != 0 ? fx : 1 - fx) * ((c & 2) != 0 ? fy : 1 - fy) * ((c & 4) != 0 ? fz : 1 - fz);
            }
            float[] p = glsl.position(i);
            double near = glsl.luminance(i, x, y, z), full = glsl.luminance(i, p[0], p[1], p[2]);
            sum += w * Math.max(0, near - cutoff) / (1 - cutoff / full);
        }
        return sum;
    }

    // far more lights than places everywhere: with the smooth grid the light that arrives still changes
    // little by little along any line, where the plain grid jumps at the borders of its nodes
    @Test
    void smoothGridHasNoStepHoweverCrowded() {
        Random random = new Random(5);
        World world = random(random, 2500, 0, 0, 0, 48);
        float cutoff = 0.004f;
        int samples = 16;
        LightCompiler.Result smooth = LightCompiler.compile(world.snapshot(1), 256, 256, 256, 0, 0, 0, 4000, samples, null, cutoff, 0f, true, 0, false, true);
        LightCompiler.Result plain = LightCompiler.compile(world.snapshot(1), 256, 256, 256, 0, 0, 0, 4000, samples, null, cutoff, 0f, true);
        assertTrue(smooth.fullNodes > 100 && plain.fullNodes > 100, smooth.fullNodes + " corners, " + plain.fullNodes + " nodes without room");
        Glsl glsl = new Glsl(smooth, write(smooth, null, null, null)), before = new Glsl(plain, write(plain, null, null, null));
        for (int n = 0; n < smooth.nodeStart.length - 1; n++) assertTrue(smooth.nodeStart[n + 1] - smooth.nodeStart[n] <= samples);
        double worst = 0, worstBefore = 0, most = 0;
        for (int line = 0; line < 40; line++) {
            float y = 215 + random.nextFloat() * 80, z = 215 + random.nextFloat() * 80;
            double last = -1, lastBefore = -1;
            for (int step = 0; step < 1600; step++) {
                // air only: next to a lamp its own light changes fast, which is no cut
                float x = 216 + step * 0.05f;
                double sum = smoothSum(glsl, cutoff, x, y, z), sumBefore = 0;
                int offset = before.offset(x, y, z);
                for (int k = 0; k < before.light_registry_array[offset]; k++) {
                    int i = before.light_registry_array[offset + 1 + k];
                    float[] p = before.position(i);
                    double near = before.luminance(i, x, y, z), full = before.luminance(i, p[0], p[1], p[2]);
                    sumBefore += Math.max(0, near - cutoff) / (1 - cutoff / full);
                }
                most = Math.max(most, sum);
                if (last >= 0) {
                    worst = Math.max(worst, Math.abs(sum - last));
                    worstBefore = Math.max(worstBefore, Math.abs(sumBefore - lastBefore));
                }
                last = sum;
                lastBefore = sumBefore;
            }
        }
        System.out.println(String.format(java.util.Locale.ROOT, "largest change over 0.05 block: smooth grid %.4f, plain grid %.4f, light up to %.3f", worst, worstBefore, most));
        assertTrue(most > 0.2, "light: " + most);
        // the plain grid jumps; the smooth one moves by what a lamp passing close gives, nothing more
        assertTrue(worstBefore > 4 * worst, worst + " / " + worstBefore);
    }

    // a tube of equal lamps along an axis is one light as strong as all of them, whose record gives the
    // place of each; other lamps stay as they are, and the order of the lamps does not matter
    @Test
    void rowsOfEqualLampsAreOneLight() {
        World world = new World();
        // 20 lamps up, a row of 5 across that meets it, a lone lamp, a pair of another kind
        for (int y = 200; y < 220; y++) world.add(250, y, 250, KINDS[0], 150);
        for (int x = 251; x < 255; x++) world.add(x, 210, 250, KINDS[0], 150);
        world.add(300, 200, 300, KINDS[0], -1);
        world.add(280, 200, 280, KINDS[1], 160);
        world.add(280, 200, 281, KINDS[1], 160);
        LightSet.Snapshot all = world.snapshot(1);
        LightSet.Snapshot rows = LightCompiler.rows(all, 8);
        java.util.HashSet<Long> covered = new java.util.HashSet<>();
        double strength = 0, given = 0;
        int single = 0;
        for (int i = 0; i < all.count; i++) given += all.kind[i].intensity;
        for (int i = 0; i < rows.count; i++) {
            int code = rows.blockId[i] >> 16, axis = code & 3, n = ((code >> 2) & 31) + 1, place = (code >> 7) & 31;
            strength += rows.kind[i].intensity;
            if (axis == 0) {
                assertEquals(0, code);
                single++;
                assertTrue(covered.add(LightCompiler.position(rows.x[i], rows.y[i], rows.z[i])));
                continue;
            }
            assertTrue(n >= 2 && n <= 8 && place == n / 2, n + " at " + place);
            for (int k = 0; k < n; k++) {
                int d = k - place;
                assertTrue(covered.add(LightCompiler.position(rows.x[i] + (axis == 1 ? d : 0), rows.y[i] + (axis == 2 ? d : 0), rows.z[i] + (axis == 3 ? d : 0))),
                    "a lamp is in two lights");
            }
        }
        assertEquals(all.count, covered.size());
        for (int i = 0; i < all.count; i++) assertTrue(covered.contains(LightCompiler.position(all.x[i], all.y[i], all.z[i])));
        assertEquals(given, strength, given * 1e-5);
        // 20 up in rows of 8, 8 and 4; the 4 across; the pair; the lone lamp
        assertEquals(6, rows.count);
        assertEquals(1, single);

        // the same lamps given in another order make the same lights
        int n = all.count;
        int[] x = new int[n], y = new int[n], z = new int[n], id = new int[n];
        LightDefs.Light[] kind = new LightDefs.Light[n];
        for (int i = 0; i < n; i++) {
            int from = (i * 7 + 3) % n;
            x[i] = all.x[from];
            y[i] = all.y[from];
            z[i] = all.z[from];
            id[i] = all.blockId[from];
            kind[i] = all.kind[from];
        }
        LightSet.Snapshot again = LightCompiler.rows(new LightSet.Snapshot(1, n, x, y, z, kind, id), 8);
        java.util.HashSet<String> first = new java.util.HashSet<>(), second = new java.util.HashSet<>();
        for (int i = 0; i < rows.count; i++) first.add(rows.x[i] + "," + rows.y[i] + "," + rows.z[i] + "," + rows.blockId[i] + "," + rows.kind[i].intensity);
        for (int i = 0; i < again.count; i++) second.add(again.x[i] + "," + again.y[i] + "," + again.z[i] + "," + again.blockId[i] + "," + again.kind[i].intensity);
        assertEquals(first, second);

        // the grid takes them: fewer lights, the blocks counted
        LightCompiler.Result grid = LightCompiler.compile(all, 256, 256, 256, 0, 0, 0, 4000, 20, null, 0.004f, 0f, true, 8, false);
        assertEquals(6, grid.count);
        assertEquals(all.count, grid.blocks);
    }

    // more lights in reach than a node has places: none may stop at the border of a node, so a light that a
    // node could not list ends before that node, and what the grid lists is what the records say
    @Test
    void crowdedNodesShortenLightsInsteadOfCuttingThem() {
        Random random = new Random(71);
        World world = random(random, 1500, 0, 0, 0, 60);
        float cutoff = 0.004f;
        int samples = 12;
        LightCompiler.Result grid = LightCompiler.compile(world.snapshot(1), 256, 256, 256, 0, 0, 0, 4000, samples, null, cutoff, 0f, true, 0, true);
        assertTrue(grid.fullNodes > 0 && grid.shortened > 0, grid.fullNodes + " full nodes, " + grid.shortened + " shortened");
        Glsl glsl = new Glsl(grid, write(grid, null, null, null));
        int inside = 0, shorter = 0;
        for (int i = 0; i < grid.count; i++) {
            float[] p = glsl.position(i);
            float r = glsl.blockRadius(i);
            if (r > 0.01f && glsl.luminance(i, p[0] + r, p[1], p[2]) > cutoff * 1.01f) shorter++;
        }
        assertEquals(grid.shortened, shorter, grid.shortened * 0.05 + 2);
        for (int n = 0; n < 3000; n++) {
            float x = 190 + random.nextFloat() * 130, y = 190 + random.nextFloat() * 130, z = 190 + random.nextFloat() * 130;
            int offset = glsl.offset(x, y, z), count = glsl.light_registry_array[offset];
            assertTrue(count <= samples);
            boolean[] listed = new boolean[grid.count];
            for (int k = 0; k < count; k++) listed[glsl.light_registry_array[offset + 1 + k]] = true;
            for (int i = 0; i < grid.count; i++) {
                float[] p = glsl.position(i);
                double d = Math.sqrt((p[0] - x) * (p[0] - x) + (p[1] - y) * (p[1] - y) + (p[2] - z) * (p[2] - z));
                if (d < glsl.blockRadius(i) - 0.01) {
                    assertTrue(listed[i], "a light in reach is not listed");
                    inside++;
                }
            }
        }
        assertTrue(inside > 1000, "lights in reach: " + inside);
    }

    @Test
    void fadeLeavesNoStepWhereTheGridEnds() {
        Random random = new Random(33);
        World world = random(random, 240, 0, 0, 0, 100);
        float cutoff = 0.004f;
        LightCompiler.Result plain = LightCompiler.compile(world.snapshot(1), 256, 256, 256, 0, 0, 0, 1000, 120, null, cutoff, 0f, false);
        LightCompiler.Result faded = LightCompiler.compile(world.snapshot(1), 256, 256, 256, 0, 0, 0, 1000, 120, null, cutoff, 0f, true);
        Glsl glsl = new Glsl(faded, write(faded, null, null, null)), before = new Glsl(plain, write(plain, null, null, null));
        // the record holds the distance at which the light gives the cutoff
        for (int i = 0; i < faded.count; i++) {
            float[] p = glsl.position(i);
            assertEquals(cutoff, glsl.luminance(i, p[0] + glsl.blockRadius(i), p[1], p[2]), cutoff * 0.01);
        }
        // every light closer to a point than that distance is in the list of the point's node
        int inside = 0;
        for (int n = 0; n < 4000; n++) {
            float x = 100 + random.nextFloat() * 312, y = 190 + random.nextFloat() * 130, z = 100 + random.nextFloat() * 312;
            int offset = glsl.offset(x, y, z), count = glsl.light_registry_array[offset];
            assertTrue(count < 120);
            boolean[] listed = new boolean[faded.count];
            for (int k = 0; k < count; k++) listed[glsl.light_registry_array[offset + 1 + k]] = true;
            for (int i = 0; i < faded.count; i++) {
                float[] p = glsl.position(i);
                double d = Math.sqrt((p[0] - x) * (p[0] - x) + (p[1] - y) * (p[1] - y) + (p[2] - z) * (p[2] - z));
                if (d < glsl.blockRadius(i) - 0.01) {
                    assertTrue(listed[i], "a light in reach is not listed");
                    inside++;
                }
            }
        }
        assertTrue(inside > 300, "lights in reach: " + inside);

        // along a line, the light that arrives (no shadows): what the pass adds up with the fade, and without
        double worst = 0, worstBefore = 0, last = -1, lastBefore = -1;
        for (int step = 0; step < 3000; step++) {
            float x = 110 + step * 0.1f, y = 250.3f, z = 247.7f;
            double sum = 0, sumBefore = 0;
            int offset = glsl.offset(x, y, z);
            for (int k = 0; k < glsl.light_registry_array[offset]; k++) {
                int i = glsl.light_registry_array[offset + 1 + k];
                float[] p = glsl.position(i);
                double near = glsl.luminance(i, x, y, z), end = cutoff;
                double full = glsl.luminance(i, p[0], p[1], p[2]);
                sum += Math.max(0, near - end) / (1 - end / full);
            }
            offset = before.offset(x, y, z);
            for (int k = 0; k < before.light_registry_array[offset]; k++) {
                sumBefore += before.luminance(before.light_registry_array[offset + 1 + k], x, y, z);
            }
            if (last >= 0) {
                worst = Math.max(worst, Math.abs(sum - last));
                worstBefore = Math.max(worstBefore, Math.abs(sumBefore - lastBefore));
            }
            last = sum;
            lastBefore = sumBefore;
        }
        // without the fade a light leaves the sum all at once at the border of a node, with about the cutoff
        System.out.println("fade: largest step along the line " + worst + ", without " + worstBefore + ", light at the end of the line " + last + " / " + lastBefore);
        assertTrue(worstBefore > cutoff * 0.7, "step without the fade " + worstBefore);
        assertTrue(worst < cutoff * 0.25, "step with the fade " + worst + ", without " + worstBefore);
    }

    @Test
    void capKeepsTheBrightestAtTheCamera() {
        Random random = new Random(11);
        World world = random(random, 3000, 0, 0, 0, 250);
        // lights the pass cannot use do not count
        for (int i = 0; i < 50; i++) world.add(600 + i, 300, 600, light(1f, 1f, 1f, 0f, 1f, 1f), -1);
        double cx = 300.5, cy = 250.25, cz = 200.75;
        LightCompiler.Result result = LightCompiler.compile(world.snapshot(1), cx, cy, cz, 0, 0, 0, 1000, 20, null);
        assertEquals(1000, result.count);
        assertEquals(3000, result.known);
        java.util.HashSet<Long> kept = new java.util.HashSet<>();
        for (long p : result.position) kept.add(p);
        assertEquals(1000, kept.size());
        float dimmestKept = Float.MAX_VALUE, brightestDropped = 0f;
        for (int i = 0; i < 3000; i++) {
            int[] at = world.at.get(i);
            double dx = at[0] + 0.5 - cx, dy = at[1] + 0.5 - cy, dz = at[2] + 0.5 - cz;
            float seen = world.kind.get(i).luminanceAt((float) (dx * dx + dy * dy + dz * dz));
            if (kept.contains(LightCompiler.position(at[0], at[1], at[2]))) dimmestKept = Math.min(dimmestKept, seen);
            else brightestDropped = Math.max(brightestDropped, seen);
        }
        assertTrue(dimmestKept >= brightestDropped, dimmestKept + " < " + brightestDropped);

        // under the cap nothing is dropped, whatever the camera
        LightCompiler.Result all = LightCompiler.compile(world.snapshot(2), cx, cy, cz, 0, 0, 0, 4000, 20, null);
        assertEquals(3000, all.count);
    }

    @Test
    void indicesAndMappingFollowChanges() {
        Random random = new Random(3);
        World world = random(random, 500, 0, 0, 0, 200);
        LightCompiler.Result first = LightCompiler.compile(world.snapshot(1), 256, 256, 256, 0, 0, 0, 1000, 20, null);
        assertEquals(0, first.mapping.length);

        // lamps broken, lamps placed, one lamp changing kind
        List<Long> removed = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            int at = random.nextInt(world.at.size());
            int[] p = world.at.remove(at);
            world.kind.remove(at);
            world.id.remove(at);
            removed.add(LightCompiler.position(p[0], p[1], p[2]));
        }
        int[] changed = world.at.get(40);
        world.kind.set(40, world.kind.get(40) == KINDS[0] ? KINDS[1] : KINDS[0]);
        for (int i = 0; i < 5; i++) world.add(100 + i, 300, 100, KINDS[2], 150);
        LightCompiler.Result second = LightCompiler.compile(world.snapshot(2), 256, 256, 256, 0, 0, 0, 1000, 20, first);
        assertEquals(493, second.count);
        assertEquals(first.count, second.mapping.length);

        Map<Long, Integer> now = new HashMap<>();
        boolean[] seen = new boolean[second.count];
        for (int i = 0; i < second.count; i++) {
            assertEquals(null, now.put(second.position[i], i));
            seen[i] = true;
        }
        for (boolean s : seen) assertTrue(s);
        int kept = 0, moved = 0;
        for (int p = 0; p < first.count; p++) {
            long position = first.position[p];
            Integer index = now.get(position);
            if (removed.contains(position) || position == LightCompiler.position(changed[0], changed[1], changed[2])) {
                assertEquals(-1, second.mapping[p], "a light that is gone or changed has no successor");
                continue;
            }
            assertEquals((int) index, second.mapping[p]);
            if (index == p) kept++;
            else moved++;
            if (p < second.count) assertEquals(p, (int) index, "a light keeps its index while the list is long enough");
        }
        assertTrue(kept >= 470 && moved <= 12, kept + " kept, " + moved + " moved");

        // nothing changed: the same list, an identity mapping
        LightCompiler.Result third = LightCompiler.compile(world.snapshot(3), 256, 256, 256, 0, 0, 0, 1000, 20, second);
        assertTrue(Arrays.equals(second.list, third.list));
        for (int p = 0; p < second.count; p++) assertEquals(p, third.mapping[p]);
    }

    // Which lights a place lists must not depend on the order they came in (the sections copied first) nor on the
    // indices they keep from the lists before: a dense base, its lights in two orders, then again over the first list
    @Test
    void gridDoesNotDependOnTheOrderOfTheLights() {
        Random random = new Random(7);
        LightDefs.Light red = light(1f, 0.1f, 0.15f, 45f, 12f, 1f), blue = light(0.1f, 0.3f, 1f, 45f, 12f, 1f);
        World world = new World();
        java.util.HashSet<Long> taken = new java.util.HashSet<>();
        while (world.at.size() < 2500) {
            int x = 208 + random.nextInt(96), y = 232 + random.nextInt(48), z = 208 + random.nextInt(96);
            if (taken.add(LightCompiler.position(x, y, z))) world.add(x, y, z, random.nextBoolean() ? red : blue, 150);
        }
        World shuffled = new World();
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < world.at.size(); i++) order.add(i);
        java.util.Collections.shuffle(order, random);
        for (int i : order) shuffled.add(world.at.get(i)[0], world.at.get(i)[1], world.at.get(i)[2], world.kind.get(i), world.id.get(i));
        for (boolean smooth : new boolean[] { true, false }) {
            LightCompiler.Result a = LightCompiler.compile(world.snapshot(1), 256, 256, 256, 0, 0, 0, 16000, 64, null, 0.02f, 0.5f, true, 8, false, smooth);
            LightCompiler.Result b = LightCompiler.compile(shuffled.snapshot(1), 256, 256, 256, 0, 0, 0, 16000, 64, null, 0.02f, 0.5f, true, 8, false, smooth);
            LightCompiler.Result c = LightCompiler.compile(shuffled.snapshot(2), 256, 256, 256, 0, 0, 0, 16000, 64, a, 0.02f, 0.5f, true, 8, false, smooth);
            assertTrue(a.fullNodes > 100, a.fullNodes + " crowded");
            int lit = 0;
            for (int node = 0; node < a.nodeStart.length - 1; node++) {
                List<String> listed = listed(a, node);
                if (!listed.isEmpty()) lit++;
                assertEquals(listed, listed(b, node), "node " + node + (smooth ? ", smooth grid" : ""));
                assertEquals(listed, listed(c, node), "node " + node + (smooth ? ", smooth grid" : "") + ", indices of the list before");
            }
            assertTrue(lit > 500, lit + " nodes lit");
        }
    }

    // the lights of a node in its order, by position, with the corners that kept them
    private static List<String> listed(LightCompiler.Result result, int node) {
        List<String> out = new ArrayList<>();
        for (int e = result.nodeStart[node]; e < result.nodeStart[node + 1]; e++) {
            int entry = result.nodeLights[e];
            out.add(result.position[entry & 0xffff] + ":" + (entry >>> 16));
        }
        return out;
    }

    @Test
    void onlyChangedRowsAreSentAgain() {
        Random random = new Random(5);
        World world = random(random, 300, 0, 0, 0, 120);
        LightCompiler.Result first = LightCompiler.compile(world.snapshot(1), 256, 256, 256, 0, 0, 0, 1000, 20, null);
        int[] sent = new int[1];
        int[] buffer = write(first, null, null, sent);
        int firstRows = sent[0];
        assertTrue(firstRows > 0 && firstRows < LightCompiler.ROWS);

        // a dim lamp far from the others goes out, another appears: only rows around them change
        world.add(60, 300, 60, KINDS[4], -1);
        LightCompiler.Result second = LightCompiler.compile(world.snapshot(2), 256, 256, 256, 0, 0, 0, 1000, 20, first);
        sent[0] = 0;
        write(second, first, buffer, sent);
        assertTrue(sent[0] > 0 && sent[0] < firstRows / 4, sent[0] + " of " + firstRows);
        assertTrue(Arrays.equals(buffer, write(second, null, null, null)));

        // nothing changed: nothing is sent
        LightCompiler.Result same = LightCompiler.compile(world.snapshot(3), 256, 256, 256, 0, 0, 0, 1000, 20, second);
        sent[0] = 0;
        write(same, second, buffer, sent);
        assertEquals(0, sent[0]);

        // the window moves: the buffer must hold exactly the grid of the new origin
        LightCompiler.Result moved = LightCompiler.compile(world.snapshot(4), 256, 256, 256, 16, 0, -32, 1000, 20, same);
        write(moved, same, buffer, null);
        assertTrue(Arrays.equals(buffer, write(moved, null, null, null)));
        assertFalse(Arrays.equals(buffer, write(same, null, null, null)));

        // all lamps gone: the buffer is zero again
        LightCompiler.Result none = LightCompiler.compile(new World().snapshot(5), 256, 256, 256, 16, 0, -32, 1000, 20, moved);
        write(none, moved, buffer, null);
        for (int v : buffer) assertEquals(0, v);
        assertEquals(0, none.count);
        for (int m : none.mapping) assertEquals(-1, m);
    }

    @Test
    void lightSetFollowsSections() {
        LightSet set = new LightSet();
        long version = set.version();
        int[] x = { 1, 2, 3 }, y = { 4, 5, 6 }, z = { 7, 8, 9 }, id = { 10, -1, 12 };
        LightDefs.Light[] kinds = { KINDS[0], KINDS[1], KINDS[2] };
        assertTrue(set.put(1L, 3, x, y, z, kinds, id));
        assertTrue(set.version() != version);
        version = set.version();
        // the same lights again, as after a section copy that changed nothing
        assertFalse(set.put(1L, 3, x.clone(), y.clone(), z.clone(), kinds.clone(), id.clone()));
        assertEquals(version, set.version());
        // a machine switching off
        assertTrue(set.put(1L, 2, x, y, z, kinds, id));
        assertEquals(2, set.total());
        // another kind of light at the same place
        assertTrue(set.put(1L, 2, x, y, z, new LightDefs.Light[] { KINDS[3], KINDS[1] }, id));
        assertTrue(set.put(2L, 1, new int[] { 40 }, new int[] { 41 }, new int[] { 42 }, new LightDefs.Light[] { KINDS[4] }, new int[] { 7 }));
        LightSet.Snapshot snapshot = set.snapshot();
        assertEquals(3, snapshot.count);
        assertEquals(set.version(), snapshot.version);
        int sum = 0;
        for (int i = 0; i < snapshot.count; i++) sum += snapshot.x[i];
        assertEquals(1 + 2 + 40, sum);
        version = set.version();
        assertFalse(set.remove(9L));
        assertEquals(version, set.version());
        assertTrue(set.put(2L, 0, x, y, z, kinds, id), "no light left removes the section");
        assertEquals(2, set.total());
        set.clear();
        assertEquals(0, set.total());
        assertEquals(0, set.snapshot().count);
    }
}
