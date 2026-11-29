package obs07.photonics.rt;

// What the texels of a model say about the light it gives: the dominant hue of its bright texels, and
// how much of its surface is emissive (labPBR emission of the specular texture).
public final class Glow {

    private static final int BINS = 12;
    // texels darker than this say nothing about a light, texels less saturated than this have no hue
    private static final float DARK = 0.2f, GREY = 0.25f;
    // share of the bright texels that must have a hue for the light to take one
    private static final float COLOURED = 0.15f;

    private final double[] binWeight = new double[BINS], binR = new double[BINS], binG = new double[BINS], binB = new double[BINS];
    private double bright, coloured, allR, allG, allB;
    private final Glow emissive;
    private double area, emissiveArea, emission;

    public Glow() {
        this(true);
    }

    private Glow(boolean withEmissive) {
        emissive = withEmissive ? new Glow(false) : null;
    }

    public void clear() {
        java.util.Arrays.fill(binWeight, 0);
        java.util.Arrays.fill(binR, 0);
        java.util.Arrays.fill(binG, 0);
        java.util.Arrays.fill(binB, 0);
        bright = coloured = allR = allG = allB = 0;
        area = emissiveArea = emission = 0;
        if (emissive != null) emissive.clear();
    }

    // one texel: colour 0..1, the surface it stands for, its emission 0..1 (0: not emissive)
    public void add(float r, float g, float b, float weight, float emits) {
        area += weight;
        if (emits > 0f && emissive != null) {
            emissiveArea += weight;
            emission += weight * emits;
            emissive.add(r, g, b, weight, 0f);
        }
        float max = Math.max(r, Math.max(g, b)), min = Math.min(r, Math.min(g, b));
        if (max < DARK) return;
        float saturation = (max - min) / max;
        double w = weight * max * max;
        bright += w;
        allR += w * r / max;
        allG += w * g / max;
        allB += w * b / max;
        if (saturation < GREY) return;
        coloured += w;
        float hue;
        if (max == r) hue = (g - b) / (max - min);
        else if (max == g) hue = 2f + (b - r) / (max - min);
        else hue = 4f + (r - g) / (max - min);
        if (hue < 0f) hue += 6f;
        int bin = Math.min(BINS - 1, (int) (hue * BINS / 6f));
        double ws = w * saturation;
        binWeight[bin] += ws;
        binR[bin] += ws * r / max;
        binG[bin] += ws * g / max;
        binB[bin] += ws * b / max;
    }

    // Colour of the light as 0xRRGGBB, brightest channel at 255: the dominant hue of the bright and
    // saturated texels when there are enough of them, else the mean of the bright ones; -1 when all is dark.
    public int color() {
        if (bright <= 0) return -1;
        double r = allR, g = allG, b = allB;
        if (coloured >= COLOURED * bright) {
            int best = 0;
            for (int i = 1; i < BINS; i++) if (binWeight[i] > binWeight[best]) best = i;
            int before = (best + BINS - 1) % BINS, after = (best + 1) % BINS;
            r = binR[best] + binR[before] + binR[after];
            g = binG[best] + binG[before] + binG[after];
            b = binB[best] + binB[before] + binB[after];
        }
        double max = Math.max(r, Math.max(g, b));
        if (max <= 0) return -1;
        return (int) Math.round(r / max * 255) << 16 | (int) Math.round(g / max * 255) << 8 | (int) Math.round(b / max * 255);
    }

    // surface seen, in block faces (a full cube drawn alone has 6)
    public float area() {
        return (float) area;
    }

    public float emissiveArea() {
        return (float) emissiveArea;
    }

    // share of the surface that is emissive
    public float emissiveShare() {
        return area > 0 ? (float) (emissiveArea / area) : 0f;
    }

    // mean emission of the emissive texels, 0..1
    public float emission() {
        return emissiveArea > 0 ? (float) (emission / emissiveArea) : 0f;
    }

    // colour of the emissive texels alone, -1 when there are none or they are dark
    public int emissiveColor() {
        return emissive != null ? emissive.color() : -1;
    }
}
