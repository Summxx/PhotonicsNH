package obs07.photonics.rt;

import java.util.BitSet;

// Cells of one section whose captured model must be captured again.
public final class DirtyCells {

    // block areas above this volume mark whole sections
    public static final long WHOLE_ABOVE = 512;

    private boolean all;
    private final BitSet cells = new BitSet(Layout.NODE_CELLS);

    public static boolean whole(int x1, int y1, int z1, int x2, int y2, int z2) {
        return (long) (x2 - x1 + 1) * (y2 - y1 + 1) * (z2 - z1 + 1) > WHOLE_ABOVE;
    }

    public void markAll() {
        all = true;
    }

    // marks the part of a block area (inclusive bounds, world coordinates) that lies in section sx, sy, sz
    public void mark(int sx, int sy, int sz, int x1, int y1, int z1, int x2, int y2, int z2) {
        int bx = sx << 4, by = sy << 4, bz = sz << 4;
        for (int y = Math.max(y1, by); y <= Math.min(y2, by + 15); y++) {
            for (int z = Math.max(z1, bz); z <= Math.min(z2, bz + 15); z++) {
                for (int x = Math.max(x1, bx); x <= Math.min(x2, bx + 15); x++) {
                    cells.set((x & 15) | ((y & 15) << 4) | ((z & 15) << 8));
                }
            }
        }
    }

    public void mark(int cell) {
        cells.set(cell);
    }

    public boolean contains(int cell) {
        return all || cells.get(cell);
    }

    public int count() {
        return all ? Layout.NODE_CELLS : cells.cardinality();
    }
}
