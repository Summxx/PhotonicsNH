package obs07.photonics.rt;

import java.util.Arrays;

// What a capture measured about the light of a look, before settings. Kept so cached looks need no new capture.
public final class LookFacts {

    // what a capture reads besides colours; SPECULAR: emission came from a real specular atlas, not the blank one
    public static final int EMISSION = 1, AREA = 2, SPECULAR = 4;
    public static final int MAX_MATERIALS = 64;
    private static final String[] NO_NAMES = new String[0];
    private static final int[] NO_METAS = new int[0];

    public final int measured;
    // Glow: colour of the bright texels (-1 when all is dark), surface seen in block faces
    public final int glow;
    public final float area;
    // Glow, with EMISSION: emissive share of the surface, emissive surface, mean emission, colour of the emissive texels
    public final float emissiveShare, emissiveArea, emission;
    public final int emissiveColor;
    // GlowArea, with AREA: glowing share of the strongest face, colour of the glowing texels (-1: none)
    public final float faceShare;
    public final int faceColor;
    // the blocks a tile entity borrows its look from (microblocks, shapes): registry names and metadata
    public final String[] materials;
    public final int[] materialMetas;

    public LookFacts(int measured, int glow, float area, float emissiveShare, float emissiveArea, float emission, int emissiveColor,
        float faceShare, int faceColor, String[] materials, int[] materialMetas) {
        this.measured = measured;
        this.glow = glow;
        this.area = area;
        this.emissiveShare = emissiveShare;
        this.emissiveArea = emissiveArea;
        this.emission = emission;
        this.emissiveColor = emissiveColor;
        this.faceShare = faceShare;
        this.faceColor = faceColor;
        this.materials = materials == null || materials.length == 0 ? NO_NAMES : materials;
        this.materialMetas = materials == null || materials.length == 0 ? NO_METAS : materialMetas;
    }

    // from what was read of the last capture; measured: what that reading looked at
    public static LookFacts of(Glow glow, GlowArea faces, int measured, String[] materials, int[] materialMetas) {
        return new LookFacts(measured, glow.color(), glow.area(), glow.emissiveShare(), glow.emissiveArea(), glow.emission(),
            glow.emissiveColor(), faces.share(), faces.color(), materials, materialMetas);
    }

    // whether these facts hold everything a capture reading this would measure
    public boolean covers(int measures) {
        return (measured & measures) == measures;
    }

    // the same but for the last digits of the sums and the order of the materials
    public boolean near(LookFacts o) {
        if (measured != o.measured || glow != o.glow || emissiveColor != o.emissiveColor || faceColor != o.faceColor) return false;
        if (!near(area, o.area) || !near(emissiveShare, o.emissiveShare) || !near(emissiveArea, o.emissiveArea)) return false;
        if (!near(emission, o.emission) || !near(faceShare, o.faceShare) || materials.length != o.materials.length) return false;
        for (int i = 0; i < materials.length; i++) {
            boolean found = false;
            for (int k = 0; k < materials.length && !found; k++) found = materialMetas[i] == o.materialMetas[k] && materials[i].equals(o.materials[k]);
            if (!found) return false;
        }
        return true;
    }

    private static boolean near(float a, float b) {
        return Math.abs(a - b) <= 1e-5f * Math.max(1f, Math.max(Math.abs(a), Math.abs(b)));
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof LookFacts)) return false;
        LookFacts o = (LookFacts) other;
        return measured == o.measured && glow == o.glow
            && Float.compare(area, o.area) == 0
            && Float.compare(emissiveShare, o.emissiveShare) == 0
            && Float.compare(emissiveArea, o.emissiveArea) == 0
            && Float.compare(emission, o.emission) == 0
            && emissiveColor == o.emissiveColor
            && Float.compare(faceShare, o.faceShare) == 0
            && faceColor == o.faceColor
            && Arrays.equals(materials, o.materials)
            && Arrays.equals(materialMetas, o.materialMetas);
    }

    @Override
    public int hashCode() {
        return 31 * (31 * glow + Float.floatToIntBits(area)) + Arrays.hashCode(materials);
    }

    @Override
    public String toString() {
        StringBuilder out = new StringBuilder();
        out.append("measured ").append(measured).append(", glow ").append(Integer.toHexString(glow)).append(", area ").append(area);
        out.append(", emissive ").append(emissiveShare).append('/').append(emissiveArea).append('/').append(emission).append('/')
            .append(Integer.toHexString(emissiveColor));
        out.append(", faces ").append(faceShare).append('/').append(Integer.toHexString(faceColor));
        for (int i = 0; i < materials.length; i++) out.append(i == 0 ? ", materials " : " ").append(materials[i]).append(':').append(materialMetas[i]);
        return out.toString();
    }
}
