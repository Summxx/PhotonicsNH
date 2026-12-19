package obs07.photonics.runtime;

import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.List;

import com.gtnewhorizon.gtnhlib.client.renderer.CapturingTessellator;
import com.gtnewhorizon.gtnhlib.client.renderer.TessellatorManager;
import com.gtnewhorizon.gtnhlib.client.renderer.cel.model.quad.ModelQuadViewMutable;

import net.coderbot.iris.texture.pbr.PBRTextureManager;
import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderBlocks;
import net.minecraft.client.renderer.texture.ITextureObject;
import net.minecraft.client.renderer.texture.TextureMap;
import net.minecraft.client.settings.GameSettings;
import net.minecraft.init.Blocks;
import net.minecraft.util.IIcon;
import net.minecraft.world.IBlockAccess;
import net.minecraft.world.World;
import net.minecraftforge.client.ForgeHooksClient;
import obs07.photonics.core.Boot;
import obs07.photonics.rt.Canonical;
import obs07.photonics.rt.Fingerprint;
import obs07.photonics.rt.Glow;
import obs07.photonics.rt.GlowArea;
import obs07.photonics.rt.LookFacts;
import obs07.photonics.rt.VoxelColor;
import obs07.photonics.rt.Voxelizer;
import obs07.photonics.shader.Tuning;

// Captures what the block renderers draw for one block, alone or in place in the world, and turns it
// into a 16^3 voxel model. Blocks that draw nothing that way get a plain box of their average colour.
final class ModelBuilder {

    private static final int GREY = 0x808080;
    private static final Field PASS_FIELD = passField();

    private final FakeAccess alone = new FakeAccess();
    private final WorldView view = new WorldView();
    private final Voxelizer voxelizer = new Voxelizer();
    private final Perf perf;
    private final AtlasReader atlas;
    // the specular atlas the loader builds next to the block atlas, when the pack uses one
    private final AtlasReader specular;
    private final Fingerprint fingerprint = new Fingerprint();
    private final float[] shade = new float[6];
    private boolean calibrated;
    private RenderBlocks renderer;

    // the quads of the last capture, block local
    private float[] qx = new float[256], qy = new float[256], qz = new float[256], qu = new float[256], qv = new float[256];
    private int[] qc = new int[256];
    // per quad of the last capture: a face of the block that an opaque neighbour covers
    private boolean[] qh = new boolean[64];
    private int quads;
    // faces of the block with at least one covered quad in the last capture, one bit per face (see Voxelizer.face)
    private int coveredFaces, coveredQuads;
    // where the last capture asked for its neighbours
    private IBlockAccess captureAccess;
    private int captureX, captureY, captureZ;
    private final float[] x = new float[4], y = new float[4], z = new float[4], u = new float[4], v = new float[4];
    private final int[] color = new int[4];

    int built, fallbacks, failures;
    private int logged;

    ModelBuilder(Perf perf) {
        this.perf = perf;
        atlas = new AtlasReader(false, perf);
        specular = new AtlasReader(true, perf);
    }

    void reset() {
        atlas.reset();
        specular.reset();
        calibrated = false;
        built = fallbacks = failures = 0;
        logged = 0;
    }

    // runs the first capture and the first read back of the atlas ahead of time
    void warmUp() {
        if (!calibrated) calibrate();
        try {
            if (captureAlone(Blocks.stone, 0) > 0) voxels();
        } catch (Throwable t) {
            // reported by the first real capture
        }
    }

    int atlasReads() {
        return atlas.reads;
    }

