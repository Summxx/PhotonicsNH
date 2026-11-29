package obs07.photonics.rt;

public final class Morton {

    private static final int[] SPREAD = new int[32];

    static {
        for (int i = 0; i < 32; i++) {
            int v = 0;
            for (int bit = 0; bit < 5; bit++) {
                if ((i & (1 << bit)) != 0) v |= 1 << (3 * bit);
            }
            SPREAD[i] = v;
        }
    }

    private Morton() {}

    public static int spread(int v) {
        return SPREAD[v];
    }

    public static int index(int x, int y, int z) {
        return SPREAD[x] | (SPREAD[y] << 1) | (SPREAD[z] << 2);
    }
}
