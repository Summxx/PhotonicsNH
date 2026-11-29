package obs07.photonics.rt;

import java.util.Collection;
import java.util.HashSet;
import java.util.Set;

// Sections the renderer dropped and is expected to make again: a reload of the renderer drops all of them
// and brings them back at once. One that comes back untouched keeps what was copied of it, one that changed
// meanwhile is copied again, and the ones still missing after the delay are given up.
public final class Limbo {

    public static final int UNKNOWN = 0, UNTOUCHED = 1, CHANGED = 2;

    private final Set<Long> waiting = new HashSet<>();
    private final Set<Long> touched = new HashSet<>();
    private final long delay;
    private long until;

    public Limbo(long delayNanos) {
        delay = delayNanos;
    }

    // the renderer dropped these sections; toCopy: the ones that waited for a copy anyway
    public void hold(Collection<Long> sections, Collection<Long> toCopy, long now) {
        touched.retainAll(waiting);
        waiting.addAll(sections);
        for (Long key : toCopy) if (waiting.contains(key)) touched.add(key);
        until = now + delay;
    }

    // something changed in a section: true when it is held here, and the change is remembered
    public boolean touch(long key) {
        if (waiting.isEmpty() || !waiting.contains(key)) return false;
        touched.add(key);
        return true;
    }

    // a section is back, or gone for good: whether it was held, and whether it changed meanwhile
    public int release(long key) {
        if (waiting.isEmpty() || !waiting.remove(key)) return UNKNOWN;
        return touched.remove(key) ? CHANGED : UNTOUCHED;
    }

    public boolean expired(long now) {
        return !waiting.isEmpty() && now - until > 0;
    }

    // the sections that did not come back; nothing is held afterwards
    public long[] giveUp() {
        long[] keys = new long[waiting.size()];
        int n = 0;
        for (long key : waiting) keys[n++] = key;
        clear();
        return keys;
    }

    public int size() {
        return waiting.size();
    }

    public void clear() {
        waiting.clear();
        touched.clear();
    }
}