    // model of a block drawn alone, indexed x | y << 4 | z << 8; a plain box when nothing is drawn.
    // aloneQuads receives the quads of the model when the caller wants to compare later.
    int[] buildAlone(StateRegistry.State state, boolean keepQuads) {
        if (!calibrated) calibrate();
        Block block = state.block;
        int meta = state.meta;
        String reason;
        try {
            if (block.getRenderType() == -1) {
                reason = "drawn by a tile entity renderer";
            } else if (captureAlone(block, meta) > 0) {
                int[] model = voxels();
                if (model != null) {
                    built++;
                    if (keepQuads) state.aloneQuads = fingerprint.sortedQuads();
                    return model;
                }
                reason = "nothing inside the block";
            } else {
                reason = block.hasTileEntity(meta) ? "nothing drawn without its tile entity" : "nothing drawn";
            }
        } catch (Throwable t) {
            failures++;
            reason = "render failed: " + t;
        }
        fallbacks++;
        if (logged < 200) {
            logged++;
            Boot.LOG.info("No model for {}:{} drawn alone ({}), plain box until it is captured in the world", name(block), meta, reason);
            if (logged == 200) Boot.LOG.info("Further blocks without a model drawn alone are not logged");
        }
        return box(block, averageColor(block, meta, null, 0, 0, 0));
    }

    int captureAlone(Block block, int meta) {
        alone.block = block;
        alone.meta = meta;
        return capture(alone, block, Canonical.X, Canonical.Y, Canonical.Z);
    }

    // the block as drawn in the world; with neighbours hidden every face is drawn. Blocks without tile
    // entity are drawn at the canonical place, so that what depends on the position alone does not vary.
    int captureInWorld(World world, Block block, int bx, int by, int bz, boolean neighbours, boolean canonical) {
        view.set(world, bx, by, bz, neighbours, canonical);
        try {
            return capture(view, block, view.x, view.y, view.z);
        } finally {
            view.world = null;
        }
    }

    // the quads, and the faces neighbours cover: those decide which face keeps an edge voxel (see voxels())
    long fingerprint() {
        long value = fingerprint.value();
        // all covered: the faces are drawn in their own order, as with none
        if (coveredFaces == 0 || coveredQuads == quads) return value;
        long h = (value ^ coveredFaces * 0xC2B2AE3D27D4EB4FL) * 0x9E3779B97F4A7C15L;
        h ^= h >>> 31;
        return h == 0 ? 1 : h;
    }

    long[] sortedQuads() {
        return fingerprint.sortedQuads();
    }

    // voxel model of the last capture, null when no voxel was filled. A voxel on an edge belongs to two faces and
    // keeps the first one drawn: faces an opaque neighbour covers come last, so that the face that is seen has its own edges
    int[] voxels() {
        long start = System.nanoTime();
        voxelizer.begin();
        for (int pass = 0; pass < 2; pass++) {
            for (int q = 0; q < quads; q++) {
                if (qh[q] != (pass == 1)) continue;
                int o = q * 4;
                for (int i = 0; i < 4; i++) {
                    x[i] = qx[o + i];
                    y[i] = qy[o + i];
                    z[i] = qz[o + i];
                    u[i] = qu[o + i];
                    v[i] = qv[o + i];
                    color[i] = qc[o + i];
                }
                voxelizer.quad(x, y, z, u, v, color, shade, atlas);
            }
        }
        int[] model = voxelizer.filled() > 0 ? voxelizer.finish() : null;
        perf.count("voxels", System.nanoTime() - start);
        return model;
    }

    // for blocks only a tile entity renderer draws: bounds and colour as they are at that place
    private final double[] bounds = new double[6];
    private int boxColor;

    long boxInWorld(World world, Block block, int meta, int bx, int by, int bz) {
        try {
            block.setBlockBoundsBasedOnState(world, bx, by, bz);
        } catch (Throwable t) {
            // keeps the bounds the block has now
        }
        bounds[0] = block.getBlockBoundsMinX();
        bounds[1] = block.getBlockBoundsMinY();
        bounds[2] = block.getBlockBoundsMinZ();
        bounds[3] = block.getBlockBoundsMaxX();
        bounds[4] = block.getBlockBoundsMaxY();
        bounds[5] = block.getBlockBoundsMaxZ();
        boxColor = averageColor(block, meta, world, bx, by, bz);
        long h = boxColor;
        for (double bound : bounds) h = h * 31 + Math.round(bound * 16.0);
        return h == 0 ? 1 : h;
    }

