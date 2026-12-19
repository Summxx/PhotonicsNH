package obs07.photonics.hooks;

import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;

import com.gtnewhorizons.angelica.glsm.backend.BackendManager;
import net.coderbot.iris.shaderpack.StringPair;
import com.google.common.collect.ImmutableList;

import net.coderbot.iris.shaderpack.ShaderPackWorkarounds;
import net.coderbot.iris.shaderpack.include.AbsolutePackPath;
import net.coderbot.iris.shaderpack.include.IncludeProcessor;
import net.coderbot.iris.shaderpack.preprocessor.JcppProcessor;
import net.coderbot.iris.shaderpack.option.ShaderPackOptions;
import net.coderbot.iris.shaderpack.preprocessor.PropertiesPreprocessor;
import obs07.photonics.core.Boot;
import obs07.photonics.core.GlSupport;
import obs07.photonics.runtime.Engine;
import obs07.photonics.shader.Directives;
import obs07.photonics.shader.HalfRes;
import obs07.photonics.shader.Includes;
import obs07.photonics.shader.LampBlend;
import obs07.photonics.shader.LampSize;
import obs07.photonics.shader.Literals;
import obs07.photonics.shader.Masks;
import obs07.photonics.shader.SlopeBias;
import obs07.photonics.shader.Tuning;
import obs07.photonics.shader.OfficialJar;
import obs07.photonics.shader.PackBlockIds;
import obs07.photonics.shader.RequiredUniforms;
import obs07.photonics.shader.SdlFetch;
import obs07.photonics.shader.StorageBindings;

// Shader loading side: defines, virtual include files, directives. Called from worker threads too.
public final class ShaderHooks {

    // resolved file path -> path relative to /photonics/
    private static final ConcurrentHashMap<Path, String> VIRTUAL = new ConcurrentHashMap<>();

    private ShaderHooks() {}

    public static Iterable<StringPair> standardDefines(Iterable<StringPair> original) {
        if (!Boot.ready() || !GlSupport.ok()) return original;
        List<StringPair> defines = new ArrayList<>();
        for (StringPair pair : original) defines.add(pair);
        defines.add(new StringPair("PHOTONICS", ""));
        defines.add(new StringPair("PHOTONICS_VERSION", OfficialJar.VERSION_DEFINE));
        return defines;
    }

    // per loading thread: the pack root being read and its ph_lights.json
    private static final ThreadLocal<Object[]> LIGHTS = new ThreadLocal<>();

    public static void registerInclude(Path root, AbsolutePackPath path) {
        String relative = Includes.relative(path.getPathString());
        if (relative != null) VIRTUAL.put(path.resolved(root), relative);
        Object[] lights = LIGHTS.get();
        if (lights == null || !root.equals(lights[0])) {
            // the pack's files can only be read while it is being loaded
            String json = null;
            int[] levelIds = null;
            try {
                Path file = root.resolve("ph_lights.json");
                if (Files.exists(file)) json = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
                file = root.resolve("block.properties");
                if (Files.exists(file)) {
                    levelIds = PackBlockIds.lightLevelIds(new String(Files.readAllBytes(file), StandardCharsets.UTF_8));
                }
            } catch (Exception e) {
                Boot.LOG.warn("Cannot read the light files of the pack: {}", e.toString());
            }
            LIGHTS.set(new Object[] { root, json, levelIds });
        }
    }

    // content for a /photonics/ file, null to read the pack's file as usual
    public static String readInclude(Path path) {
        String relative = VIRTUAL.get(path);
        if (relative == null) return null;
        return Includes.resolve(Boot.jar(), relative, Files.exists(path));
    }

    public static String forward(String source) {
        return source == null ? null : Includes.forward(source);
    }

    // the define list of each pack being used, to find its directives from the preprocessor hook
    private static final List<Object[]> PACKS = new ArrayList<>();

