package obs07.photonics.rt;

import java.util.Iterator;
import java.util.LinkedHashSet;

// Whether a kind of tile entity is still worth capturing. Empty kinds wait, doubling each time, but are never
// dropped for good: some only draw once the server sent their data.
public final class RendererTries {

    public static final int TRIES = 4;
    // wait before the first try after giving up
    public static final long RETRY_NANOS = 4_000_000_000L;
    private static final int DOUBLINGS = 6, KEPT = 4096;
    private static final long WAKE_NANOS = 1_000_000_000L;
    private int empty, shown, flying, limit = TRIES, retries;
    private long retryAt, wokeAt;
    private boolean woke;
    // blocks left empty while the kind never showed anything
    private final LinkedHashSet<Long> silent = new LinkedHashSet<>();

    // whether to leave it alone now; true once the wait is over lets one more try through
    public boolean givenUp(long now) {
        if (!resting()) return false;
        if (now - retryAt < 0) return true;
        limit++;
        return false;
    }

    // nothing shown in all the tries given so far
    public boolean resting() {
        return shown == 0 && empty >= limit;
    }

    // the captures on their way are the last tries: another one waits for what they show
    public boolean undecided() {
        return shown == 0 && empty < limit && empty + flying >= limit;
    }

    public void sent() {
        flying++;
    }

    // a capture on its way was read, or dropped unread
    public void landed() {
        flying--;
    }

    // what a try showed; when it is the first that showed something, the blocks to draw again
    public long[] result(boolean drew, long now) {
        if (!drew) {
            empty++;
            if (shown == 0 && empty == limit) retryAt = now + (RETRY_NANOS << Math.min(retries++, DOUBLINGS));
            return null;
        }
        if (shown++ != 0 || silent.isEmpty()) return null;
        long[] wake = new long[silent.size()];
        int i = 0;
        for (long key : silent) wake[i++] = key;
        silent.clear();
        return wake;
    }

    // a block this kind left empty
    public void silent(long key) {
        if (shown == 0 && silent.size() < KEPT) silent.add(key);
    }

    // When a try is due, at most once a second: a few of the blocks left empty, for one of them to be drawn
    // again. They leave the list, and come back at its end if they are left empty again.
    public long[] due(long now, int count) {
        if (!resting() || now - retryAt < 0 || silent.isEmpty() || (woke && now - wokeAt < WAKE_NANOS)) return null;
        woke = true;
        wokeAt = now;
        long[] keys = new long[Math.min(count, silent.size())];
        Iterator<Long> it = silent.iterator();
        for (int i = 0; i < keys.length; i++) {
            keys[i] = it.next();
            it.remove();
        }
        return keys;
    }

    public int results() {
        return empty + shown;
    }

}
