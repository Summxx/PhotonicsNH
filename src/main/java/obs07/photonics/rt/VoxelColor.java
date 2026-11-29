package obs07.photonics.rt;

public final class VoxelColor {

    private VoxelColor() {}

    // r, g, b in 0..255, alpha in 0..127; the top bits hold 127 - alpha so that opaque is 0
    public static int pack(int r, int g, int b, int alpha7) {
        return Math.max(r, 1) | (Math.max(g, 1) << 8) | (Math.max(b, 1) << 16) | ((127 - alpha7) << 24);
    }

    public static int alpha7(int packed) {
        return 127 - (packed >>> 24);
    }

    public static boolean opaque(int packed) {
        return (packed & 0x7f000000) == 0;
    }
}
