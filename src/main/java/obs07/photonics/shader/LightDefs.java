package obs07.photonics.shader;

import java.util.HashMap;
import java.util.Map;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

// Light definitions of a pack (ph_lights.json), indexed by the pack's block ids, plus the generic
// definition used for emitters the pack does not list.
public final class LightDefs {

    public static final class Light {

        // colour 0..1, intensity as written in the file (the shader side uses intensity / 100)
        public float r = 1f, g = 1f, b = 1f;
        public float intensity = 1f, radius = 1f, falloff = 1f;
        public boolean traced = true;

        Light copy() {
            Light l = new Light();
            l.r = r;
            l.g = g;
            l.b = b;
            l.intensity = intensity;
            l.radius = radius;
            l.falloff = falloff;
            l.traced = traced;
            return l;
        }

        // palette record value: only lights that are not traced glow through their voxels
        public int emission() {
            return emission(false);
        }

        // glow: traced lights glow too, for when no pass traces them
        public int emission(boolean glow) {
            return emission(glow ? 1f : 0f);
        }

        // glow: the share of its light a traced light also gives through its voxels (to the indirect rays)
        public int emission(float glow) {
            float scale = intensity / 100f * (traced ? glow : 1f);
            if (!(scale > 0f)) return 0;
            return unorm(r * scale) | (unorm(g * scale) << 8) | (unorm(b * scale) << 16);
        }

        private static int unorm(float v) {
            return Math.max(0, Math.min(255, Math.round(v * 255f)));
        }

        // constant term of the attenuation, and the luminance under which a light is not worth a ray
        public static final float ATTENUATION = 0.9f, THRESHOLD = 0.001f;

        // luminance of what the shader gets as the colour of the light
        public float luminance() {
            return (0.2126f * r + 0.7152f * g + 0.0722f * b) * (intensity / 100f);
        }

        // luminance at a squared distance, with the attenuation of the lighting pass
        public float luminanceAt(float distanceSquared) {
            return luminance() / (ATTENUATION + distanceSquared * falloff / radius);
        }

        // distance in blocks past which the light is under the threshold
        public float reach() {
            return (float) Math.sqrt((luminance() / THRESHOLD - ATTENUATION) * radius / falloff);
        }

        // whether a lighting pass can use it at all
        public boolean usable() {
            return intensity > 0f && radius > 0f && falloff > 0f && luminance() > THRESHOLD;
        }

        public boolean same(Light o) {
            return o == this || (o != null && r == o.r
                && g == o.g
                && b == o.b
                && intensity == o.intensity
                && radius == o.radius
                && falloff == o.falloff);
        }
    }

    public static final LightDefs EMPTY = new LightDefs();

    private final Map<Integer, Light> byPackId = new HashMap<>();
    private final Map<String, Map<String, JsonElement>> defines = new HashMap<>();
    private int unresolved;
    private String problem;

    private LightDefs() {}

    public static LightDefs parse(String text) {
        return parse(text, null);
    }

    // the file of the pack, then one whose definitions and defines come on top of it (either may be null)
    public static LightDefs parse(String pack, String extra) {
        LightDefs defs = new LightDefs();
        defs.read(pack);
        defs.fromPack = defs.byPackId.size();
        String problem = defs.problem;
        defs.problem = null;
        defs.read(extra);
        defs.extraProblem = defs.problem;
        defs.problem = problem;
        return defs;
    }

    private int fromPack;
    private String extraProblem;

    // definitions the file of the pack gave, before the extra file
    public int fromPack() {
        return fromPack;
    }

    public String extraProblem() {
        return extraProblem;
    }

    private void read(String text) {
        LightDefs defs = this;
        if (text == null) return;
        int start = text.indexOf('{');
        if (start < 0) return;
        try {
            JsonObject root = new JsonParser().parse(text.substring(start).replace('`', '"')).getAsJsonObject();
            if (root.has("defines") && root.get("defines").isJsonObject()) {
                for (Map.Entry<String, JsonElement> kind : root.getAsJsonObject("defines").entrySet()) {
                    if (!kind.getValue().isJsonObject()) continue;
                    Map<String, JsonElement> values = defs.defines.get(kind.getKey());
                    if (values == null) values = new HashMap<>();
                    for (Map.Entry<String, JsonElement> e : kind.getValue().getAsJsonObject().entrySet()) {
                        values.put(e.getKey(), e.getValue());
                    }
                    defs.defines.put(kind.getKey(), values);
                }
            }
            if (root.has("lights") && root.get("lights").isJsonObject()) {
                defs.groups(root.getAsJsonObject("lights"), new Light());
            }
        } catch (RuntimeException e) {
            defs.problem = e.toString();
        }
    }

