package obs07.photonics.runtime;

import java.util.Collections;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;

import org.joml.Matrix4d;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3d;
import org.joml.Vector3f;

import com.google.common.collect.ImmutableSet;
import com.gtnewhorizons.angelica.glsm.backend.BackendManager;
import com.gtnewhorizons.angelica.rendering.RenderingState;

import net.coderbot.iris.Iris;
import net.coderbot.iris.postprocess.ProgramBuildContext;

import net.coderbot.iris.block_rendering.BlockMaterialMapping;
import net.coderbot.iris.block_rendering.BlockRenderingSettings;
import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureMap;
import net.minecraft.entity.Entity;
import net.minecraft.world.World;
import obs07.photonics.core.Boot;
import obs07.photonics.hooks.RenderHooks;
import obs07.photonics.hooks.ShaderHooks;
import obs07.photonics.rt.Layout;
import obs07.photonics.rt.LookCache;
import obs07.photonics.rt.Pace;
import obs07.photonics.shader.Directives;
import obs07.photonics.shader.LightDefs;
import obs07.photonics.shader.Tuning;

// Per frame driver, render thread only: copies sections, captures models, uploads batches, binds buffers.
public final class Engine {

    public static final Engine INSTANCE = new Engine();

    // time allowed per frame on the render thread: a tenth of a frame for sections, within these bounds;
    // more while the structure fills (see sectionBudget)
    private static final long MIN_SECTION_BUDGET = 1_500_000L, MAX_SECTION_BUDGET = 5_000_000L;
    private static final long FIXED_SECTION_BUDGET = Math.round(Double.parseDouble(System.getProperty("photonics.budgetMs", "0")) * 1e6);
    private static final long MODEL_BUDGET = 1_500_000L;
    private static final boolean NARROW_PALETTE = Boolean.getBoolean("photonics.narrowPalette");
    // lights kept for the lighting pass, instead of the number the pack asks for
    private static final int MAX_LIGHTS = Integer.getInteger("photonics.maxLights", 0);
    private static final int MAX_BACKLOG = 96;
    // -Dphotonics.timeAlways=true: the parts of a frame are also timed for a pack that does not use the mod
    private static final boolean TIME_ALWAYS = Boolean.getBoolean("photonics.timeAlways");
    // -Dphotonics.logSeconds: time between two reports in the log
    private static final long LOG_MILLIS = Math.max(1, Integer.getInteger("photonics.logSeconds", 15)) * 1000L;

    private final int maxSections = Math.max(256, Math.min(16384, Integer.getInteger("photonics.maxSections", 16384)));
    private final Map<Object, Directives> pipelines = Collections.synchronizedMap(new WeakHashMap<Object, Directives>());
    private final Perf perf = new Perf();
    private final LookCache cache = new LookCache(1_500_000, 64L << 20);
    private final CacheStore store = new CacheStore(cache);
    private final SectionTracker tracker = new SectionTracker(cache);
    private final StateRegistry states = new StateRegistry();
    private final ModelBuilder models = new ModelBuilder(perf);
    private final Resolver resolver = new Resolver(states, models, tracker, perf, cache);
    private int paletteSlots = Layout.PALETTE_SLOTS;
    private long lastFrame, frameNanos = 25_000_000L, modNanos;
    private final GpuStore gpu = new GpuStore();
    private final LightStore lamps = new LightStore(tracker.lights);
    private boolean lampsActive;
    // a batch for another window origin, waiting for the light grid of that origin
    private Compiler.Batch held;
    private Compiler compiler;
    private Object active;
    private LightDefs lightDefs = LightDefs.EMPTY;
    private int[] lightLevelIds;
    private boolean failed;
    private boolean nothingLeftLogged;

    // values of the structure currently on the GPU
    private volatile double offsetX, offsetY, offsetZ;
    private final float[] minVoxel = new float[3];
    private final float[] maxVoxel = new float[3];
    private int sections, palette, sectionSlots;
    private long paletteOverflows, paletteFallbacks, droppedSections, batches, compileNanos;
    private long lastLog, lastRoll, loggedBlockUpdates, loggedLightUpdates, loggedCopies;
    private double blockUpdateRate, lightUpdateRate, copyRate;
    private boolean warnedOverflow, warnedDropped, warnedSoft;

    private Engine() {}

    public void pipelineCreated(Object pipeline, Directives directives) {
        if (directives != null) pipelines.put(pipeline, directives);
    }

    // lamp light kept by place in the world, when the settings ask for it
    final BakeStore bake = new BakeStore();

    // lamp shadows traced by the graphics card, when the settings ask for it and it can
    public final Rays rays = new Rays(
        () -> RayLoader.load(new java.io.File(new java.io.File(Minecraft.getMinecraft().mcDataDir, "photonics"), "lib").toPath(), Rays.class.getClassLoader()),
        Boot.LOG::info,
        Boot.LOG::error);
    private boolean raysFailed, cardNotice;

    {
        rays.onFailure(() -> raysFailed = true);
    }

    // the passes are built again without the graphics card tracing; nothing else is given up
    private void rebuildWithoutRays() {
        raysFailed = false;
        if (reloadWanted) return;
        for (Passes pass : giPasses.values()) {
            try {
                pass.destroy();
            } catch (Throwable ignored) {
                // nothing more to release
            }
        }
        giPasses.clear();
        giRunning = false;
        reloadWanted = true;
    }

    // the mask of the trace for the lamp pass, 0 when there is none
    public int rayMask() {
        Passes passes = passes();
        return passes != null ? passes.mask() : 0;
    }

