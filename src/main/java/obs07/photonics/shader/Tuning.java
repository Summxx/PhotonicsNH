package obs07.photonics.shader;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Properties;

// Settings read from <game>/photonics/photonics.properties each time a pack is loaded. The fields start with what
// Photonics does; load() gives them the defaults of the mod (those of SETTINGS) for what the file does not say.
public final class Tuning {

    // lamps the pack does not define: strength and reach per light level
    public static volatile float lampIntensity = 3f, lampRadius = 0.3f;
    // 0 keeps the number of lamps asked by the pack
    public static volatile int maxLamps;
    // blocks whose texture is emissive (labPBR, alpha of the specular texture) give light, when at least
    // this share of what they draw is
    public static volatile boolean emissiveLights;
    public static volatile float emissiveShare = 0.25f;
    // with emissiveLights: the light follows the glowing share of the strongest face of the block instead (GlowArea,
    // Tipers's area lights), emissiveShare is unused; light levels added to that rule (-3..3)
    public static volatile boolean emissiveArea = true;
    public static volatile int emissiveAreaLevel;
    // luminance at a node of the light grid under which a lamp is not listed there (the contract has 0.001)
    public static volatile float gridCutoff = 0.001f;
    // how much the brightest channel of a lamp counts next to its luminance when lamps are ranked (0: luminance only)
    public static volatile float colourWeight;
    // how far the shadow ray of a lamp starts above a surface that follows no axis, in voxels (see SlopeBias)
    public static volatile float slopeBias = 1f;
    // size of a lamp for its shadows (radius in blocks of the disk the shadow rays aim at) and how many lamps
    // of a place get such shadows (see LampSize)
    public static volatile float lampSize = LampSize.PHOTONICS_RADIUS;
    public static volatile int softLamps = LampSize.PHOTONICS_SOFT;
    // every lamp of a place aimed at its disk in turn, this many per pixel and per frame (0: as Photonics), and
    // the rounds of the list the result is averaged over (see LampBlend)
    public static volatile int blendRays;
    public static volatile int blendRounds = 32;
    // each lamp fades to nothing at the distance where the light grid stops listing it
    public static volatile boolean lampFade;
    // with the fade: a light that a full node of the grid cannot list ends before that node
    public static volatile boolean lampFit;
    // equal lamps in a row (a neon tube) count as one light, up to this many; needs the blend, which aims along the row
    public static volatile int lampRow;
    // the lighting pass shows the light grid instead of the light
    public static volatile boolean lampDebug;
    // a ray through glass keeps at least 1 - alpha of its light (see GlassTint)
    public static volatile boolean glassFloor;
    // share of 1 - alpha that glass lets through at least (glass.floor.level)
    public static volatile float glassFloorLevel = 0.5f;

    // lights are weighed from corner to corner of the nodes of the light grid: none stops at a border. Needs
    // the blend and the fade
    public static volatile boolean lampSmooth;
    // places of a node of the light grid, 0 for what the pack asks
    public static volatile int lampPlaces;

    // the lighting pass is drawn at this fraction of the screen along each axis: 1, or 2 for one pixel out of
    // four, each standing for a different one of its four each frame (see HalfRes); the result is taken to
    // the screen by the pass of the mod (see Upsample), which averages over this many pixels of the pass
    // (0: no such pass at full size)
    public static volatile int lampScale = 1;
    public static volatile float lampFilter;
    // the history of a pixel is kept by the surface it lies on, not by its texture normal (see LampBlend.steady)
    public static volatile boolean lampSteady;
    // through a move of the camera the average of a pixel comes from the pixels around its old place, each
    // counting for its rounds, and the round under way from the nearest one (see LampBlend)
    public static volatile boolean lampCarry;
    // how much a pixel in its first rounds takes from the pixels around the place it had, 0 to 1 (with lamp.carry)
    public static volatile float lampShare;
    // the lamp light of surfaces is kept by place in the world and given back to pixels that start (see
    // LampBlend); the size in blocks of a cell of that cache near the camera
    public static volatile boolean lampCache;
    // debug: hooks of the mod left out, comma separated (images, samplers, uniforms, text, timer, blocks)
    public static volatile String debugSkip = "";
    // trace_ray through Angelica's TLAS (ray queries) on SDL GPU, the voxel traversal otherwise
    public static volatile boolean hwTrace;

