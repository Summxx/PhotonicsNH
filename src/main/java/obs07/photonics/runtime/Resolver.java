package obs07.photonics.runtime;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.world.IBlockAccess;
import net.minecraft.world.World;
import obs07.photonics.core.Boot;
import obs07.photonics.rt.Canonical;
import obs07.photonics.rt.Classifier;
import obs07.photonics.rt.Fingerprint;
import obs07.photonics.rt.Glow;
import obs07.photonics.rt.GlowArea;
import obs07.photonics.rt.Layout;
import obs07.photonics.rt.LookCache;
import obs07.photonics.rt.LookIndex;
import obs07.photonics.rt.SkyLight;
import obs07.photonics.rt.Variants;
import obs07.photonics.rt.ViewVoxels;
import obs07.photonics.rt.Voxelizer;
import obs07.photonics.shader.LightDefs;
import obs07.photonics.shader.PackBlockIds;
import obs07.photonics.shader.Tuning;

// Decides which state a block gets at its place in the world: its base state, or a look captured there.
// Render thread only.
final class Resolver {

    // result of resolve() for a block that draws nothing solid: it is left out of the structure
    static final int EMPTY = -1;
    // room kept below the palette capacity: for looks made between two reports of the structure, and
    // for blocks that trade one look for another
    private static final int SOFT_MARGIN = 496, HARD_MARGIN = 64;
    private static final String[] STEP = { "simple", "probe", "tile capture", "context capture", "tile entity renderer" };
    private static final boolean BORROW_LIGHT_IDS = Boolean.getBoolean("photonics.borrowLightIds");
    // GregTech keeps every machine, cable and pipe under a few metadata values of one block
    private static final int LOOKS_PER_BLOCK = 1024;
    // a look that fills less of the outer layer of its block than this is thin
    static final float THIN = 0.25f;

    final StateRegistry states;
    final ModelBuilder models;
    final Perf perf;
    final Variants variants = new Variants(Layout.PALETTE_SLOTS - SOFT_MARGIN, LOOKS_PER_BLOCK);
    // set by the tracker before resolve(): whether the block is close to the camera, and the state it had
    boolean near = true;
    int previous;
    // set by the tracker: the section is far and gives its palette entries to nearer blocks
    boolean demoted;
    // set by resolve(): the block uses its base model because the palette is short
    boolean degraded;
    // set by resolve(): with degraded, the block is shown as the nearest look of the palette (palette.approx)
    boolean approximated;
    // the looks that may stand for others, and the stand-in found for each refused look (state | index size << 32)
    final LookIndex index = new LookIndex();
    private final java.util.HashMap<Long, Long> standIns = new java.util.HashMap<>();
    long approximations, standInMisses;
    // blocks shown as nothing instead of their base model for want of room
    long degradedEmpty;
    // set by resolve(): the name of the look in the cache, and whether the block gives light at its place
    long lookKey;
    boolean lit;
    int litLevel;
    long restored;
    private final LookCache cache;
    final TesrCapture tesr = new TesrCapture();
    private final FakeAccess lightProbe = new FakeAccess();
    private final SectionTracker tracker;
    private Compiler compiler;
    private LightDefs lightDefs = LightDefs.EMPTY;
    // pack ids of blocks that give light: a look carrying one would make a stand-in glow in the reflections
    private final java.util.Set<Integer> emitterIds = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final java.util.function.IntPredicate glowing = id -> emitterIds.contains(id) || lightDefs.forPackId(id) != null
        || id >= Tuning.paletteApproxGlowFrom && id <= Tuning.paletteApproxGlowTo;
    // share of their light that traced lamps also give to the indirect rays: 1 when no pass traces them
    volatile float lampsGlow;
    private int[] lightLevelIds;
    long borrowedIds;
    long failures, boxes;
    private int loggedFailures;

    Resolver(StateRegistry states, ModelBuilder models, SectionTracker tracker, Perf perf, LookCache cache) {
        this.cache = cache;
        this.states = states;
        this.models = models;
        this.tracker = tracker;
        this.perf = perf;
    }