    // lighting passes of each pipeline that has them
    private final Map<Object, Passes> giPasses = new WeakHashMap<>();
    private boolean giRunning, reloadWanted, giHooked;
    private int framesWithoutGi;
    private final Matrix4d viewProjection = new Matrix4d(), modelView = new Matrix4d();
    private final Matrix4f mvp = new Matrix4f(), previousMvp = new Matrix4f(), directions = new Matrix4f();
    private final Vector3d previousCamera = new Vector3d();
    private boolean havePrevious;

    // called while the pipeline is being built, before the pack's deferred programs
    public void buildGi(Object pipeline, ProgramBuildContext context, ImmutableSet<Integer> flipped, Directives directives,
        int dimension) {
        Passes old = giPasses.remove(pipeline);
        if (old != null) old.destroy();
        if (directives.restirActive) {
            // checked before anything is built: the pack is then loaded again with the basic mode
            String memory = RestirPasses.memoryProblem(context.renderTargets().getCurrentWidth(), context.renderTargets().getCurrentHeight());
            if (memory != null) {
                passesFailed(true, memory, null);
                return;
            }
        }
        Passes passes = directives.restirActive ? RestirPasses.build(directives, context, flipped, dimension)
            : LightPasses.build(directives, context, flipped, dimension);
        giPasses.put(pipeline, passes);
        Boot.LOG.info(
            "Photonics passes built for dimension {}: indirect light {}, lamp light {}",
            dimension,
            passes.gi() ? directives.combinedGi() ? "on, combined into the lamp light" : "on" : "off",
            !passes.lamps() ? "off" : passes.restir() ? "traced (RESTIR, denoiser drawn " + ((RestirPasses) passes).denoiserDraws + " times)"
                : passes.rt() ? "traced, its shadows by the graphics card" : "traced");
    }

    // called every frame where the pack's deferred programs are about to run
    public void runGi(Object pipeline) {
        giHooked = true;
        if (failed || pipeline != active) return;
        Passes pass = giPasses.get(pipeline);
        if (pass == null) return;
        try {
            if (pass.prepare()) {
                gpu.resizeImages(pass.width(), pass.height());
                giRunning = false;
            }
            pass.render();
            previousMvp.set(modelviewProjection());
            previousCamera.set(RenderingState.INSTANCE.getCameraPosition());
            havePrevious = true;
            if (!giRunning) {
                giRunning = true;
                if (pass.gi()) Boot.LOG.info("Photonics indirect light running at {}x{}", pass.width(), pass.height());
                if (pass.lamps()) Boot.LOG.info("Photonics lamp light running at {}x{}{}", pass.width(), pass.height(), pass.restir() ? " (RESTIR)" : "");
            }
        } catch (Throwable t) {
            // with the graphics card tracing, that is what goes first: the lighting pass traces again
            if (t instanceof Rays.Failed) return;
            if (pass.rt() && rays.active()) rays.fail("the passes around its trace could not be drawn", t);
            else passesFailed(pass.lamps(), "its passes could not be drawn", t);
        }
    }

    // What failed is given up for the session and the pack reloaded without it, so that nothing of the
    // pack waits for light that will not come. With RESTIR it is RESTIR that goes first: the pack then gets
    // the basic mode. With lamps traced by the basic mode it is lamp light that goes: the pack then gets
    // indirect light with glowing lamps, and loses that too if it fails again.
    public void passesFailed(boolean withLamps, String what, Throwable t) {
        // one thing is given up per reload: what else fails before it is judged again afterwards
        if (reloadWanted) return;
        String message;
        if (withLamps && !ShaderHooks.restirBlocked() && RenderHooks.restirWanted()) {
            ShaderHooks.blockRestir(what);
            message = "Photonics RESTIR is switched off (" + what + "): reloading the pack with the basic lighting mode";
        } else if (withLamps && !ShaderHooks.lampsBlocked()) {
            ShaderHooks.blockLamps(what);
            message = "Photonics lamp light is switched off (" + what + "): reloading the pack without it";
        } else if (ShaderHooks.giBlocked()) {
            // nothing is left to give up: reloading again would only loop
            if (!nothingLeftLogged) Boot.LOG.error("Photonics passes still fail with everything switched off ({}), the pack is left as it is", what);
            nothingLeftLogged = true;
            return;
        } else {
            ShaderHooks.blockGi(what);
            message = "Photonics indirect light is switched off (" + what + "): reloading the pack with reflections only";
        }
        if (t != null) Boot.LOG.error(message, t);
        else Boot.LOG.error(message);
        lampsActive = false;
        for (Passes pass : giPasses.values()) {
            try {
                pass.destroy();
            } catch (Throwable ignored) {
                // nothing more to release
            }
        }
        giPasses.clear();
        giRunning = false;
        reloadWanted = true;
    }

    // client tick: a safe place to reload the pack
    public void clientTick() {
        if (!reloadWanted) return;
        reloadWanted = false;
        try {
            Iris.reload();
        } catch (Throwable t) {
            Boot.LOG.error("The pack could not be reloaded; reload it by hand to get rid of the lighting that failed", t);
        }
    }

    // gbufferProjection * gbufferModelView, as the pack gets them
    private Matrix4d viewProjection() {
        modelView.set(RenderingState.INSTANCE.getModelViewMatrix());
        Entity view = Minecraft.getMinecraft().renderViewEntity;
        if (view != null) modelView.translate(0.0, view.getEyeHeight(), 0.0);
        return viewProjection.set(RenderingState.INSTANCE.getProjectionMatrix()).mul(modelView);
    }

