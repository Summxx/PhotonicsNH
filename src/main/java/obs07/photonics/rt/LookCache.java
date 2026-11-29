package obs07.photonics.rt;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

// What was captured, kept apart from the structure: the look of each captured block by position, and the
// voxel model of each look. Survives a section being unloaded and the structure being rebuilt, and is
// what the cache file holds. Blocks are named by a hash of their registry name and metadata, since the
// ids of the structure do not last.
public final class LookCache {

    // look of a cell: not known, the model of its block and metadata, nothing drawn; anything else names a model
    public static final long NONE = 0, BASE = 1, EMPTY = 2;

    // a look name from a model fingerprint
    public static long key(long fingerprint) {
        return fingerprint >= NONE && fingerprint <= EMPTY ? fingerprint + 0x9E3779B97F4A7C15L : fingerprint;
    }

    public static final class Section {

        // hash of every block and metadata of the section when its looks were taken
        public final long blocks;
        public final short[] index;
        public final long[] stable;
        public final long[] look;
        public final byte[] flags;
        // false once block updates of the section may have been missed
        public volatile boolean observed;

        public Section(long blocks, short[] index, long[] stable, long[] look, byte[] flags, boolean observed) {
            this.blocks = blocks;
            this.index = index;
            this.stable = stable;
            this.look = look;
            this.flags = flags;
            this.observed = observed;
        }

        // from the resolved cells of a loaded section; cells in dirty keep their look and are compared again when
        // they come back (every chunk that arrives announces all its blocks: dropping them emptied the cache)
        public static Section of(ResolvedCells cells, DirtyCells dirty, boolean observed) {
            int n = cells.size();
            short[] index = new short[n];
            long[] look = new long[n];
            byte[] flags = new byte[n];
            for (int i = 0; i < n; i++) {
                index[i] = (short) cells.index[i];
                boolean stale = dirty != null && dirty.contains(cells.index[i]);
                look[i] = cells.look[i];
                flags[i] = (byte) ((cells.flags[i] & (ResolvedCells.LIGHT | ResolvedCells.RECHECK)) | (stale ? ResolvedCells.RECHECK : 0));
            }
            return new Section(cells.blocks, index, cells.stable.clone(), look, flags, observed);
        }

        public int size() {
            return index.length;
        }
    }

    public static final class Snapshot {

        public final Map<Long, Section> sections;
        public final Map<Long, byte[]> looks;

        public Snapshot(Map<Long, Section> sections, Map<Long, byte[]> looks) {
            this.sections = sections;
            this.looks = looks;
        }
    }

    private final int maxCells;
    private final long maxLookBytes;
    private final LinkedHashMap<Long, Section> sections = new LinkedHashMap<>();
    private final LinkedHashMap<Long, byte[]> looks = new LinkedHashMap<>(256, 0.75f, true);
    private int cells;
    private long lookBytes;
    private boolean changed;
    private final Deflater deflater = new Deflater(Deflater.BEST_SPEED);
    private final Inflater inflater = new Inflater();
    private final byte[] plain = new byte[Layout.NODE_CELLS * 4];
    private byte[] packed = new byte[Layout.NODE_CELLS * 4 + 1024];

    public LookCache(int maxCells, long maxLookBytes) {
        this.maxCells = maxCells;
        this.maxLookBytes = maxLookBytes;
    }

    public synchronized void put(long key, Section section) {
        Section old = sections.remove(key);
        if (old != null) cells -= old.size();
        if (section.size() == 0) return;
        sections.put(key, section);
        cells += section.size();
        changed = true;
        Iterator<Section> eldest = sections.values().iterator();
        while (cells > maxCells && sections.size() > 1) {
            cells -= eldest.next().size();
            eldest.remove();
        }
    }

    public synchronized Section take(long key) {
        Section section = sections.remove(key);
        if (section != null) cells -= section.size();
        return section;
    }

    public synchronized boolean has(long key) {
        return sections.containsKey(key);
    }

    // the cells that changed since the section was kept are compared again when they come back; observed false:
    // it is no longer followed
    public synchronized void release(long key, DirtyCells dirty, boolean observed) {
        Section section = sections.get(key);
        if (section == null) return;
        if (!observed) section.observed = false;
        if (dirty == null) return;
        for (int i = 0; i < section.index.length; i++) {
            if (dirty.contains(section.index[i] & 0xfff)) {
                section.flags[i] |= ResolvedCells.RECHECK;
                changed = true;
            }
        }
    }

    private static long lookKey(long stable, long look) {
        return look * 0x9E3779B97F4A7C15L ^ stable;
    }

    public synchronized boolean hasLook(long stable, long look) {
        return looks.containsKey(lookKey(stable, look));
    }

    public synchronized void putLook(long stable, long look, int[] model) {
        long key = lookKey(stable, look);
        if (looks.containsKey(key)) return;
        ByteBuffer.wrap(plain).asIntBuffer().put(model, 0, Layout.NODE_CELLS);
        deflater.reset();
        deflater.setInput(plain);
        deflater.finish();
        int length = 0;
        while (!deflater.finished()) {
            if (length == packed.length) packed = Arrays.copyOf(packed, packed.length * 2);
            length += deflater.deflate(packed, length, packed.length - length);
        }
        looks.put(key, Arrays.copyOf(packed, length));
        lookBytes += length;
        changed = true;
        Iterator<byte[]> eldest = looks.values().iterator();
        while (lookBytes > maxLookBytes && looks.size() > 1) {
            lookBytes -= eldest.next().length;
            eldest.remove();
        }
    }

    // the voxel model of a look, null when it is not kept
    public synchronized int[] look(long stable, long look) {
        byte[] data = looks.get(lookKey(stable, look));
        return data == null ? null : unpack(data);
    }

    private int[] unpack(byte[] data) {
        inflater.reset();
        inflater.setInput(data);
        try {
            int length = 0;
            while (length < plain.length) {
                int n = inflater.inflate(plain, length, plain.length - length);
                if (n == 0) return null;
                length += n;
            }
        } catch (DataFormatException e) {
            return null;
        }
        int[] model = new int[Layout.NODE_CELLS];
        ByteBuffer.wrap(plain).asIntBuffer().get(model);
        return model;
    }

    // whether a stored model can be read back
    public synchronized boolean readable(byte[] data) {
        return unpack(data) != null;
    }

    public synchronized Snapshot snapshot() {
        changed = false;
        return new Snapshot(new LinkedHashMap<>(sections), new LinkedHashMap<>(looks));
    }

    // adds what a cache file held; what is already known wins. Sections from a file were not followed.
    public synchronized void merge(Snapshot loaded) {
        for (Map.Entry<Long, byte[]> e : loaded.looks.entrySet()) {
            if (looks.containsKey(e.getKey())) continue;
            looks.put(e.getKey(), e.getValue());
            lookBytes += e.getValue().length;
        }
        for (Map.Entry<Long, Section> e : loaded.sections.entrySet()) {
            if (sections.containsKey(e.getKey())) continue;
            e.getValue().observed = false;
            sections.put(e.getKey(), e.getValue());
            cells += e.getValue().size();
        }
    }

    public synchronized void clear() {
        sections.clear();
        looks.clear();
        cells = 0;
        lookBytes = 0;
        changed = false;
    }

    public synchronized boolean changed() {
        return changed;
    }

    public synchronized int sections() {
        return sections.size();
    }

    public synchronized int cells() {
        return cells;
    }

    public synchronized int looks() {
        return looks.size();
    }

    public synchronized long lookBytes() {
        return lookBytes;
    }
}