    void start(Compiler compiler, LightDefs lightDefs, int[] lightLevelIds, int paletteSlots) {
        variants.limits(paletteSlots - SOFT_MARGIN, paletteSlots - HARD_MARGIN, LOOKS_PER_BLOCK * (paletteSlots / Layout.PALETTE_SLOTS));
        this.compiler = compiler;
        this.lightDefs = lightDefs;
        this.lightLevelIds = lightLevelIds;
        outside.clear();
        lastOutside = null;
        lookInfo.clear();
        emissiveLights = materialLights = 0;
        variants.clear();
        variants.lend(Tuning.paletteLend);
        index.clear();
        standIns.clear();
        emitterIds.clear();
        approximations = standInMisses = 0;
        failures = boxes = 0;
        degradedEmpty = 0;
        demoted = false;
        loggedFailures = 0;
    }

    // pack id, light and emission of a base state, worked out once
    StateRegistry.State info(int base) {
        StateRegistry.State state = states.get(base);
        if (state.infoReady) return state;
        state.infoReady = true;
        long start = System.nanoTime();
        try {
            return info(state);
        } finally {
            perf.step("block info", state.block.getClass().getName() + ":" + state.meta, System.nanoTime() - start);
        }
    }

    private StateRegistry.State info(StateRegistry.State state) {
        Block block = state.block;
        state.packId = Engine.packBlockId(block, state.meta);
        try {
            lightProbe.block = block;
            lightProbe.meta = state.meta;
            state.lightLevel = block.getLightValue(lightProbe, Canonical.X, Canonical.Y, Canonical.Z);
        } catch (Throwable t) {
            try {
                state.lightLevel = block.getLightValue();
            } catch (Throwable ignored) {
                state.lightLevel = 0;
            }
        }
        // a tile entity can change what the block emits (machines, lamps)
        state.lightPerInstance = state.mode != StateRegistry.SIMPLE && state.mode != StateRegistry.PROBE
            && state.mode != StateRegistry.CONTEXT
            && overridesLight(block);
        state.light = state.packId >= 0 ? lightDefs.forPackId(state.packId) : null;
        state.packLight = state.light != null;
        if (state.light == null && state.lightLevel > 0) {
            state.light = LightDefs.fromLevel(state.lightLevel, models.glowColor(block, state.meta));
        }
        state.emission = state.light != null ? state.light.emission(lampsGlow) : 0;
        state.recordId = recordId(state, state.lightLevel);
        if (state.light != null) {
            if (state.packId >= 0) emitterIds.add(state.packId);
            if (state.recordId >= 0) emitterIds.add(state.recordId);
        }
        return state;
    }

    // the pack shades a reflected voxel from its block id: with -Dphotonics.borrowLightIds=true an emitter
    // it does not list is given the id the pack has for a light source of the same level. Off by default.
    private int recordId(StateRegistry.State state, int level) {
        if (state.packId >= 0 || !BORROW_LIGHT_IDS) return state.packId;
        int borrowed = PackBlockIds.forLevel(lightLevelIds, level);
        if (borrowed >= 0) borrowedIds++;
        return borrowed;
    }

    private static boolean overridesLight(Block block) {
        try {
            return block.getClass()
                .getMethod("getLightValue", IBlockAccess.class, int.class, int.class, int.class)
                .getDeclaringClass() != Block.class;
        } catch (Throwable t) {
            return false;
        }
    }

    // light level of a block at its place, 0 when it gives no light
    int lightLevel(World world, StateRegistry.State state, int x, int y, int z) {
        if (!state.lightPerInstance) return state.light != null ? Math.max(state.lightLevel, 1) : 0;
        // a block that tells its light at its place is believed, also when the pack has a light for it (a lamp that is off)
        try {
            return Math.max(0, state.block.getLightValue(world, x, y, z));
        } catch (Throwable t) {
            return 0;
        }
    }

    private static final class Outside {

        final LightDefs.Light[] light = new LightDefs.Light[16];
        final int[] id = new int[16];
    }

    private static final LightDefs.Light NO_LIGHT = new LightDefs.Light();
    private final java.util.IdentityHashMap<Block, Outside> outside = new java.util.IdentityHashMap<>();
    private Block lastOutside;
    private int lastOutsideMeta = -1;
    private LightDefs.Light lastOutsideLight;
    // set by outsideLight(): the pack id of that block
    int outsideId;