    // world space to clip space
    public Matrix4fc modelviewProjection() {
        Vector3d camera = RenderingState.INSTANCE.getCameraPosition();
        return mvp.set(viewProjection().translate(-camera.x, -camera.y, -camera.z));
    }

    public Matrix4fc previousModelviewProjection() {
        return havePrevious ? previousMvp : modelviewProjection();
    }

    public Vector3d previousWorldCameraPosition() {
        return havePrevious ? previousCamera : RenderingState.INSTANCE.getCameraPosition();
    }

    // clip space to view direction
    public Matrix4fc directionMatrix() {
        return directions.set(viewProjection().invert());
    }

    // a target of the lighting pass, for the samplers of the pack; 0 when the pass is not there
    public int radiosity(int index, boolean previous) {
        Passes pass = active != null ? giPasses.get(active) : null;
        return pass != null ? pass.texture(index, previous) : 0;
    }

    // the parts of a frame on the graphics card
    final FrameTimer frames = new FrameTimer();
    private static final org.joml.Vector2i NONE = new org.joml.Vector2i();

    public void mark(String part) {
        if ((active != null || TIME_ALWAYS) && !failed) frames.mark(part);
    }

    private Passes passes() {
        return active != null ? giPasses.get(active) : null;
    }

    // the iteration of the RESTIR denoiser being drawn
    public int atrousIteration() {
        Passes pass = passes();
        return pass instanceof RestirPasses ? ((RestirPasses) pass).iteration() : 0;
    }

    // which of its screen pixels a pixel of the lighting pass stands for, this frame and the one before
    public org.joml.Vector2ic passOffset() {
        Passes pass = passes();
        return pass != null ? pass.offset() : NONE;
    }

    public org.joml.Vector2ic passPreviousOffset() {
        Passes pass = passes();
        return pass != null ? pass.previousOffset() : NONE;
    }

    public org.joml.Vector2ic screenSize() {
        Passes pass = passes();
        return pass != null ? pass.fullSize() : NONE;
    }

    // a target of the lighting pass as written this frame, for the pass that spreads it over the screen
    public int passTarget(int index) {
        Passes pass = passes();
        return pass != null ? pass.passTarget(index) : 0;
    }

    // the second F3 line: where the frame goes
    public String frameLine() {
        return "Photonics frame: " + frames.report() + "; mod on the processor: " + perf.stagesLine();
    }

    // lights the lighting pass may read this frame
    public int lightCount() {
        return lampsActive ? lamps.count() : 0;
    }

    public void pipelineDestroyed(Object pipeline) {
        Passes pass = giPasses.remove(pipeline);
        if (pass != null) {
            pass.destroy();
            giRunning = false;
        }
        pipelines.remove(pipeline);
        if (pipeline == active) deactivate();
    }

    public void sectionAdded(int x, int y, int z) {
        tracker.added(x, y, z);
    }

    public void sectionChanged(int x, int y, int z) {
        tracker.changed(x, y, z);
    }

    // blocks changed in this area: models captured there are captured again
    public void blocksChanged(int x1, int y1, int z1, int x2, int y2, int z2) {
        tracker.blocksChanged(x1, y1, z1, x2, y2, z2);
    }

    public void lightChanged() {
        if (active != null) tracker.lightChanged();
    }

    public void sectionRemoved(int x, int y, int z) {
        tracker.removed(x, y, z, active != null ? compiler : null);
    }

    // The renderer drops its sections, to make them again or because the world goes away. What the
    // structure holds stays: the sections that come back are taken up where they were.
    public void sectionsCleared() {
        Minecraft mc = Minecraft.getMinecraft();
        int held = tracker.suspend();
        long now = System.currentTimeMillis();
        // leaves look different with fancy graphics: the models are made again
        boolean rebuild = active != null && fancyGraphics != mc.gameSettings.fancyGraphics;
        if (held > 0 || active != null) {
            Boot.LOG.info(
                "The renderer dropped its sections (time {}): {} sections, {}; window {}x{}, {}, render distance {}, {} s after the time before; asked by {}",
                ++reloads,
                held,
                active == null ? "nothing to keep" : rebuild ? "structure made again (graphics setting changed)" : "structure kept",
                mc.displayWidth,
                mc.displayHeight,
                focus(),
                mc.gameSettings.renderDistanceChunks,
                lastReload == 0 ? "-" : String.valueOf((now - lastReload) / 1000),
                caller());
        }
        lastReload = now;
        reloadReport = active != null && held > 0;
        if (rebuild) restart(true);
    }

    private int reloads;
    private long lastReload;
    private boolean reloadReport, fancyGraphics;

    private static String focus() {
        try {
            return org.lwjgl.opengl.Display.isActive() ? "focused" : "not focused";
        } catch (Throwable t) {
            return "focus unknown";
        }
    }

    // who asked the renderer to drop its sections: the frames below the renderer's own
    private static String caller() {
        StackTraceElement[] stack = new Throwable().getStackTrace();
        StringBuilder out = new StringBuilder();
        int shown = 0;
        for (int i = 2; i < stack.length && shown < 12; i++) {
            String type = stack[i].getClassName();
            if (type.startsWith("obs07.") || type.endsWith("SectionManager")) continue;
            if (shown++ > 0) out.append(" < ");
            out.append(type.substring(type.lastIndexOf('.') + 1)).append('.').append(stack[i].getMethodName()).append(':')
                .append(stack[i].getLineNumber());
        }
        return out.toString();
    }

