package obs07.photonics.rt;

// Turns a dense grid of payloads (0 = empty) into a node: Morton order, data cells negated,
// empty cells holding an empty box that contains them.
public final class NodeEncoder {

    private static final int MAX_AREA = 300;

    private final int size;
    private final int shift;
    private final int stride;
    private final int[] sums;

    public NodeEncoder(int size) {
        if (size != 16 && size != 32) throw new IllegalArgumentException("size " + size);
        this.size = size;
        this.shift = size == 16 ? 4 : 5;
        this.stride = size + 1;
        this.sums = new int[stride * stride * stride];
    }

    public static int rawIndex(int x, int y, int z, int shift) {
        return x | (y << shift) | (z << (2 * shift));
    }

    public static int box(int x1, int y1, int z1, int x2, int y2, int z2) {
        return x1 | (y1 << 5) | (z1 << 10) | ((x2 - 1) << 15) | ((y2 - 1) << 20) | ((z2 - 1) << 25);
    }

    // raw is indexed x | y << shift | z << 2 * shift, out is in Morton order; returns the data cell count
    public int encode(int[] raw, int[] out, int outOffset) {
        final int n = size;
        final int s = stride;
        int data = 0;
        for (int z = 0; z < n; z++) {
            for (int y = 0; y < n; y++) {
                int row = 0;
                for (int x = 0; x < n; x++) {
                    if (raw[rawIndex(x, y, z, shift)] != 0) {
                        row++;
                        data++;
                    }
                    sums[(x + 1) + s * ((y + 1) + s * (z + 1))] = row + sums[(x + 1) + s * (y + s * (z + 1))]
                        + sums[(x + 1) + s * ((y + 1) + s * z)]
                        - sums[(x + 1) + s * (y + s * z)];
                }
            }
        }
        for (int z = 0; z < n; z++) {
            for (int y = 0; y < n; y++) {
                for (int x = 0; x < n; x++) {
                    int payload = raw[rawIndex(x, y, z, shift)];
                    out[outOffset + Morton.index(x, y, z)] = payload != 0 ? -payload : grow(x, y, z, data);
                }
            }
        }
        return data;
    }

    private int count(int x1, int y1, int z1, int x2, int y2, int z2) {
        final int s = stride;
        return sums[x2 + s * (y2 + s * z2)] - sums[x1 + s * (y2 + s * z2)]
            - sums[x2 + s * (y1 + s * z2)]
            - sums[x2 + s * (y2 + s * z1)]
            + sums[x1 + s * (y1 + s * z2)]
            + sums[x1 + s * (y2 + s * z1)]
            + sums[x2 + s * (y1 + s * z1)]
            - sums[x1 + s * (y1 + s * z1)];
    }

    private int grow(int x, int y, int z, int data) {
        final int n = size;
        int x1 = x, y1 = y, z1 = z, x2 = x + 1, y2 = y + 1, z2 = z + 1;
        boolean grown = true;
        while (grown) {
            grown = false;
            for (int dir = 0; dir < 6; dir++) {
                int w = x2 - x1, h = y2 - y1, d = z2 - z1;
                if (2 * (w * h + w * d + h * d) >= MAX_AREA) return box(x1, y1, z1, x2, y2, z2);
                switch (dir) {
                    case 0:
                        if (z2 < n && (data == 0 || count(x1, y1, z2, x2, y2, z2 + 1) == 0)) {
                            z2++;
                            grown = true;
                        }
                        break;
                    case 1:
                        if (z1 > 0 && (data == 0 || count(x1, y1, z1 - 1, x2, y2, z1) == 0)) {
                            z1--;
                            grown = true;
                        }
                        break;
                    case 2:
                        if (x2 < n && (data == 0 || count(x2, y1, z1, x2 + 1, y2, z2) == 0)) {
                            x2++;
                            grown = true;
                        }
                        break;
                    case 3:
                        if (x1 > 0 && (data == 0 || count(x1 - 1, y1, z1, x1, y2, z2) == 0)) {
                            x1--;
                            grown = true;
                        }
                        break;
                    case 4:
                        if (y2 < n && (data == 0 || count(x1, y2, z1, x2, y2 + 1, z2) == 0)) {
                            y2++;
                            grown = true;
                        }
                        break;
                    default:
                        if (y1 > 0 && (data == 0 || count(x1, y1 - 1, z1, x2, y1, z2) == 0)) {
                            y1--;
                            grown = true;
                        }
                        break;
                }
            }
        }
        return box(x1, y1, z1, x2, y2, z2);
    }
}