    // the light of a block that is left out of the structure (liquids, portals), null when it gives none
    LightDefs.Light outsideLight(Block block, int meta) {
        if (block == lastOutside && meta == lastOutsideMeta) return lastOutsideLight;
        Outside known = outside.get(block);
        if (known == null) outside.put(block, known = new Outside());
        int m = meta & 15;
        LightDefs.Light light = known.light[m];
        if (light == null) {
            int id = Engine.packBlockId(block, meta);
            light = id >= 0 ? lightDefs.forPackId(id) : null;
            if (light == null) {
                int level = 0;
                try {
                    level = block.getLightValue();
                } catch (Throwable t) {
                    // no light
                }
                if (level > 0) light = LightDefs.fromLevel(level, models.glowColor(block, meta));
            }
            known.light[m] = light != null ? light : NO_LIGHT;
            known.id[m] = id;
        }
        lastOutside = block;
        lastOutsideMeta = meta;
        outsideId = known.id[m];
        return lastOutsideLight = known.light[m] == NO_LIGHT ? null : known.light[m];
    }

    // level assumed for a lit block whose level was not kept (look caches written before it was)
    private static final int UNKNOWN_LEVEL = 8;

    // The light a lit block gives at its place: the pack's definition, else the one of its look, else one
    // made from its level there with the colour and size of the look. look is the state of the cell.
    LightDefs.Light instanceLight(StateRegistry.State state, StateRegistry.State look, int level) {
        if (state.packLight || (level <= 0 && state.light != null)) return state.light;
        // a look with glowing faces: its light depends on the level too (GlowArea.level)
        boolean area = look.glowShare > 0f;
        if (!area && look.lookLight != null) return look.lookLight;
        if (level <= 0) level = UNKNOWN_LEVEL;
        level = Math.min(level, 15);
        if (look.levelLights == null) {
            look.levelLights = new LightDefs.Light[16];
            if (look.glow < 0) look.glow = models.glowColor(state.block, state.meta);
        }
        LightDefs.Light light = look.levelLights[level];
        if (light == null) {
            if (area) light = areaLight(look.glowShare, look.glowShareColor, level);
            if (light == null) light = LightDefs.scaled(LightDefs.fromLevel(level, look.glow), look.lightScale);
            look.levelLights[level] = light;
        }
        return light;
    }

    // what is known of a look once it was captured: kept for the looks that come back from the cache
    private static final class LookInfo {

        int glow = -1;
        float scale = 1f;
        LightDefs.Light light;
        float share;
        int shareColor = 0xffffff;
    }

    private final java.util.HashMap<Long, LookInfo> lookInfo = new java.util.HashMap<>();
    private World atWorld;
    private int atX, atY, atZ;
    private LightDefs.Light strongest;
    long emissiveLights, materialLights;

    private static long infoKey(StateRegistry.State state, long look) {
        return state.stable * 31 + look;
    }

    // the light of a full lamp scaled to what an emissive surface shows, null when too little of it is
    private LightDefs.Light emissiveLight(Glow glow) {
        if (!Tuning.emissiveLights || glow.emissiveShare() < Tuning.emissiveShare) return null;
        int color = glow.emissiveColor();
        if (color < 0) return null;
        return LightDefs.scaled(LightDefs.fromLevel(15, color), glow.emission() * sizeFactor(glow.emissiveArea()));
    }

    // The light of a look at a cell that is not lit for the game. With emissive.by.area, none for a block whose
    // own light is listed whatever its place (SectionTracker.copy): one block, one light.
    LightDefs.Light lookLight(StateRegistry.State state, StateRegistry.State look) {
        return byArea() && state.light != null && !state.lightPerInstance ? null : look.lookLight;
    }

    // with emissive.by.area: whether the light of emissive textures follows the glowing share of a face
    private static boolean byArea() {
        return Tuning.emissiveLights && Tuning.emissiveArea;
    }

    // the light of glowing faces (GlowArea.level) for a block of this level at its place, null when they give none
    private static LightDefs.Light areaLight(float share, int color, int level) {
        float at = GlowArea.level(share, Tuning.emissiveAreaLevel, level);
        return at > 0f ? LightDefs.fromLevel(at, color) : null;
    }