    // the block atlas was stitched: models are stale unless it came out the same
    public void resourcesReloaded(TextureMap map) {
        long signature = CacheStore.describe(map);
        boolean same = signature != 0 && signature == CacheStore.atlasSignature;
        CacheStore.atlasSignature = signature;
        if (!same) {
            tracker.requeue(false);
            cache.clear();
            states.forget();
        }
        if (active != null) restart(same);
    }

    // the client world is going away
    public void worldUnloaded() {
        bake.close();
        store.close(tracker);
        if (active != null) restart(true);
    }

    // keepLooks: the looks captured so far still hold and come back from the cache
    private boolean clearCache;

    // fill report once nothing new waited for FILL_QUIET, again when late sections waited over FILL_WAVE
    private static final long FILL_QUIET = 5_000_000_000L, FILL_WAVE = 5_000_000_000L;
    private long waitNanos, longestWait;
    private long fillStart, fillScan, fillTurn, fillCopy, fillCopies, fillWait, fillGc, fillLights;
    private long fillSeen, fillBusy, fillLastBusy, fillWave;
    private boolean fillReported = true, fillFirst;

    private static long gcMillis() {
        long sum = 0;
        for (java.lang.management.GarbageCollectorMXBean gc : java.lang.management.ManagementFactory.getGarbageCollectorMXBeans()) {
            sum += Math.max(0, gc.getCollectionTime());
        }
        return sum;
    }

    private void fillStarts() {
        fillStart = System.nanoTime();
        fillScan = tracker.scanNanos;
        fillTurn = tracker.turnNanos;
        fillCopy = tracker.copyNanos;
        fillCopies = tracker.timedCopies;
        fillWait = waitNanos;
        longestWait = 0;
        fillGc = gcMillis();
        fillLights = lamps.busyNanos;
        fillSeen = fillLastBusy = fillStart;
        fillBusy = fillWave = 0;
        fillReported = false;
        fillFirst = true;
    }

    private void fillReport(long now) {
        long step = Math.min(now - fillSeen, 100_000_000L);
        fillSeen = now;
        if (tracker.loading() || compiler.backlog() > 0) {
            if (fillReported) {
                fillReported = false;
                fillWave = fillBusy;
            }
            fillBusy += step;
            fillLastBusy = now;
            return;
        }
        if (fillReported || sections == 0 || now - fillLastBusy < FILL_QUIET) return;
        fillReported = true;
        if (!fillFirst && fillBusy - fillWave < FILL_WAVE) return;
        fillFirst = false;
        long copies = tracker.timedCopies - fillCopies;
        Boot.LOG.info(String.format(Locale.ROOT,
            "Photonics fill: %d sections in %.1f s (sections waited for %.1f s of them); captures %d (%.0f us each, %.1f s); "
                + "copies %d (%.0f us each without their captures); on the render thread: "
                + "queue scans %.0f ms, palette turns %.0f ms, waits for the tracker %.1f ms (longest %.1f ms); garbage collection %d ms; "
                + "light thread busy %.1f s; steps: %s",
            sections, (fillLastBusy - fillStart) / 1e9, fillBusy / 1e9, perf.captures, perf.captureMicros(), perf.captureNanos / 1e9, copies,
            copies == 0 ? 0 : (tracker.copyNanos - fillCopy) / 1e3 / copies,
            (tracker.scanNanos - fillScan) / 1e6, (tracker.turnNanos - fillTurn) / 1e6, (waitNanos - fillWait) / 1e6, longestWait / 1e6,
            gcMillis() - fillGc, (lamps.busyNanos - fillLights) / 1e9, perf.kinds()));
    }

    private void restart(boolean keepLooks) {
        Vector3d eye = RenderingState.INSTANCE.getCameraPosition();
        rays.clear((int) Math.floor(eye.x) & ~15, 0, (int) Math.floor(eye.z) & ~15);
        bake.restart();
        clearCache = true;
        fancyGraphics = Minecraft.getMinecraft().gameSettings.fancyGraphics;
        held = null;
        lamps.restart();
        compiler.reset();
        tracker.requeue(keepLooks);
        states.clear();
        models.reset();
        resolver.start(compiler, lightDefs, lightLevelIds, paletteSlots);
        perf.reset();
        fillStarts();
        for (int i = 0; i < 3; i++) minVoxel[i] = maxVoxel[i] = 0f;
        sections = palette = 0;
        paletteFallbacks = paletteOverflows = droppedSections = 0;
        warnedSoft = false;
    }

