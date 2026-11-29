package obs07.photonics.rt;

// Binary layout shared with the shaders (root_uniform and cb_block).
public final class Layout {

    public static final int NODE = 16;
    public static final int NODE_CELLS = NODE * NODE * NODE;
    public static final int ROOT = 32;
    public static final int ROOT_CELLS = ROOT * ROOT * ROOT;

    // palette record: block id, emission, 16^3 voxel node
    public static final int RECORD_INTS = 2 + NODE_CELLS;
    // Palette entries. The index has 13 bits in a section cell, but the pack's own reflection tracer and
    // get_block_pointer mask it with 0xfff: 4096 unless those masks could be widened in the loaded sources.
    public static final int PALETTE_SLOTS = 4096;
    public static final int PALETTE_SLOTS_WIDE = 8192;

    public static final int PALETTE_BITS = 13;
    // empty box covering a whole 16^3 node, content of a model that is not built yet
    public static final int EMPTY_BLOCK = 519536640;

    public static final int VOXELS_PER_BLOCK = 16;
    public static final int WINDOW_BLOCKS = ROOT * NODE;

    private Layout() {}

    public static int paletteInts(int paletteSlots) {
        return paletteSlots * RECORD_INTS;
    }

    // section records come after the palette region
    public static int sectionOffset(int slot, int paletteSlots) {
        return paletteInts(paletteSlots) + slot * NODE_CELLS;
    }

    public static int recordOffset(int paletteSlot) {
        return paletteSlot * RECORD_INTS;
    }

    public static long cbBytes(int sectionSlots, int paletteSlots) {
        return 4L * (paletteInts(paletteSlots) + (long) sectionSlots * NODE_CELLS);
    }

    // window origin in sections for a camera block coordinate
    public static int windowOrigin(int cameraBlock) {
        return Math.floorDiv(cameraBlock - WINDOW_BLOCKS / 2, NODE);
    }
}
