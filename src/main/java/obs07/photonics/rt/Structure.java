package obs07.photonics.rt;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

// CPU side of the ray tracing structure: block palette, section records and root grid.
// Not thread safe, owned by the compiler thread.
public final class Structure {

    public interface Sink {

        void cb(int intOffset, int[] data);

        void root(int[] data);
    }

    private static final int[] UPLOADED = new int[0];

    public int paletteSlots() {
        return paletteSlots;
    }

    private static final class Section {

        final int x, y, z;
        int slot = -1;
        int[] record;
        int[] palette = new int[0];
        boolean dirty;

        Section(int x, int y, int z) {
            this.x = x;
            this.y = y;
            this.z = z;
        }
    }

    private final int maxSections;
    private final int paletteSlots;
    // above this many entries in use, entries no section uses are freed at each flush
    private final int evictAbove;
    private final NodeEncoder nodeEncoder = new NodeEncoder(Layout.NODE);
    private final NodeEncoder rootEncoder = new NodeEncoder(Layout.ROOT);

    // palette, slot 0 is never used
    private final int[] slotState;
    private final int[] slotRefs;
    private final BitSet slotDirty;
    private int[] stateSlot = new int[256];
    private int[][] stateRecord = new int[256][];
    // for a model captured in the world: the block + metadata state to use when it cannot have an entry
    private int[] stateBase = new int[256];
    private int[] retired = new int[64];
    private int retiredCount;
    private long paletteFallbacks;
    private int nextSlot = 1;
    private final int[] freeSlots;
    private int freeSlotCount;
    private long paletteOverflows;

    private final Map<Long, Section> sections = new HashMap<>();
    private final List<Section> dirtySections = new ArrayList<>();
    private final int[] freeSectionSlots;
    private int freeSectionSlotCount;
    private int nextSectionSlot;
    private long droppedSections;

    private final int[] raw = new int[Layout.NODE_CELLS];
    private final int[] used;
    private final int[] usedMark;
    private int usedStamp;

    private final int[][] spare = new int[128][];
    private int spareCount;
    // two root arrays in turn: the one handed out last may still be on its way to the GPU
    private final int[][] roots = { new int[Layout.ROOT_CELLS], new int[Layout.ROOT_CELLS] };
    private int rootTurn;

    private boolean rootDirty = true;
    private int originX, originY, originZ;
    private final int[] rootRaw = new int[Layout.ROOT_CELLS];
    private final int[] min = new int[3];
    private final int[] max = new int[3];

    public Structure(int maxSections) {
        this(maxSections, Layout.PALETTE_SLOTS);
    }

    public Structure(int maxSections, int paletteSlots) {
        this.paletteSlots = paletteSlots;
        this.evictAbove = paletteSlots * 3 / 4;
        this.slotState = new int[paletteSlots];
        this.slotRefs = new int[paletteSlots];
        this.freeSlots = new int[paletteSlots];
        this.used = new int[paletteSlots];
        this.usedMark = new int[paletteSlots];
        this.slotDirty = new BitSet(paletteSlots);
        this.maxSections = maxSections;
        this.freeSectionSlots = new int[maxSections];
    }

    public static long key(int x, int y, int z) {
        return ((long) x & 0x3ffffffL) << 38 | ((long) z & 0x3ffffffL) << 12 | ((long) y & 0xfffL);
    }

    public int sectionCount() {
        return sections.size();
    }

    public int paletteCount() {
        return nextSlot - 1 - freeSlotCount;
    }

    public long paletteOverflows() {
        return paletteOverflows;
    }

    // cells that got their base state because the palette had no room for their own model
    public long paletteFallbacks() {
        return paletteFallbacks;
    }

    // declares state as a look of base; its model must be set before a section uses it
    public void setVariant(int state, int base) {
        ensureState(Math.max(state, base));
        stateBase[state] = base;
    }

    // variant states dropped since the last call: their ids must not be handed out again
    public int[] takeRetired() {
        int[] out = Arrays.copyOf(retired, retiredCount);
        retiredCount = 0;
        return out;
    }

    public long droppedSections() {
        return droppedSections;
    }

    public int highestSectionSlot() {
        return nextSectionSlot;
    }

    public boolean hasPendingUploads() {
        return rootDirty || !dirtySections.isEmpty() || !slotDirty.isEmpty();
    }

