package obs07.photonics.shader;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

// The photonics.* keys of shaders.properties and the PH_* defines derived from them.
public final class Directives {

    public enum AlphaMode {
        NONE,
        BLOCK,
        VOXEL
    }

    public enum LightingMode {
        OFF,
        BASIC,
        RESTIR
    }

    public static final String PREFIX = "photonics.";

    public Boolean enabled;
    public float renderScale = 1.0f;
    public int maxLights = 1000;
    public AlphaMode alphaMode = AlphaMode.NONE;
    public float enchantmentGlintStrength = 0.2f;
    public Boolean useSeparateHandheldRays;
    public Boolean enableGi;
    public Boolean enableBlockLight;
    public Boolean enableHandheldLight;
    public Boolean enableLightBinning;
    public Boolean voxelizeLava;
    public LightingMode lightingMode = LightingMode.BASIC;
    public int restirInitialSamples = 32;
    public int restirSpatialReuseSamples = 5;
    public float restirSpatialReuseRadius = 10.0f;
    public int restirAccumulationFrames = 32;
    public int restirDenoiserPasses = 5;
    public Boolean restirSoftShadows;
    public Boolean restirCombinedGi;
    public int maxSamples = 20;

    public final List<String> warnings = new ArrayList<>();
    // content of the pack's ph_lights.json, null when it has none
    public String lightsJson;
    // the pack's block ids for a light source of each level, see PackBlockIds
    public int[] lightLevelIds;
    // 12 bit palette masks in the sources that read the structure: widened ones, and unknown ones left
    public final java.util.concurrent.atomic.AtomicInteger masksWidened = new java.util.concurrent.atomic.AtomicInteger();
    public final java.util.concurrent.atomic.AtomicInteger masksUnknown = new java.util.concurrent.atomic.AtomicInteger();

    // programs of the pack that read the structure
    public final java.util.concurrent.atomic.AtomicInteger structureReaders = new java.util.concurrent.atomic.AtomicInteger();

    // whether every source that reads the structure accepts 13 bit palette indices. A pack with no such
    // program leaves the structure to the passes of the mod, which always do
    public boolean widePalette() {
        return masksUnknown.get() == 0 && (masksWidened.get() > 0 || structureReaders.get() == 0);
    }

    public static Directives parse(Map<?, ?> properties) {
        Directives d = new Directives();
        for (Map.Entry<?, ?> entry : properties.entrySet()) {
            String key = String.valueOf(entry.getKey()).trim();
            if (!key.startsWith(PREFIX)) continue;
            d.set(key.substring(PREFIX.length()), String.valueOf(entry.getValue()).trim());
        }
        return d;
    }

    private void set(String key, String value) {
        switch (key) {
            case "enabled":
                enabled = bool(key, value);
                break;
            case "renderScale":
                renderScale = number(key, value, renderScale);
                break;
            case "maxLights":
                maxLights = integer(key, value, maxLights, 1);
                break;
            case "alphaMode":
                try {
                    alphaMode = AlphaMode.valueOf(value.toUpperCase(Locale.ROOT));
                } catch (IllegalArgumentException e) {
                    warn(key, value);
                }
                break;
            case "enchantmentGlintStrength":
                enchantmentGlintStrength = number(key, value, enchantmentGlintStrength);
                break;
            case "useSeparateHandheldRays":
                useSeparateHandheldRays = bool(key, value);
                break;
            case "enableGi":
                enableGi = bool(key, value);
                break;
            case "enableBlockLight":
                enableBlockLight = bool(key, value);
                break;
            case "enableHandheldLight":
                enableHandheldLight = bool(key, value);
                break;
            case "enableLightBinning":
                enableLightBinning = bool(key, value);
                break;
            case "voxelizeLava":
                voxelizeLava = bool(key, value);
                break;
            case "lightingMode":
                try {
                    lightingMode = LightingMode.valueOf(value.toUpperCase(Locale.ROOT));
                } catch (IllegalArgumentException e) {
                    warn(key, value);
                }
                break;
            case "restirInitialSamples":
                restirInitialSamples = integer(key, value, restirInitialSamples, 1);
                break;
            case "restirSpatialReuseSamples":
                restirSpatialReuseSamples = integer(key, value, restirSpatialReuseSamples, 1);
                break;
            case "restirSpatialReuseRadius":
                restirSpatialReuseRadius = number(key, value, restirSpatialReuseRadius);
                break;
            case "restirAccumulationFrames":
                restirAccumulationFrames = integer(key, value, restirAccumulationFrames, 1);
                break;
            case "restirDenoiserPasses":
                restirDenoiserPasses = integer(key, value, restirDenoiserPasses, 0);
                break;
            case "restirSoftShadows":
                restirSoftShadows = bool(key, value);
                break;
            case "restirCombinedGi":
                restirCombinedGi = bool(key, value);
                break;
            case "maxSamples":
                maxSamples = integer(key, value, maxSamples, 1);
                break;
            default:
                warnings.add("unknown directive " + PREFIX + key);
        }
    }

