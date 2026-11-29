package obs07.photonics.rt;

import java.util.Arrays;
import java.util.function.IntPredicate;

// The looks of the palette by rough shape and colour, to show a block refused a look of its own as the
// nearest look there is instead of a full box or nothing. A shape is which of the 4 x 4 x 4 parts of the
// block (cubes of 4 voxels) hold voxels; the colour is the mean of the voxels, 4 bits a channel.
public final class LookIndex {

    // parts of 4 voxels that differ, at most, for a look to stand for another of the same rough shape
    public static final int MAX_DIFFERENCE = 12;
    // colour steps (out of 15 a channel, summed) that count as one part of shape
    static final int COLOUR_STEPS = 3;

    private int[] states = new int[256];
    private long[] shapes = new long[256];
    private int[] colours = new int[256];
    private int[] bases = new int[256];
    private int[] eighths = new int[256];
    private int[] ids = new int[256];
    private int count;
    // place of a state in the arrays + 1
    private final LongIntMap at = new LongIntMap();
    public long queries, scanned;

    // which parts of 4 x 4 x 4 voxels hold a voxel: bit px | py << 2 | pz << 4 (model indexed x | y << 4 | z << 8)
    public static long shape(int[] model) {
        long bits = 0;
        for (int i = 0; i < Layout.NODE_CELLS; i++) {
            if (model[i] == 0) continue;
            int x = i & 15, y = (i >> 4) & 15, z = i >> 8;
            bits |= 1L << ((x >> 2) | (y >> 2) << 2 | (z >> 2) << 4);
        }
        return bits;
    }

    // which eighths of the block hold a voxel
    public static int octants(long shape) {
        int out = 0;
        for (int p = 0; p < 64; p++) {
            if ((shape >>> p & 1) == 0) continue;
            int px = p & 3, py = p >> 2 & 3, pz = p >> 4;
            out |= 1 << ((px >> 1) | (py >> 1) << 1 | (pz >> 1) << 2);
        }
        return out;
    }

    // mean colour of the voxels, r | g << 4 | b << 8 in steps of 17
    public static int colour(int[] model) {
        long r = 0, g = 0, b = 0, n = 0;
        for (int v : model) {
            if (v == 0) continue;
            r += v & 0xff;
            g += (v >> 8) & 0xff;
            b += (v >> 16) & 0xff;
            n++;
        }
        if (n == 0) return 0;
        return (int) (r / n / 17) | (int) (g / n / 17) << 4 | (int) (b / n / 17) << 8;
    }

    static int colourDistance(int a, int b) {
        return Math.abs((a & 15) - (b & 15)) + Math.abs((a >> 4 & 15) - (b >> 4 & 15)) + Math.abs((a >> 8 & 15) - (b >> 8 & 15));
    }

    public int size() {
        return count;
    }

    // looks without a pack id
    public void add(int state, int base, long shape, int colour) {
        add(state, base, shape, colour, -1);
    }

    public int nearest(long shape, int colour, int base) {
        return nearest(shape, colour, base, -1, null);
    }

    // a look that may stand for others: no light of its own (its record would make a block glow); id: the pack id its
    // palette entry carries, which a block it stands for takes too
    public void add(int state, int base, long shape, int colour, int id) {
        if (at.get(state) != 0) return;
        if (count == states.length) {
            int size = count * 2;
            states = Arrays.copyOf(states, size);
            shapes = Arrays.copyOf(shapes, size);
            colours = Arrays.copyOf(colours, size);
            bases = Arrays.copyOf(bases, size);
            eighths = Arrays.copyOf(eighths, size);
            ids = Arrays.copyOf(ids, size);
        }
        ids[count] = id;
        states[count] = state;
        eighths[count] = octants(shape);
        shapes[count] = shape;
        colours[count] = colour;
        bases[count] = base;
        at.put(state, ++count);
    }

    public void remove(int state) {
        int i = at.get(state) - 1;
        if (i < 0) return;
        at.remove(state);
        int last = --count;
        if (i != last) {
            states[i] = states[last];
            shapes[i] = shapes[last];
            colours[i] = colours[last];
            bases[i] = bases[last];
            eighths[i] = eighths[last];
            ids[i] = ids[last];
            at.put(states[i], i + 1);
        }
    }

    public boolean has(int state) {
        return at.get(state) != 0;
    }

    public void clear() {
        count = 0;
        at.clear();
    }

    // The look nearest to this shape and colour: fewest parts that differ, then nearest colour, a look of the
    // same block first. A look with the same eighths filled stands for it when none is within MAX_DIFFERENCE
    // parts. 0 when nothing comes close. A shape with no voxel has no stand-in. A look whose pack id glows (the
    // reflections of a pack light a voxel from its id) stands only for blocks of the same id.
    public int nearest(long shape, int colour, int base, int id, IntPredicate glows) {
        queries++;
        if (shape == 0) return 0;
        int octants = octants(shape);
        int best = 0, bestScore = Integer.MAX_VALUE, fallback = 0, fallbackScore = Integer.MAX_VALUE;
        for (int i = 0; i < count; i++) {
            if (ids[i] != id && ids[i] >= 0 && glows != null && glows.test(ids[i])) continue;
            int differ = Long.bitCount(shapes[i] ^ shape);
            int score = differ * COLOUR_STEPS * 4 + colourDistance(colours[i], colour) * 4 + (bases[i] == base ? 0 : 2);
            if (differ <= MAX_DIFFERENCE) {
                if (score < bestScore) {
                    bestScore = score;
                    best = states[i];
                }
            } else if (best == 0 && score < fallbackScore && eighths[i] == octants) {
                fallbackScore = score;
                fallback = states[i];
            }
        }
        scanned += count;
        return best != 0 ? best : fallback;
    }
}
