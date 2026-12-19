package obs07.photonics.rt;

// How often a section may be copied again, and how a block that keeps changing its look is calmed down.
public final class Pace {

    public static final long MIN_INTERVAL = 250_000_000L;
    public static final long MAX_INTERVAL = 8_000_000_000L;

    private static final int STRIKE = 4;
    private static final int FREEZE_AT = 12;

    private Pace() {}

    // time before the next copy of a section: short after a copy that changed something, doubling while
    // copies find nothing new (light updates around machines ask for many of those)
    public static long nextInterval(long interval, boolean changed) {
        if (changed || interval <= 0) return MIN_INTERVAL;
        return Math.min(interval * 2, MAX_INTERVAL);
    }

    // strikes of a block after a capture. A capture that made a new look while the block already had
    // another one is a strike; quiet captures wear strikes off.
    public static int strikes(int strikes, boolean newLookReplacedAnother) {
        return newLookReplacedAnother ? Math.min(strikes + STRIKE, 120) : Math.max(strikes - 1, 0);
    }

    // Time a frame may give to copying and capturing sections while the structure fills: a share of the frame
    // without the mod's own time, within bounds.
    public static long fillBudget(float share, long frameNanos, long modNanos, long min, long max) {
        return Math.max(min, Math.min(Math.max(min, max), (long) (share * Math.max(0L, frameNanos - modNanos))));
    }

    // seconds a block keeps its current look without being captured again, 0 when it is not frozen.
    // Three new looks in a row freeze it; a block that goes on changing is left alone for longer.
    public static int freezeSeconds(int strikes) {
        if (strikes < FREEZE_AT) return 0;
        return strikes >= 2 * FREEZE_AT ? 300 : 30;
    }
}
