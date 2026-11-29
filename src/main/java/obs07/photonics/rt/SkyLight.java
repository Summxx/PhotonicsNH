package obs07.photonics.rt;

public final class SkyLight {

    // face order: -X, +X, -Y, +Y, -Z, +Z
    public static final int[] DX = { -1, 1, 0, 0, 0, 0 };
    public static final int[] DY = { 0, 0, -1, 1, 0, 0 };
    public static final int[] DZ = { 0, 0, 0, 0, -1, 1 };

    public static final int EDGE = 18;

    private SkyLight() {}

    // index into an 18^3 array covering a section and one block around it
    public static int index(int x, int y, int z) {
        return (x + 1) + EDGE * ((y + 1) + EDGE * (z + 1));
    }

    // 3 bits per face, sky light 0..15 halved, never below the block's own level
    public static int pack(byte[] sky, int x, int y, int z) {
        int self = sky[index(x, y, z)] >> 1;
        int packed = 0;
        for (int face = 0; face < 6; face++) {
            int level = sky[index(x + DX[face], y + DY[face], z + DZ[face])] >> 1;
            packed |= Math.max(level, self) << (3 * face);
        }
        return packed;
    }
}
