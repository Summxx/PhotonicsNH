package obs07.photonics.rt;

import java.awt.image.BufferedImage;
import java.io.File;
import java.util.Random;

import javax.imageio.ImageIO;

import obs07.photonics.shader.LightDefs;

// A software run of the lamp part of the basic lighting pass on a small scene: a transcription of
// sample_direct / ph_process_direct / ph_sample_direct_lighting / jitter_sample_position (basic/lighting.fsh,
// common/util.glsl), of the attenuation of the Eclipse pack (photonics/modifiers/attenuation_modifier.glsl,
// plain surfaces) and of the statements the mod puts in their place, over the real structure and light grid.
final class LampLab {

    // how the pass runs
    static final class Mode {

        final String name;
        // ph_light_jitter_radius, and the lamps of a place aimed at their disk every frame
        float jitter = 1f / 16f;
        int soft = 3;
        // the blend of the mod: rays per frame over all lamps of the place, history in rounds of the list
        boolean blend;
        int rays = 3, rounds = 32;
        // the fade of each lamp to nothing at the distance where the grid stops listing it
        boolean fade;
        float cutoff = 0.003f, colourWeight = 0.5f;
        int samples = 20;

        Mode(String name) {
            this.name = name;
        }
    }

    static final int STONE = 1, GREEN = 2, BLUE = 3;
    static final int FLOOR = 99;

    final Scene scene;
    final TestWorld world = new TestWorld();
    final LightDefs.Light green, blue;
    private final java.util.List<int[]> lamps = new java.util.ArrayList<>();
    private final java.util.List<LightDefs.Light> kinds = new java.util.ArrayList<>();
    LightCompiler.Result grid;
    int[] registry;
    long rays;
    Mode mode;

    // a wall with two grooves one block wide and deep, a tube of thin lit microblocks at the back of each,
    // a floor, and a wall coming back towards the viewer on the right
    LampLab() {
        world.model(STONE, 1, TestWorld.cube(VoxelColor.pack(150, 150, 155, 127)));
        world.model(GREEN, 510, TestWorld.box(VoxelColor.pack(112, 227, 1, 127), 7, 0, 13, 9, 16, 15));
        world.model(BLUE, 510, TestWorld.box(VoxelColor.pack(1, 66, 255, 127), 7, 0, 13, 9, 16, 15));
        for (int x = 84; x <= 120; x++) {
            for (int z = 88; z <= 111; z++) world.set(x, FLOOR, z, STONE);
            for (int y = 100; y <= 117; y++) {
                world.set(x, y, 110, STONE);
                world.set(x, y, 111, STONE);
            }
        }
        for (int z = 100; z <= 109; z++) for (int y = 100; y <= 117; y++) world.set(113, y, z, STONE);
        // what a strip of 2 x 2 voxels shows of a full lamp, as Resolver.sizeFactor gives it
        float size = (float) Math.sqrt((4 * 2 / 16f + 2 * 4 / 256f) / 6f);
        green = LightDefs.scaled(lamp(0.439f, 0.890f, 0f), size);
        blue = LightDefs.scaled(lamp(0f, 0.259f, 1f), size);
        for (int y = 100; y <= 113; y++) {
            tube(105, y, GREEN, green);
            tube(96, y, BLUE, blue);
        }
        scene = new Scene(world, 512, Layout.PALETTE_SLOTS_WIDE);
        world.feed(scene.structure);
        scene.upload(104, 104, 100);
    }

    private static LightDefs.Light lamp(float r, float g, float b) {
        LightDefs.Light light = new LightDefs.Light();
        light.r = r;
        light.g = g;
        light.b = b;
        light.intensity = 45f;
        light.radius = 12f;
        light.falloff = 0.4f;
        return light;
    }

    private void tube(int x, int y, int state, LightDefs.Light kind) {
        world.set(x, y, 110, state);
        lamps.add(new int[] { x, y, 110 });
        kinds.add(kind);
    }

    void use(Mode mode) {
        this.mode = mode;
        int n = lamps.size();
        int[] x = new int[n], y = new int[n], z = new int[n], id = new int[n];
        for (int i = 0; i < n; i++) {
            x[i] = lamps.get(i)[0];
            y[i] = lamps.get(i)[1];
            z[i] = lamps.get(i)[2];
            id[i] = 510;
        }
        LightSet.Snapshot snapshot = new LightSet.Snapshot(1, n, x, y, z, kinds.toArray(new LightDefs.Light[0]), id);
        grid = LightCompiler.compile(snapshot, 104, 104, 100, scene.ox * 16, scene.oy * 16, scene.oz * 16, 4000, mode.samples, null,
            mode.cutoff, mode.colourWeight, mode.fade);
        registry = new int[LightCompiler.ROWS * grid.rowInts()];
        for (int row = 0; row < LightCompiler.ROWS; row++) if (!grid.rowEmpty(row)) grid.row(row, registry, row * grid.rowInts());
        rays = 0;
    }

