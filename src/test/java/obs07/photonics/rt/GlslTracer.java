package obs07.photonics.rt;

// Java transcription of the shader side traversals, used to check what the encoder writes:
// trace_wsr from the pack (lib/specular.glsl) and trace_ray from ph_raytracing.glsl.
final class GlslTracer {

    static final int[] MORTON = { 0, 1, 8, 9, 64, 65, 72, 73, 512, 513, 520, 521, 576, 577, 584, 585, 4096, 4097,
        4104, 4105, 4160, 4161, 4168, 4169, 4608, 4609, 4616, 4617, 4672, 4673, 4680, 4681 };

    static final int PH_BYTE_SIZE = 4 + 4 + 4 * 16 * 16 * 16;

    int[] rootArray;
    int[] cbArray;
    final float[] worldMinVoxel = new float[3];
    final float[] worldMaxVoxel = new float[3];
    final float[] worldOffset = new float[3];
    int rayIterationCount = 100;
    // ray_target of ph_raytracing.glsl: the block (window coordinates) that ends the ray when it is entered, null for none
    int[] rayTarget;

    static final class Result {

        boolean hit;
        boolean boundReached;
        final float[] position = new float[3];
        final float[] normal = new float[3];
        final float[] color = new float[3];
        final float[] tint = { 1f, 1f, 1f };
        final int[] voxel = new int[3];
        int blockId = -1;
        int skyBrightness;
        float skyLightMap;
        int entry;
        int iterations;
        // false when the ray hit on its very first step: the shader then leaves the normal at zero
        boolean normalSet;
        // the ray ended by entering the target block
        boolean targetReached;
    }

    static int index(int x, int y, int z) {
        return MORTON[x] | (MORTON[y] << 1) | (MORTON[z] << 2);
    }

    boolean isInside(float[] p) {
        for (int i = 0; i < 3; i++) {
            float s = (p[i] < worldMinVoxel[i] ? 0f : 1f) - (p[i] < worldMaxVoxel[i] ? 0f : 1f);
            if (s == 0f) return false;
        }
        return true;
    }

    float intersectsWorld(float[] directionInv, float[] origin) {
        if (isInside(origin)) return 0f;
        float[] tmin = new float[3], tmax = new float[3];
        for (int i = 0; i < 3; i++) {
            float tbot = directionInv[i] * (worldMinVoxel[i] - origin[i]);
            float ttop = directionInv[i] * (worldMaxVoxel[i] - origin[i]);
            tmin[i] = Math.min(ttop, tbot);
            tmax[i] = Math.max(ttop, tbot);
        }
        float t0 = Math.max(Math.max(tmin[0], tmin[1]), Math.max(tmin[0], tmin[2]));
        float t1 = Math.min(Math.min(tmax[0], tmax[1]), Math.min(tmax[0], tmax[2]));
        return t1 > Math.max(t0, 0f) ? t0 : -1f;
    }

    static int fakeAirEntry(int x, int y, int z) {
        int value = x | (y << 5) | (z << 10);
        return value | (value << 15);
    }

    static int resultSkyLight(int skyBrightness, float[] normal) {
        int index = (int) (Math.abs(normal[0]) * (normal[0] * 0.5f + 0.5f)
            + Math.abs(normal[1]) * (normal[1] * 0.5f + 2.5f)
            + Math.abs(normal[2]) * (normal[2] * 0.5f + 4.5f)
            + 0.5f);
        index = Math.max(0, Math.min(5, index));
        int level = (skyBrightness >> (index * 3)) & 0x7;
        return (int) ((level / 7f) * 15f);
    }

    static float[] unpackColor(int packed) {
        return new float[] { (packed & 0xff) / 255f, ((packed >> 8) & 0xff) / 255f, ((packed >> 16) & 0xff) / 255f,
            (127 - (packed >> 24)) / 127f };
    }

    private static float sign(float v) {
        return v > 0f ? 1f : v < 0f ? -1f : 0f;
    }

    private static float nudge(float v) {
        if (v <= 0f) return Math.min(v, -0.0001f);
        return Math.max(v, 0.0001f);
    }

