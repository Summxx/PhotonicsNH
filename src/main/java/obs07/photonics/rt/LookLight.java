package obs07.photonics.rt;

import obs07.photonics.shader.LightDefs;
import obs07.photonics.shader.Tuning;

// The light of a look: what its capture measured (LookFacts), read with the settings in use.
public final class LookLight {

    // colour of the bright texels of the look (-1: not known), share of a full block's light its surface gives
    public int glow = -1;
    public float scale = 1f;
    // the light it gives whatever its level (emissive texture, material with a definition), null when none
    public LightDefs.Light light;
    // with emissive.by.area: glowing share of its strongest face (0: none) and the colour of its glowing texels
    public float share;
    public int shareColor = 0xffffff;
    // the light comes from a material the pack has a light for, from an emissive texture
    public boolean material, emissive;
    // pack id of the lamp a microblock or shape is made of (lampMaterialId), -1 when none
    public int materialId = -1;

    // with emissive.by.area: whether the light of emissive textures follows the glowing share of a face
    public static boolean byArea() {
        return Tuning.emissiveLights && Tuning.emissiveArea;
    }

    // the light of glowing faces (GlowArea.level) for a block of this level at its place, null when they give none
    public static LightDefs.Light areaLight(float share, int color, int level) {
        float at = GlowArea.level(share, Tuning.emissiveAreaLevel, level);
        return at > 0f ? LightDefs.fromLevel(at, color) : null;
    }

    // The pack id a look made of these materials carries (pack id and light level of each, level 0: no light): the
    // brightest one when every material gives light, so that the pack shades the voxels as that lamp; -1 otherwise.
    public static int lampMaterialId(int[] ids, int[] levels) {
        int id = -1, best = 0;
        for (int i = 0; i < ids.length; i++) {
            if (ids[i] < 0 || levels[i] <= 0) return -1;
            if (levels[i] > best) {
                best = levels[i];
                id = ids[i];
            }
        }
        return id;
    }

    // How much of a full block's light a smaller surface gives (area in block faces, 6 for a cube). The
    // square root keeps thin shapes such as neon tubes visible.
    public static float sizeFactor(float area) {
        return (float) Math.sqrt(Math.max(0.01f, Math.min(1f, area / 6f)));
    }

    // the light of a full lamp scaled to what an emissive surface shows (see Glow), null when too little of it is
    public static LightDefs.Light emissiveLight(float share, int color, float emission, float area) {
        if (!Tuning.emissiveLights || share < Tuning.emissiveShare) return null;
        if (color < 0) return null;
        return LightDefs.scaled(LightDefs.fromLevel(15, color), emission * sizeFactor(area));
    }

    // measures: what a capture reads now; material: strongest pack light of a material, or null;
    // packLight: the pack defines the light of the block itself
    public static LookLight of(LookFacts facts, int measures, LightDefs.Light material, boolean packLight) {
        LookLight found = new LookLight();
        found.glow = facts.glow;
        found.scale = sizeFactor(facts.area);
        if (material != null) {
            found.light = LightDefs.scaled(material, found.scale);
            found.material = true;
        } else if (byArea()) {
            // the pack's lights stay as the pack defines them
            if (!packLight) {
                boolean area = (measures & LookFacts.AREA) != 0;
                found.share = area ? facts.faceShare : 0f;
                int color = area ? facts.faceColor : -1;
                found.shareColor = color < 0 ? 0xffffff : color;
                // a block that is not lit for the game; Resolver.instanceLight() gives the light of a lit one
                found.light = areaLight(found.share, found.shareColor, 0);
                found.emissive = found.share > 0f;
            }
        } else if ((measures & LookFacts.EMISSION) != 0) {
            found.light = emissiveLight(facts.emissiveShare, facts.emissiveColor, facts.emission, facts.emissiveArea);
            found.emissive = found.light != null;
        }
        return found;
    }
}
