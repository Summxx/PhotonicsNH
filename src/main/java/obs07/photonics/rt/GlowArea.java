package obs07.photonics.rt;

import java.util.Arrays;

// How much of a face of a block glows, seen from each of its six sides: each quad is read at the resolution of its
// texture onto a grid of the face it turns to, quads over the same spot count once (the strongest), and the side
// that glows most is the one that counts. level() turns that share into a light level (Tipers's area lights).
public final class GlowArea {

    // cells of the grid along a side of a face
    public static final int CELLS = 16;
    private static final float CELL = 1f / (CELLS * CELLS);
    private static final int MAX_STEPS = 64;

    private final float[][] faces = new float[6][CELLS * CELLS];
    // glowing area of the quad being read, by cell
    private final float[] quad = new float[CELLS * CELLS];
    private final int[] touched = new int[CELLS * CELLS];
    private int touchedCount, used;
    private final Glow tint = new Glow();

    public void clear() {
        for (int f = 0; f < 6; f++) if ((used & 1 << f) != 0) Arrays.fill(faces[f], 0f);
        used = 0;
        tint.clear();
    }

    // One quad: four vertices from o, block local, texture coordinates in an atlas of w x h texels, r g b the colour
    // of its vertices. A texel glows by its labPBR emission (alpha 1..254 of the specular texture) where it is opaque.
    public void quad(float[] x, float[] y, float[] z, float[] u, float[] v, int o, float r, float g, float b,
        Voxelizer.Texture albedo, Voxelizer.Texture specular, int w, int h) {
        float ax = x[o + 2] - x[o], ay = y[o + 2] - y[o], az = z[o + 2] - z[o];
        float bx = x[o + 3] - x[o + 1], by = y[o + 3] - y[o + 1], bz = z[o + 3] - z[o + 1];
        float nx = ay * bz - az * by, ny = az * bx - ax * bz, nz = ax * by - ay * bx;
        float length = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (!(length > 1e-9f)) return;
        int face = Voxelizer.face(nx, ny, nz);
        float onFace = Math.abs(face < 2 ? nx : face < 4 ? ny : nz) / 2f;
        int across = steps(x, y, z, u, v, o, o + 1, w, h), down = steps(x, y, z, u, v, o, o + 3, w, h);
        // the surface a sample stands for, as drawn and as seen from its side
        float weight = length / 2f / (across * down), seen = onFace / (across * down);
        for (int j = 0; j < down; j++) {
            float t = (j + 0.5f) / down;
            for (int i = 0; i < across; i++) {
                float s = (i + 0.5f) / across;
                float w0 = (1 - s) * (1 - t), w1 = s * (1 - t), w2 = s * t, w3 = (1 - s) * t;
                float tu = w0 * u[o] + w1 * u[o + 1] + w2 * u[o + 2] + w3 * u[o + 3];
                float tv = w0 * v[o] + w1 * v[o + 1] + w2 * v[o + 2] + w3 * v[o + 3];
                int a = specular.rgba(tu, tv) >>> 24;
                if (a == 0 || a == 255) continue;
                int texel = albedo.rgba(tu, tv);
                if ((texel >>> 24) < 128) continue;
                float emits = a / 254f;
                tint.add((texel & 0xff) / 255f * r, ((texel >> 8) & 0xff) / 255f * g, ((texel >> 16) & 0xff) / 255f * b, weight * emits, 0f);
                float px = w0 * x[o] + w1 * x[o + 1] + w2 * x[o + 2] + w3 * x[o + 3];
                float py = w0 * y[o] + w1 * y[o + 1] + w2 * y[o + 2] + w3 * y[o + 3];
                float pz = w0 * z[o] + w1 * z[o + 1] + w2 * z[o + 2] + w3 * z[o + 3];
                mark(face, px, py, pz, seen * emits);
            }
        }
        if (touchedCount == 0) return;
        float[] grid = faces[face];
        for (int k = 0; k < touchedCount; k++) {
            int cell = touched[k];
            grid[cell] = Math.max(grid[cell], Math.min(CELL, quad[cell]));
            quad[cell] = 0f;
        }
        touchedCount = 0;
        used |= 1 << face;
    }

    private void mark(int face, float x, float y, float z, float area) {
        float a = face < 2 ? y : x, b = face < 4 ? z : y;
        int cell = cell(a) + CELLS * cell(b);
        if (quad[cell] == 0f) touched[touchedCount++] = cell;
        quad[cell] += area;
    }

    private static int cell(float at) {
        return Math.max(0, Math.min(CELLS - 1, (int) Math.floor(at * CELLS)));
    }

    // samples along an edge: one per texel of its texture, and at least one per cell of the grid it crosses
    private static int steps(float[] x, float[] y, float[] z, float[] u, float[] v, int from, int to, int w, int h) {
        float du = (u[to] - u[from]) * w, dv = (v[to] - v[from]) * h;
        float dx = x[to] - x[from], dy = y[to] - y[from], dz = z[to] - z[from];
        double n = Math.max(Math.sqrt(du * du + dv * dv), Math.sqrt(dx * dx + dy * dy + dz * dz) * CELLS);
        return (int) Math.max(1, Math.min(MAX_STEPS, Math.ceil(n - 0.01)));
    }

    // glowing share of the face that glows most, 0..1, weighed by the emission of its texels
    public float share() {
        float best = 0f;
        for (int f = 0; f < 6; f++) {
            if ((used & 1 << f) == 0) continue;
            float sum = 0f;
            for (float c : faces[f]) sum += c;
            best = Math.max(best, sum);
        }
        return Math.min(1f, best);
    }

    // colour of the glowing texels as 0xRRGGBB, -1 when there are none or they are dark
    public int color() {
        return tint.color();
    }

    // Tipers's rule: level 11 when half of a face glows, 2 less each time that share halves, at most 11 (11 + offset
    // for a positive offset); a block the game already gives light 7, 10 or 13 and more gets at least 7, 9 or 11.
    // 0 when it gives no light (under half a level, or nothing glows).
    public static float level(float share, int offset, int vanilla) {
        if (!(share > 0f)) return 0f;
        float level = Math.min(11f + Math.max(0, offset), 11f + offset + 2f * (float) (Math.log(share / 0.5f) / Math.log(2)));
        if (vanilla >= 7) level = Math.max(level, vanilla >= 13 ? 11f : vanilla >= 10 ? 9f : 7f);
        return level < 0.5f ? 0f : level;
    }
}
