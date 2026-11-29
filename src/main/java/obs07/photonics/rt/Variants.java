package obs07.photonics.rt;

import java.util.Arrays;

// Models captured in the world, one state id per distinct look of a base state (block + metadata).
// Keeps the palette inside its budget: past the soft limit no new look is created and the caller
// uses the base state instead. Nothing here allocates per lookup.
public final class Variants {

    // Palette entries in use above which new looks are refused: first for blocks far from the camera,
    // then for near ones; a block that trades its look for another may go on up to the hard limit, since
    // it gives an entry back.
    private int farLimit, softLimit, hardLimit;
    private int perBaseLimit;
    // far blocks may take the room kept for near ones, which near blocks take back (SectionTracker.demoteFar)
    private boolean lend;
    // (base, fingerprint) -> state, and what each state was made for
    private final LongIntMap states = new LongIntMap();
    private long[] keyOfState = new long[256];
    private int[] baseOfState = new int[256];
    private int[] liveByBase = new int[256];
    private int[] createdByBase = new int[256];
    // looks made per base state, and how many of them are thin (cables, covers, pipes)
    private int[] shapedByBase = new int[256];
    private int[] thinByBase = new int[256];
    private int live;
    private int paletteLive;
    private int createdSinceReport;
    private long created, degraded, retired;

    public Variants(int softLimit, int perBaseLimit) {
        this.perBaseLimit = perBaseLimit;
        limits(softLimit, softLimit);
    }

    public void limits(int softLimit, int hardLimit) {
        this.softLimit = softLimit;
        this.hardLimit = hardLimit;
        this.farLimit = lend ? softLimit - NEAR_MARGIN : softLimit * 4 / 5;
    }

    public void lend(boolean on) {
        lend = on;
        limits(softLimit, hardLimit);
    }

    public boolean lends() {
        return lend;
    }

    public void limits(int softLimit, int hardLimit, int perBaseLimit) {
        limits(softLimit, hardLimit);
        this.perBaseLimit = perBaseLimit;
    }

    public int softLimit() {
        return softLimit;
    }

    // whether the palette is short enough that looks are being refused
    public boolean full() {
        return paletteLive + createdSinceReport >= softLimit;
    }

    // room for looks that were refused earlier
    public boolean roomAgain() {
        return paletteLive + createdSinceReport < farLimit;
    }

    // room for the looks of near blocks, with a margin below the limit they are refused at
    public boolean roomNear() {
        return paletteLive + createdSinceReport < softLimit - NEAR_MARGIN;
    }

    static final int NEAR_MARGIN = 256;
    // looks of a base state seen before its thin ones decide how it is shown without a look of its own
    static final int SHAPES_TO_DECIDE = 8;

    // a look refused without asking: the block is far and its place goes to nearer ones
    public void refuse() {
        degraded++;
    }

    // what a look of this base state is like; thin: little of the outer layer of the block is filled
    public void noteShape(int base, boolean thin) {
        grow(base + 1);
        shapedByBase[base]++;
        if (thin) thinByBase[base]++;
    }

    // most looks of this base state are thin: a full box in its place would cast shadows it does not have
    public boolean mostlyThin(int base) {
        if (base >= shapedByBase.length) return false;
        int shaped = shapedByBase[base];
        return shaped >= SHAPES_TO_DECIDE && thinByBase[base] * 2 > shaped;
    }

    private void grow(int size) {
        if (size <= keyOfState.length) return;
        size = Math.max(size, keyOfState.length * 2);
        keyOfState = Arrays.copyOf(keyOfState, size);
        baseOfState = Arrays.copyOf(baseOfState, size);
        liveByBase = Arrays.copyOf(liveByBase, size);
        createdByBase = Arrays.copyOf(createdByBase, size);
        shapedByBase = Arrays.copyOf(shapedByBase, size);
        thinByBase = Arrays.copyOf(thinByBase, size);
    }

    private static long key(int base, long fingerprint) {
        return fingerprint * 0x100000001b3L + base;
    }

    // the state of this look, 0 when it has none yet
    public int find(int base, long fingerprint) {
        return states.get(key(base, fingerprint));
    }

    public boolean mayCreate(int base) {
        return mayCreate(base, true, false);
    }

    // whether a new look may still get its own palette entry; counts the refusals.
    // near: the block is close to the camera. replacing: the block had another look, which it gives up.
    public boolean mayCreate(int base, boolean near, boolean replacing) {
        int inUse = paletteLive + createdSinceReport;
        int limit = replacing ? hardLimit : near ? softLimit : farLimit;
        if (inUse >= limit || (base < liveByBase.length && liveByBase[base] >= perBaseLimit)) {
            degraded++;
            return false;
        }
        return true;
    }

    public void add(int base, long fingerprint, int state) {
        grow(Math.max(base, state) + 1);
        long key = key(base, fingerprint);
        states.put(key, state);
        keyOfState[state] = key;
        baseOfState[state] = base;
        liveByBase[base]++;
        createdByBase[base]++;
        live++;
        createdSinceReport++;
        created++;
    }

    // the structure dropped this state: the same look seen again gets a new one
    public void retire(int state) {
        if (state >= baseOfState.length || baseOfState[state] == 0) return;
        if (states.get(keyOfState[state]) == state) states.remove(keyOfState[state]);
        liveByBase[baseOfState[state]]--;
        baseOfState[state] = 0;
        live--;
        retired++;
    }

    // palette entries in use, as last reported by the structure
    public void report(int paletteCount) {
        paletteLive = paletteCount;
        createdSinceReport = 0;
    }

    public void clear() {
        states.clear();
        Arrays.fill(baseOfState, 0);
        Arrays.fill(liveByBase, 0);
        Arrays.fill(createdByBase, 0);
        Arrays.fill(shapedByBase, 0);
        Arrays.fill(thinByBase, 0);
        live = 0;
        paletteLive = 0;
        createdSinceReport = 0;
        created = degraded = retired = 0;
    }

    public int live() {
        return live;
    }

    public int live(int base) {
        return base < liveByBase.length ? liveByBase[base] : 0;
    }

    public int created(int base) {
        return base < createdByBase.length ? createdByBase[base] : 0;
    }

    // the base states that made the most looks, most first
    public int[] top(int count) {
        int[] top = new int[count];
        int found = 0;
        for (int base = 1; base < createdByBase.length; base++) {
            int made = createdByBase[base];
            if (made == 0) continue;
            if (found < count) top[found++] = base;
            else if (made > createdByBase[top[count - 1]]) top[count - 1] = base;
            else continue;
            for (int i = found - 1; i > 0 && createdByBase[top[i - 1]] < createdByBase[top[i]]; i--) {
                int swap = top[i];
                top[i] = top[i - 1];
                top[i - 1] = swap;
            }
        }
        return Arrays.copyOf(top, found);
    }

    public long created() {
        return created;
    }

    public long degraded() {
        return degraded;
    }

    public long retired() {
        return retired;
    }
}