    private static Directives directivesOf(Object defines) {
        synchronized (PACKS) {
            for (int i = PACKS.size() - 1; i >= 0; i--) {
                Object list = ((java.lang.ref.WeakReference<?>) PACKS.get(i)[0]).get();
                if (list == null) PACKS.remove(i);
                else if (list == defines) return (Directives) PACKS.get(i)[1];
            }
        }
        return null;
    }

    private static final java.util.concurrent.atomic.AtomicInteger TRACED = new java.util.concurrent.atomic.AtomicInteger();

    // debug.skip=trace: the first line each rewrite changes, for the first programs
    private static void traceChange(String step, String before, String after) {
        if (before == after || before.equals(after) || !Tuning.skip("trace") || TRACED.incrementAndGet() > 80) return;
        String[] a = before.split("\n", -1), b = after.split("\n", -1);
        int changed = 0;
        for (int i = 0; i < Math.min(a.length, b.length); i++) {
            if (a[i].equals(b[i])) continue;
            if (changed++ < 3) Boot.LOG.info("trace {} line {} of {}: [{}] -> [{}]", step, i, a.length, a[i].trim(), b[i].trim());
        }
        Boot.LOG.info("trace {}: {} lines changed, {} -> {} lines, program starts [{}]", step, changed, a.length, b.length,
            before.substring(0, Math.min(80, before.length())).replace('\n', ' '));
    }

    // runs on the preprocessed text of every program, whether it came from the disk cache or not
    public static String afterPreprocess(String source, Object defines) {
        if (source == null) return null;
        if (Tuning.skip("text")) return source;
        // every source: a program may include a file of the mod (the samplers) without reading the structure
        String out = Tuning.skip("required") ? source : RequiredUniforms.apply(source);
        traceChange("required", source, out);
        if (!Tuning.skip("literals")) {
            String before = out;
            out = Literals.normalize(out);
            traceChange("literals", before, out);
        }
        Directives directives = directivesOf(defines);
        if (BackendManager.RENDER_BACKEND.isSDLGPU()) {
            if (!Tuning.skip("bindings")) out = StorageBindings.apply(out, Engine.bindings());
            if (!Tuning.skip("fetch")) out = SdlFetch.apply(out);
            // debug.skip hwmod / hwpack: hardware rays only in the pack's programs / only in the mod's passes (which pass no defines)
            if (obs07.photonics.shader.HwTrace.on()) {
                out = Tuning.skip(defines == null || MOD_PASS.get() ? "hwmod" : "hwpack") ? obs07.photonics.shader.HwTrace.applySoft(out)
                    : obs07.photonics.shader.HwTrace.apply(out);
            }
        }
        if (out.contains(Literals.PHOTONICS_MARKER) && !Tuning.skip("masks")) {
            Masks.Result masks = Masks.widen(out);
            traceChange("masks", out, masks.source);
            out = masks.source;
            if (directives != null) {
                directives.structureReaders.incrementAndGet();
                directives.masksWidened.addAndGet(masks.widened);
                directives.masksUnknown.addAndGet(masks.unknown);
            }
        }
        return out;
    }