    int[] boxModel() {
        if (bounds[3] > bounds[0] && bounds[4] > bounds[1] && bounds[5] > bounds[2]) {
            return Voxelizer.box(boxColor, bounds[0], bounds[1], bounds[2], bounds[3], bounds[4], bounds[5]);
        }
        return Voxelizer.cube(boxColor);
    }

    private static int[] box(Block block, int color) {
        try {
            double x1 = block.getBlockBoundsMinX(), y1 = block.getBlockBoundsMinY(), z1 = block.getBlockBoundsMinZ();
            double x2 = block.getBlockBoundsMaxX(), y2 = block.getBlockBoundsMaxY(), z2 = block.getBlockBoundsMaxZ();
            if (x2 > x1 && y2 > y1 && z2 > z1) return Voxelizer.box(color, x1, y1, z1, x2, y2, z2);
        } catch (Throwable t) {
            // full cube
        }
        return Voxelizer.cube(color);
    }

    static String name(Block block) {
        try {
            return String.valueOf(Block.blockRegistry.getNameForObject(block));
        } catch (Throwable t) {
            return block.getClass().getName();
        }
    }

    // measures the per face shading the block renderer bakes into vertex colours, on plain stone
    private void calibrate() {
        calibrated = true;
        Arrays.fill(shade, 1f);
        float[] measured = new float[6];
        boolean[] seen = new boolean[6];
        try {
            int count = captureAlone(Blocks.stone, 0);
            for (int q = 0; q < count; q++) {
                int o = q * 4;
                float ax = qx[o + 2] - qx[o], ay = qy[o + 2] - qy[o], az = qz[o + 2] - qz[o];
                float bx = qx[o + 3] - qx[o + 1], by = qy[o + 3] - qy[o + 1], bz = qz[o + 3] - qz[o + 1];
                float nx = ay * bz - az * by, ny = az * bx - ax * bz, nz = ax * by - ay * bx;
                if (nx * nx + ny * ny + nz * nz < 1e-12f) continue;
                int face = Voxelizer.face(nx, ny, nz);
                int c = qc[o];
                measured[face] = Math.max(c & 0xff, Math.max((c >> 8) & 0xff, (c >> 16) & 0xff)) / 255f;
                seen[face] = true;
            }
            if (count == 0) Boot.LOG.warn("Stone drawn alone gave no quad: block capture does not work here, models are plain boxes");
        } catch (Throwable t) {
            Boot.LOG.warn("Block capture does not work here, models are plain boxes", t);
            return;
        }
        for (int face = 0; face < 6; face++) {
            if (seen[face] && measured[face] > 0.05f) shade[face] = measured[face];
        }
        Boot.LOG.info("Face shading baked by the block renderer: {}", Arrays.toString(shade));
    }

    // draws the block into the capturing tessellator and keeps its quads, block local; returns their number
    private int capture(IBlockAccess access, Block block, int bx, int by, int bz) {
        quads = 0;
        coveredFaces = coveredQuads = 0;
        captureAccess = access;
        captureX = bx;
        captureY = by;
        captureZ = bz;
        fingerprint.begin();
        GameSettings settings = Minecraft.getMinecraft().gameSettings;
        int smoothLighting = settings.ambientOcclusion;
        CapturingTessellator tessellator = TessellatorManager.startCapturingAndGet();
        boolean stopped = false;
        try {
            // flat lighting: vertex colours then only hold the tint and a per face factor
            settings.ambientOcclusion = 0;
            tessellator.setTranslation(-bx, -by, -bz);
            // the capturing tessellator only collects quads when a drawing is ended
            tessellator.startDrawingQuads();
            draw(access, block, bx, by, bz);
            try {
                tessellator.draw();
            } catch (IllegalStateException e) {
                // the renderer ended the drawing itself
            }
            List<ModelQuadViewMutable> captured = TessellatorManager.stopCapturingToPooledQuads();
            stopped = true;
            for (int i = 0, n = captured.size(); i < n; i++) store(captured.get(i));
        } finally {
            settings.ambientOcclusion = smoothLighting;
            captureAccess = null;
            release(tessellator, stopped);
        }
        return quads;
    }