    private void activate(Object pipeline, Directives directives) {
        if (compiler == null) compiler = new Compiler(maxSections);
        compiler.rays = rays;
        compiler.bake = bake;
        boolean wide = directives.widePalette() && !NARROW_PALETTE;
        int slots = wide ? Layout.PALETTE_SLOTS_WIDE : Layout.PALETTE_SLOTS;
        if (gpu.created() && gpu.paletteSlots() != slots) gpu.destroy();
        if (!gpu.created() && !gpu.create(maxSections, slots)) {
            gpu.destroy();
            if (!wide || !gpu.create(maxSections, slots = Layout.PALETTE_SLOTS)) {
                failed = true;
                return;
            }
            Boot.LOG.warn("No memory for the wide palette on the graphics card: 4095 entries");
        }
        paletteSlots = slots;
        compiler.paletteSlots(slots);
        Boot.LOG.info(
            "Palette of {} entries, {} MiB on the graphics card: {}",
            slots - 1,
            Layout.cbBytes(maxSections, slots) >> 20,
            slots == Layout.PALETTE_SLOTS_WIDE
                ? directives.structureReaders.get() == 0 ? "no program of the pack reads the structure, 13 bits"
                    : directives.masksWidened.get() + " palette masks of the pack widened to 13 bits"
                : NARROW_PALETTE ? "kept at 12 bits by -Dphotonics.narrowPalette"
                    : directives.masksUnknown.get() > 0
                        ? directives.masksUnknown.get() + " 12 bit masks of the pack are not known, nothing is assumed about them"
                        : directives.masksWidened.get() == 0 ? "the palette masks of the pack were not found" : "12 bits");
        active = pipeline;
        Boot.LOG.info("Photonics settings, {}", Tuning.load(Minecraft.getMinecraft().mcDataDir));
        lightDefs = LightDefs.parse(directives.lightsJson, Tuning.extraLights(Minecraft.getMinecraft().mcDataDir));
        lightLevelIds = directives.lightLevelIds;
        resolver.lampsGlow = !directives.giActive ? 0f : directives.lampsGlow ? 1f : directives.lampsTraced ? Tuning.lampBounce : 0f;
        if (directives.giActive && directives.lampsGlow) Boot.LOG.info("Lamps glow through indirect light: they are not traced");
        if (lightDefs.problem() != null) Boot.LOG.warn("ph_lights.json of the pack cannot be read: {}", lightDefs.problem());
        if (lightDefs.extraProblem() != null) Boot.LOG.warn("photonics/lights.json cannot be read: {}", lightDefs.extraProblem());
        // the pack was compiled for these passes: without them its ambient or lamp light would stay dark
        lampsActive = false;
        if (directives.passesActive() && !giPasses.containsKey(pipeline)) {
            passesFailed(directives.lampsTraced, "its passes were not built with the pipeline", null);
        } else if (directives.lampsTraced) {
            if (!RenderHooks.samplersHooked()) {
                passesFailed(true, "the targets of its pass could not be given to the programs", null);
            } else if (directives.restirActive
                // RESTIR draws its lamps from the whole list and reads no grid: a grid of one place a node
                ? !lamps.create(MAX_LIGHTS > 0 ? MAX_LIGHTS : Tuning.restirLamps > 0 ? Tuning.restirLamps : directives.maxLights, 1, true)
                : !lamps.create(MAX_LIGHTS > 0 ? MAX_LIGHTS : Tuning.maxLamps > 0 ? Tuning.maxLamps : directives.maxLights,
                    directives.maxSamples)) {
                passesFailed(true, "its buffers could not be allocated", null);
            } else {
                lampsActive = true;
                // the pass was built for the table: without it there is no lamp light to show
                if (!directives.restirActive && Tuning.bake() && !bake.create(Tuning.bakeMib)) {
                    passesFailed(true, "the lamp light table could not be allocated", null);
                }
            }
        }
        restart(true);
        // first uses are slow (capture set up, atlas read back, a shader for the off screen renderer):
        // paid here, while the pack is loading anyway, not in the first frames of the world
        long warm = System.nanoTime();
        models.warmUp();
        resolver.tesr.warmUp();
        Boot.LOG.info("Capture warm up took {} ms", (System.nanoTime() - warm) / 1_000_000L);
        Boot.LOG.info(
            "Photonics structure started for the current shader pipeline, {} light definitions: {} from the pack, the others added or replaced by photonics/lights.json ({} entries not understood); materials: {}",
            lightDefs.size(),
            lightDefs.fromPack(),
            lightDefs.unresolved(),
            Materials.found());
    }

    private void deactivate() {
        active = null;
        giRunning = false;
        lampsActive = false;
        held = null;
        frames.reset();
        if (compiler != null) compiler.reset();
        rays.clear(0, 0, 0);
        // what settled is written before the table goes, and read again by the next pipeline
        bake.close();
        bake.destroy();
        gpu.destroy();
        lamps.destroy();
        resolver.tesr.destroy();
        for (int i = 0; i < 3; i++) minVoxel[i] = maxVoxel[i] = 0f;
    }

    public void beginFrame(Object pipeline) {
        if (failed) return;
        try {
            frame(pipeline);
        } catch (Throwable t) {
            failed = true;
            Boot.LOG.error("Photonics stopped after an error in its frame update", t);
            try {
                deactivate();
            } catch (Throwable ignored) {
                // nothing more to release
            }
        }
    }