    public static boolean skip(String hook) {
        return ("," + debugSkip + ",").contains("," + hook + ",");
    }
    public static volatile float lampCacheCell = 0.25f;
    // reach, in pixels of the lighting pass, of the average a pixel with a short history gets (see Upsample); 0: none
    public static volatile float lampYoung;
    // frames between two traces of the lamps and indirect rays of a pixel, tiles of the pass in turn (see LampRate)
    public static volatile int lampRate = 1;
    // the lighting pass drawn as two programs, indirect rays then lamps (see ShaderHooks.INDIRECT_ALONE)
    public static volatile boolean lampSplit;
    // time given per frame, in ms, to comparing blocks of the look cache with the world once nothing else waits
    public static volatile float recheckMs = 0f;

    // lamp shadows traced by the graphics card (Vulkan ray queries) instead of the rays of the lighting pass:
    // rays a pixel may trace a frame, lamps of a place traced every frame (the others take turns), frames the
    // light is averaged over, and the memory of the graphics card it may take, in MiB
    public static volatile boolean lampRt;
    public static volatile int rtRays = 24, rtFixed = 12, rtFrames = 16, rtMemory = 400;
    // diagnosis: the graphics card is given up after this many traces, as after an error (0 = never)
    public static volatile int rtFail;
    // lamp light kept by place in the world (runtime/BakeStore): rounds that settle a cell, its size in blocks
    // near the camera, the memory of its table in MiB
    public static volatile boolean lampBake;
    public static volatile int bakeRounds = 512, bakeMib = 64;
    public static volatile float bakeCell = 0.25f;

    // far blocks may take the palette room kept for near ones, near blocks take it back when they wait
    public static volatile boolean paletteLend;
    // a block refused a look of its own is shown as the nearest look of the palette (rough shape and colour)
    public static volatile boolean paletteApprox;
    // pack ids the reflections of the pack light a voxel by (Eclipse: 100-281): a look carrying one stands only for
    // blocks of its id; none by default (ids of blocks that give light, and of the pack's lights, always count)
    public static volatile int paletteApproxGlowFrom = 1, paletteApproxGlowTo = 0;

    // the RESTIR lighting mode when the pack asks for it (false: the basic mode whatever the pack asks), and
    // its number of lamps, 0 for the pack's value (lamps.max is for the basic mode, whose grid keeps a few
    // lamps per place: RESTIR picks its lamps at random from the whole list)
    public static volatile boolean restir = true;
    public static volatile int restirLamps;

    // frame share while new sections wait, capped at fillCapMs; fillGuiShare with a screen open (0: the same)
    public static volatile float fillShare = 0.35f, fillCapMs = 8f, fillGuiShare;
    // sections sent to the graphics card in one frame while the structure fills (24 the rest of the time)
    public static volatile int fillBatch = 64;
    // sections around the camera where looks of the cache are compared with the world, 0 for everywhere
    public static volatile int recheckRadius;

    // preset=photonics in the file: the settings the file does not give are those of Photonics, not the mod's
    public static final String PRESET_PHOTONICS = "photonics";

