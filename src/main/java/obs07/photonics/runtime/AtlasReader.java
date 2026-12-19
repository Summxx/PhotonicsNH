package obs07.photonics.runtime;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashMap;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL45;

import net.coderbot.iris.texture.pbr.PBRTextureManager;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.ITextureObject;
import net.minecraft.client.renderer.texture.TextureMap;
import obs07.photonics.core.Boot;
import obs07.photonics.core.GlSupport;
import obs07.photonics.rt.Voxelizer;
import obs07.photonics.shader.Tuning;

// Reads texels of the block atlas back from the GPU, a tile at a time.
final class AtlasReader implements Voxelizer.Texture {

    // one read back per tile: large enough for a whole sprite of the usual packs
    private static final int TILE = 64;
    private static final int WHITE = 0xffffffff;

    private final HashMap<Integer, int[]> tiles = new HashMap<>();
    // rectangles of texels (x0 | y0 << 16 | x1 << 32 | y1 << 48) and whether one of them is emissive
    private final HashMap<Long, Boolean> emitting = new HashMap<>();
    private final ByteBuffer pixels = ByteBuffer.allocateDirect(TILE * TILE * 4).order(ByteOrder.BIG_ENDIAN);
    private int atlas, width, height;
    // without glGetTextureSubImage (SDL GPU, OpenGL 4.3 and 4.4) the atlas is read through a framebuffer
    private int framebuffer;
    private boolean broken;
    // reads the specular atlas of the block atlas instead of the atlas itself
    private final boolean specular;
    private final Perf perf;
    int reads;

    AtlasReader(boolean specular, Perf perf) {
        this.specular = specular;
        this.perf = perf;
    }

    void reset() {
        tiles.clear();
        emitting.clear();
        width = 0;
        broken = false;
    }