    // How much of a full block's light a smaller surface gives (area in block faces, 6 for a cube). The
    // square root keeps thin shapes such as neon tubes visible.
    private static float sizeFactor(float area) {
        return (float) Math.sqrt(Math.max(0.01f, Math.min(1f, area / 6f)));
    }

    // from the capture that was just made of the block at the place of the last resolve()
    private LookInfo analyse(StateRegistry.State state) {
        LookInfo found = new LookInfo();
        Glow glow = models.glow();
        found.glow = glow.color();
        found.scale = sizeFactor(glow.area());
        // a microblock or a shape made of a block the pack has a light for
        strongest = null;
        if (state.tile && atWorld != null) {
            Materials.each(atWorld.getTileEntity(atX, atY, atZ), (block, meta) -> {
                int id = Engine.packBlockId(block, meta);
                LightDefs.Light light = id >= 0 ? lightDefs.forPackId(id) : null;
                if (light != null && (strongest == null || light.luminance() > strongest.luminance())) strongest = light;
            });
        }
        if (strongest != null) {
            found.light = LightDefs.scaled(strongest, found.scale);
            materialLights++;
        } else if (byArea()) {
            // the pack's lights stay as the pack defines them
            if (!state.packLight) {
                GlowArea faces = models.faces();
                found.share = faces.share();
                int color = faces.color();
                found.shareColor = color < 0 ? 0xffffff : color;
                // a block that is not lit for the game; instanceLight() gives the light of a lit one
                found.light = areaLight(found.share, found.shareColor, 0);
                if (found.share > 0f) emissiveLights++;
            }
        } else {
            found.light = emissiveLight(glow);
            if (found.light != null) emissiveLights++;
        }
        return found;
    }

    void buildBase(int base) {
        StateRegistry.State state = states.get(base);
        if (state.modelBuilt) return;
        state.modelBuilt = true;
        long start = System.nanoTime();
        try {
            buildBase(base, state);
        } finally {
            perf.step("model drawn alone", state.block.getClass().getName() + ":" + state.meta, System.nanoTime() - start);
        }
    }

    private void buildBase(int base, StateRegistry.State state) {
        int fallbacksBefore = models.fallbacks;
        int[] model = models.buildAlone(state, state.mode == StateRegistry.PROBE);
        state.aloneBox = models.fallbacks != fallbacksBefore;
        info(base);
        if (models.fallbacks == fallbacksBefore && !state.packLight && !state.lightPerInstance) {
            // the light of a block the pack does not define: its colour, or whether it gives any, shows in what it draws
            Glow glow = models.glow();
            LightDefs.Light better = null;
            if (byArea()) {
                GlowArea faces = models.faces();
                int color = faces.color();
                better = areaLight(faces.share(), color < 0 ? 0xffffff : color, state.lightLevel);
                if (better != null) emissiveLights++;
                else if (state.lightLevel > 0 && glow.color() >= 0) better = LightDefs.fromLevel(state.lightLevel, glow.color());
            } else if (state.lightLevel > 0) {
                if (glow.color() >= 0) better = LightDefs.fromLevel(state.lightLevel, glow.color());
            } else {
                better = emissiveLight(glow);
                if (better != null) emissiveLights++;
            }
            if (better != null && !better.same(state.light)) {
                state.light = better;
                state.emission = better.emission(lampsGlow);
                tracker.relight(base);
            }
        }
        // a block that draws nothing alone may still draw in the world
        byte mode = models.fallbacks != fallbacksBefore ? Classifier.afterAloneFailed(state.mode) : state.mode;
        if (mode != state.mode) {
            states.setMode(state, mode);
            tracker.reclassified(base);
        } else {
            tracker.verified(base);
        }
        info(base);
        compiler.model(base, state.recordId, state.emission, model);
    }

