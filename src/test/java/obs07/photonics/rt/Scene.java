package obs07.photonics.rt;

// A test world encoded into flat arrays, plus the comparison between the shader traversal and an exact walk.
final class Scene {

    final TestWorld world;
    final Structure structure;
    final GlslTracer tracer = new GlslTracer();
    final int[] cb;
    final int[] root = new int[Layout.ROOT_CELLS];
    int ox, oy, oz;
    int uploads;

    long rays, hits, misses, bounded;

    Scene(TestWorld world, int maxSections) {
        this(world, maxSections, Layout.PALETTE_SLOTS);
    }

    Scene(TestWorld world, int maxSections, int paletteSlots) {
        this.world = world;
        this.structure = new Structure(maxSections, paletteSlots);
        this.cb = new int[Layout.paletteInts(paletteSlots) + maxSections * Layout.NODE_CELLS];
        tracer.cbArray = cb;
        tracer.rootArray = root;
    }

    void upload(double camX, double camY, double camZ) {
        ox = Layout.windowOrigin((int) Math.floor(camX));
        oy = Layout.windowOrigin((int) Math.floor(camY));
        oz = Layout.windowOrigin((int) Math.floor(camZ));
        structure.setOrigin(ox, oy, oz);
        structure.flush(new Structure.Sink() {

            @Override
            public void cb(int intOffset, int[] data) {
                System.arraycopy(data, 0, cb, intOffset, data.length);
                uploads++;
            }

            @Override
            public void root(int[] data) {
                System.arraycopy(data, 0, root, 0, data.length);
                uploads++;
            }
        });
        for (int i = 0; i < 3; i++) {
            tracer.worldMinVoxel[i] = structure.minVoxel()[i];
            tracer.worldMaxVoxel[i] = structure.maxVoxel()[i];
        }
        tracer.worldOffset[0] = ox * 16;
        tracer.worldOffset[1] = oy * 16;
        tracer.worldOffset[2] = oz * 16;
    }

    float[] rt(double x, double y, double z) {
        return new float[] { (float) (x - ox * 16), (float) (y - oy * 16), (float) (z - oz * 16) };
    }

    int worldVoxel(int vx, int vy, int vz) {
        return world.voxel(vx + ox * 256, vy + oy * 256, vz + oz * 256);
    }

    // traces a ray given in world block coordinates and compares with the exact walk; returns null when
    // they agree, a message otherwise
    String check(double x, double y, double z, double dx, double dy, double dz, int mask, int mode,
        GlslTracer.Result[] out) {
        float[] origin = rt(x, y, z);
        float[] dir = { (float) dx, (float) dy, (float) dz };
        GlslTracer.Result r = tracer.trace(origin, dir, mask, mode);
        if (out != null) out[0] = r;
        rays++;

        double len = Math.sqrt((double) dir[0] * dir[0] + (double) dir[1] * dir[1] + (double) dir[2] * dir[2]);
        double[] d = { dir[0] / len, dir[1] / len, dir[2] / len };
        double[] o = { origin[0] * 16.0, origin[1] * 16.0, origin[2] * 16.0 };
        double tMax = Double.POSITIVE_INFINITY;
        for (int i = 0; i < 3; i++) {
            double a = (tracer.worldMinVoxel[i] - o[i]) / d[i], b = (tracer.worldMaxVoxel[i] - o[i]) / d[i];
            tMax = Math.min(tMax, Math.max(a, b));
        }

        final boolean skipTranslucent = mode == 1;
        double[] truth = TestWorld.walk(o, d, tMax, (vx, vy, vz, t) -> {
            int c = worldVoxel(vx, vy, vz);
            if (c == 0) return false;
            if (skipTranslucent && !VoxelColor.opaque(c)) return false;
            return !Double.isNaN(TestWorld.enter(o, d, vx, vy, vz, -0.02));
        });

        if (r.boundReached) {
            bounded++;
            return null;
        }
        if (!r.hit) {
            misses++;
            if (truth != null) {
                return "missed voxel " + (int) truth[0] + "," + (int) truth[1] + "," + (int) truth[2] + " at t="
                    + truth[3];
            }
            return null;
        }
        hits++;
        int c = worldVoxel(r.voxel[0], r.voxel[1], r.voxel[2]);
        if (c == 0) return "hit an empty voxel " + r.voxel[0] + "," + r.voxel[1] + "," + r.voxel[2];
        double tw = TestWorld.enter(o, d, r.voxel[0], r.voxel[1], r.voxel[2], 0.02);
        if (Double.isNaN(tw)) return "hit voxel is not on the ray";
        if (truth != null && truth[3] < tw - 0.05) {
            return "skipped voxel " + (int) truth[0] + "," + (int) truth[1] + "," + (int) truth[2];
        }
        if (r.entry != -c) return "wrong voxel payload";
        float[] rgb = { (c & 0xff) / 255f, ((c >> 8) & 0xff) / 255f, ((c >> 16) & 0xff) / 255f };
        for (int i = 0; i < 3; i++) if (rgb[i] != r.color[i]) return "wrong colour";
        int bx = (r.voxel[0] >> 4) + ox * 16, by = (r.voxel[1] >> 4) + oy * 16, bz = (r.voxel[2] >> 4) + oz * 16;
        int state = world.get(bx, by, bz);
        if (r.blockId != world.blockIds.get(state)) return "wrong block id " + r.blockId;
        if (r.skyBrightness != world.expectedSky(bx, by, bz)) return "wrong sky light";
        double exact = TestWorld.enter(o, d, r.voxel[0], r.voxel[1], r.voxel[2], 0);
        if (!Double.isNaN(exact) && r.normalSet) {
            for (int i = 0; i < 3; i++) {
                if (Math.abs(r.position[i] * 16.0 - (o[i] + exact * d[i])) > 0.1) return "hit position off by more than 0.1";
            }
        }
        if (!r.normalSet) return null;
        // entry face, when it is not a near tie
        double best = -1, second = -1;
        int axis = -1;
        for (int i = 0; i < 3; i++) {
            double plane = d[i] > 0 ? r.voxel[i] : r.voxel[i] + 1;
            double t = (plane - o[i]) / d[i];
            if (t > best) {
                second = best;
                best = t;
                axis = i;
            } else if (t > second) {
                second = t;
            }
        }
        if (best - second > 0.05) {
            for (int i = 0; i < 3; i++) {
                float expected = i == axis ? (d[i] > 0 ? -1f : 1f) : 0f;
                if (r.normal[i] != expected) return "wrong normal";
            }
        }
        return null;
    }
}