    private void groups(JsonObject groups, Light inherited) {
        for (Map.Entry<String, JsonElement> entry : groups.entrySet()) {
            if (entry.getValue().isJsonObject()) group(entry.getValue().getAsJsonObject(), inherited);
        }
    }

    // values are inherited down the tree, child groups sit under "overrides"
    private void group(JsonObject group, Light inherited) {
        Light light = inherited.copy();
        if (group.has("color")) color(light, resolve("colors", group.get("color")));
        if (group.has("intensity")) light.intensity = number(resolve("intensities", group.get("intensity")), light.intensity);
        if (group.has("radius")) light.radius = number(resolve("radii", group.get("radius")), light.radius);
        if (group.has("falloff")) light.falloff = number(resolve("falloffs", group.get("falloff")), light.falloff);
        if (group.has("is_traced") && group.get("is_traced").isJsonPrimitive()) light.traced = group.get("is_traced").getAsBoolean();
        if (group.has("blocks") && group.get("blocks").isJsonArray()) {
            JsonArray blocks = group.getAsJsonArray("blocks");
            for (JsonElement block : blocks) {
                String name = block.isJsonPrimitive() ? block.getAsString()
                    : block.isJsonObject() && block.getAsJsonObject().has("value")
                        ? block.getAsJsonObject().get("value").getAsString()
                        : "";
                // "*N" is every block the pack's block.properties files under id N
                if (name.startsWith("*")) {
                    try {
                        byPackId.put(Integer.parseInt(name.substring(1).trim()), light);
                        continue;
                    } catch (NumberFormatException e) {
                        // counted below
                    }
                }
                unresolved++;
            }
        }
        if (group.has("overrides") && group.get("overrides").isJsonObject()) groups(group.getAsJsonObject("overrides"), light);
    }

    // "*name" refers to the defines section
    private JsonElement resolve(String kind, JsonElement value) {
        if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()) {
            String text = value.getAsString();
            if (text.startsWith("*")) {
                Map<String, JsonElement> values = defines.get(kind);
                JsonElement defined = values == null ? null : values.get(text.substring(1));
                if (defined != null) return defined;
            }
        }
        return value;
    }

    private static float number(JsonElement value, float fallback) {
        try {
            return value.getAsFloat();
        } catch (RuntimeException e) {
            return fallback;
        }
    }

    // "#rrggbb" or "rgb(r, g, b)" with components in 0..1
    private static void color(Light light, JsonElement value) {
        try {
            String text = value.getAsString().trim();
            if (text.startsWith("#") && text.length() == 7) {
                int rgb = Integer.parseInt(text.substring(1), 16);
                light.r = (rgb >> 16 & 0xff) / 255f;
                light.g = (rgb >> 8 & 0xff) / 255f;
                light.b = (rgb & 0xff) / 255f;
            } else if (text.startsWith("rgb(") && text.endsWith(")")) {
                String[] parts = text.substring(4, text.length() - 1).split(",");
                light.r = Float.parseFloat(parts[0].trim());
                light.g = Float.parseFloat(parts[1].trim());
                light.b = Float.parseFloat(parts[2].trim());
            }
        } catch (RuntimeException e) {
            // keeps the inherited colour
        }
    }

    public Light forPackId(int id) {
        return byPackId.get(id);
    }

    public int size() {
        return byPackId.size();
    }

    // block entries that are not pack ids
    public int unresolved() {
        return unresolved;
    }

    public String problem() {
        return problem;
    }

    // an emitter the pack does not describe: strength from its light level, colour from its texture
    // a copy of a light with its intensity scaled
    public static Light scaled(Light of, float factor) {
        Light light = of.copy();
        light.intensity = of.intensity * factor;
        return light;
    }

    public static Light fromLevel(int level, int rgb) {
        return fromLevel((float) level, rgb);
    }

    // a level that need not be whole (area lights)
    public static Light fromLevel(float level, int rgb) {
        Light light = new Light();
        light.r = (rgb >> 16 & 0xff) / 255f;
        light.g = (rgb >> 8 & 0xff) / 255f;
        light.b = (rgb & 0xff) / 255f;
        light.intensity = Tuning.lampIntensity * level;
        light.radius = Tuning.lampRadius * level;
        light.falloff = 0.4f;
        light.traced = true;
        return light;
    }
}