    // the state for the block at this place; base when nothing better can be had
    int resolve(World world, int base, int x, int y, int z) {
        StateRegistry.State state = states.get(base);
        long start = System.nanoTime();
        createdLook = false;
        degraded = false;
        approximated = false;
        lookKey = LookCache.BASE;
        atWorld = world;
        atX = x;
        atY = y;
        atZ = z;
        try {
            if (!state.infoReady) info(base);
            int level = state.lightPerInstance ? lightLevel(world, state, x, y, z) : 0;
            lit = level > 0;
            litLevel = level;
            // a machine that is lit and one that is not are two looks even when they draw the same
            lookId = BORROW_LIGHT_IDS && state.lightPerInstance ? recordId(state, level) : state.recordId;
            switch (state.mode) {
                case StateRegistry.PROBE:
                    return probe(world, state, base, x, y, z);
                case StateRegistry.TILE:
                    return tile(world, state, base, x, y, z);
                case StateRegistry.CONTEXT:
                    if (models.captureInWorld(world, state.block, x, y, z, true, !state.tile) == 0) return base;
                    return look(base);
                case StateRegistry.BOX:
                    return box(world, state, base, x, y, z);
                default:
                    return base;
            }
        } catch (Throwable t) {
            failures++;
            if (loggedFailures < 30) {
                loggedFailures++;
                Boot.LOG.info("Capture of {}:{} at {},{},{} failed: {}", ModelBuilder.name(state.block), state.meta, x, y, z, t.toString());
            }
            lookKey = LookCache.NONE;
            return base;
        } finally {
            // refused before anything was drawn: the look has no name
            if (degraded && lookKey == LookCache.BASE) lookKey = LookCache.NONE;
            long spent = System.nanoTime() - start;
            perf.captures++;
            perf.captureNanos += spent;
            perf.step(STEP[state.mode], state.block.getClass().getName() + ":" + state.meta, spent);
        }
    }

    // the state for a look the cache knows, without capturing anything; 0 when its model is not kept
    int restore(World world, int base, long look, int x, int y, int z) {
        StateRegistry.State state = states.get(base);
        createdLook = false;
        degraded = false;
        approximated = false;
        if (look == LookCache.BASE) return base;
        if (look == LookCache.EMPTY) return EMPTY;
        if (!state.infoReady) info(base);
        lookId = BORROW_LIGHT_IDS && state.lightPerInstance ? recordId(state, lightLevel(world, state, x, y, z)) : state.recordId;
        long fingerprint = look * 31 + lookId;
        int known = known(base, fingerprint);
        if (known != 0) return known;
        // no room for another look: the block keeps the model of its kind, and nothing needs capturing for that
        if (!mayCreate(base)) return refused(base, look, null);
        if (!cache.hasLook(state.stable, look)) return 0;
        // what a look says about light is only known once it was captured: the first block that has it is
        if (state.mode != StateRegistry.BOX && !lookInfo.containsKey(infoKey(state, look))) return 0;
        int[] model = cache.look(state.stable, look);
        if (model == null) return 0;
        restored++;
        return create(base, look, fingerprint, model, false);
    }

    // tile entity blocks: neighbours hidden so that every face is drawn and equal machines share a model;
    // the first ones are also drawn with their neighbours, to find blocks that connect when drawn
    private int tile(World world, StateRegistry.State state, int base, int x, int y, int z) {
        Block block = state.block;
        if (models.captureInWorld(world, block, x, y, z, false, false) == 0) {
            if (models.captureInWorld(world, block, x, y, z, true, false) == 0) return box(world, state, base, x, y, z);
            // only draws with its neighbours around
            states.setMode(state, StateRegistry.CONTEXT);
            return look(base);
        }
        if (Classifier.tileNeedsProbe(state.probes) && hasNeighbour(world, x, y, z, null)) {
            long[] hidden = models.sortedQuads();
            boolean agrees = models.captureInWorld(world, block, x, y, z, true, false) == 0
                || Fingerprint.subset(models.sortedQuads(), hidden);
            byte mode = Classifier.afterTileProbe(state.probes, agrees);
            if (mode != state.mode) {
                states.setMode(state, mode);
                return look(base);
            }
            models.captureInWorld(world, block, x, y, z, false, false);
        }
        return look(base);
    }

