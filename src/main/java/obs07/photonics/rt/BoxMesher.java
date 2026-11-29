package obs07.photonics.rt;

// Covers the solid voxels of a 16 x 16 x 16 grid with as few boxes as a greedy sweep finds: each voxel not
// covered yet starts a box that grows along x, then y, then z while every voxel it would take is solid and
// free. The boxes do not overlap and cover exactly the solid voxels.
public final class BoxMesher {

    private final boolean[] taken = new boolean[Layout.NODE_CELLS];

    // solid: by x | y << 4 | z << 8. out takes six bytes a box, x0 y0 z0 x1 y1 z1 with the far corner
    // excluded (1 to 16), and must hold 6 * 4096 bytes for the worst grid. Returns the number of boxes.
    public int mesh(boolean[] solid, byte[] out) {
        java.util.Arrays.fill(taken, false);
        int count = 0;
        for (int z = 0; z < 16; z++) {
            for (int y = 0; y < 16; y++) {
                for (int x = 0; x < 16; x++) {
                    if (!free(solid, x, y, z)) continue;
                    int x1 = x + 1;
                    while (x1 < 16 && free(solid, x1, y, z)) x1++;
                    int y1 = y + 1;
                    while (y1 < 16 && row(solid, x, x1, y1, z)) y1++;
                    int z1 = z + 1;
                    grow: while (z1 < 16) {
                        for (int yy = y; yy < y1; yy++) if (!row(solid, x, x1, yy, z1)) break grow;
                        z1++;
                    }
                    for (int zz = z; zz < z1; zz++) {
                        for (int yy = y; yy < y1; yy++) {
                            for (int xx = x; xx < x1; xx++) taken[xx | yy << 4 | zz << 8] = true;
                        }
                    }
                    int at = 6 * count++;
                    out[at] = (byte) x;
                    out[at + 1] = (byte) y;
                    out[at + 2] = (byte) z;
                    out[at + 3] = (byte) x1;
                    out[at + 4] = (byte) y1;
                    out[at + 5] = (byte) z1;
                }
            }
        }
        return count;
    }

    private boolean free(boolean[] solid, int x, int y, int z) {
        int i = x | y << 4 | z << 8;
        return solid[i] && !taken[i];
    }

    private boolean row(boolean[] solid, int x0, int x1, int y, int z) {
        for (int x = x0; x < x1; x++) if (!free(solid, x, y, z)) return false;
        return true;
    }
}