    // The file written when there is none: key, default, the line above it. The defaults are also the first
    // values of the variables of load(), which is what holds without a file.
    static final String[][] SETTINGS = {
        { "lamp.radius.per.level", "0.8", "reach of a lamp the pack does not define, in blocks per light level (15 for a full lamp)" },
        { "lamp.intensity.per.level", "3", "strength of such a lamp per light level" },
        { "lamps.max", "16000", "most lamps traced at once, 0 = the number the pack asks for" },
        { "emissive.lights", "true", "blocks with a glowing texture (labPBR emission) give light in its colour" },
        { "emissive.by.area", "true", "that light follows how much of the strongest face glows; false = one threshold for the whole block" },
        { "emissive.area.level", "0", "light levels added to glowing faces, -3 to 3" },
        { "emissive.min.share", "0.03", "with emissive.by.area=false: share of what a block draws that must glow" },
        { "lamp.grid.cutoff", "0.02", "a lamp is listed where it still gives this much light (0.001 = Photonics; higher = shorter reach, faster)" },
        { "lamp.colour.weight", "0.5", "how much the brightest colour channel counts when lamps are ranked (0 = luminance only, as Photonics)" },
        { "slope.bias", "1", "how far above a slope the shadow ray of a lamp starts, in voxels (0 = Photonics, dotted shadows)" },
        { "lamp.size", "0.4", "size of a lamp for its shadows, radius in blocks (0.0625 = Photonics, hard shadows; up to 0.5)" },
        { "lamp.soft.count", "3", "with lamp.blend.rays=0: lamps of a place that get soft shadows" },
        { "lamp.blend.rays", "3", "lamps of a place traced per pixel and per frame, each in its turn (0 = Photonics: only the strongest are soft)" },
        { "lamp.blend.rounds", "16", "rounds of the lamps of a place the light is averaged over (more = less grain, slower to follow a change)" },
        { "lamp.fade", "true", "a lamp fades out where lamp.grid.cutoff stops listing it, instead of ending in a step" },
        { "lamp.bounce", "0", "share of the light of a traced lamp that also reaches the indirect light, 0 to 1" },
        { "lamp.row", "8", "equal lamps in a straight row count as one light, up to this many (0 = every block is a light)" },
        { "lamp.fit", "false", "with lamp.fade: a lamp that a full place of the light grid cannot list ends before it" },
        { "glass.floor", "true", "glass lets through at least the light it shows behind it on screen (false = Photonics: dark glass stops it)" },
        { "glass.floor.level", "0.5", "with glass.floor: share of what glass shows behind it on screen that a ray keeps at least, 0 to 1" },
        { "lamp.debug", "false", "shows the light grid instead of the lamp light (green = its places, blue = how full, red = full)" },
        { "lamp.smooth", "true", "no lamp stops at a border of the light grid (needs lamp.fade and lamp.blend.rays)" },
        { "lamp.places", "64", "places of the light grid per 8 blocks, 0 = what the pack asks (at most 120)" },
        { "lamp.scale", "2", "the lighting pass on every pixel (1) or on one pixel out of four (2), about four times cheaper" },
        { "lamp.filter", "2", "reach in pixels of the average that takes the lamp light to the screen (1 to 2.5; 0 = none at lamp.scale=1)" },
        { "lamp.steady", "true", "the history of a pixel is kept by the surface it lies on, not by its texture normal" },
        { "lamp.carry", "true", "a pixel that moved takes its history from the pixels around the place it had" },
        { "lamp.share", "1", "how much a pixel in its first rounds leans on its neighbours, 0 to 1 (needs lamp.carry)" },
        { "lamp.cache", "true", "lamp light kept by place in the world and given to pixels that come into view (16 MiB)" },
        { "lamp.cache.cell", "0.25", "size in blocks of a cell of that cache near the camera, 0.125 to 1" },
        { "lamp.young", "0", "reach in pixels of a wider average for pixels with a short history, 0 to 10" },
        { "lamp.rate", "1", "a pixel traces its lamps and indirect rays one frame out of this many, 1 to 4 (slower to follow a lamp that changes)" },
        { "lamp.split", "false", "the indirect rays and the lamps in two smaller passes instead of one, the same light for less time on the graphics card" },
        { "recheck.ms", "1", "ms per frame for comparing the looks of the cache with the world once nothing else waits" },
        { "lamp.rt", "false", "lamp shadows traced by the graphics card (Vulkan ray queries beside OpenGL)" },
        { "lamp.rt.rays", "24", "with lamp.rt: lamps of a place traced a frame" },
        { "lamp.rt.fixed", "12", "with lamp.rt: how many of them are traced every frame, the others in turn" },
        { "lamp.rt.frames", "16", "with lamp.rt: frames the lamp light is averaged over" },
        { "lamp.rt.memory", "400", "with lamp.rt: most memory of the graphics card it may take, MiB" },
        { "palette.lend", "true", "far blocks may use the palette room kept for near ones, near blocks take it back" },
        { "palette.approx", "true", "a block without room for its look is shown as the nearest existing look" },
        { "palette.approx.glow", "100-281", "pack ids that glow in reflections: a look carrying one only stands for blocks of the same id" },
        { "restir", "true", "the ReSTIR lighting mode when the pack asks for it; false = always the basic mode" },
        { "restir.lamps.max", "0", "most lamps with ReSTIR, 0 = the number the pack asks for" },
        { "fill.share", "0.35", "share of a frame given to filling the structure while the world comes in (0.1 = no more than its upkeep)" },
        { "fill.cap.ms", "8", "most time a frame gives to it, ms" },
        { "fill.gui.share", "0", "the share while a screen is open, 0 = fill.share" },
        { "fill.batch", "64", "sections sent to the graphics card per frame while it fills (24 = as during upkeep)" }, };