    // custom renderers without tile entity: compared with the model drawn alone until enough agree
    private int probe(World world, StateRegistry.State state, int base, int x, int y, int z) {
        if (!hasNeighbour(world, x, y, z, null)) return base;
        buildBase(base);
        if (state.mode != StateRegistry.PROBE) return resolve(world, base, x, y, z);
        boolean agrees = models.captureInWorld(world, state.block, x, y, z, true, true) == 0 || state.aloneQuads == null
            || Fingerprint.subset(models.sortedQuads(), state.aloneQuads);
        byte mode = Classifier.afterProbe(state.probes, agrees, hasNeighbour(world, x, y, z, state.block));
        if (mode != state.mode) {
            states.setMode(state, mode);
            state.aloneQuads = null;
        }
        return mode == StateRegistry.CONTEXT ? look(base) : base;
    }

    private int box(World world, StateRegistry.State state, int base, int x, int y, int z) {
        // rendering off screen costs too much to do it for a result that cannot get a palette entry
        if (variants.full() && !(previous > 0 && previous != base)) {
            variants.mayCreate(base, false, false);
            degraded = true;
            return degradedState(base);
        }
        // what a tile entity renderer draws, rendered off screen; a box when that is not possible
        int[] drawn = tesr.capture(world.getTileEntity(x, y, z), 0, 0, 0);
        if (drawn == TesrCapture.EMPTY) {
            // the model may be drawn by the same block next to it and reach in here (double chests)
            for (int face = 0; face < 6 && drawn == TesrCapture.EMPTY; face++) {
                int dx = SkyLight.DX[face], dy = SkyLight.DY[face], dz = SkyLight.DZ[face];
                if (world.getBlock(x + dx, y + dy, z + dz) != state.block) continue;
                int[] part = tesr.capture(world.getTileEntity(x + dx, y + dy, z + dz), dx, dy, dz);
                if (part == null) break;
                drawn = part;
            }
            if (drawn == TesrCapture.EMPTY) {
                if (tesr.proven()) {
                    lookKey = LookCache.EMPTY;
                    return EMPTY;
                }
                drawn = null;
            }
        }
        if (drawn != null) {
            lookKey = LookCache.key(ViewVoxels.hash(drawn));
            long drawnFingerprint = lookKey * 31 + lookId;
            int known = known(base, drawnFingerprint);
            if (known != 0) return known;
            return mayCreate(base) ? create(base, lookKey, drawnFingerprint, drawn, false) : refused(base, lookKey, drawn);
        }
        lookKey = LookCache.key(models.boxInWorld(world, state.block, state.meta, x, y, z));
        long fingerprint = lookKey * 31 + lookId;
        int known = known(base, fingerprint);
        if (known != 0) return known;
        if (!mayCreate(base)) return refused(base, lookKey, models.boxModel());
        boxes++;
        return create(base, lookKey, fingerprint, models.boxModel(), false);
    }

    // the state of the last capture
    private int look(int base) {
        long look = LookCache.key(models.fingerprint());
        long fingerprint = look * 31 + lookId;
        int known = known(base, fingerprint);
        if (known != 0) {
            lookKey = look;
            return known;
        }
        if (!mayCreate(base)) {
            // refused for want of room: its name is kept, the same look may get an entry later
            lookKey = look;
            return refused(base, look, CAPTURED);
        }
        int[] model = models.voxels();
        if (model == null) return base;
        lookKey = look;
        return create(base, look, fingerprint, model, true);
    }

    private int lookId;
    // whether the last resolve() made a look that did not exist
    boolean createdLook;

    // the blocks that made the most looks: name:meta made/live
    String topLooks(int count) {
        StringBuilder out = new StringBuilder();
        for (int base : variants.top(count)) {
            StateRegistry.State state = states.get(base);
            if (out.length() > 0) out.append(", ");
            out.append(ModelBuilder.name(state.block)).append(':').append(state.meta).append(' ').append(variants.created(base))
                .append('/').append(variants.live(base));
        }
        return out.length() == 0 ? "none" : out.toString();
    }

    // whether this block may get a look of its own now. A block that already had one trades it in.
    private boolean mayCreate(int base) {
        if (demoted) {
            variants.refuse();
            degraded = true;
            return false;
        }
        boolean allowed = variants.mayCreate(base, near, previous > 0 && previous != base);
        if (!allowed) degraded = true;
        return allowed;
    }