    public static Directives parseDirectives(String contents, ShaderPackOptions options, Iterable<StringPair> environment) {
        // off whatever the pack says: the context cannot run it
        if (!GlSupport.ok()) return new Directives();
        Directives directives;
        try {
            Properties properties = new Properties();
            properties.load(new StringReader(PropertiesPreprocessor.preprocessSource(contents, options, environment)));
            directives = Directives.parse(properties);
            // the settings may ask for more places in a node of the light grid than the pack does
            Tuning.load(net.minecraft.client.Minecraft.getMinecraft().mcDataDir);
            if (Tuning.lampPlaces > 0) directives.maxSamples = Tuning.lampPlaces;
        } catch (Exception e) {
            Boot.LOG.error("Cannot read the photonics directives of shaders.properties", e);
            return new Directives();
        }
        Object[] lights = LIGHTS.get();
        if (lights != null) {
            directives.lightsJson = (String) lights[1];
            directives.lightLevelIds = (int[]) lights[2];
        }
        for (String warning : directives.warnings) Boot.LOG.warn("shaders.properties: {}", warning);
        directives.environment = environment;
        LOADING.set(directives);
        if (directives.isEnabled()) {
            // the voxel structure, plus indirect light and lamp light when the pack asks for them
            String passes = passesUnavailable(directives);
            String gi = !directives.gi() ? "the pack does not ask for it"
                : !GI_ENABLED ? "-Dphotonics.gi=false"
                    : giBlocked != null ? "it failed earlier in this session (" + giBlocked + ")" : passes;
            String lamps = !directives.blockLight() ? "the pack does not ask for it"
                : !LAMPS_ENABLED ? "-Dphotonics.blockLight=false"
                    : lampsBlocked != null ? "it failed earlier in this session (" + lampsBlocked + ")" : passes;
            String restir = directives.lightingMode != Directives.LightingMode.RESTIR ? null
                : lamps != null ? "no lamp light to trace" : restirUnavailable();
            boolean withRestir = directives.lightingMode == Directives.LightingMode.RESTIR && restir == null;
            String off = withRestir ? directives.restrictToRestir(gi == null)
                : gi == null || lamps == null ? directives.restrictToPasses(gi == null, lamps == null, restir)
                    : directives.restrictToStructure();
            Boot.LOG.info(
                "Photonics lighting for this pack: indirect light {}, lamp light {}{}",
                gi == null ? "on" : "off (" + gi + ")",
                lamps == null ? withRestir ? "traced (RESTIR)" : "traced (BASIC)"
                    : directives.lampsGlow ? "not traced (" + lamps + "), lamps glow through indirect light" : "off (" + lamps + ")",
                off != null ? "; not available: " + off : "");
        }
        return directives;
    }

    // the files of the indirect light passes, read through the pack like any program
    public static final String GI_VERTEX = "/photonics/common/screen.vsh", GI_LIGHTING = "/photonics/basic/lighting.fsh",
        GI_INDIRECT = "/photonics/common/indirect.fsh";
    private static final boolean GI_ENABLED = !"false".equals(System.getProperty("photonics.gi"));
    private static final boolean LAMPS_ENABLED = !"false".equals(System.getProperty("photonics.blockLight"));
    // the passes of the RESTIR lighting mode, in the order they are drawn, then its denoiser
    public static final String RESTIR_SAMPLING = "/photonics/restir/sampling.fsh", RESTIR_SETUP = "/photonics/restir/spatial_reuse/setup.fsh",
        RESTIR_LIGHTING = "/photonics/restir/lighting.fsh", RESTIR_ACCUMULATION = "/photonics/restir/accumulation.fsh",
        RESTIR_DENOISING = "/photonics/restir/denoising.fsh";
    public static final String[] RESTIR_REUSE = { "/photonics/restir/spatial_reuse/pass0.fsh", "/photonics/restir/spatial_reuse/pass1.fsh",
        "/photonics/restir/spatial_reuse/pass2.fsh" };
    private static final String[] RESTIR_FILES = { RESTIR_SAMPLING, RESTIR_SETUP, RESTIR_REUSE[0], RESTIR_REUSE[1], RESTIR_REUSE[2],
        RESTIR_LIGHTING, RESTIR_ACCUMULATION, RESTIR_DENOISING };
    private static final boolean RESTIR_ENABLED = !"false".equals(System.getProperty("photonics.restir"));
    // why indirect light, lamp light, or RESTIR is off for the rest of the session after a failure, null when it is not
    private static volatile String giBlocked, lampsBlocked, restirBlocked;
    // per loading thread: the pack root whose include graph got the pass files, the directives being read
    private static final ThreadLocal<Path> GI_SOURCES = new ThreadLocal<>(), RESTIR_SOURCES = new ThreadLocal<>();
    private static final ThreadLocal<Directives> LOADING = new ThreadLocal<>();

    public static void blockGi(String why) {
        giBlocked = why;
    }

    public static boolean giBlocked() {
        return giBlocked != null;
    }

    public static void blockLamps(String why) {
        lampsBlocked = why;
    }