    private void warn(String key, String value) {
        warnings.add("unexpected value '" + value + "' for " + PREFIX + key);
    }

    // the properties preprocessor expands a boolean option that is on to 1
    private Boolean bool(String key, String value) {
        if ("true".equalsIgnoreCase(value) || "1".equals(value)) return Boolean.TRUE;
        if ("false".equalsIgnoreCase(value) || "0".equals(value)) return Boolean.FALSE;
        warn(key, value);
        return null;
    }

    private float number(String key, String value, float fallback) {
        try {
            return Float.parseFloat(value);
        } catch (NumberFormatException e) {
            warn(key, value);
            return fallback;
        }
    }

    private int integer(String key, String value, int fallback, int min) {
        try {
            int parsed = Integer.parseInt(value);
            if (parsed >= min) return parsed;
        } catch (NumberFormatException e) {
            // reported below
        }
        warn(key, value);
        return fallback;
    }

    public boolean isEnabled() {
        return Boolean.TRUE.equals(enabled);
    }

    private static boolean notFalse(Boolean value) {
        return !Boolean.FALSE.equals(value);
    }

    public boolean gi() {
        return notFalse(enableGi);
    }

    public boolean blockLight() {
        return notFalse(enableBlockLight);
    }

    public boolean handheldLight() {
        return notFalse(enableHandheldLight);
    }

    public boolean lightBinning() {
        return enableLightBinning != null ? enableLightBinning : lightingMode == LightingMode.BASIC;
    }

    // keeps only the voxel structure: no lighting passes, no lights. Returns what was switched off.
    public String restrictToStructure() {
        List<String> off = new ArrayList<>();
        if (lightingMode != LightingMode.OFF) off.add("lightingMode " + lightingMode);
        if (gi()) off.add("GI");
        if (blockLight()) off.add("block light");
        if (handheldLight()) off.add("handheld light");
        lightingMode = LightingMode.OFF;
        enableGi = Boolean.FALSE;
        enableBlockLight = Boolean.FALSE;
        enableHandheldLight = Boolean.FALSE;
        enableLightBinning = Boolean.FALSE;
        return off.isEmpty() ? null : String.join(", ", off);
    }

    // keeps the voxel structure and indirect light: the basic lighting mode with every light off, so that
    // only its indirect rays are traced. Returns what was switched off or changed.
    public String restrictToGi() {
        return restrictToPasses(true, false);
    }

    // keeps the voxel structure and what the basic lighting mode gives: its indirect rays (gi), the light
    // of the lamps (lamps), or both. Returns what was switched off or changed.
    public String restrictToPasses(boolean gi, boolean lamps) {
        return restrictToPasses(gi, lamps, null);
    }

    // why: when the pack asks for another lighting mode, the reason it is not given, for the log
    public String restrictToPasses(boolean gi, boolean lamps, String why) {
        List<String> off = new ArrayList<>();
        if (lightingMode != LightingMode.BASIC) {
            off.add("lightingMode " + lightingMode + " (BASIC is used" + (why != null ? ": " + why : "") + ")");
        }
        if (gi() && !gi) off.add("indirect light");
        // lamps the pack wants lit but that are not traced glow through the indirect rays instead
        lampsGlow = gi && blockLight() && !lamps;
        if (blockLight() && !lamps) off.add(lampsGlow ? "block light (lamps glow through indirect light instead)" : "block light");
        if (handheldLight()) off.add("handheld light");
        lightingMode = LightingMode.BASIC;
        enableGi = gi;
        enableBlockLight = lamps;
        enableHandheldLight = Boolean.FALSE;
        // the lighting pass reads the light registry even with no light
        enableLightBinning = Boolean.TRUE;
        restirCombinedGi = Boolean.FALSE;
        giActive = gi;
        lampsTraced = lamps;
        restirActive = false;
        return off.isEmpty() ? null : String.join(", ", off);
    }