    // voxels is indexed x | y << 4 | z << 8, 0 = empty, else a packed colour
    public void setModel(int state, int blockId, int emission, int[] voxels) {
        int[] record = new int[Layout.RECORD_INTS];
        record[0] = blockId;
        record[1] = emission;
        nodeEncoder.encode(voxels, record, 2);
        ensureState(state);
        stateRecord[state] = record;
        int slot = stateSlot[state];
        if (slot != 0) slotDirty.set(slot);
    }

    public boolean hasModel(int state) {
        return state < stateRecord.length && stateRecord[state] != null;
    }

    // states is indexed x | y << 4 | z << 8 (0 = nothing), sky covers the section and one block around it
    public void putSection(int x, int y, int z, int[] states, byte[] sky) {
        long key = key(x, y, z);
        Section section = sections.get(key);
        int[] oldPalette = section != null ? section.palette : null;

        usedStamp++;
        int usedCount = 0;
        int lastState = 0, lastSlot = 0;
        boolean any = false;
        for (int i = 0; i < Layout.NODE_CELLS; i++) {
            int state = states[i];
            if (state == 0) {
                raw[i] = 0;
                continue;
            }
            int slot;
            if (state == lastState) {
                slot = lastSlot;
            } else {
                // a look keeps the entry of its block alive: that is where it goes when the palette is short
                int base = state < stateBase.length ? stateBase[state] : 0;
                if (base != 0) usedCount = use(slotFor(base), usedCount);
                slot = slotFor(state);
                lastState = state;
                lastSlot = slot;
                usedCount = use(slot, usedCount);
            }
            if (slot == 0) {
                raw[i] = 0;
                continue;
            }
            int sx = i & 15, sy = (i >> 4) & 15, sz = i >> 8;
            raw[i] = slot | (SkyLight.pack(sky, sx, sy, sz) << Layout.PALETTE_BITS);
            any = true;
        }
        if (oldPalette != null) release(oldPalette);

        if (!any) {
            for (int i = 0; i < usedCount; i++) slotRefs[used[i]]--;
            if (section != null) drop(section);
            return;
        }
        if (section == null) {
            int slot = allocateSectionSlot();
            if (slot < 0) {
                for (int i = 0; i < usedCount; i++) slotRefs[used[i]]--;
                droppedSections++;
                return;
            }
            section = new Section(x, y, z);
            section.slot = slot;
            sections.put(key, section);
            rootDirty = true;
        }
        section.palette = Arrays.copyOf(used, usedCount);
        if (section.record == null) section.record = spareCount > 0 ? spare[--spareCount] : new int[Layout.NODE_CELLS];
        nodeEncoder.encode(raw, section.record, 0);
        if (!section.dirty) {
            section.dirty = true;
            dirtySections.add(section);
        }
    }

    // counts a palette entry as used by the section being built
    private int use(int slot, int usedCount) {
        if (slot != 0 && usedMark[slot] != usedStamp) {
            usedMark[slot] = usedStamp;
            used[usedCount++] = slot;
            slotRefs[slot]++;
        }
        return usedCount;
    }

    public void removeSection(int x, int y, int z) {
        Section section = sections.get(key(x, y, z));
        if (section == null) return;
        release(section.palette);
        drop(section);
    }

    public void clearSections() {
        for (Section section : new ArrayList<>(sections.values())) {
            release(section.palette);
            drop(section);
        }
    }

    private void drop(Section section) {
        sections.remove(key(section.x, section.y, section.z));
        freeSectionSlots[freeSectionSlotCount++] = section.slot;
        section.slot = -1;
        section.record = null;
        rootDirty = true;
    }

    private void release(int[] palette) {
        for (int slot : palette) slotRefs[slot]--;
    }

    private int allocateSectionSlot() {
        if (freeSectionSlotCount > 0) return freeSectionSlots[--freeSectionSlotCount];
        if (nextSectionSlot < maxSections) return nextSectionSlot++;
        return -1;
    }

    private void ensureState(int state) {
        if (state >= stateSlot.length) {
            int size = Math.max(state + 1, stateSlot.length * 2);
            stateSlot = Arrays.copyOf(stateSlot, size);
            stateRecord = Arrays.copyOf(stateRecord, size);
            stateBase = Arrays.copyOf(stateBase, size);
        }
    }

