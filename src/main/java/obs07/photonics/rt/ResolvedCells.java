package obs07.photonics.rt;

// The cells of a section whose state was resolved in the world, in increasing cell order,
// kept to resolve only what changed the next time the section is copied.
public final class ResolvedCells {

    public final int[] index;
    public final int[] base;
    // 0: not resolved yet, negative: the block draws nothing
    public final int[] state;
    // see Pace: blocks that keep changing their look
    public final byte[] strikes;
    public final int[] frozenUntil;
    // LIT: the block gives light; DEGRADED: it uses its base model because the palette was short
    public final byte[] flags;
    // RECHECK: the look comes from the cache and was not compared with the world yet; APPROX: with DEGRADED, the
    // state is the nearest look of another block (never kept in the cache file)
    public static final byte LIT = 1, DEGRADED = 2, RECHECK = 4, APPROX = 8;
    // the four high bits: the light level of a lit block at its place, 0 when it is not known
    public static final byte LIGHT = (byte) (0xf0 | LIT);

    public static byte light(boolean lit, int level) {
        return lit ? (byte) (LIT | Math.max(0, Math.min(15, level)) << 4) : 0;
    }

    public static int level(byte flags) {
        return (flags >> 4) & 15;
    }
    // name of the look in the cache (LookCache.NONE when the cell has none), block name hash, section hash
    public final long[] look;
    public final long[] stable;
    public long blocks;
    private int cursor;
    private int found = -1;
    // why the last reuse() call found nothing: 1 not listed, 2 another block
    private int miss;

    public ResolvedCells(int[] index, int[] base, int[] state) {
        this(index, base, state, new byte[index.length], new int[index.length], new byte[index.length]);
    }

    public ResolvedCells(int[] index, int[] base, int[] state, byte[] strikes, int[] frozenUntil) {
        this(index, base, state, strikes, frozenUntil, new byte[index.length]);
    }

    public ResolvedCells(int[] index, int[] base, int[] state, byte[] strikes, int[] frozenUntil, byte[] flags) {
        this(index, base, state, strikes, frozenUntil, flags, new long[index.length], new long[index.length], 0);
    }

    public ResolvedCells(int[] index, int[] base, int[] state, byte[] strikes, int[] frozenUntil, byte[] flags, long[] look,
        long[] stable, long blocks) {
        this.look = look;
        this.stable = stable;
        this.blocks = blocks;
        this.index = index;
        this.base = base;
        this.state = state;
        this.strikes = strikes;
        this.frozenUntil = frozenUntil;
        this.flags = flags;
    }

    // how many cells carry this flag
    public int count(byte flag) {
        int n = 0;
        for (byte f : flags) if ((f & flag) != 0) n++;
        return n;
    }

    public int size() {
        return index.length;
    }

    public void rewind() {
        cursor = 0;
        found = -1;
    }

    // The state kept for this cell, 0 when it must be resolved again. Cells must be asked in increasing
    // order. A frozen block keeps its state even when it is dirty. now is in seconds.
    public int reuse(int cell, int baseNow, DirtyCells dirty, int now) {
        return reuse(cell, baseNow, dirty, now, false);
    }

    // retryDegraded: blocks that had to use their base model are resolved again (the palette has room)
    public int reuse(int cell, int baseNow, DirtyCells dirty, int now, boolean retryDegraded) {
        return reuse(cell, baseNow, dirty, now, retryDegraded, false);
    }

    // loading: the world is still coming in; a block of the same kind that announces itself keeps what it had and
    // is compared in the background, as a look from the cache is
    public int reuse(int cell, int baseNow, DirtyCells dirty, int now, boolean retryDegraded, boolean loading) {
        found = -1;
        while (cursor < index.length && index[cursor] < cell) cursor++;
        miss = cursor == index.length || index[cursor] != cell ? 1 : base[cursor] != baseNow ? 2 : 0;
        if (miss != 0) return 0;
        found = cursor;
        if (state[cursor] != 0 && frozenUntil[cursor] > now) return state[cursor];
        // a look from the cache that was not compared yet waits for its background check
        if (dirty != null && dirty.contains(cell) && (state[cursor] == 0 || (!loading && (flags[cursor] & RECHECK) == 0))) return 0;
        if (retryDegraded && (flags[cursor] & DEGRADED) != 0) return 0;
        return state[cursor];
    }

    public int previousMiss() {
        return found < 0 ? miss : 0;
    }

    public long previousLook() {
        return found < 0 ? 0 : look[found];
    }

    public byte previousFlags() {
        return found < 0 ? 0 : flags[found];
    }

    // what the cell of the last reuse() call had: its state (0 if none), strikes and freeze
    public int previousState() {
        return found < 0 ? 0 : state[found];
    }

    public byte previousStrikes() {
        return found < 0 ? 0 : strikes[found];
    }

    public int previousFrozenUntil() {
        return found < 0 ? 0 : frozenUntil[found];
    }
}