    private void store(ModelQuadViewMutable quad) {
        if ((quads + 1) * 4 > qx.length) {
            int size = qx.length * 2;
            qx = Arrays.copyOf(qx, size);
            qy = Arrays.copyOf(qy, size);
            qz = Arrays.copyOf(qz, size);
            qu = Arrays.copyOf(qu, size);
            qv = Arrays.copyOf(qv, size);
            qc = Arrays.copyOf(qc, size);
            qh = Arrays.copyOf(qh, size / 4);
        }
        int o = quads * 4;
        for (int i = 0; i < 4; i++) {
            x[i] = qx[o + i] = quad.getX(i);
            y[i] = qy[o + i] = quad.getY(i);
            z[i] = qz[o + i] = quad.getZ(i);
            u[i] = qu[o + i] = quad.getTexU(i);
            v[i] = qv[o + i] = quad.getTexV(i);
            color[i] = qc[o + i] = quad.getColor(i);
        }
        fingerprint.quad(x, y, z, u, v, color);
        qh[quads] = covered(o);
        quads++;
    }

    // a quad lying on a face of the block whose neighbour on that side is an opaque cube
    private boolean covered(int o) {
        IBlockAccess access = captureAccess;
        if (access == null) return false;
        int face = Voxelizer.boundaryFace(qx, qy, qz, o);
        if (face < 0) return false;
        int side = (face & 1) == 0 ? -1 : 1;
        try {
            Block neighbour = access.getBlock(captureX + (face < 2 ? side : 0), captureY + (face == 2 || face == 3 ? side : 0),
                captureZ + (face > 3 ? side : 0));
            if (neighbour == null || !neighbour.isOpaqueCube()) return false;
        } catch (Throwable t) {
            return false;
        }
        coveredFaces |= 1 << face;
        coveredQuads++;
        return true;
    }

    private void draw(IBlockAccess access, Block block, int bx, int by, int bz) {
        // one renderer for all captures, replaced when a block renderer threw and may have left it dirty
        RenderBlocks renderer = this.renderer;
        this.renderer = null;
        if (renderer == null) renderer = new RenderBlocks();
        renderer.blockAccess = access;
        renderer.renderAllFaces = true;
        int previousPass = ForgeHooksClient.getWorldRenderPass();
        try {
            for (int pass = 0; pass < 2; pass++) {
                if (!block.canRenderInPass(pass)) continue;
                worldRenderPass(pass);
                renderer.renderBlockByRenderType(block, bx, by, bz);
            }
            renderer.blockAccess = null;
            this.renderer = renderer;
        } finally {
            worldRenderPass(previousPass);
        }
    }

    // multi pass block renderers ask Forge which pass is being drawn
    private static void worldRenderPass(int pass) {
        if (PASS_FIELD == null) return;
        try {
            PASS_FIELD.setInt(null, pass);
        } catch (Throwable t) {
            // the pass stays as it was
        }
    }

    private static Field passField() {
        try {
            Field field = ForgeHooksClient.class.getDeclaredField("worldRenderPass");
            field.setAccessible(true);
            return field;
        } catch (Throwable t) {
            return null;
        }
    }

    // leaves the capturing tessellator clean, also after a renderer threw half way
    private static void release(CapturingTessellator tessellator, boolean stopped) {
        if (!stopped) {
            try {
                tessellator.discard();
            } catch (Throwable t) {
                // already clean
            }
            try {
                TessellatorManager.stopCapturingToPooledQuads();
            } catch (Throwable t) {
                // nothing was being captured any more
            }
        }
        try {
            tessellator.clearQuads();
            tessellator.clearPrimitives();
            tessellator.setTranslation(0, 0, 0);
        } catch (Throwable t) {
            // nothing to clear
        }
    }