    private boolean find() {
        if (broken) return false;
        if (width > 0) return true;
        ITextureObject texture = Minecraft.getMinecraft().getTextureManager().getTexture(TextureMap.locationBlocksTexture);
        if (texture == null) return fail("the block atlas is not loaded");
        atlas = texture.getGlTextureId();
        if (specular) {
            // the loader builds it the first time the block atlas is bound for the world: asked for here, it is there before
            try {
                atlas = PBRTextureManager.INSTANCE.getOrLoadHolder(atlas).getSpecularTexture().getGlTextureId();
            } catch (Throwable t) {
                return fail(t.toString());
            }
        }
        int previous = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, atlas);
        width = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_WIDTH);
        height = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_HEIGHT);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, previous);
        if (width <= 0 || height <= 0) return fail("the block atlas has no size");
        animated = AnimatedSprites.of(texture, specular);
        return true;
    }

    private boolean fail(String why) {
        broken = true;
        width = 0;
        if (specular) Boot.LOG.info("Emissive textures cannot be read ({}), they give no light", why);
        else Boot.LOG.warn("Block textures cannot be read back ({}), voxel models are white", why);
        return false;
    }

    // animated sprites are read from their frames, not from the atlas
    private AnimatedSprites animated;

    boolean usable() {
        return find();
    }

    int width() {
        return find() ? width : 0;
    }

    int height() {
        return find() ? height : 0;
    }

    @Override
    public int rgba(float u, float v) {
        if (!find()) return specular ? 0 : WHITE;
        return texel(Math.max(0, Math.min(width - 1, (int) (u * width))), Math.max(0, Math.min(height - 1, (int) (v * height))));
    }

    // whether a rectangle given in UV holds a texel with labPBR emission (alpha 1..254), read once per rectangle
    boolean emits(float minU, float minV, float maxU, float maxV) {
        if (!find()) return false;
        int x0 = Math.max(0, Math.min(width - 1, (int) Math.floor(minU * width + 0.01f)));
        int y0 = Math.max(0, Math.min(height - 1, (int) Math.floor(minV * height + 0.01f)));
        int x1 = Math.max(x0, Math.min(width - 1, (int) Math.ceil(maxU * width - 0.01f) - 1));
        int y1 = Math.max(y0, Math.min(height - 1, (int) Math.ceil(maxV * height - 0.01f) - 1));
        long key = x0 | (long) y0 << 16 | (long) x1 << 32 | (long) y1 << 48;
        Boolean known = emitting.get(key);
        if (known != null) return known;
        // a rectangle larger than any sprite is read as it is drawn
        boolean any = (long) (x1 - x0 + 1) * (y1 - y0 + 1) > 256 * 256;
        for (int y = y0; !any && y <= y1; y++) {
            for (int x = x0; !any && x <= x1; x++) {
                int a = texel(x, y) >>> 24;
                any = a > 0 && a < 255;
            }
        }
        if (!broken) emitting.put(key, any);
        return any;
    }

    private int texel(int x, int y) {
        int key = (x / TILE) | ((y / TILE) << 16);
        int[] tile = tiles.get(key);
        if (tile == null) {
            tile = read(x / TILE * TILE, y / TILE * TILE);
            if (tile == null) return specular ? 0 : WHITE;
            tiles.put(key, tile);
        }
        return tile[(x % TILE) + TILE * (y % TILE)];
    }

    private int[] read(int x, int y) {
        int w = Math.min(TILE, width - x), h = Math.min(TILE, height - y);
        long start = System.nanoTime();
        try {
            pixels.clear();
            pixels.limit(w * h * 4);
            // debug.skip=subimage: the framebuffer read under any OpenGL
            if (!GlSupport.textureSubImage() || Tuning.skip("subimage")) readPixels(x, y, w, h);
            else GL45.glGetTextureSubImage(atlas, 0, x, y, 0, w, h, 1, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, pixels);
            reads++;
            perf.count("atlas read", System.nanoTime() - start);
        } catch (Throwable t) {
            fail(t.toString());
            return null;
        }
        int[] tile = new int[TILE * TILE];
        for (int j = 0; j < h; j++) {
            for (int i = 0; i < w; i++) {
                int rgba = pixels.getInt((i + j * w) * 4);
                // bytes are R, G, B, A
                tile[i + TILE * j] = (rgba >>> 24) | ((rgba >>> 8) & 0xff00) | ((rgba << 8) & 0xff0000) | (rgba << 24);
            }
        }
        if (animated != null) animated.overlay(tile, TILE, x, y, w, h);
        return tile;
    }

    private void readPixels(int x, int y, int w, int h) {
        int previous = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        if (framebuffer == 0) framebuffer = GL30.glGenFramebuffers();
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, framebuffer);
        GL30.glFramebufferTexture2D(GL30.GL_READ_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, atlas, 0);
        GL11.glReadBuffer(GL30.GL_COLOR_ATTACHMENT0);
        GL11.glReadPixels(x, y, w, h, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, pixels);
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, previous);
    }

    // average colour of the opaque texels of an icon rectangle given in UV, -1 when nothing is readable;
    // with bright set, only of the texels close to the brightest one
    int average(float minU, float minV, float maxU, float maxV, boolean bright) {
        if (!find()) return -1;
        int[] texels = new int[64];
        int top = 0;
        for (int j = 0; j < 8; j++) {
            for (int i = 0; i < 8; i++) {
                int texel = rgba(minU + (maxU - minU) * (i + 0.5f) / 8f, minV + (maxV - minV) * (j + 0.5f) / 8f);
                texels[i + 8 * j] = texel;
                if ((texel >>> 24) >= 128) top = Math.max(top, luma(texel));
            }
        }
        int floor = bright ? top * 6 / 10 : 0;
        long r = 0, g = 0, b = 0, n = 0;
        for (int texel : texels) {
            if ((texel >>> 24) < 128 || luma(texel) < floor) continue;
            r += texel & 0xff;
            g += (texel >> 8) & 0xff;
            b += (texel >> 16) & 0xff;
            n++;
        }
        if (n == 0 || broken) return -1;
        return (int) (r / n) | ((int) (g / n) << 8) | ((int) (b / n) << 16);
    }

    private static int luma(int texel) {
        return ((texel & 0xff) * 54 + ((texel >> 8) & 0xff) * 183 + ((texel >> 16) & 0xff) * 19) >> 8;
    }
}
