package obs07.photonics.shader;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.Properties;

// Settings read from <game>/photonics/photonics.properties each time a pack is loaded.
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
    public static volatile float lampCacheCell = 0.25f;
    // reach, in pixels of the lighting pass, of the average a pixel with a short history gets (see Upsample); 0: none
    public static volatile float lampYoung;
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
        float intensity = 3f, radius = 0.3f, share = 0.25f, cutoff = 0.001f, colour = 0f, slope = 1f,
            size = LampSize.PHOTONICS_RADIUS;
        int soft = LampSize.PHOTONICS_SOFT, rays = 0, rounds = 32;
        boolean fade = false, fit = false, debug = false, smooth = false;
        int places = 0;
        int row = 0, scale = 1;
        float filter = 0f, recheck = 0f;
        boolean steady = false;
        boolean carry = false, cache = false;
        float cell = 0.25f, young = 0f, lean = 0f;
        float bounce = 0f;
        boolean emissive = false, byArea = true;
        int areaLevel = 0;
        int lamps = 0;
        boolean rt = false;
        int rtBudget = 24, rtAlways = 12, rtMean = 16, rtCap = 400, rtGiveUp = 0;
        boolean bake = false;
        int bakeAt = 512, bakeRoom = 64;
        float bakeSize = 0.25f;
        boolean lendPalette = false, approxPalette = false;
        int glowFrom = 1, glowTo = 0;
        boolean withRestir = true;
        int restirCap = 0;
        File file = new File(new File(gameDir, "photonics"), "photonics.properties");
        String state = "defaults";
        if (file.isFile()) {
            Properties p = new Properties();
            try (InputStream in = new FileInputStream(file)) {
                p.load(in);
                intensity = number(p, "lamp.intensity.per.level", intensity, 0.1f, 100f);
                radius = number(p, "lamp.radius.per.level", radius, 0.05f, 4f);
                lamps = (int) number(p, "lamps.max", 0f, 0f, 16000f);
                emissive = "true".equalsIgnoreCase(p.getProperty("emissive.lights", "false").trim());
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
                fade = "true".equalsIgnoreCase(p.getProperty("lamp.fade", "false").trim());
                bounce = number(p, "lamp.bounce", bounce, 0f, 1f);
                fit = "true".equalsIgnoreCase(p.getProperty("lamp.fit", "false").trim());
                row = (int) number(p, "lamp.row", row, 0f, 32f);
                debug = "true".equalsIgnoreCase(p.getProperty("lamp.debug", "false").trim());
                smooth = "true".equalsIgnoreCase(p.getProperty("lamp.smooth", "false").trim());
                places = (int) number(p, "lamp.places", places, 0f, 120f);
                scale = (int) number(p, "lamp.scale", scale, 1f, 2f);
                filter = number(p, "lamp.filter", filter, 0f, 2.5f);
                steady = "true".equalsIgnoreCase(p.getProperty("lamp.steady", "false").trim());
                carry = "true".equalsIgnoreCase(p.getProperty("lamp.carry", "false").trim());
                cache = "true".equalsIgnoreCase(p.getProperty("lamp.cache", "false").trim());
                lean = number(p, "lamp.share", lean, 0f, 1f);
                cell = number(p, "lamp.cache.cell", cell, 0.125f, 1f);
                young = number(p, "lamp.young", young, 0f, 10f);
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
                lendPalette = "true".equalsIgnoreCase(p.getProperty("palette.lend", "false").trim());
                approxPalette = "true".equalsIgnoreCase(p.getProperty("palette.approx", "false").trim());
                String glow = p.getProperty("palette.approx.glow", "").trim();
                java.util.regex.Matcher range = java.util.regex.Pattern.compile("(\\d+)\\s*-\\s*(\\d+)").matcher(glow);
                if (range.matches()) {
                    glowFrom = Integer.parseInt(range.group(1));
                    glowTo = Integer.parseInt(range.group(2));
                }
                withRestir = !"false".equalsIgnoreCase(p.getProperty("restir", "true").trim());
                restirCap = (int) number(p, "restir.lamps.max", 0f, 0f, 16000f);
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
        return state + ": lamp intensity " + intensity + " and radius " + radius + " per light level, "
            + (lamps > 0 ? lamps + " lamps at most" : "lamp count of the pack")
            + ", emissive textures " + (emissive ? byArea ? "give light by the glowing share of a face (level " + (11 + areaLevel)
                + " at half a face, 2 less per halving)" : "give light from a share of " + share : "give no light")
            + ", grid cutoff " + cutoff + ", colour weight " + colour + ", slope bias " + slope + ", lamp size " + size
            + (rays > 0 ? " for every lamp of a place, " + rays + " per frame over " + rounds + " rounds" : " for " + soft + " lamps of a place")
            + (fade ? ", lamps fade out where the grid ends" : "") + (fit ? " and before a full node" : "")
            + (rays > 0 && row > 1 ? ", rows of up to " + row + " equal lamps are one light" : "") + (smooth && fade && rays > 0 ? ", no light stops at a border of the grid" : "") + (places > 0 ? ", " + places + " places in a node" : "")
            + (debug ? ", THE LIGHT GRID IS SHOWN INSTEAD OF THE LIGHT" : "") + (bounce > 0f ? ", lamp bounce " + bounce : "")
            + (scale > 1 ? ", lighting pass on one pixel out of " + scale * scale : "")
            + (scale > 1 || filter > 0f ? ", lamp light averaged over " + Math.max(1f, filter) + " pixels of the pass" : "")
            + (steady ? ", histories kept by the surface" : "") + (carry ? ", rounds carried through camera moves" + (lean > 0f ? " and shared by " + lean + " in the first rounds" : "") : "")
            + (cache ? ", lamp light kept by place (cells of " + cell + ")" : "") + (young > 0f ? ", short histories averaged over " + young + " pixels" : "") + (recheck > 0f ? ", " + recheck + " ms a frame for cache checks when idle" : "")
            + (bake && rays > 0 ? ", lamp light kept by place (cells of " + bakeSize + ", settled after " + bakeAt + " rounds, " + bakeRoom + " MiB)" : "")
            + (rt ? ", lamp shadows asked from the graphics card (" + rtBudget + " rays a pixel, " + Math.min(rtAlways, rtBudget) + " every frame, mean of " + rtMean
                + " frames, " + rtCap + " MiB at most" + (rtGiveUp > 0 ? ", GIVEN UP AFTER " + rtGiveUp + " TRACES (lamp.rt.fail)" : "") + ")" : "")
            + (lendPalette ? ", far blocks borrow the room of near ones" : "") + (approxPalette ? ", blocks without room shown as the nearest look" : "")
            + (withRestir ? restirCap > 0 ? ", " + restirCap + " lamps with RESTIR" : "" : ", RESTIR OFF (restir=false)");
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