    static String defaultFile() {
        StringBuilder out = new StringBuilder("# Photonics NH settings, read each time a shader pack is loaded.\n"
            + "# A line that is removed takes its default again. With the line preset=photonics, removed lines take the\n"
            + "# values of the original Photonics instead.\n");
        for (String[] setting : SETTINGS) out.append("\n# ").append(setting[2]).append('\n').append(setting[0]).append('=').append(setting[1]).append('\n');
        return out.toString();
    }

    // writes the settings file with every default when the game folder has none; true when it was written
    public static boolean writeDefaults(File gameDir) {
        File folder = new File(gameDir, "photonics");
        File file = new File(folder, "photonics.properties"), part = new File(folder, "photonics.properties.part");
        if (file.exists()) return false;
        try {
            folder.mkdirs();
            Files.write(part.toPath(), defaultFile().getBytes(StandardCharsets.ISO_8859_1));
            // fails when a file appeared meanwhile: it is never replaced
            Files.move(part.toPath(), file.toPath());
            return true;
        } catch (Exception e) {
            part.delete();
            return false;
        }
    }

    public static boolean bake() {
        return lampBake && blendRays > 0;
    }

    public static boolean smooth() {
        return lampSmooth && lampFade && blendRays > 0;
    }

    public static int rows() {
        return blendRays > 0 ? lampRow : 0;
    }
    // share of the light of a traced lamp that its voxels also give to the indirect rays (0: none, as Photonics):
    // surfaces a lamp does not see get its light after one bounce
    public static volatile float lampBounce;

    private Tuning() {}

