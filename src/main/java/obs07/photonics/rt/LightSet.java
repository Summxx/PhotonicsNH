package obs07.photonics.rt;

import java.util.HashMap;

import obs07.photonics.shader.LightDefs;

// The light sources of the copied sections, with their place. Filled on the render thread, read by the
// light compiler through snapshots.
public final class LightSet {

    public static final class Snapshot {

        public final long version;
        public final int count;
        // block positions
        public final int[] x, y, z;
        public final LightDefs.Light[] kind;
        // the pack's id of the block, -1 when it has none
        public final int[] blockId;

        public Snapshot(long version, int count, int[] x, int[] y, int[] z, LightDefs.Light[] kind, int[] blockId) {
            this.version = version;
            this.count = count;
            this.x = x;
            this.y = y;
            this.z = z;
            this.kind = kind;
            this.blockId = blockId;
        }
    }

    private static final class Entry {

        int[] x, y, z, blockId;
        LightDefs.Light[] kind;
    }

    private final HashMap<Long, Entry> sections = new HashMap<>();
    private long version;
    private int total;

    // the lights of a section; true when they are not the ones already known
    public synchronized boolean put(long key, int count, int[] x, int[] y, int[] z, LightDefs.Light[] kind, int[] blockId) {
        if (count == 0) return remove(key);
        Entry old = sections.get(key);
        if (old != null && old.x.length == count) {
            boolean same = true;
            for (int i = 0; i < count && same; i++) {
                same = old.x[i] == x[i] && old.y[i] == y[i]
                    && old.z[i] == z[i]
                    && old.blockId[i] == blockId[i]
                    && old.kind[i].same(kind[i]);
            }
            if (same) return false;
        }
        Entry entry = new Entry();
        entry.x = java.util.Arrays.copyOf(x, count);
        entry.y = java.util.Arrays.copyOf(y, count);
        entry.z = java.util.Arrays.copyOf(z, count);
        entry.blockId = java.util.Arrays.copyOf(blockId, count);
        entry.kind = java.util.Arrays.copyOf(kind, count);
        sections.put(key, entry);
        total += count - (old != null ? old.x.length : 0);
        version++;
        return true;
    }

    public synchronized boolean remove(long key) {
        Entry old = sections.remove(key);
        if (old == null) return false;
        total -= old.x.length;
        version++;
        return true;
    }

    public synchronized void clear() {
        if (sections.isEmpty()) return;
        sections.clear();
        total = 0;
        version++;
    }

    // changes whenever the set does
    public synchronized long version() {
        return version;
    }

    public synchronized int total() {
        return total;
    }

    public synchronized Snapshot snapshot() {
        int[] x = new int[total], y = new int[total], z = new int[total], blockId = new int[total];
        LightDefs.Light[] kind = new LightDefs.Light[total];
        int at = 0;
        for (Entry entry : sections.values()) {
            int n = entry.x.length;
            System.arraycopy(entry.x, 0, x, at, n);
            System.arraycopy(entry.y, 0, y, at, n);
            System.arraycopy(entry.z, 0, z, at, n);
            System.arraycopy(entry.blockId, 0, blockId, at, n);
            System.arraycopy(entry.kind, 0, kind, at, n);
            at += n;
        }
        return new Snapshot(version, total, x, y, z, kind, blockId);
    }
}
