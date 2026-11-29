package obs07.photonics.runtime;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;

import net.minecraft.block.Block;
import net.minecraft.block.BlockEndPortal;
import net.minecraft.block.BlockLiquid;
import net.minecraft.block.BlockPortal;
import net.minecraft.block.BlockSign;
import net.minecraft.block.BlockSkull;
import net.minecraft.block.BlockTripWire;
import net.minecraft.block.material.Material;
import net.minecraft.init.Blocks;
import net.minecraftforge.fluids.IFluidBlock;
import obs07.photonics.rt.Classifier;
import obs07.photonics.shader.LightDefs;

// Dense ids for what the structure holds. A base state is a (block, metadata) pair; a variant is one
// look of a base state captured in the world. 0 means "not in the structure". Render thread only.
final class StateRegistry {

    static final byte SIMPLE = Classifier.SIMPLE, PROBE = Classifier.PROBE, TILE = Classifier.TILE,
        CONTEXT = Classifier.CONTEXT, BOX = Classifier.BOX;

    static final class State {

        Block block;
        int meta;
        // 0 for a base state
        int base;
        byte mode;
        boolean tile;
        final Classifier.Probes probes = new Classifier.Probes();
        // quads of the model drawn alone, kept while the block is being probed
        long[] aloneQuads;
        boolean modelBuilt;
        // the model drawn alone is a plain box: nothing was drawn without the tile entity
        boolean aloneBox;
        boolean retired;
        // filled on first use
        boolean infoReady;
        int packId = -1;
        // block id written in the palette record: the pack id, or a borrowed light id for an unlisted emitter
        int recordId = -1;
        int lightLevel;
        boolean lightPerInstance;
        LightDefs.Light light;
        // the light comes from the pack's definitions, not from the light level
        boolean packLight;
        // lights made from the level a block has at its place, by level
        LightDefs.Light[] levelLights;
        // for a look: colour of its bright texels (-1: not known), share of a full block's surface it
        // shows, and the light it gives whatever its level (emissive texture, material with a definition)
        int glow = -1;
        float lightScale = 1f;
        LightDefs.Light lookLight;
        // for a look, with emissive.by.area: glowing share of its strongest face (0: none) and the colour of its
        // glowing texels; its light then also depends on the level the block has at its place
        float glowShare;
        int glowShareColor = 0xffffff;
        int emission;
        // hash of the registry name and metadata: names the block in the look cache
        long stable;
    }

    private static final class Metas {

        final int[] low = new int[16];
        HashMap<Integer, Integer> high;
    }

    private static final int EXCLUDED = -1;

    private final IdentityHashMap<Block, Metas> byBlock = new IdentityHashMap<>();
    private final List<State> states = new ArrayList<>();
    private final ArrayDeque<Integer> needModel = new ArrayDeque<>();
    // kept when the registry is cleared
    private final IdentityHashMap<Block, Long> nameHashes = new IdentityHashMap<>();
    private Block lastBlock;
    private int lastMeta;
    private int lastId;
    int excluded, baseCount, variantCount;
    final int[] modes = new int[Classifier.MODES];

    StateRegistry() {
        states.add(null);
    }

    void clear() {
        byBlock.clear();
        states.clear();
        states.add(null);
        needModel.clear();
        lastBlock = null;
        excluded = baseCount = variantCount = 0;
        java.util.Arrays.fill(modes, 0);
    }

    State get(int id) {
        return states.get(id);
    }

    // next base state waiting for its model, -1 when none
    int pollModel() {
        Integer id = needModel.poll();
        return id == null ? -1 : id;
    }

    int pendingModels() {
        return needModel.size();
    }

    int id(Block block, int meta) {
        if (block == lastBlock && meta == lastMeta) return lastId;
        Metas entry = byBlock.get(block);
        if (entry == null) {
            entry = new Metas();
            byBlock.put(block, entry);
        }
        int id;
        if (meta >= 0 && meta < 16) {
            id = entry.low[meta];
            if (id == 0) entry.low[meta] = id = create(block, meta);
        } else {
            if (entry.high == null) entry.high = new HashMap<>();
            Integer known = entry.high.get(meta);
            if (known == null) entry.high.put(meta, known = create(block, meta));
            id = known;
        }
        if (id == EXCLUDED) id = 0;
        lastBlock = block;
        lastMeta = meta;
        lastId = id;
        return id;
    }

    int newVariant(int base) {
        State variant = new State();
        State of = states.get(base);
        variant.block = of.block;
        variant.meta = of.meta;
        variant.base = base;
        variant.stable = of.stable;
        variant.modelBuilt = true;
        states.add(variant);
        variantCount++;
        return states.size() - 1;
    }

    // ids in use so far, base states and looks
    int count() {
        return states.size();
    }

    void retire(int id) {
        if (id > 0 && id < states.size() && !states.get(id).retired) {
            states.get(id).retired = true;
            variantCount--;
        }
    }

    void setMode(State state, byte mode) {
        modes[state.mode]--;
        state.mode = mode;
        modes[mode]++;
        learned.put(state.stable, mode);
    }

    // how blocks turned out to be drawn, kept when the registry is cleared
    private final HashMap<Long, Byte> learned = new HashMap<>();

    // block textures changed: nothing learned is trusted
    void forget() {
        learned.clear();
    }

    private int create(Block block, int meta) {
        State state = new State();
        state.block = block;
        state.meta = meta;
        try {
            if (!inStructure(block, meta)) state = null;
            else {
                state.mode = classify(block, meta);
                state.tile = block.hasTileEntity(meta);
            }
        } catch (Throwable t) {
            state = null;
        }
        if (state == null) {
            excluded++;
            return EXCLUDED;
        }
        state.stable = stable(block, meta);
        Byte mode = learned.get(state.stable);
        if (mode != null) state.mode = mode;
        states.add(state);
        baseCount++;
        modes[state.mode]++;
        int id = states.size() - 1;
        needModel.add(id);
        return id;
    }

    private long stable(Block block, int meta) {
        Long name = nameHashes.get(block);
        if (name == null) {
            String text = String.valueOf(Block.blockRegistry.getNameForObject(block));
            long h = 0xcbf29ce484222325L;
            for (int i = 0; i < text.length(); i++) h = (h ^ text.charAt(i)) * 0x100000001b3L;
            nameHashes.put(block, name = h);
        }
        long h = (name ^ meta) * 0x9E3779B97F4A7C15L;
        return h ^ h >>> 32;
    }

    private static byte classify(Block block, int meta) {
        return Classifier.initial(block.getRenderType(), block.hasTileEntity(meta));
    }

    // fluids, signs, heads and portals stay out, like in the reference implementation
    private static boolean inStructure(Block block, int meta) {
        if (block == Blocks.air) return false;
        Material material = block.getMaterial();
        if (material == Material.air || material.isLiquid()) return false;
        if (block instanceof BlockLiquid || block instanceof IFluidBlock) return false;
        if (block instanceof BlockSign || block instanceof BlockSkull
            || block instanceof BlockPortal
            || block instanceof BlockEndPortal
            || block instanceof BlockTripWire) return false;
        // nothing is drawn for it in the world and no tile entity renderer either
        if (block.getRenderType() == -1 && !block.hasTileEntity(meta)) return false;
        return true;
    }
}