    public static String load(File gameDir) {
        float intensity = 3f, radius = 0.8f, share = 0.03f, cutoff = 0.02f, colour = 0.5f, slope = 1f,
            size = 0.4f;
        int soft = LampSize.PHOTONICS_SOFT, rays = 3, rounds = 16;
        boolean fade = true, fit = false, debug = false, smooth = true, floor = true;
        float floorLevel = 0.5f;
        int places = 64;
        int row = 8, scale = 2;
        float filter = 2f, recheck = 1f;
        boolean steady = true;
        boolean carry = true, cache = true;
        float cell = 0.25f, young = 0f, lean = 1f;
        int rate = 1;
        boolean split = false;
        float bounce = 0f;
        boolean emissive = true, byArea = true;
        int areaLevel = 0;
        int lamps = 16000;
        boolean rt = false;
        int rtBudget = 24, rtAlways = 12, rtMean = 16, rtCap = 400, rtGiveUp = 0;
        boolean bake = false;
        int bakeAt = 512, bakeRoom = 64;
        float bakeSize = 0.25f;
        boolean lendPalette = true, approxPalette = true;
        int glowFrom = 100, glowTo = 281;
        boolean withRestir = true;
        int restirCap = 0;
        float fill = 0.35f, fillCap = 8f, fillGui = 0f;
        int batch = 64, recheckWithin = 0;
        String preset = "";
        File file = new File(new File(gameDir, "photonics"), "photonics.properties");
        String state = "defaults";
        if (file.isFile()) {
            Properties p = new Properties();
            try (InputStream in = new FileInputStream(file)) {
                p.load(in);
                preset = p.getProperty("preset", "").trim();
                if (PRESET_PHOTONICS.equalsIgnoreCase(preset)) {
                    radius = 0.3f;
                    share = 0.25f;
                    cutoff = 0.001f;
                    colour = 0f;
                    size = LampSize.PHOTONICS_RADIUS;
                    rays = 0;
                    rounds = 32;
                    fade = smooth = steady = carry = cache = emissive = lendPalette = approxPalette = floor = false;
                    places = row = lamps = 0;
                    scale = 1;
                    filter = recheck = lean = 0f;
                    glowFrom = 1;
                    glowTo = 0;
                }
                intensity = number(p, "lamp.intensity.per.level", intensity, 0.1f, 100f);
                radius = number(p, "lamp.radius.per.level", radius, 0.05f, 4f);
                lamps = (int) number(p, "lamps.max", lamps, 0f, 16000f);
                emissive = flag(p, "emissive.lights", emissive);
                share = number(p, "emissive.min.share", share, 0.01f, 1f);
                byArea = !"false".equalsIgnoreCase(p.getProperty("emissive.by.area", "true").trim());
                areaLevel = Math.round(number(p, "emissive.area.level", 0f, -3f, 3f));
                cutoff = number(p, "lamp.grid.cutoff", cutoff, 0.001f, 0.05f);
                colour = number(p, "lamp.colour.weight", colour, 0f, 1f);
                slope = number(p, "slope.bias", slope, 0f, 4f);
                size = number(p, "lamp.size", size, 0.01f, 0.5f);
                soft = (int) number(p, "lamp.soft.count", soft, 1f, 16f);
                rays = (int) number(p, "lamp.blend.rays", rays, 0f, 16f);
                rounds = (int) number(p, "lamp.blend.rounds", rounds, 1f, 256f);
                fade = flag(p, "lamp.fade", fade);
                bounce = number(p, "lamp.bounce", bounce, 0f, 1f);
                fit = "true".equalsIgnoreCase(p.getProperty("lamp.fit", "false").trim());
                row = (int) number(p, "lamp.row", row, 0f, 32f);
                debug = "true".equalsIgnoreCase(p.getProperty("lamp.debug", "false").trim());
                floor = flag(p, "glass.floor", floor);
                floorLevel = number(p, "glass.floor.level", floorLevel, 0f, 1f);
                smooth = flag(p, "lamp.smooth", smooth);
                places = (int) number(p, "lamp.places", places, 0f, 120f);
                scale = (int) number(p, "lamp.scale", scale, 1f, 2f);
                filter = number(p, "lamp.filter", filter, 0f, 2.5f);
                steady = flag(p, "lamp.steady", steady);
                carry = flag(p, "lamp.carry", carry);
                cache = flag(p, "lamp.cache", cache);
                lean = number(p, "lamp.share", lean, 0f, 1f);
                cell = number(p, "lamp.cache.cell", cell, 0.125f, 1f);
                young = number(p, "lamp.young", young, 0f, 10f);
                rate = (int) number(p, "lamp.rate", rate, 1f, 4f);
                split = flag(p, "lamp.split", split);
                recheck = number(p, "recheck.ms", recheck, 0f, 5f);
                rt = "true".equalsIgnoreCase(p.getProperty("lamp.rt", "false").trim());
                rtBudget = (int) number(p, "lamp.rt.rays", rtBudget, 1f, 60f);
                rtAlways = (int) number(p, "lamp.rt.fixed", rtAlways, 0f, 60f);
                rtMean = (int) number(p, "lamp.rt.frames", rtMean, 1f, 64f);
                rtCap = (int) number(p, "lamp.rt.memory", rtCap, 64f, 4096f);
                rtGiveUp = (int) number(p, "lamp.rt.fail", 0f, 0f, 1000000f);
                bake = "true".equalsIgnoreCase(p.getProperty("lamp.bake", "false").trim());
                bakeAt = (int) number(p, "lamp.bake.rounds", bakeAt, 4f, 65536f);
                bakeRoom = (int) number(p, "lamp.bake.mib", bakeRoom, 8f, 1024f);
                bakeSize = number(p, "lamp.bake.cell", bakeSize, 0.0625f, 1f);
                lendPalette = flag(p, "palette.lend", lendPalette);
                approxPalette = flag(p, "palette.approx", approxPalette);
                String glow = p.getProperty("palette.approx.glow");
                if (glow != null) {
                    // anything but a range is no id at all
                    java.util.regex.Matcher range = java.util.regex.Pattern.compile("(\\d+)\\s*-\\s*(\\d+)").matcher(glow.trim());
                    glowFrom = range.matches() ? Integer.parseInt(range.group(1)) : 1;
                    glowTo = range.matches() ? Integer.parseInt(range.group(2)) : 0;
                }
                withRestir = !"false".equalsIgnoreCase(p.getProperty("restir", "true").trim());
                restirCap = (int) number(p, "restir.lamps.max", 0f, 0f, 16000f);
                fill = number(p, "fill.share", fill, 0.1f, 0.9f);
                fillCap = number(p, "fill.cap.ms", fillCap, 1.5f, 50f);
                fillGui = number(p, "fill.gui.share", fillGui, 0f, 0.9f);
                batch = (int) number(p, "fill.batch", batch, 24f, 256f);
                recheckWithin = (int) number(p, "recheck.radius", recheckWithin, 0f, 32f);
                debugSkip = p.getProperty("debug.skip", "").replace(" ", "");
                hwTrace = "true".equalsIgnoreCase(p.getProperty("hw.trace", "false").trim());
                HwTrace.configure(HwTrace.WORLD, number(p, "hw.trace.far", 0f, 0f, 1024f), (int) number(p, "hw.trace.candidates", 64f, 1f, 256f));
                HwTrace.reach(number(p, "hw.trace.reach", 0f, 0f, 64f));
                HwTrace.minSteps((int) number(p, "hw.trace.minsteps", 0f, 0f, 1000f));
                state = file.getName();
            } catch (Exception e) {
                state = "defaults, " + file.getName() + " cannot be read: " + e;
            }
        }
        lampIntensity = intensity;
        lampRadius = radius;
        maxLamps = lamps;
        emissiveLights = emissive;
        emissiveShare = share;
        emissiveArea = byArea;
        emissiveAreaLevel = areaLevel;
        gridCutoff = cutoff;
        colourWeight = colour;
        slopeBias = slope;
        lampSize = size;
        softLamps = soft;
        blendRays = rays;
        blendRounds = rounds;
        lampFade = fade;
        lampFit = fit;
        lampRow = row;
        lampDebug = debug;
        glassFloor = floor;
        glassFloorLevel = floorLevel;
        lampSmooth = smooth;
        lampPlaces = places;
        lampScale = scale;
        lampFilter = filter;
        lampSteady = steady;
        lampCarry = carry;
        lampShare = lean;
        lampCache = cache;
        lampCacheCell = cell;
        lampYoung = young;
        lampRate = rate;
        lampSplit = split;
        recheckMs = recheck;
        lampBounce = bounce;
        lampRt = rt;
        rtRays = rtBudget;
        rtFixed = Math.min(rtAlways, rtBudget);
        rtFrames = rtMean;
        rtMemory = rtCap;
        rtFail = rtGiveUp;
        lampBake = bake;
        bakeRounds = bakeAt;
        bakeMib = bakeRoom;
        bakeCell = bakeSize;
        paletteLend = lendPalette;
        paletteApprox = approxPalette;
        paletteApproxGlowFrom = glowFrom;
        paletteApproxGlowTo = glowTo;
        restir = withRestir;
        restirLamps = restirCap;
        fillShare = fill;
        fillCapMs = fillCap;
        fillGuiShare = fillGui;
        fillBatch = batch;
        recheckRadius = recheckWithin;
        return state + (preset.isEmpty() ? "" : PRESET_PHOTONICS.equalsIgnoreCase(preset) ? " on the settings of Photonics" : ", PRESET " + preset + " IS NOT KNOWN (photonics)")
            + ": lamp intensity " + intensity + " and radius " + radius + " per light level, "
            + (lamps > 0 ? lamps + " lamps at most" : "lamp count of the pack")
            + ", emissive textures " + (emissive ? byArea ? "give light by the glowing share of a face (level " + (11 + areaLevel)
                + " at half a face, 2 less per halving)" : "give light from a share of " + share : "give no light")
            + ", grid cutoff " + cutoff + ", colour weight " + colour + ", slope bias " + slope + ", lamp size " + size
            + (rays > 0 ? " for every lamp of a place, " + rays + " per frame over " + rounds + " rounds" : " for " + soft + " lamps of a place")
            + (fade ? ", lamps fade out where the grid ends" : "") + (fit ? " and before a full node" : "")
            + (rays > 0 && row > 1 ? ", rows of up to " + row + " equal lamps are one light" : "") + (smooth && fade && rays > 0 ? ", no light stops at a border of the grid" : "") + (places > 0 ? ", " + places + " places in a node" : "")
            + (debug ? ", THE LIGHT GRID IS SHOWN INSTEAD OF THE LIGHT" : "") + (floor ? ", glass lets through what it shows" : "") + (bounce > 0f ? ", lamp bounce " + bounce : "")
            + (scale > 1 ? ", lighting pass on one pixel out of " + scale * scale : "")
            + (scale > 1 || filter > 0f ? ", lamp light averaged over " + Math.max(1f, filter) + " pixels of the pass" : "")
            + (steady ? ", histories kept by the surface" : "") + (carry ? ", rounds carried through camera moves" + (lean > 0f ? " and shared by " + lean + " in the first rounds" : "") : "")
            + (cache ? ", lamp light kept by place (cells of " + cell + ")" : "") + (young > 0f ? ", short histories averaged over " + young + " pixels" : "")
            + (rate > 1 ? ", lamps and indirect rays of a pixel traced one frame out of " + rate : "") + (split ? ", indirect rays and lamps in two passes" : "") + (recheck > 0f ? ", " + recheck + " ms a frame for cache checks when idle" : "")
            + (bake && rays > 0 ? ", lamp light kept by place (cells of " + bakeSize + ", settled after " + bakeAt + " rounds, " + bakeRoom + " MiB)" : "")
            + (rt ? ", lamp shadows asked from the graphics card (" + rtBudget + " rays a pixel, " + Math.min(rtAlways, rtBudget) + " every frame, mean of " + rtMean
                + " frames, " + rtCap + " MiB at most" + (rtGiveUp > 0 ? ", GIVEN UP AFTER " + rtGiveUp + " TRACES (lamp.rt.fail)" : "") + ")" : "")
            + (lendPalette ? ", far blocks borrow the room of near ones" : "") + (approxPalette ? ", blocks without room shown as the nearest look" : "")
            + (withRestir ? restirCap > 0 ? ", " + restirCap + " lamps with RESTIR" : "" : ", RESTIR OFF (restir=false)")
            + (fill > 0.1f ? ", the structure fills on " + fill + " of a frame (" + fillCap + " ms at most"
                + (fillGui > fill ? ", " + fillGui + " with a screen open" : "") + ")" : ", the structure fills on a tenth of a frame")
            + (batch != 24 ? ", " + batch + " sections a batch" : "");
    }

    // content of <game>/photonics/lights.json, light definitions that come on top of the pack's; null when absent
    public static String extraLights(File gameDir) {
        File file = new File(new File(gameDir, "photonics"), "lights.json");
        if (!file.isFile()) return null;
        try {
            return new String(java.nio.file.Files.readAllBytes(file.toPath()), java.nio.charset.StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean flag(Properties p, String key, boolean fallback) {
        String value = p.getProperty(key);
        return value == null ? fallback : "true".equalsIgnoreCase(value.trim());
    }

    private static float number(Properties p, String key, float fallback, float min, float max) {
        String value = p.getProperty(key);
        if (value == null) return fallback;
        try {
            return Math.max(min, Math.min(max, Float.parseFloat(value.trim())));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