    // What a block without a look of its own is shown as. Its base model is right when the block draws
    // alone; a block only its tile entity draws has a plain box there, which is a full cube for most of
    // them: for kinds whose looks are mostly thin (cables, covers, pipes) nothing is less wrong.
    int degradedState(int base) {
        StateRegistry.State state = states.get(base);
        if (!state.modelBuilt) buildBase(base);
        if (state.aloneBox && variants.mostlyThin(base)) {
            degradedEmpty++;
            return EMPTY;
        }
        return base;
    }

    // model argument of refused(): the voxels of the last capture
    private static final int[] CAPTURED = new int[0];

    // A block refused a look of its own: with palette.approx, the nearest look of the palette (rough shape and
    // colour) when one is close enough, else what degradedState gives. Blocks of a kind that gives light keep
    // the model of their kind (a stand-in would show its light or none). model: the voxels of the refused
    // look, CAPTURED for the last capture, null to read them from the cache when needed.
    private int refused(int base, long look, int[] model) {
        StateRegistry.State state = states.get(base);
        if (!Tuning.paletteApprox || look == LookCache.NONE || look == LookCache.BASE || look == LookCache.EMPTY || state.light != null) {
            return degradedState(base);
        }
        long key = look * 0x9E3779B97F4A7C15L ^ state.stable;
        Long known = standIns.get(key);
        int stand = known != null ? (int) (long) known : 0;
        // a stand-in that left the palette, or none found while the palette held far fewer looks: looked for again
        boolean stale = known != null && (stand > 0 ? states.get(stand).retired || !index.has(stand) : (known >>> 32) + 256 < index.size());
        if (known == null || stale) {
            int[] voxels = model == CAPTURED ? models.voxels() : model != null ? model : cache.look(state.stable, look);
            stand = voxels == null ? 0 : index.nearest(LookIndex.shape(voxels), LookIndex.colour(voxels), base, state.recordId, glowing);
            if (stand == 0) standInMisses++;
            standIns.put(key, (long) stand & 0xffffffffL | (long) index.size() << 32);
        }
        if (stand <= 0) return degradedState(base);
        approximated = true;
        approximations++;
        return stand;
    }

    private int known(int base, long fingerprint) {
        int id = variants.find(base, fingerprint);
        if (id != 0 && states.get(id).retired) {
            variants.retire(id);
            index.remove(id);
            return 0;
        }
        return id;
    }

    // captured: the quads of the look are the ones of the last capture
    private int create(int base, long look, long fingerprint, int[] model, boolean captured) {
        StateRegistry.State info = info(base);
        variants.noteShape(base, Voxelizer.outerShare(model) < THIN);
        cache.putLook(info.stable, look, model);
        int id = states.newVariant(base);
        Long key = infoKey(info, look);
        LookInfo found = lookInfo.get(key);
        if (found == null) lookInfo.put(key, found = captured ? analyse(info) : new LookInfo());
        StateRegistry.State variant = states.get(id);
        variant.glow = found.glow;
        variant.lightScale = found.scale;
        variant.lookLight = found.light;
        variant.glowShare = found.share;
        variant.glowShareColor = found.shareColor;
        createdLook = true;
        variants.add(base, fingerprint, id);
        // a look with no light of its own may stand for refused ones
        if (Tuning.paletteApprox && found.light == null && info.light == null) {
            index.add(id, base, LookIndex.shape(model), LookIndex.colour(model), lookId);
        }
        compiler.variant(id, base, lookId, found.light != null ? found.light.emission(lampsGlow) : info.emission, model);
        return id;
    }

    void retired(int[] ids) {
        for (int id : ids) {
            variants.retire(id);
            states.retire(id);
            index.remove(id);
        }
    }

    // any block on one of the six faces, or that very block when one is given
    private static boolean hasNeighbour(World world, int x, int y, int z, Block same) {
        return is(world.getBlock(x - 1, y, z), same) || is(world.getBlock(x + 1, y, z), same)
            || is(world.getBlock(x, y - 1, z), same)
            || is(world.getBlock(x, y + 1, z), same)
            || is(world.getBlock(x, y, z - 1), same)
            || is(world.getBlock(x, y, z + 1), same);
    }

    private static boolean is(Block block, Block same) {
        return same == null ? block != Blocks.air : block == same;
    }
}