    public static boolean lampsBlocked() {
        return lampsBlocked != null;
    }

    public static void blockRestir(String why) {
        restirBlocked = why;
    }

    public static boolean restirBlocked() {
        return restirBlocked != null;
    }

    // why the RESTIR passes cannot run for the pack being loaded on this thread, null when they can
    private static String restirUnavailable() {
        if (!RESTIR_ENABLED) return "-Dphotonics.restir=false";
        if (!Tuning.restir) return "restir=false in photonics.properties";
        if (restirBlocked != null) return "it failed earlier in this session (" + restirBlocked + ")";
        Object[] lights = LIGHTS.get();
        if (RESTIR_SOURCES.get() == null || lights == null || !RESTIR_SOURCES.get().equals(lights[0])) {
            return "its pass files could not be added to the pack";
        }
        return null;
    }

    // the lamp cache is given up for the session: the lighting pass has no image unit for it
    private static volatile boolean cacheBlocked;

    public static void blockCache() {
        cacheBlocked = true;
    }

    public static boolean cacheBlocked() {
        return cacheBlocked;
    }

    // why no pass of the mod can run for this pack, null when they can
    private static String passesUnavailable(Directives directives) {
        if (directives.renderScale != 1.0f) return "render scale " + directives.renderScale + " is not supported";
        Object[] lights = LIGHTS.get();
        if (GI_SOURCES.get() == null || lights == null || !GI_SOURCES.get().equals(lights[0])) {
            return "its pass files could not be added to the pack";
        }
        return null;
    }

    // adds the pass files to the files the pack reads, when all they include is there
    public static ImmutableList<AbsolutePackPath> startPaths(Path root, ImmutableList<AbsolutePackPath> starts) {
        GI_SOURCES.remove();
        RESTIR_SOURCES.remove();
        try {
            if (!Boot.ready() || !GlSupport.ok()) return starts;
            if ((!GI_ENABLED || giBlocked != null) && (!LAMPS_ENABLED || lampsBlocked != null)) return starts;
            if (!Files.exists(root.resolve("photonics/shader_interface.glsl"))) return starts;
            ImmutableList.Builder<AbsolutePackPath> all = ImmutableList.builder();
            all.addAll(starts);
            for (String file : new String[] { GI_VERTEX, GI_LIGHTING, GI_INDIRECT }) {
                String missing = missing(root, file);
                if (missing != null) {
                    Boot.LOG.warn("Photonics lighting passes are off: {} (needed by {}) is in neither the pack nor the mod", missing, file);
                    return starts;
                }
                AbsolutePackPath path = AbsolutePackPath.fromAbsolutePath(file);
                if (!starts.contains(path)) all.add(path);
            }
            GI_SOURCES.set(root);
            // the settings are read again when the pack's directives are, right after
            Tuning.load(net.minecraft.client.Minecraft.getMinecraft().mcDataDir);
            if (RESTIR_ENABLED && Tuning.restir && restirBlocked == null && LAMPS_ENABLED && lampsBlocked == null) {
                String missing = null;
                for (String file : RESTIR_FILES) {
                    missing = missing(root, file);
                    if (missing != null) {
                        Boot.LOG.warn("Photonics RESTIR is off: {} (needed by {}) is in neither the pack nor the mod", missing, file);
                        break;
                    }
                }
                if (missing == null) {
                    for (String file : RESTIR_FILES) {
                        AbsolutePackPath path = AbsolutePackPath.fromAbsolutePath(file);
                        if (!starts.contains(path)) all.add(path);
                    }
                    RESTIR_SOURCES.set(root);
                }
            }
            return all.build();
        } catch (Throwable t) {
            Boot.LOG.warn("Photonics lighting passes are off: {}", t.toString());
            GI_SOURCES.remove();
            RESTIR_SOURCES.remove();
            return starts;
        }
    }