    private void frame(Object pipeline) {
        Directives directives = pipelines.get(pipeline);
        if (directives == null || !directives.isEnabled()) {
            if (active != null) deactivate();
            if (TIME_ALWAYS) idleFrame();
            return;
        }
        World world = Minecraft.getMinecraft().theWorld;
        if (world == null) return;
        if (active != pipeline) {
            if (active != null) deactivate();
            activate(pipeline, directives);
            if (failed) return;
        }
        frames.begin("mod");
        perf.beginFrame();
        store.follow(world, tracker);
        long frameStart = System.nanoTime();
        if (lastFrame != 0) frameNanos += (Math.min(frameStart - lastFrame, 100_000_000L) - frameNanos) / 16;
        lastFrame = frameStart;
        boolean filling = tracker.loading();
        long sectionBudget = sectionBudget(filling);
        compiler.batchSections(filling ? Tuning.fillBatch : Compiler.SECTIONS_PER_BATCH);

        Vector3d camera = RenderingState.INSTANCE.getCameraPosition();
        int cameraX = (int) Math.floor(camera.x), cameraY = (int) Math.floor(camera.y), cameraZ = (int) Math.floor(camera.z);
        int originX = Layout.windowOrigin(cameraX), originY = Layout.windowOrigin(cameraY), originZ = Layout.windowOrigin(cameraZ);
        tracker.origin(originX, originY, originZ, compiler);
        compiler.origin(originX, originY, originZ);
        tracker.recheckNanos = (long) ((Tuning.recheckMs > 0f ? Tuning.recheckMs : 1f) * 1e6f);
        resolver.tesr.frame();
        long drainAsked = System.nanoTime();
        tracker.drain(world, resolver, compiler, cameraX, cameraY, cameraZ, sectionBudget, MAX_BACKLOG);
        resolver.tesr.wake(tracker);
        // how long the render thread waited for the tracker (another thread holding it)
        long waited = Math.max(0, tracker.drainEntered - drainAsked);
        if (tracker.drainEntered >= drainAsked) {
            waitNanos += waited;
            longestWait = Math.max(longestWait, waited);
        }
        fillReport(System.nanoTime());
        if (reloadReport) {
            // the renderer makes its sections again inside the reload: by now they are back
            reloadReport = false;
            Boot.LOG.info(
                "The renderer made its sections again: {} kept what they held, {} wait for a copy, {} are not back (dropped after 10 s)",
                tracker.reattached,
                tracker.pending(),
                tracker.inLimbo());
        }
        perf.stage(0);
        buildModels();
        perf.stage(1);

        Compiler.Batch batch = held != null ? held : compiler.poll();
        held = null;
        // what the cache holds was lit by the structure before a restart
        gpu.cache(lampsActive && !directives.restirActive && Tuning.lampCache && Tuning.blendRays > 0 && !ShaderHooks.cacheBlocked(), clearCache);
        clearCache = false;
        if (lampsActive) {
            long now = System.nanoTime();
            // the light grid only holds for one window origin: a batch that moves the window waits for its grid
            if (batch != null && !lamps.ready(batch.originX * Layout.NODE, batch.originY * Layout.NODE, batch.originZ * Layout.NODE, now)) {
                held = batch;
                batch = null;
            }
            try {
                lamps.frame(camera.x, camera.y, camera.z, now, tracker.pending() > 0);
            } catch (Throwable t) {
                passesFailed(true, "its buffers could not be filled", t);
            }
        }
        if (batch != null) {
            gpu.upload(batch);
            compiler.uploaded(batch);
            offsetX = batch.originX * 16.0;
            offsetY = batch.originY * 16.0;
            offsetZ = batch.originZ * 16.0;
            for (int i = 0; i < 3; i++) {
                minVoxel[i] = batch.min[i];
                maxVoxel[i] = batch.max[i];
            }
            sections = batch.sections;
            palette = batch.palette;
            sectionSlots = batch.sectionSlots;
            paletteOverflows = batch.paletteOverflows;
            paletteFallbacks = batch.paletteFallbacks;
            droppedSections = batch.droppedSections;
            compileNanos += batch.compileNanos;
            batches++;
            resolver.retired(batch.retired);
            rays.forget(batch.retired);
            resolver.variants.report(batch.palette);
            warn();
        }
        if (lampsActive && bake.created()) {
            bake.useFile(store.bakeFile());
            // the places of the file are checked once everything is copied, rechecked against the world and lit
            bake.check(tracker.pending() == 0 && tracker.toRecheck() == 0 && lamps.idle(), System.nanoTime());
            // the window the lighting pass reads the structure in
            bake.frame((int) offsetX, (int) offsetY, (int) offsetZ);
        }
        bindBlocks();
        // passes that are built but never drawn would leave the pack without its ambient light
        if (giPasses.containsKey(pipeline) && !giRunning && !giHooked && ++framesWithoutGi > 200) {
            passesFailed(directives.lampsTraced, "its passes are never asked to draw", null);
        }
        if (raysFailed) {
            rebuildWithoutRays();
            if (rays.cardFailed()) cardNotice = true;
        }
        if (cardNotice && Minecraft.getMinecraft().thePlayer != null) {
            cardNotice = false;
            Boot.LOG.error("The graphics card failed while tracing lamp shadows: if parts of the world stay black, restart the game (lamp.rt=false keeps it from happening again)");
            Minecraft.getMinecraft().thePlayer.addChatMessage(new net.minecraft.util.ChatComponentText(
                "Photonics: the graphics card failed while tracing lamp shadows. If parts of the world stay black, restart the game."));
        }
        perf.stage(2);
        perf.endFrame();
        modNanos += (Math.min(System.nanoTime() - frameStart, 100_000_000L) - modNanos) / 16;
        frames.mark("sky");
        long now = System.currentTimeMillis();
        if (now - lastRoll >= 2000 || now < lastRoll) {
            lastRoll = now;
            perf.roll();
            frames.roll();
            Passes passes = giPasses.get(pipeline);
            if (passes != null && passes.timer() != null) passes.timer().roll();
        }
        log();
    }

    // section time this frame: fill.share while new sections wait, else a tenth (of the frame minus the mod's time)
    private long sectionBudget(boolean filling) {
        if (FIXED_SECTION_BUDGET > 0) return FIXED_SECTION_BUDGET;
        float share = Tuning.fillShare;
        if (!filling || share <= 0.1f) return Math.max(MIN_SECTION_BUDGET, Math.min(MAX_SECTION_BUDGET, frameNanos / 10));
        if (Tuning.fillGuiShare > share && Minecraft.getMinecraft().currentScreen != null) share = Tuning.fillGuiShare;
        return Pace.fillBudget(share, frameNanos, modNanos, MIN_SECTION_BUDGET, (long) (Tuning.fillCapMs * 1e6f));
    }