    // ---- the shader side ----

    private static float dot(float[] a, float[] b) {
        return a[0] * b[0] + a[1] * b[1] + a[2] * b[2];
    }

    private static float[] cross(float[] a, float[] b) {
        return new float[] { a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0] };
    }

    private static float[] normalize(float[] a) {
        float l = (float) Math.sqrt(dot(a, a));
        return new float[] { a[0] / l, a[1] / l, a[2] / l };
    }

    // load_light_offset
    int offset(float[] p) {
        return (1 + mode.samples) * (int) (Math.floor(p[1] / 8f) * 64 * 64 + Math.floor(p[2] / 8f) * 64 + Math.floor(p[0] / 8f));
    }

    // load_light: position relative to the structure
    private float[] position(int index) {
        float[] l = grid.list;
        return new float[] { l[index * 12] - scene.ox * 16, l[index * 12 + 1] - scene.oy * 16, l[index * 12 + 2] - scene.oz * 16 };
    }

    // jitter_sample_position
    private float[] jitter(float[] position, float[] origin, Random random) {
        float[] centre = { (float) Math.floor(position[0]) + 0.5f, (float) Math.floor(position[1]) + 0.5f, (float) Math.floor(position[2]) + 0.5f };
        float a = random.nextFloat(), b = random.nextFloat();
        float[] dir = { centre[0] - origin[0], centre[1] - origin[1], centre[2] - origin[2] };
        float[] tangent = normalize(cross(dir, normalize(new float[] { 0f, 1f, 1f })));
        float[] bitangent = normalize(cross(tangent, dir));
        float radius = mode.jitter * (float) Math.sqrt(a);
        float angle = b * 2f * 3.14159265f;
        float px = radius * (float) Math.cos(angle), py = radius * (float) Math.sin(angle);
        return new float[] { centre[0] + px * tangent[0] + py * bitangent[0], centre[1] + px * tangent[1] + py * bitangent[1],
            centre[2] + px * tangent[2] + py * bitangent[2] };
    }

    // ph_sample_direct_lighting with the attenuation of the pack; target: where the ray aims (the centre, or a point of the disk)
    float[] sample(float[] position, float[] normal, int index, float[] target) {
        float[] l = grid.list;
        float scale = 0.02f;
        float[] origin = { position[0] + normal[0] * scale, position[1] + normal[1] * scale, position[2] + normal[2] * scale };
        float[] toLight = { target[0] - origin[0], target[1] - origin[1], target[2] - origin[2] };
        float d2 = dot(toLight, toLight);
        float[] dir = normalize(toLight);
        if (dot(dir, normal) < 0.01f) return new float[3];
        float k = l[index * 12 + 10] * l[index * 12 + 9], constant = l[index * 12 + 8];
        float att = 1f / (d2 * k + constant);
        float shade = att * Math.max(0f, Math.min(1f, dot(normal, dir)));
        if (mode.fade) {
            // what the mod adds after the attenuation: down to nothing at the distance kept in the record
            float reach = l[index * 12 + 11];
            float end = 1f / (reach * reach * k + constant);
            shade *= Math.max(0f, att - end) / (att * (1f - end * constant));
        }
        float[] color = { l[index * 12 + 4] * shade, l[index * 12 + 5] * shade, l[index * 12 + 6] * shade };
        boolean same = Math.floor(target[0]) == Math.floor(position[0]) && Math.floor(target[1]) == Math.floor(position[1])
            && Math.floor(target[2]) == Math.floor(position[2]);
        if (same) return color;
        if (0.2126f * color[0] + 0.7152f * color[1] + 0.0722f * color[2] < 0.0001f) return new float[3];
        scene.tracer.rayTarget = new int[] { (int) target[0], (int) target[1], (int) target[2] };
        scene.tracer.rayIterationCount = 20;
        GlslTracer.Result hit = scene.tracer.trace(origin, dir, 0x1fff, 1);
        scene.tracer.rayTarget = null;
        scene.tracer.rayIterationCount = 100;
        rays++;
        if (!hit.hit) return new float[3];
        if (Math.floor(target[0]) != Math.floor(hit.position[0]) || Math.floor(target[1]) != Math.floor(hit.position[1])
            || Math.floor(target[2]) != Math.floor(hit.position[2])) return new float[3];
        for (int i = 0; i < 3; i++) color[i] *= hit.tint[i];
        return color;
    }

    // the lamp cache of the mod (ph_recall / ph_remember) for surfaces that face up, near the camera
    static final class Kept {

        final float cell;
        private final java.util.HashMap<Long, float[]> cells = new java.util.HashMap<>();
        long hits, misses;

        Kept(float cell) {
            this.cell = cell;
        }

        private static long key(int x, int y, int z, int count) {
            return ((long) (x & 0xfffff) << 44) | ((long) (y & 0xfff) << 32) | ((long) (z & 0xfffff) << 12) | (count & 0xfff);
        }

        float[] recall(float[] p, int count) {
            float u = p[2] / cell - 0.5f, v = p[0] / cell - 0.5f;
            int y = (int) Math.floor((p[1] + 0.03f) / cell), bu = (int) Math.floor(u), bv = (int) Math.floor(v);
            float fu = u - bu, fv = v - bv, total = 0f;
            float[] sum = new float[4];
            for (int i = 0; i < 4; i++) {
                float[] kept = cells.get(key(bv + (i >> 1), y, bu + (i & 1), count));
                if (kept == null) continue;
                float w = ((i & 1) != 0 ? fu : 1f - fu) * ((i >> 1) != 0 ? fv : 1f - fv);
                for (int c = 0; c < 4; c++) sum[c] += w * kept[c];
                total += w;
            }
            if (total < 0.3f) {
                misses++;
                return null;
            }
            hits++;
            return new float[] { sum[0] / total, sum[1] / total, sum[2] / total, sum[3] / total };
        }

        void remember(float[] p, int count, float[] light) {
            long key = key((int) Math.floor(p[0] / cell), (int) Math.floor((p[1] + 0.03f) / cell), (int) Math.floor(p[2] / cell), count);
            float[] kept = cells.get(key);
            if (kept == null) {
                cells.put(key, new float[] { half(light[0]), half(light[1]), half(light[2]), 1f });
                return;
            }
            kept[3] = Math.min(kept[3] + 1f, 16f);
            for (int c = 0; c < 3; c++) kept[c] = half(kept[c] + (light[c] - kept[c]) / kept[3]);
        }
    }

    Kept kept;

    // what a pixel keeps from frame to frame: the two targets direct and direct_soft
    static final class History {

        final float[] direct = new float[4], soft = new float[4];
        // the pixel
        int x, y;
    }

    private static void add(float[] to, float[] colour, float factor) {
        for (int i = 0; i < 3; i++) to[i] += factor * colour[i];
    }

    // one frame of sample_direct for a pixel whose history holds (a still camera)
    void frame(History h, float[] position, float[] normal, Random random, int frameCounter) {
        int offset = offset(position);
        int count = registry[offset];
        float[] origin = { position[0] + normal[0] * 0.02f, position[1] + normal[1] * 0.02f, position[2] + normal[2] * 0.02f };
        if (!mode.blend) {
            // the pass as shipped: the history of a pixel restarts at random, the lamps past the first ones get
            // one ray to their centre and are kept, the first ones a ray to their disk every frame
            if (random.nextFloat() > 0.995f) {
                java.util.Arrays.fill(h.direct, 0f);
                java.util.Arrays.fill(h.soft, 0f);
            }
            int soft = Math.min(mode.soft, count);
            for (; h.direct[3] < count - soft; h.direct[3]++) {
                int index = registry[soft + (int) h.direct[3] + offset + 1];
                add(h.direct, sample(position, normal, index, position(index)), 1f);
            }
            for (int i = 0; i < soft; i++) {
                int index = registry[((int) h.soft[3] % soft) + offset + 1];
                add(h.soft, sample(position, normal, index, jitter(position(index), origin, random)), soft);
                h.soft[3]++;
            }
            h.direct[3] = Math.max(h.direct[3], 0.01f);
            h.soft[3] = Math.max(h.soft[3], 0.01f);
            return;
        }
        // the statements of the mod (LampBlend)
        if (count <= 0) {
            java.util.Arrays.fill(h.direct, 0f);
            java.util.Arrays.fill(h.soft, 0f);
            h.soft[3] = 1f;
            return;
        }
        float share = 1f / count;
        float[] part = { -h.direct[0] * count, -h.direct[1] * count, -h.direct[2] * count };
        float[] mean = { h.soft[0] + h.direct[0], h.soft[1] + h.direct[1], h.soft[2] + h.direct[2] };
        int place = (int) h.direct[3];
        int rounds = (int) (h.soft[3] * 128f + 0.5f);
        if (h.soft[3] < 0.004f || h.soft[3] > 0.75f) {
            // a new history: every lamp once, at a point of its disk
            java.util.Arrays.fill(mean, 0f);
            rounds = 1;
            int first = Math.min(count, obs07.photonics.shader.LampBlend.FIRST + obs07.photonics.shader.LampBlend.SCAN);
            float[] found = kept != null ? kept.recall(position, count) : null;
            if (found != null) {
                mean = new float[] { found[0], found[1], found[2] };
                // a cell that few pixels fed counts for few rounds
                rounds = 1 + (int) Math.min(found[3], obs07.photonics.shader.LampBlend.KEPT - 1);
                first = 0;
            }
            for (int i = 0, traced = 0; i < first && traced < obs07.photonics.shader.LampBlend.FIRST; i++) {
                int index = registry[offset + 1 + i];
                if (behind(position(index), origin, normal)) continue;
                add(mean, sample(position, normal, index, aim(position(index), origin, index, frameCounter & 1023, h)), 1f);
                traced++;
            }
            java.util.Arrays.fill(part, 0f);
            place = 0;
        } else {
            if (place >= count) {
                java.util.Arrays.fill(part, 0f);
                place = 0;
            }
            for (int i = 0, traced = 0; i < mode.rays + obs07.photonics.shader.LampBlend.SCAN && traced < mode.rays && place < count; i++) {
                int index = registry[offset + 1 + place];
                place++;
                // a lamp behind the surface takes no ray and no turn
                if (behind(position(index), origin, normal)) continue;
                add(part, sample(position, normal, index, aim(position(index), origin, index, rounds, h)), 1f);
                traced++;
            }
            if (place >= count) {
                rounds = rounds >= 64 ? 33 : rounds + 1;
                float weight = 1f / Math.min(rounds - 1, mode.rounds);
                for (int i = 0; i < 3; i++) mean[i] = Math.max(0f, mean[i] + (part[i] - mean[i]) * weight);
                if (kept != null) kept.remember(position, count, mean);
                java.util.Arrays.fill(part, 0f);
                place = 0;
            }
        }
        for (int i = 0; i < 3; i++) {
            // direct is a target of half floats
            h.direct[i] = half(-part[i] * share);
            h.soft[i] = mean[i] + part[i] * share;
        }
        h.direct[3] = Math.max(place, 0.01f);
        h.soft[3] = Math.max(rounds / 128f, 0.01f);
    }

    private static boolean behind(float[] light, float[] origin, float[] normal) {
        return (light[0] - origin[0]) * normal[0] + (light[1] - origin[1]) * normal[1] + (light[2] - origin[2]) * normal[2] < -0.5f;
    }

    // the eleven bits a half float keeps
    private static float half(float v) {
        if (v == 0f) return 0f;
        float unit = Math.scalb(1f, Math.getExponent(v) - 10);
        return Math.round(v / unit) * unit;
    }

    // ph_aim: a point of the disk of a lamp for one turn, a fixed sequence shifted for each pixel and lamp
    private float[] aim(float[] position, float[] origin, int lamp, int turn, History h) {
        int hash = h.x * 1973 + h.y * 9277 + lamp * 26699;
        hash = (hash ^ 61) ^ (hash >>> 16);
        hash *= 9;
        hash ^= hash >>> 4;
        hash *= 0x27d4eb2d;
        hash ^= hash >>> 15;
        float u = (hash & 0xffff) / 65536f + turn * 0.7548777f, v = (hash >>> 16) / 65536f + turn * 0.5698403f;
        u -= (float) Math.floor(u);
        v -= (float) Math.floor(v);
        float[] centre = { (float) Math.floor(position[0]) + 0.5f, (float) Math.floor(position[1]) + 0.5f, (float) Math.floor(position[2]) + 0.5f };
        float[] dir = { centre[0] - origin[0], centre[1] - origin[1], centre[2] - origin[2] };
        float[] tangent = normalize(cross(dir, normalize(new float[] { 0f, 1f, 1f })));
        float[] bitangent = normalize(cross(tangent, dir));
        float radius = mode.jitter * (float) Math.sqrt(u);
        float angle = v * 6.2831853f;
        float px = radius * (float) Math.cos(angle), py = radius * (float) Math.sin(angle);
        return new float[] { centre[0] + px * tangent[0] + py * bitangent[0], centre[1] + px * tangent[1] + py * bitangent[1],
            centre[2] + px * tangent[2] + py * bitangent[2] };
    }

    // sample_photonics_direct of basic/samplers.glsl
    static float[] shown(History h) {
        float a = Math.max(h.soft[3], 1f);
        return new float[] { h.soft[0] / a + h.direct[0], h.soft[1] / a + h.direct[1], h.soft[2] / a + h.direct[2] };
    }

    // lamp light at a surface point (world coordinates) after a number of frames with a still camera
    float[] light(double x, double y, double z, float[] normal, int frames, long seed) {
        float[] p = scene.rt(x - 0.01 * normal[0], y - 0.01 * normal[1], z - 0.01 * normal[2]);
        History h = new History();
        h.x = (int) (seed & 0x3ff);
        h.y = (int) (seed >> 10 & 0x3ff);
        Random random = new Random(seed);
        for (int f = 0; f < frames; f++) frame(h, p, normal, random, 5000 + f);
        return shown(h);
    }

    static float luminance(float[] c) {
        return 0.2126f * c[0] + 0.7152f * c[1] + 0.0722f * c[2];
    }

    // ---- a view of the scene ----

    // the first surface a ray of the viewer meets: {x, y, z, nx, ny, nz} in world coordinates, null for none
    double[] surface(double[] eye, double[] dir) {
        scene.tracer.rayTarget = null;
        scene.tracer.rayIterationCount = 100;
        GlslTracer.Result hit = scene.tracer.trace(scene.rt(eye[0], eye[1], eye[2]), new float[] { (float) dir[0], (float) dir[1], (float) dir[2] },
            0x1fff, 2);
        if (!hit.hit || !hit.normalSet) return null;
        return new double[] { hit.position[0] + scene.ox * 16, hit.position[1] + scene.oy * 16, hit.position[2] + scene.oz * 16, hit.normal[0],
            hit.normal[1], hit.normal[2], hit.color[0], hit.color[1], hit.color[2] };
    }

    // lamp light times the colour of the surface, clipped as a display does; the tubes themselves are drawn lit
    void picture(File file, int width, int height, int frames) throws Exception {
        double[] eye = { 101.3, 105.5, 96.5 }, at = { 106.5, 102.0, 110.0 };
        double[] forward = { at[0] - eye[0], at[1] - eye[1], at[2] - eye[2] };
        double fl = Math.sqrt(forward[0] * forward[0] + forward[1] * forward[1] + forward[2] * forward[2]);
        for (int i = 0; i < 3; i++) forward[i] /= fl;
        double[] right = { -forward[2], 0, forward[0] };
        double rl = Math.sqrt(right[0] * right[0] + right[2] * right[2]);
        right[0] /= rl;
        right[2] /= rl;
        double[] up = { right[1] * forward[2] - right[2] * forward[1], right[2] * forward[0] - right[0] * forward[2],
            right[0] * forward[1] - right[1] * forward[0] };
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        double tan = Math.tan(Math.toRadians(35));
        for (int py = 0; py < height; py++) {
            for (int px = 0; px < width; px++) {
                double sx = (2.0 * (px + 0.5) / width - 1.0) * tan * width / height, sy = (1.0 - 2.0 * (py + 0.5) / height) * tan;
                double[] dir = { forward[0] + sx * right[0] + sy * up[0], forward[1] + sx * right[1] + sy * up[1],
                    forward[2] + sx * right[2] + sy * up[2] };
                double[] s = surface(eye, dir);
                int rgb = 0x0a0c12;
                if (s != null) {
                    float[] c;
                    if (s[6] != s[7]) {
                        c = new float[] { (float) s[6] * 2f, (float) s[7] * 2f, (float) s[8] * 2f };
                    } else {
                        float[] n = { (float) s[3], (float) s[4], (float) s[5] };
                        c = light(s[0], s[1], s[2], n, frames, px * 7919L + py * 104729L);
                        for (int i = 0; i < 3; i++) c[i] = c[i] * (float) s[6] * 1.3f + 0.012f;
                    }
                    rgb = 0;
                    for (int i = 0; i < 3; i++) {
                        int v = (int) Math.round(255.0 * Math.pow(Math.max(0f, Math.min(1f, c[i])), 1 / 2.2));
                        rgb = rgb << 8 | v;
                    }
                }
                image.setRGB(px, py, rgb);
            }
        }
        file.getParentFile().mkdirs();
        ImageIO.write(image, "png", file);
    }
}
