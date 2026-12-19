package obs07.photonics.rt;

import java.util.Arrays;

// Rasterises textured quads of one block (coordinates 0..1) into a 16^3 surface shell.
public final class Voxelizer {

    public interface Texture {

        // r | g << 8 | b << 16 | a << 24
        int rgba(float u, float v);
    }

    private final int[] voxels = new int[Layout.NODE_CELLS];
    private int filled;
    private int quads;

    public void begin() {
        Arrays.fill(voxels, 0);
        filled = 0;
        quads = 0;
    }

    public int filled() {
        return filled;
    }

    public int quads() {
        return quads;
    }

    // -X 0, +X 1, -Y 2, +Y 3, -Z 4, +Z 5
    public static int face(float nx, float ny, float nz) {
        float ax = Math.abs(nx), ay = Math.abs(ny), az = Math.abs(nz);
        if (ax >= ay && ax >= az) return nx > 0 ? 1 : 0;
        if (ay >= az) return ny > 0 ? 3 : 2;
        return nz > 0 ? 5 : 4;
    }

    private static final float ON_FACE = 1f / 64f;

    // the face of the block a quad lies on (see face()), -1 when it lies inside the block; vertices o to o + 3
    public static int boundaryFace(float[] x, float[] y, float[] z, int o) {
        float ax = x[o + 2] - x[o], ay = y[o + 2] - y[o], az = z[o + 2] - z[o];
        float bx = x[o + 3] - x[o + 1], by = y[o + 3] - y[o + 1], bz = z[o + 3] - z[o + 1];
        float nx = ay * bz - az * by, ny = az * bx - ax * bz, nz = ax * by - ay * bx;
        if (!(nx * nx + ny * ny + nz * nz > 1e-12f)) return -1;
        int face = face(nx, ny, nz);
        float[] axis = face < 2 ? x : face < 4 ? y : z;
        float plane = (face & 1) == 0 ? 0f : 1f;
        for (int i = 0; i < 4; i++) if (Math.abs(axis[o + i] - plane) > ON_FACE) return -1;
        return face;
    }

    // x, y, z, u, v have four entries, color is r | g << 8 | b << 16 | a << 24 per vertex;
    // shade holds the per face factor the renderer baked into the vertex colours
    public void quad(float[] x, float[] y, float[] z, float[] u, float[] v, int[] color, float[] shade, Texture texture) {
        float ax = x[2] - x[0], ay = y[2] - y[0], az = z[2] - z[0];
        float bx = x[3] - x[1], by = y[3] - y[1], bz = z[3] - z[1];
        float nx = ay * bz - az * by, ny = az * bx - ax * bz, nz = ax * by - ay * bx;
        float length = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (!(length > 1e-9f)) return;
        nx /= length;
        ny /= length;
        nz /= length;
        quads++;
        float unshade = 1f / Math.max(shade[face(nx, ny, nz)], 0.05f);

        int stepsS = steps(Math.max(distance(x, y, z, 0, 1), distance(x, y, z, 3, 2)));
        int stepsT = steps(Math.max(distance(x, y, z, 0, 3), distance(x, y, z, 1, 2)));
        for (int j = 0; j < stepsT; j++) {
            float t = (j + 0.5f) / stepsT;
            for (int i = 0; i < stepsS; i++) {
                float s = (i + 0.5f) / stepsS;
                float w0 = (1 - s) * (1 - t), w1 = s * (1 - t), w2 = s * t, w3 = (1 - s) * t;
                float px = (w0 * x[0] + w1 * x[1] + w2 * x[2] + w3 * x[3]) * 16f - 0.5f * nx;
                float py = (w0 * y[0] + w1 * y[1] + w2 * y[2] + w3 * y[3]) * 16f - 0.5f * ny;
                float pz = (w0 * z[0] + w1 * z[1] + w2 * z[2] + w3 * z[3]) * 16f - 0.5f * nz;
                if (px < -1f || py < -1f || pz < -1f || px > 17f || py > 17f || pz > 17f) continue;
                int texel = texture.rgba(
                    w0 * u[0] + w1 * u[1] + w2 * u[2] + w3 * u[3],
                    w0 * v[0] + w1 * v[1] + w2 * v[2] + w3 * v[3]);
                float alpha = ((texel >>> 24) / 255f) * channel(color, 24, w0, w1, w2, w3);
                if (alpha < 1f / 128f) continue;
                int r = tint(texel & 0xff, channel(color, 0, w0, w1, w2, w3) * unshade);
                int g = tint((texel >> 8) & 0xff, channel(color, 8, w0, w1, w2, w3) * unshade);
                int b = tint((texel >> 16) & 0xff, channel(color, 16, w0, w1, w2, w3) * unshade);
                int packed = VoxelColor.pack(r, g, b, Math.min(127, (int) (alpha * 127f)));
                int index = clamp((int) Math.floor(px)) | (clamp((int) Math.floor(py)) << 4)
                    | (clamp((int) Math.floor(pz)) << 8);
                int old = voxels[index];
                if (old == 0) filled++;
                if (old == 0 || VoxelColor.alpha7(packed) > VoxelColor.alpha7(old)) voxels[index] = packed;
            }
        }
    }