    // paletteMask: 0xfff in the pack's trace_wsr, 0x1fff in trace_ray.
    // mode 0: trace_wsr without TRANSLUCENT_IN_REFLECTIONS (any voxel stops the ray)
    // mode 1: trace_ray with PH_USE_TRANSPARENCY and transparency = true (translucent blocks are skipped and tint)
    // mode 2: trace_ray with transparency = false
    Result trace(float[] origin, float[] dir, int paletteMask, int mode) {
        Result r = new Result();
        float[] d = dir.clone();
        if (mode != 0) for (int i = 0; i < 3; i++) d[i] = nudge(d[i]);
        float len = (float) Math.sqrt(d[0] * d[0] + d[1] * d[1] + d[2] * d[2]);
        for (int i = 0; i < 3; i++) d[i] = d[i] / len;

        float[] dInv = { 1f / d[0], 1f / d[1], 1f / d[2] };
        float[] origin16 = { 16f * origin[0], 16f * origin[1], 16f * origin[2] };
        float t0 = intersectsWorld(dInv, origin16);
        if (t0 == -1f) return r;

        float[] position = new float[3];
        for (int i = 0; i < 3; i++) position[i] = origin[i] * 16f + (t0 + 0.03f) * d[i];

        float[] dSign = { sign(d[0]), sign(d[1]), sign(d[2]) };
        int[] intersectionIndex = { (int) (7.5f * dSign[0] + 7.5f), (int) (7.5f * dSign[1] + 12.5f),
            (int) (7.5f * dSign[2] + 17.5f) };
        float[] skipDelta = { dSign[0] * 0.00001f, dSign[1] * 0.00001f, dSign[2] * 0.00001f };
        int[] intersectionOffset = { Math.max((int) dSign[0], 0), Math.max((int) dSign[1], 0),
            Math.max((int) dSign[2], 0) };

        int tMin = -1;
        int blockIndex = -1;
        int voxelIndex = 0;
        int[] newIndex = new int[3];
        int[] oldIndex = new int[3];
        int[] entries = new int[3];
        float[] previousTint = { -1f, -1f, -1f };
        int[] w = new int[3];
        int i = rayIterationCount;
        for (; !(r.boundReached = i < 0); i--) {
            for (int a = 0; a < 3; a++) w[a] = (int) position[a];
            if (!isInside(position)) {
                r.iterations = rayIterationCount - i;
                return r;
            }
            if (rayTarget != null && (w[0] >> 4) == rayTarget[0] && (w[1] >> 4) == rayTarget[1] && (w[2] >> 4) == rayTarget[2]) {
                r.hit = true;
                r.targetReached = true;
                break;
            }
            int scale;
            int entry;

            newIndex[0] = index((w[0] >> 8) & 31, (w[1] >> 8) & 31, (w[2] >> 8) & 31);
            if (newIndex[0] != oldIndex[0]) entries[0] = rootArray[newIndex[0]];

            if (entries[0] < 0) {
                int bx = (w[0] >> 4) & 15, by = (w[1] >> 4) & 15, bz = (w[2] >> 4) & 15;
                newIndex[1] = -entries[0] + index(bx, by, bz);
                if (newIndex[1] != oldIndex[1]) {
                    entries[1] = cbArray[newIndex[1]];
                    if (entries[1] < 0) {
                        int blockData = -entries[1];
                        blockIndex = (blockData & paletteMask) * (PH_BYTE_SIZE / 4);
                        r.skyBrightness = blockData >> 13;
                        r.blockId = cbArray[blockIndex];
                        voxelIndex = blockIndex + 2;
                    } else {
                        blockIndex = -1;
                    }
                }
                if (blockIndex != -1) {
                    newIndex[2] = voxelIndex + index(w[0] & 15, w[1] & 15, w[2] & 15);
                    if (newIndex[2] != oldIndex[2]) entries[2] = cbArray[newIndex[2]];
                    if (entries[2] < 0) {
                        if (mode != 1 || (-entries[2] & 0x7f000000) == 0) {
                            r.hit = true;
                            break;
                        }
                        float[] color = unpackColor(-entries[2]);
                        if (previousTint[0] != color[0] || previousTint[1] != color[1]
                            || previousTint[2] != color[2]) {
                            float edge = 0.5f < color[3] ? 0f : 1f;
                            float weight = Math.abs(color[3] * 2f - 1f);
                            for (int a = 0; a < 3; a++) {
                                r.tint[a] *= color[a] + (edge - color[a]) * weight;
                                previousTint[a] = color[a];
                            }
                        }
                        scale = 4;
                        entry = fakeAirEntry(bx, by, bz);
                    } else {
                        scale = 0;
                        entry = entries[2];
                    }
                } else {
                    scale = 4;
                    entry = entries[1];
                }
            } else {
                scale = 8;
                entry = entries[0];
            }
            System.arraycopy(newIndex, 0, oldIndex, 0, 3);

            int[] intersection = new int[3];
            for (int a = 0; a < 3; a++) {
                intersection[a] = (((entry >> intersectionIndex[a]) & 31) + intersectionOffset[a]) << scale;
            }
            scale += 4;
            if (scale == 12) scale++;
            float[] t = new float[3];
            for (int a = 0; a < 3; a++) {
                intersection[a] += w[a] & (-1 << scale);
                t[a] = (intersection[a] - position[a]) * dInv[a];
            }
            tMin = t[0] >= t[1] ? 1 : 0;
            tMin = t[2] < t[tMin] ? 2 : tMin;
            float step = t[tMin];
            for (int a = 0; a < 3; a++) position[a] += step * d[a];
            position[tMin] = (intersection[tMin] * 0.01f + skipDelta[tMin]) * 100f;
        }
        r.iterations = rayIterationCount - i;
        r.entry = entries[2];
        r.color[0] = ((-entries[2]) & 0xff) / 255f;
        r.color[1] = ((-entries[2] >> 8) & 0xff) / 255f;
        r.color[2] = ((-entries[2] >> 16) & 0xff) / 255f;
        for (int a = 0; a < 3; a++) {
            r.position[a] = position[a] / 16f;
            r.voxel[a] = w[a];
        }
        if (tMin != -1) r.normal[tMin] = sign(-dSign[tMin]);
        r.normalSet = tMin != -1;
        r.skyLightMap = resultSkyLight(r.skyBrightness, r.normal) / 15f;
        return r;
    }

    // get_block_pointer + get_block_id from ph_raytracing.glsl, position in blocks relative to the window
    int blockId(float[] position) {
        return blockId(position, 0xfff);
    }

    // paletteMask: 0xfff as shipped, 0x1fff once the mod widened it in the loaded source
    int blockId(float[] position, int paletteMask) {
        float[] p16 = { 16f * position[0], 16f * position[1], 16f * position[2] };
        if (!isInside(p16)) return -1;
        int wx = (int) position[0], wy = (int) position[1], wz = (int) position[2];
        int index = rootArray[index((wx >> 4) & 31, (wy >> 4) & 31, (wz >> 4) & 31)];
        if (index >= 0) return -1;
        index = cbArray[-index + index(wx & 15, wy & 15, wz & 15)];
        if (index >= 0) return -1;
        return cbArray[(-index & paletteMask) * (PH_BYTE_SIZE / 4)];
    }
}