    // the first file a pass file includes that is in neither the pack nor the mod, null when all are there
    private static String missing(Path root, String file) throws java.io.IOException {
        return Includes.missing(file, path -> {
            String relative = Includes.relative(path);
            Path packFile = root.resolve(path.substring(1));
            boolean inPack = Files.isRegularFile(packFile);
            String fromMod = relative != null ? Includes.resolve(Boot.jar(), relative, inPack) : null;
            if (fromMod != null) return fromMod;
            return inPack ? new String(Files.readAllBytes(packFile), StandardCharsets.UTF_8) : null;
        });
    }

    // the include processor of the pack being loaded on this thread
    public static void processorCreated(Object processor) {
        Directives directives = LOADING.get();
        if (directives == null) return;
        directives.includeProcessor = processor;
        LOADING.remove();
    }

    // a pass file as the pack would preprocess it, with the dimension define the pack's own programs carry
    // in their folder; null when the pack does not hold it
    public static String passSource(Directives directives, String file, int dimension) {
        return passSource(directives, file, dimension, Tuning.lampScale);
    }

    // parts of the lighting pass when the graphics card traces the lamp shadows: the pass without lamp light,
    // which also writes where each pixel is, and the pass of the lamps alone, which reads what the trace saw
    public static final int WHOLE = 0, PLACE = 1, LAMPS = 2;
    // the lighting pass drawn as two (lamp.split): the indirect rays alone, then the lamps alone, which also write
    // the targets; each program is smaller than the whole one, and the graphics card runs more pixels of it at once
    public static final int INDIRECT_ALONE = 3, LAMPS_ALONE = 4;

    // scale: pixels of the screen per pixel of the lighting pass along an axis
    public static String passSource(Directives directives, String file, int dimension, int scale) {
        return passSource(directives, file, dimension, scale, WHOLE);
    }

    // a pass file through the pack's include processor and the preprocessor, with the pack's defines but the
    // one left out (null for none), and the dimension define; null when the pack does not hold it
    // set while a pass of the mod goes through the pack's preprocessor
    private static final ThreadLocal<Boolean> MOD_PASS = ThreadLocal.withInitial(() -> false);

    private static String preprocessed(Directives directives, String file, int dimension, String left) {
        if (!(directives.includeProcessor instanceof IncludeProcessor) || !(directives.environment instanceof Iterable)) return null;
        ImmutableList<String> lines = ((IncludeProcessor) directives.includeProcessor).getIncludedFile(AbsolutePackPath.fromAbsolutePath(file));
        if (lines == null) return null;
        StringBuilder text = new StringBuilder();
        for (String line : lines) text.append(line).append('\n');
        List<StringPair> defines = new ArrayList<>();
        for (Object pair : (Iterable<?>) directives.environment) {
            if (left == null || !left.equals(((StringPair) pair).getKey())) defines.add((StringPair) pair);
        }
        defines.add(new StringPair(dimension == -1 ? "NETHER" : dimension == 1 ? "END" : "OVERWORLD", ""));
        MOD_PASS.set(true);
        try {
            return JcppProcessor.glslPreprocessSource(ShaderPackWorkarounds.apply(text.toString()), defines);
        } finally {
            MOD_PASS.set(false);
        }
    }

    // a pass file of the RESTIR mode as Photonics has it: only the start of the shadow rays above slopes and
    // the size of the lamps are changed, the rewrites of the basic lighting pass do not apply
    public static String restirSource(Directives directives, String file, int dimension) {
        String source = preprocessed(directives, file, dimension, null);
        if (source == null) return null;
        return LampSize.apply(SlopeBias.apply(afterPreprocess(source, null), Tuning.slopeBias), Tuning.lampSize, LampSize.PHOTONICS_SOFT);
    }