    // average colour of the block's icons, at its place in the world when one is given
    int averageColor(Block block, int meta, World world, int bx, int by, int bz) {
        long r = 0, g = 0, b = 0, n = 0;
        for (int side = 0; side < 6; side++) {
            try {
                IIcon icon = null;
                if (world != null) {
                    try {
                        icon = block.getIcon(world, bx, by, bz, side);
                    } catch (Throwable t) {
                        // falls back to the icon of the metadata
                    }
                }
                if (icon == null) icon = block.getIcon(side, meta);
                if (icon == null) continue;
                int c = atlas.average(
                    Math.min(icon.getMinU(), icon.getMaxU()),
                    Math.min(icon.getMinV(), icon.getMaxV()),
                    Math.max(icon.getMinU(), icon.getMaxU()),
                    Math.max(icon.getMinV(), icon.getMaxV()),
                    false);
                if (c < 0) continue;
                r += c & 0xff;
                g += (c >> 8) & 0xff;
                b += (c >> 16) & 0xff;
                n++;
            } catch (Throwable t) {
                // some blocks have no icon without their tile entity
            }
        }
        int rgb;
        if (n > 0) {
            rgb = (int) (r / n) << 16 | (int) (g / n) << 8 | (int) (b / n);
            try {
                int tint = block.getRenderColor(meta);
                rgb = ((rgb >> 16 & 0xff) * (tint >> 16 & 0xff) / 255) << 16 | ((rgb >> 8 & 0xff) * (tint >> 8 & 0xff) / 255) << 8
                    | ((rgb & 0xff) * (tint & 0xff) / 255);
            } catch (Throwable t) {
                // untinted
            }
        } else {
            try {
                rgb = block.getMapColor(meta).colorValue;
                if (rgb == 0) rgb = GREY;
            } catch (Throwable t) {
                rgb = GREY;
            }
        }
        return VoxelColor.pack(rgb >> 16 & 0xff, rgb >> 8 & 0xff, rgb & 0xff, 127);
    }

    private final Glow glow = new Glow();
    private final GlowArea faces = new GlowArea();

    // the glowing share of the faces of the last capture, filled by glow() with emissive.by.area
    GlowArea faces() {
        return faces;
    }

    private int measured;

    // what glow() reads besides colours with the settings in use: LookFacts.EMISSION, AREA, SPECULAR
    int measures() {
        if (!Tuning.emissiveLights || !specular.usable()) return 0;
        int measures = Tuning.emissiveArea ? LookFacts.EMISSION | LookFacts.AREA : LookFacts.EMISSION;
        return specularLoaded() ? measures | LookFacts.SPECULAR : measures;
    }

    // whether the loader built a specular atlas for the block atlas: it hands out a blank texture when it did not
    private static boolean specularLoaded() {
        try {
            ITextureObject blocks = Minecraft.getMinecraft().getTextureManager().getTexture(TextureMap.locationBlocksTexture);
            PBRTextureManager loader = PBRTextureManager.INSTANCE;
            return blocks != null
                && loader.getOrLoadHolder(blocks.getGlTextureId()).getSpecularTexture() != loader.getHolder(-1).getSpecularTexture();
        } catch (Throwable t) {
            return false;
        }
    }

    // what the last glow() read
    int measured() {
        return measured;
    }