    // the pack does not use the mod: only the parts of its frame are timed
    private void idleFrame() {
        frames.begin("sky");
        long now = System.currentTimeMillis();
        if (now - lastRoll >= 2000 || now < lastRoll) {
            lastRoll = now;
            frames.roll();
        }
        if (now - lastLog < LOG_MILLIS) return;
        lastLog = now;
        Boot.LOG.info("Photonics frame: " + frames.report() + "; the pack does not use the mod");
    }

    private void buildModels() {
        long deadline = System.nanoTime() + MODEL_BUDGET;
        int state;
        while ((state = states.pollModel()) >= 0) {
            resolver.buildBase(state);
            if (System.nanoTime() >= deadline) break;
        }
    }

    // the id the pack's block.properties gives this block, -1 when it has none
    static int packBlockId(Block block, int meta) {
        try {
            var matches = BlockRenderingSettings.INSTANCE.getBlockMetaMatches();
            var metaMap = matches != null ? matches.get(block) : null;
            return metaMap != null ? BlockMaterialMapping.resolveId(metaMap, meta) : -1;
        } catch (Throwable t) {
            return -1;
        }
    }

    private void warn() {
        if (paletteOverflows > 0 && !warnedOverflow) {
            warnedOverflow = true;
            Boot.LOG.warn("More than {} different blocks around the camera: the extra ones are left out of the structure", paletteSlots - 1);
        }
        if (resolver.variants.degraded() > 0 && !warnedSoft) {
            warnedSoft = true;
            Boot.LOG.warn(
                "Palette budget reached ({} entries): blocks seen from now on use the model of their block and metadata instead of their own look",
                palette);
        }
        if (droppedSections > 0 && !warnedDropped) {
            warnedDropped = true;
            Boot.LOG.warn("The structure is full ({} sections): raise -Dphotonics.maxSections", maxSections);
        }
    }

    private void log() {
        long now = System.currentTimeMillis();
        if (now - lastLog < LOG_MILLIS) return;
        double seconds = Math.max(1.0, (now - lastLog) / 1000.0);
        blockUpdateRate = (tracker.blockUpdates - loggedBlockUpdates) / seconds;
        lightUpdateRate = (tracker.lightUpdates - loggedLightUpdates) / seconds;
        copyRate = (tracker.snapshots - loggedCopies) / seconds;
        loggedBlockUpdates = tracker.blockUpdates;
        loggedLightUpdates = tracker.lightUpdates;
        loggedCopies = tracker.snapshots;
        lastLog = now;
        Boot.LOG.info(buildStatus());
        Boot.LOG.info(frameLine());
        Boot.LOG.info(detail());
    }

    public boolean active() {
        return active != null;
    }

    private String statusLine = "";
    private long statusTime;

    // the F3 line, rebuilt a few times per second at most
    public String status() {
        long now = System.currentTimeMillis();
        if (now - statusTime > 250 || now < statusTime) {
            statusTime = now;
            statusLine = buildStatus();
        }
        return statusLine;
    }

    private String buildStatus() {
        if (failed) return "Photonics: stopped after an error, see the log";
        if (active == null) return "Photonics: idle (no pack using it)";
        long degraded = resolver.variants.degraded() + paletteFallbacks;
        Passes passes = giPasses.get(active);
        return String.format(
            Locale.ROOT,
            "Photonics: %d sections (%d waiting), palette %d/%d (%d blocks, %d looks, %d blocks without their look%s, %d refusals), %d models + %d boxes, %s, %d lights, %.2f ms/frame (max %.1f), indirect light %s, lamps %s, gpu %s",
            sections,
            tracker.pending(),
            palette,
            paletteSlots - 1,
            states.baseCount,
            states.variantCount,
            tracker.degradedNow,
            Tuning.paletteApprox ? " (" + tracker.approxNow + " as the nearest look)" : "",
            degraded,
            models.built,
            models.fallbacks,
            resolver.tesr.off() ? "tesr off" : resolver.tesr.captured + " tesr",
            tracker.lights.total(),
            perf.averageMs(),
            perf.maxMs(),
            giRunning && passes != null && passes.gi() ? "on" : "off",
            lampsActive ? lamps.count() + "/" + Math.max(lamps.known(), lamps.count()) + " traced" + (passes != null && passes.restir() ? " (RESTIR)" : "")
                : resolver.lampsGlow > 0f ? "glow" : "off",
            gpuTimes(passes));
    }

    // GPU time of each pass of the mod over the last two seconds
    private static String gpuTimes(Passes passes) {
        if (passes == null || passes.timer() == null || passes.timer().off()) return "not measured";
        StringBuilder out = new StringBuilder();
        String[] names = passes.names();
        for (int i = 0; i < names.length; i++) {
            if (i > 0) out.append(" + ");
            out.append(names[i]).append(String.format(Locale.ROOT, " %.2f", passes.timer().ms(i)));
        }
        return out.append(" ms").toString();
    }