    public static String passSource(Directives directives, String file, int dimension, int scale, int part) {
        boolean unlit = part == PLACE || part == INDIRECT_ALONE, drawn = part == WHOLE || part == LAMPS_ALONE;
        String source = preprocessed(directives, file, dimension, unlit ? "PH_ENABLE_BLOCKLIGHT" : part == LAMPS || part == LAMPS_ALONE ? "PH_ENABLE_GI" : null);
        if (source == null) return null;
        source = LampSize.apply(SlopeBias.apply(afterPreprocess(source, null), Tuning.slopeBias), Tuning.lampSize, Tuning.softLamps);
        if (BackendManager.RENDER_BACKEND.isSDLGPU() && !Tuning.skip("nobounds")) source = obs07.photonics.shader.LightBounds.history(obs07.photonics.shader.LightBounds.apply(source, directives.maxSamples));
        if (Tuning.skip("trace")) { // debug: every ray misses at once, without walking the voxels
            String stub = source.replaceFirst("void\\s+trace_ray\\s*\\(\\s*inout\\s+RayJob\\s+job\\s*,\\s*bool\\s+transparency\\s*\\)\\s*\\{",
                    "void trace_ray(inout RayJob job, bool transparency) { job.result_hit = false; job.result_position = vec3(47823934.0) - world_offset; return;");
            Boot.LOG.info("debug.skip trace: {} {}", file, stub.equals(source) ? "has no trace_ray" : "rays stubbed");
            source = stub;
        }
        if (GI_LIGHTING.equals(file) && directives.lampsTraced && drawn) {
            if (Tuning.blendRays > 0 && !LampBlend.applies(source)) {
                Boot.LOG.warn("lamp.blend.rays: the statements of the lighting pass were not found, lamps are traced as Photonics does");
            }
            if (Tuning.lampFade && !LampBlend.fades(source)) {
                Boot.LOG.warn("lamp.fade: the statement of the lighting pass was not found, lamps do not fade out");
            }
        }
        // the pass without lamp light keeps the statements of Photonics, which it never runs; the pass that
        // reads the trace has no use for the lamp cache, nor has SDL GPU, where the drawn pass cannot read it back
        boolean cache = Tuning.lampCache && !cacheBlocked && drawn && !BackendManager.RENDER_BACKEND.isSDLGPU();
        source = LampBlend.fade(LampBlend.apply(source, unlit ? 0 : Tuning.blendRays, Tuning.blendRounds, Tuning.rows() > 1,
            Tuning.lampDebug && drawn ? directives.maxSamples : 0, Tuning.smooth(), Tuning.lampCarry, Tuning.lampShare,
            cache ? Tuning.lampCacheCell : 0f, Tuning.bake() && drawn ? Tuning.bakeRounds : 0,
            Tuning.bakeCell), Tuning.lampFade && !unlit);
        if (!GI_LIGHTING.equals(file)) return source;
        if (directives.lampsTraced && Tuning.lampSteady && drawn && !LampBlend.steadies(source)) {
            Boot.LOG.warn("lamp.steady: the statements of the lighting pass were not found, histories are kept as Photonics does");
        }
        // the pass that spreads the lamp light tells surfaces apart by the normal the lighting pass stores
        boolean spread = Tuning.blendRays > 0 && (scale > 1 || Tuning.lampFilter > 0f);
        if (directives.lampsTraced) source = LampBlend.steady(source, Tuning.lampSteady || spread, scale);
        source = HalfRes.apply(source, scale > 1);
        if (part == PLACE) return obs07.photonics.shader.LampRt.place(source);
        if (part == LAMPS) return obs07.photonics.shader.LampRt.lamps(source, Tuning.rtFixed, Tuning.rtFrames);
        // not on SDL GPU, where the image writes of the indirect rays are split off into a compute pass
        if (Tuning.lampRate > 1 && directives.lampsTraced && !BackendManager.RENDER_BACKEND.isSDLGPU()) {
            if (drawn && !obs07.photonics.shader.LampRate.applies(source)) {
                Boot.LOG.warn("lamp.rate: the loop of the lamp blend was not found, every pixel is traced every frame");
            }
            source = obs07.photonics.shader.LampRate.apply(source, Tuning.lampRate, drawn, part != LAMPS_ALONE && !Tuning.skip("rategi"));
        }
        return debugOutputs(source);
    }