    // What the texels of the last capture say about the light the block gives. The result is reused by
    // the next call.
    Glow glow() {
        glow.clear();
        faces.clear();
        measured = measures();
        boolean emission = (measured & LookFacts.EMISSION) != 0;
        boolean area = (measured & LookFacts.AREA) != 0;
        for (int q = 0; q < quads; q++) {
            int o = q * 4;
            float ax = qx[o + 2] - qx[o], ay = qy[o + 2] - qy[o], az = qz[o + 2] - qz[o];
            float bx = qx[o + 3] - qx[o + 1], by = qy[o + 3] - qy[o + 1], bz = qz[o + 3] - qz[o + 1];
            float nx = ay * bz - az * by, ny = az * bx - ax * bz, nz = ax * by - ay * bx;
            float length = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
            if (!(length > 1e-9f)) continue;
            float unshade = 1f / Math.max(shade[Voxelizer.face(nx, ny, nz)], 0.05f);
            float r = 0, g = 0, b = 0;
            for (int i = 0; i < 4; i++) {
                r += qc[o + i] & 0xff;
                g += (qc[o + i] >> 8) & 0xff;
                b += (qc[o + i] >> 16) & 0xff;
            }
            r = Math.min(1f, r / 1020f * unshade);
            g = Math.min(1f, g / 1020f * unshade);
            b = Math.min(1f, b / 1020f * unshade);
            if (area && specular.emits(Math.min(Math.min(qu[o], qu[o + 1]), Math.min(qu[o + 2], qu[o + 3])),
                Math.min(Math.min(qv[o], qv[o + 1]), Math.min(qv[o + 2], qv[o + 3])),
                Math.max(Math.max(qu[o], qu[o + 1]), Math.max(qu[o + 2], qu[o + 3])),
                Math.max(Math.max(qv[o], qv[o + 1]), Math.max(qv[o + 2], qv[o + 3])))) {
                faces.quad(qx, qy, qz, qu, qv, o, r, g, b, atlas, specular, atlas.width(), atlas.height());
            }
            // the cross product of the diagonals is twice the area
            float weight = length / 2f / (GLOW_STEPS * GLOW_STEPS);
            for (int j = 0; j < GLOW_STEPS; j++) {
                float t = (j + 0.5f) / GLOW_STEPS;
                for (int i = 0; i < GLOW_STEPS; i++) {
                    float sx = (i + 0.5f) / GLOW_STEPS;
                    float w0 = (1 - sx) * (1 - t), w1 = sx * (1 - t), w2 = sx * t, w3 = (1 - sx) * t;
                    float tu = w0 * qu[o] + w1 * qu[o + 1] + w2 * qu[o + 2] + w3 * qu[o + 3];
                    float tv = w0 * qv[o] + w1 * qv[o + 1] + w2 * qv[o + 2] + w3 * qv[o + 3];
                    int texel = atlas.rgba(tu, tv);
                    if ((texel >>> 24) < 128) continue;
                    float emits = 0f;
                    if (emission) {
                        // labPBR: alpha 1..254 of the specular texture is emission, 255 and 0 are none
                        int a = specular.rgba(tu, tv) >>> 24;
                        if (a > 0 && a < 255) emits = a / 254f;
                    }
                    glow.add((texel & 0xff) / 255f * r, ((texel >> 8) & 0xff) / 255f * g, ((texel >> 16) & 0xff) / 255f * b, weight, emits);
                }
            }
        }
        return glow;
    }

    private static final int GLOW_STEPS = 4;

    // colour of the light a block gives off, from its icons: the dominant hue of their bright texels, as 0xRRGGBB
    int glowColor(Block block, int meta) {
        glow.clear();
        float tr = 1f, tg = 1f, tb = 1f;
        try {
            int tint = block.getRenderColor(meta);
            tr = (tint >> 16 & 0xff) / 255f;
            tg = (tint >> 8 & 0xff) / 255f;
            tb = (tint & 0xff) / 255f;
        } catch (Throwable t) {
            // untinted
        }
        for (int side = 0; side < 6; side++) {
            try {
                IIcon icon = block.getIcon(side, meta);
                if (icon == null) continue;
                for (int j = 0; j < 8; j++) {
                    for (int i = 0; i < 8; i++) {
                        int texel = atlas.rgba(
                            icon.getMinU() + (icon.getMaxU() - icon.getMinU()) * (i + 0.5f) / 8f,
                            icon.getMinV() + (icon.getMaxV() - icon.getMinV()) * (j + 0.5f) / 8f);
                        if ((texel >>> 24) < 128) continue;
                        glow.add((texel & 0xff) / 255f * tr, ((texel >> 8) & 0xff) / 255f * tg, ((texel >> 16) & 0xff) / 255f * tb, 1f, 0f);
                    }
                }
            } catch (Throwable t) {
                // no icon for this side
            }
        }
        int color = glow.color();
        return color < 0 ? 0xffffff : color;
    }
}