    // keeps the voxel structure and the lamp light of the RESTIR lighting mode, with its indirect rays (gi)
    // or without. No light binning: RESTIR draws its lights from the whole list. Returns what was switched off.
    public String restrictToRestir(boolean gi) {
        List<String> off = new ArrayList<>();
        if (gi() && !gi) off.add("indirect light");
        if (handheldLight()) off.add("handheld light");
        lightingMode = LightingMode.RESTIR;
        enableGi = gi;
        enableBlockLight = Boolean.TRUE;
        enableHandheldLight = Boolean.FALSE;
        enableLightBinning = Boolean.FALSE;
        lampsGlow = false;
        giActive = gi;
        lampsTraced = true;
        restirActive = true;
        return off.isEmpty() ? null : String.join(", ", off);
    }

    // with RESTIR and indirect light: the indirect rays go into the lamp light, the indirect pass is not drawn
    public boolean combinedGi() {
        return restirActive && giActive && Boolean.TRUE.equals(restirCombinedGi);
    }

    // denoiser draws a frame: Photonics runs at least 7 passes when the pack asks for any, plus the first one
    public int denoiserDraws() {
        return restirDenoiserPasses == 0 ? 0 : Math.max(restirDenoiserPasses, 7) + 1;
    }

    // set by restrictToPasses / restrictToRestir: the passes of indirect light, and those of lamp light, are
    // wanted for this pack, and lamp light comes from the RESTIR passes
    public boolean giActive;
    public boolean lampsTraced;
    public boolean lampsGlow;
    public boolean restirActive;

    public boolean passesActive() {
        return giActive || lampsTraced;
    }
    // the define list the pack preprocesses its sources with, and its include processor (loader objects)
    public Object environment;
    public Object includeProcessor;

    // source defines, not visible to shaders.properties
    public List<String[]> defines() {
        List<String[]> defines = new ArrayList<>();
        add(defines, "PH_RENDER_SCALE", Float.toString(renderScale));
        add(defines, "PH_MAX_LIGHTS", Integer.toString(maxLights));
        if (alphaMode != AlphaMode.NONE) add(defines, "PH_USE_TRANSPARENCY", "");
        if (alphaMode == AlphaMode.VOXEL) add(defines, "PH_FULL_TRANSPARENCY", "");
        if (gi()) add(defines, "PH_ENABLE_GI", "");
        if (blockLight()) add(defines, "PH_ENABLE_BLOCKLIGHT", "");
        if (handheldLight()) add(defines, "PH_ENABLE_HANDHELD_LIGHT", "");
        if (lightBinning()) add(defines, "PH_ENABLE_LIGHT_BINNING", "");
        if (notFalse(useSeparateHandheldRays)) add(defines, "PH_SEPARATE_HANDHELD_RAYS", "");
        add(defines, "PH_LIGHTING_MODE", Integer.toString(lightingMode.ordinal()));
        add(defines, "PH_RESTIR_INITIAL_SAMPLES", Integer.toString(restirInitialSamples));
        add(defines, "PH_RESTIR_SPATIAL_REUSE_SAMPLES", Integer.toString(restirSpatialReuseSamples));
        add(defines, "PH_RESTIR_SPATIAL_REUSE_RADIUS", Float.toString(restirSpatialReuseRadius));
        add(defines, "PH_RESTIR_ACCUMULATION_FRAMES", Integer.toString(restirAccumulationFrames));
        add(defines, "PH_RESTIR_DENOISER_PASSES", Integer.toString(restirDenoiserPasses));
        if (notFalse(restirSoftShadows)) add(defines, "PH_RESTIR_SOFT_SHADOWS", "");
        if (lightingMode == LightingMode.RESTIR && Boolean.TRUE.equals(restirCombinedGi)) {
            add(defines, "PH_RESTIR_COMBINED_GI", "");
        }
        add(defines, "PH_MAX_SAMPLES", Integer.toString(maxSamples));
        boolean hw = HwTrace.on();
        // debug.skip=hwrequest: the TLAS is asked for, the rays stay on the voxel traversal (cost of the TLAS alone)
        HwTrace.request(hw || Tuning.skip("hwrequest"));
        if (hw) add(defines, HwTrace.DEFINE, "");
        return defines;
    }

    private static void add(List<String[]> defines, String key, String value) {
        defines.add(new String[] { key, value });
    }
}