    private int slotFor(int state) {
        ensureState(state);
        int slot = stateSlot[state];
        if (slot != 0) return slot;
        int base = stateBase[state];
        // a variant whose model is gone (retired) or never came is its base state
        if (base != 0 && stateRecord[state] == null) return slotFor(base);
        if (freeSlotCount == 0 && nextSlot >= paletteSlots) evict();
        if (freeSlotCount > 0) {
            slot = freeSlots[--freeSlotCount];
        } else if (nextSlot < paletteSlots) {
            slot = nextSlot++;
        } else if (base != 0) {
            paletteFallbacks++;
            retire(state);
            return slotFor(base);
        } else {
            paletteOverflows++;
            return 0;
        }
        slotState[slot] = state;
        stateSlot[state] = slot;
        slotDirty.set(slot);
        return slot;
    }

    private void retire(int state) {
        stateRecord[state] = null;
        if (retiredCount == retired.length) retired = Arrays.copyOf(retired, retiredCount * 2);
        retired[retiredCount++] = state;
    }

    // frees every palette entry that no section uses any more; unused variants are forgotten
    private void evict() {
        for (int slot = 1; slot < paletteSlots; slot++) {
            int state = slotState[slot];
            if (slotRefs[slot] == 0 && state != 0) {
                stateSlot[state] = 0;
                slotState[slot] = 0;
                slotDirty.clear(slot);
                freeSlots[freeSlotCount++] = slot;
                if (stateBase[state] != 0) retire(state);
            }
        }
    }

    // gives back a section record handed out by flush, once it has been uploaded
    public void recycle(int[] record) {
        if (record.length == Layout.NODE_CELLS && spareCount < spare.length) spare[spareCount++] = record;
    }

    // origin is the window origin in sections
    public void setOrigin(int x, int y, int z) {
        if (x != originX || y != originY || z != originZ) {
            originX = x;
            originY = y;
            originZ = z;
            rootDirty = true;
        }
    }

    public int originX() {
        return originX;
    }

    public int originY() {
        return originY;
    }

    public int originZ() {
        return originZ;
    }

    // bounds of the sections present in the window, in voxels relative to the window origin
    public int[] minVoxel() {
        return min;
    }

    public int[] maxVoxel() {
        return max;
    }

    // palette records first, then section records, then the root: the order they must reach the GPU in
    public boolean flush(Sink sink) {
        boolean any = false;
        // make room early: variants nobody shows any more should not push the palette to its limit
        if (paletteCount() > evictAbove) evict();
        for (int slot = slotDirty.nextSetBit(0); slot >= 0; slot = slotDirty.nextSetBit(slot + 1)) {
            int[] record = stateRecord[slotState[slot]];
            if (record == null) {
                record = new int[Layout.RECORD_INTS];
                record[0] = -1;
                Arrays.fill(record, 2, Layout.RECORD_INTS, Layout.EMPTY_BLOCK);
            }
            sink.cb(Layout.recordOffset(slot), record);
            // a look is uploaded once: its copy on this side is not needed again
            if (stateBase[slotState[slot]] != 0) stateRecord[slotState[slot]] = UPLOADED;
            any = true;
        }
        slotDirty.clear();
        for (Section section : dirtySections) {
            section.dirty = false;
            if (section.slot < 0) continue;
            sink.cb(Layout.sectionOffset(section.slot, paletteSlots), section.record);
            section.record = null;
            any = true;
        }
        dirtySections.clear();
        if (rootDirty) {
            sink.root(buildRoot());
            rootDirty = false;
            any = true;
        }
        return any;
    }

    private int[] buildRoot() {
        Arrays.fill(rootRaw, 0);
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        for (Section section : sections.values()) {
            int x = section.x - originX, y = section.y - originY, z = section.z - originZ;
            if (x < 0 || y < 0 || z < 0 || x >= Layout.ROOT || y >= Layout.ROOT || z >= Layout.ROOT) continue;
            rootRaw[NodeEncoder.rawIndex(x, y, z, 5)] = Layout.sectionOffset(section.slot, paletteSlots);
            minX = Math.min(minX, x);
            minY = Math.min(minY, y);
            minZ = Math.min(minZ, z);
            maxX = Math.max(maxX, x + 1);
            maxY = Math.max(maxY, y + 1);
            maxZ = Math.max(maxZ, z + 1);
        }
        if (maxX == Integer.MIN_VALUE) {
            Arrays.fill(min, 0);
            Arrays.fill(max, 0);
        } else {
            int scale = Layout.NODE * Layout.VOXELS_PER_BLOCK;
            min[0] = minX * scale;
            min[1] = minY * scale;
            min[2] = minZ * scale;
            max[0] = maxX * scale;
            max[1] = maxY * scale;
            max[2] = maxZ * scale;
        }
        int[] root = roots[rootTurn ^= 1];
        rootEncoder.encode(rootRaw, root, 0);
        return root;
    }
}