    private static float distance(float[] x, float[] y, float[] z, int a, int b) {
        float dx = x[a] - x[b], dy = y[a] - y[b], dz = z[a] - z[b];
        return (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    // two samples per voxel along each edge
    private static int steps(float length) {
        return Math.max(1, Math.min(64, (int) Math.ceil(length * 32f)));
    }

    private static float channel(int[] color, int shift, float w0, float w1, float w2, float w3) {
        return (w0 * ((color[0] >>> shift) & 0xff) + w1 * ((color[1] >>> shift) & 0xff)
            + w2 * ((color[2] >>> shift) & 0xff)
            + w3 * ((color[3] >>> shift) & 0xff)) / 255f;
    }

    private static int tint(int texel, float factor) {
        return Math.max(0, Math.min(255, (int) (texel * Math.min(factor, 1f))));
    }

    private static int clamp(int v) {
        return v < 0 ? 0 : v > 15 ? 15 : v;
    }

    // the model, indexed x | y << 4 | z << 8
    public int[] finish() {
        return voxels.clone();
    }

    public static int[] cube(int packed) {
        int[] cube = new int[Layout.NODE_CELLS];
        Arrays.fill(cube, packed);
        return cube;
    }

    // share of the outer layer of the block (the voxels on its faces) that a model fills: 1 for a full cube,
    // little for a cable, a cover or a pipe
    public static float outerShare(int[] model) {
        int filled = 0;
        for (int i = 0; i < Layout.NODE_CELLS; i++) {
            if (model[i] == 0) continue;
            int x = i & 15, y = (i >> 4) & 15, z = i >> 8;
            if (x == 0 || y == 0 || z == 0 || x == 15 || y == 15 || z == 15) filled++;
        }
        return filled / (float) OUTER_VOXELS;
    }

    static final int OUTER_VOXELS = Layout.NODE_CELLS - 14 * 14 * 14;

    // solid box given in block units (0..1), at least one voxel thick on every axis
    public static int[] box(int packed, double x1, double y1, double z1, double x2, double y2, double z2) {
        int ax = lower(x1), ay = lower(y1), az = lower(z1);
        int bx = upper(x2, ax), by = upper(y2, ay), bz = upper(z2, az);
        int[] box = new int[Layout.NODE_CELLS];
        for (int z = az; z < bz; z++) for (int y = ay; y < by; y++) for (int x = ax; x < bx; x++) {
            box[x | (y << 4) | (z << 8)] = packed;
        }
        return box;
    }

    private static int lower(double v) {
        return Math.max(0, Math.min(15, (int) Math.floor(v * 16.0 + 0.5)));
    }

    private static int upper(double v, int lower) {
        return Math.max(lower + 1, Math.min(16, (int) Math.floor(v * 16.0 + 0.5)));
    }
}
