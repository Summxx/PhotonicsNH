package obs07.photonics.rt;

// How the model of a block is obtained. A general rule (tile entity, render type, probing), no list of mods.
public final class Classifier {

    // drawn alone, one model per metadata
    public static final byte SIMPLE = 0;
    // custom renderer without tile entity: drawn alone until a capture in the world proves otherwise
    public static final byte PROBE = 1;
    // has a tile entity: captured in place with its neighbours hidden, so that every face is drawn
    public static final byte TILE = 2;
    // reads its neighbours when drawn: captured in place
    public static final byte CONTEXT = 3;
    // only a tile entity renderer draws it: a box of its bounds
    public static final byte BOX = 4;
    public static final int MODES = 5;

    // vanilla render types whose shape or texture reads the neighbours:
    // fire, redstone wire, door, stairs, fence, pane, stem, vine, wall, double plant, stained pane
    private static final int[] NEIGHBOUR_TYPES = { 3, 5, 7, 10, 11, 18, 19, 20, 32, 40, 41 };
    private static final int LAST_VANILLA_TYPE = 41;

    private static final int TILE_PROBES = 4;
    private static final int PROBES_WITH_SAME_NEIGHBOUR = 3;
    private static final int PROBES_MAX = 12;

    public static final class Probes {

        public int total, withSameNeighbour;
    }

    private Classifier() {}

    public static byte initial(int renderType, boolean tileEntity) {
        if (renderType == -1) return BOX;
        if (tileEntity) return TILE;
        for (int type : NEIGHBOUR_TYPES) if (renderType == type) return CONTEXT;
        if (renderType >= 0 && renderType <= LAST_VANILLA_TYPE) return SIMPLE;
        return PROBE;
    }

    // a block that draws nothing alone can only be captured in the world
    public static byte afterAloneFailed(byte mode) {
        return mode == SIMPLE || mode == PROBE ? CONTEXT : mode;
    }

    // a custom renderer was drawn in place. agrees: its quads are all quads of the model drawn alone
    // (a subset is fine, that is face culling). It stays PROBE until enough captures agree.
    public static byte afterProbe(Probes probes, boolean agrees, boolean sameBlockNextToIt) {
        if (!agrees) return CONTEXT;
        probes.total++;
        if (sameBlockNextToIt) probes.withSameNeighbour++;
        return probes.withSameNeighbour >= PROBES_WITH_SAME_NEIGHBOUR || probes.total >= PROBES_MAX ? SIMPLE : PROBE;
    }

    // whether a tile entity block should still be drawn a second time with its neighbours, to compare
    public static boolean tileNeedsProbe(Probes probes) {
        return probes.total < TILE_PROBES;
    }

    // agrees: drawn with its neighbours it shows nothing that it does not show without them
    public static byte afterTileProbe(Probes probes, boolean agrees) {
        if (!agrees) return CONTEXT;
        probes.total++;
        return TILE;
    }
}