    // second log line: how blocks are drawn, what asks for work and what it costs
    private String detail() {
        return String.format(
            Locale.ROOT,
            "Photonics detail: longest frame %.1f ms (%s), slowest step: %s; updates per second: %.0f block, %.0f light, %.1f section copies; "
                + "%d copies (%d unchanged and not sent), %d captures (%.0f us each, %d failed, %d reused), %d blocks frozen for changing look too often; "
                + "most looks: %s; modes simple %d, probing %d, tile %d, context %d, box %d; "
                + "%d tile entity renderers drew nothing, %d skipped (kinds given up: %s), read back %s, %d looks made, %d retired, %d waiting models, %d MiB sent in %d batches, compiler %d ms, %d block bindings; "
                + "cache: %d sections and %d looks kept (%d KiB, %d + %d from the file), %d sections taken, %d refused, %d looks taken (%d models rebuilt), %d rechecked, %d differed, %d to recheck%s; "
                + "blocks sent to capture: %d never captured, %d changed, %d named by the cache without a model (%d kept while loading; changed: %d no cache section, %d not in it, %d not listed, %d other block, %d resolved, %d never resolved, %d while loading); %d renderer reloads, %d sections dropped after the last; "
                + "gpu: %s; lamps: %s; lights from emissive textures: %d kinds, from materials: %d kinds; lamp shadows by the graphics card: %s; lamp light kept by place: %s; "
                + "palette: %d far looks given up for nearer blocks (%d sections taking no new look), %d blocks without room shown as nothing (thin kinds), "
                + "%d shown as the nearest look (%d looks to choose from, %d refused looks without a near one); steps: %s",
            perf.peakMs(),
            perf.peakStages(),
            perf.slowestStep(),
            blockUpdateRate,
            lightUpdateRate,
            copyRate,
            tracker.snapshots,
            tracker.unchanged,
            perf.captures,
            perf.captureMicros(),
            resolver.failures,
            tracker.reused,
            tracker.freezes,
            resolver.topLooks(5),
            states.modes[StateRegistry.SIMPLE],
            states.modes[StateRegistry.PROBE],
            states.modes[StateRegistry.TILE],
            states.modes[StateRegistry.CONTEXT],
            states.modes[StateRegistry.BOX],
            resolver.tesr.drewNothing,
            resolver.tesr.skipped,
            resolver.tesr.silentClasses(),
            resolver.tesr.reads(),
            resolver.variants.created(),
            resolver.variants.retired(),
            states.pendingModels(),
            gpu.uploadedBytes >> 20,
            batches,
            compileNanos / 1_000_000L,
            RenderHooks.boundBlocks(),
            cache.sections(),
            cache.looks(),
            cache.lookBytes() >> 10,
            store.fileSections,
            store.fileLooks,
            tracker.cacheSections,
            tracker.cacheRejected,
            tracker.cacheLooks,
            resolver.restored,
            tracker.rechecks,
            tracker.differences,
            tracker.toRecheck(),
            tracker.loading() ? " (sections never copied still wait)" : "",
            tracker.askedUnknown,
            tracker.askedChanged,
            tracker.askedUnkept,
            tracker.keptWhileLoading,
            tracker.changedWhy[0],
            tracker.changedWhy[1],
            tracker.changedWhy[2],
            tracker.changedWhy[3],
            tracker.changedWhy[4],
            tracker.changedWhy[5],
            tracker.changedLoading,
            reloads,
            tracker.limboDropped,
            gpuTimes(giPasses.get(active)),
            lampsActive ? lamps.status() : resolver.lampsGlow > 0f ? "not traced, they glow through indirect light" : "off",
            resolver.emissiveLights,
            resolver.materialLights,
            rays.status(),
            bake.status(),
            tracker.demotions,
            tracker.demotedSections(),
            resolver.degradedEmpty,
            resolver.approximations,
            resolver.index.size(),
            resolver.standInMisses,
            perf.kinds());
    }

    // the uniform code copies what it is given, so one vector per value is enough
    private final Vector3f offsetVector = new Vector3f(), minVector = new Vector3f(), maxVector = new Vector3f(),
        cameraVector = new Vector3f();
    private final Vector3d worldCameraVector = new Vector3d();

    public Vector3f worldOffset() {
        return offsetVector.set((float) offsetX, (float) offsetY, (float) offsetZ);
    }

    public Vector3f worldMinVoxel() {
        return minVector.set(minVoxel[0], minVoxel[1], minVoxel[2]);
    }

    public Vector3f worldMaxVoxel() {
        return maxVector.set(maxVoxel[0], maxVoxel[1], maxVoxel[2]);
    }

    public Vector3f rtCameraPosition() {
        Vector3d camera = RenderingState.INSTANCE.getCameraPosition();
        return cameraVector.set((float) (camera.x - offsetX), (float) (camera.y - offsetY), (float) (camera.z - offsetZ));
    }

    public Vector3d worldCameraPosition() {
        return worldCameraVector.set(RenderingState.INSTANCE.getCameraPosition());
    }

    public static int[] bindings() {
        return Bindings.current();
    }

    // on SDL GPU the shadow pass of a voxelizing pack takes binding points 9 and up
    public void afterShadows() {
        if (!failed && active != null && BackendManager.RENDER_BACKEND.isSDLGPU()) bindBlocks();
    }

    private void bindBlocks() {
        int[] indices = Bindings.current();
        gpu.bind(indices);
        if (lampsActive) lamps.bind(indices);
        if (lampsActive && bake.created()) bake.bind(indices[5], indices[6]);
    }

    public int image(int index) {
        return gpu.image(index);
    }

    // the table of the lamp cache, 0 when there is none
    public int lampCache() {
        return gpu.cache();
    }
}