    // debug: lightclamp keeps the pass but cleans what it writes, lightzero draws it writing nothing but zeros
    private static String debugOutputs(String source) {
        for (String part : new String[] {"sample_indirect", "sample_direct"}) {
            if (!Tuning.skip("no" + part)) continue;
            String cut = source.replaceAll("\\b" + part + "\\s*\\(\\s*\\)\\s*;", ";");
            Boot.LOG.info("debug.skip no{}: {}", part, cut.equals(source) ? "call not found" : "call removed");
            source = cut;
        }
        if (Tuning.skip("nohistory")) {
            String cut = source.replaceFirst("Frag\\s+frag\\s*=\\s*ph_history\\s*\\(\\s*center\\s*\\)\\s*;", "Frag frag = NULL4;");
            Boot.LOG.info("debug.skip nohistory: {}", cut.equals(source) ? "call not found" : "call removed");
            source = cut;
        }
        if (Tuning.skip("noprocess")) {
            String cut = source.replaceFirst("\\bph_process_direct\\s*\\(\\s*frag\\s*,[^;]*\\)\\s*;", ";");
            Boot.LOG.info("debug.skip noprocess: {}", cut.equals(source) ? "call not found" : "call removed");
            source = cut;
        }
        boolean clamp = Tuning.skip("lightclamp"), zero = Tuning.skip("lightzero");
        if (!clamp && !zero) return source;
        String renamed = source.replaceFirst("void\\s+main\\s*\\(\\s*\\)", "void ph_dbg_main()");
        if (renamed.equals(source)) {
            Boot.LOG.warn("debug.skip lightclamp/lightzero: no main in the lighting pass");
            return source;
        }
        String body = zero
            ? "    position_frag_out = vec4(0.0); normal_frag_out = vec4(0.0); direct_frag_out = vec4(0.0); direct_soft_frag_out = vec4(0.0, 0.0, 0.0, 1.0);\n"
            : "    ph_dbg_main();\n"
              + "    position_frag_out = mix(position_frag_out, vec4(0.0), isnan(position_frag_out));\n"
              + "    normal_frag_out = mix(normal_frag_out, vec4(0.0), isnan(normal_frag_out));\n"
              + "    direct_frag_out = clamp(mix(direct_frag_out, vec4(0.0), isnan(direct_frag_out)), -1.0e4, 1.0e4);\n"
              + "    direct_soft_frag_out = clamp(mix(direct_soft_frag_out, vec4(0.0), isnan(direct_soft_frag_out)), -1.0e4, 1.0e4);\n";
        Boot.LOG.info("debug.skip {}: lighting outputs {}", zero ? "lightzero" : "lightclamp", zero ? "zeroed" : "cleaned");
        return renamed + "\nvoid main() {\n" + body + "}\n";
    }

    // adds the PH_* defines to the list the pack preprocesses its sources with
    public static void appendDefines(Directives directives, Iterable<StringPair> environment) {
        if (directives == null || !(environment instanceof List)) return;
        boolean photonics = false;
        for (StringPair pair : environment) {
            if ("PH_LIGHTING_MODE".equals(pair.getKey())) return;
            if ("PHOTONICS".equals(pair.getKey())) photonics = true;
        }
        if (!photonics) return;
        @SuppressWarnings("unchecked")
        List<StringPair> list = (List<StringPair>) environment;
        StringBuilder log = new StringBuilder();
        try {
            for (String[] define : directives.defines()) {
                list.add(new StringPair(define[0], define[1]));
                log.append(' ').append(define[0]);
                if (!define[1].isEmpty()) log.append('=').append(define[1]);
            }
        } catch (UnsupportedOperationException e) {
            Boot.LOG.error("Cannot add the PH_ defines: the define list of the pack is read only");
            return;
        }
        synchronized (PACKS) {
            PACKS.add(new Object[] { new java.lang.ref.WeakReference<Object>(environment), directives });
        }
        Boot.LOG.info("Photonics {} for this pack, source defines:{}", directives.isEnabled() ? "enabled" : "disabled", log);
    }
}
