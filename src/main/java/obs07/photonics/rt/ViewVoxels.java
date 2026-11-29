package obs07.photonics.rt;

// Turns six orthographic views of a block (colour and depth, one per axis direction) into a voxel shell.
// Used for what only a tile entity renderer draws: it is rendered off screen from the six sides.
public final class ViewVoxels {

    public static final int VIEWS = 6;

    // direction each view looks in, and its up vector
    private static final int[][] FORWARD = { { -1, 0, 0 }, { 1, 0, 0 }, { 0, -1, 0 }, { 0, 1, 0 }, { 0, 0, -1 }, { 0, 0, 1 } };
    private static final int[][] UP = { { 0, 1, 0 }, { 0, 1, 0 }, { 0, 0, 1 }, { 0, 0, 1 }, { 0, 1, 0 }, { 0, 1, 0 } };
    // how far behind the surface the voxel is looked up, in blocks
    private static final float INSIDE = 0.02f;
    private static final float FAR = 0.9995f;

    private ViewVoxels() {}

    // right vector: with up and the reverse of forward it makes a right handed basis, so that the
    // winding of the faces is kept and face culling works as in the world
    static int[] right(int view) {
        int[] u = UP[view], f = FORWARD[view];
        int bx = -f[0], by = -f[1], bz = -f[2];
        return new int[] { u[1] * bz - u[2] * by, u[2] * bx - u[0] * bz, u[0] * by - u[1] * bx };
    }

    // corner of the block where the image starts: left, bottom, near
    static int[] origin(int view) {
        int[] r = right(view), u = UP[view], f = FORWARD[view];
        int[] o = new int[3];
        for (int c = 0; c < 3; c++) o[c] = r[c] + u[c] + f[c] < 0 ? 1 : 0;
        return o;
    }

    // model view matrix of a view, column major, for a projection glOrtho(0, 1, 0, 1, 0, 1):
    // the block fills the image and the depth range
    public static float[] matrix(int view) {
        int[] r = right(view), u = UP[view], f = FORWARD[view], o = origin(view);
        float[] m = new float[16];
        for (int c = 0; c < 3; c++) {
            m[c * 4] = r[c];
            m[c * 4 + 1] = u[c];
            m[c * 4 + 2] = -f[c];
        }
        m[12] = -(r[0] * o[0] + r[1] * o[1] + r[2] * o[2]);
        m[13] = -(u[0] * o[0] + u[1] * o[1] + u[2] * o[2]);
        m[14] = f[0] * o[0] + f[1] * o[1] + f[2] * o[2];
        m[15] = 1f;
        return m;
    }

    // The six views sit side by side in one image of 6 * size by size pixels, rows from the bottom,
    // as glReadPixels gives them. rgba is r | g << 8 | b << 16 | a << 24, depth is 0 (near face of the
    // block) to 1. Returns the model indexed x | y << 4 | z << 8, or null when nothing was drawn.
    public static int[] fill(int size, int[] rgba, float[] depth) {
        int width = VIEWS * size;
        int[] sumR = new int[Layout.NODE_CELLS], sumG = new int[Layout.NODE_CELLS], sumB = new int[Layout.NODE_CELLS];
        int[] count = new int[Layout.NODE_CELLS];
        boolean any = false;
        for (int view = 0; view < VIEWS; view++) {
            int[] r = right(view), u = UP[view], f = FORWARD[view], o = origin(view);
            for (int j = 0; j < size; j++) {
                for (int i = 0; i < size; i++) {
                    int pixel = view * size + i + j * width;
                    float d = depth[pixel];
                    if (!(d < FAR)) continue;
                    float ex = (i + 0.5f) / size, ey = (j + 0.5f) / size, ez = Math.min(d + INSIDE, 0.999f);
                    int index = 0;
                    for (int c = 0; c < 3; c++) {
                        float p = o[c] + ex * r[c] + ey * u[c] + ez * f[c];
                        int voxel = Math.max(0, Math.min(15, (int) Math.floor(p * 16f)));
                        index |= voxel << (4 * c);
                    }
                    int color = rgba[pixel];
                    sumR[index] += color & 0xff;
                    sumG[index] += (color >> 8) & 0xff;
                    sumB[index] += (color >> 16) & 0xff;
                    count[index]++;
                    any = true;
                }
            }
        }
        if (!any) return null;
        int[] voxels = new int[Layout.NODE_CELLS];
        for (int index = 0; index < voxels.length; index++) {
            int n = count[index];
            if (n > 0) voxels[index] = VoxelColor.pack(sumR[index] / n, sumG[index] / n, sumB[index] / n, 127);
        }
        return voxels;
    }

    // 64 bit hash of a model, to recognise equal ones
    public static long hash(int[] voxels) {
        long h = 0xcbf29ce484222325L;
        for (int v : voxels) {
            h ^= v;
            h *= 0x100000001b3L;
            h ^= h >>> 29;
        }
        return h == 0 ? 1 : h;
    }
}
