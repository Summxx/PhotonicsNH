package obs07.photonics.runtime;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;

import org.joml.Matrix4f;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL30;

import com.gtnewhorizons.angelica.api.glstate.GLState;
import com.gtnewhorizons.angelica.glsm.GLSMAttribStack;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.texture.TextureMap;
import net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher;
import net.minecraft.client.renderer.tileentity.TileEntitySpecialRenderer;
import net.minecraft.tileentity.TileEntity;
import obs07.photonics.core.Boot;
import obs07.photonics.rt.ViewVoxels;

// Voxel model of a block that only a tile entity renderer draws: the renderer is run off screen, in a
// small framebuffer, from the six sides, and colour and depth are read back. The pose is the one of the
// moment, without partial ticks. Any error switches the capture off for good: such blocks are boxes again.
final class TesrCapture {

    static final int[] EMPTY = new int[0];

    private static final boolean ALLOWED = !"false".equalsIgnoreCase(System.getProperty("photonics.tesrCapture"));
    // two pixels per voxel
    private static final int SIZE = 32;
    private static final int WIDTH = ViewVoxels.VIEWS * SIZE;

    private int framebuffer, colorTexture, depthBuffer;
    private boolean off = !ALLOWED;
    private final ByteBuffer pixels = BufferUtils.createByteBuffer(WIDTH * SIZE * 4);
    private final FloatBuffer depths = BufferUtils.createFloatBuffer(WIDTH * SIZE);
    private final IntBuffer viewport = BufferUtils.createIntBuffer(16);
    private final FloatBuffer[] views = new FloatBuffer[ViewVoxels.VIEWS];
    private final FloatBuffer modelView = BufferUtils.createFloatBuffer(16), projection = BufferUtils.createFloatBuffer(16);
    private final Matrix4f matrix = new Matrix4f();
    private final int[] rgba = new int[WIDTH * SIZE];
    private final float[] depth = new float[WIDTH * SIZE];
    long captured, drewNothing;

    TesrCapture() {
        for (int view = 0; view < views.length; view++) {
            views[view] = BufferUtils.createFloatBuffer(16);
            views[view].put(ViewVoxels.matrix(view)).flip();
        }
    }

    boolean off() {
        return off;
    }

    private boolean proven;

    // whether a capture has shown something: only then does an empty one mean "draws nothing"
    boolean proven() {
        return proven;
    }

    // Draws one textured quad through the whole capture path. Creates the framebuffer, makes the state
    // manager build what it needs for such draws, and checks that something really comes back.
    void warmUp() {
        if (off) return;
        long before = captured;
        int[] model = capture(null, null, 0, 0, 0);
        captured = before;
        if (off) return;
        if (model == null || model == EMPTY) {
            switchOff(null, "a test quad drawn off screen did not come back", null);
        } else {
            proven = true;
        }
    }

    // null: not captured (switched off, no renderer, error); EMPTY: the renderer drew nothing solid in the
    // block; else the model, indexed x | y << 4 | z << 8. The offset is where the tile entity stands
    // relative to the block being captured: a model can reach into the block next to its own.
    int[] capture(TileEntity tile, int offsetX, int offsetY, int offsetZ) {
        if (off || tile == null) return null;
        TileEntitySpecialRenderer renderer;
        try {
            renderer = TileEntityRendererDispatcher.instance.getSpecialRenderer(tile);
        } catch (Throwable t) {
            return null;
        }
        if (renderer == null) return null;
        // a kind of tile entity that never drew anything is not rendered again
        int[] seen = classes.get(tile.getClass());
        if (seen == null) classes.put(tile.getClass(), seen = new int[2]);
        if (seen[1] == 0 && seen[0] >= EMPTY_TRIES) {
            skipped++;
            return EMPTY;
        }
        int[] model = capture(renderer, tile, offsetX, offsetY, offsetZ);
        if (model == EMPTY) seen[0]++;
        else if (model != null) seen[1]++;
        return model;
    }

    private static final int EMPTY_TRIES = 4;
    // per tile entity class: captures that showed nothing, captures that showed something
    private final java.util.IdentityHashMap<Class<?>, int[]> classes = new java.util.IdentityHashMap<>();
    long skipped;

    // the tile entity classes given up on
    String silentClasses() {
        StringBuilder out = new StringBuilder();
        int n = 0;
        for (java.util.Map.Entry<Class<?>, int[]> e : classes.entrySet()) {
            if (e.getValue()[1] != 0 || e.getValue()[0] < EMPTY_TRIES) continue;
            if (n++ < 6) out.append(n > 1 ? ", " : "").append(e.getKey().getSimpleName());
        }
        return n == 0 ? "none" : n > 6 ? out + " and " + (n - 6) + " more" : out.toString();
    }

    // renderer null: the warm up quad
    private int[] capture(TileEntitySpecialRenderer renderer, TileEntity tile, int offsetX, int offsetY, int offsetZ) {
        if (framebuffer == 0 && !create()) return null;

        for (int i = 0; i < 16 && GL11.glGetError() != GL11.GL_NO_ERROR; i++) {
            // errors left by somebody else are not ours
        }
        // everything the renderer may touch is saved through the state manager and put back below
        int previousFramebuffer = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        int previousReadFramebuffer = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        int matrixMode = GL11.glGetInteger(GL11.GL_MATRIX_MODE);
        int activeTexture = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        int attribDepth = GLSMAttribStack.getAttribDepth();
        viewport.clear();
        GL11.glGetInteger(GL11.GL_VIEWPORT, viewport);
        GLState.getModelViewMatrix(matrix).get(modelView);
        GLState.getProjectionMatrix(matrix).get(projection);
        Throwable failure = null;

        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();
        GL11.glOrtho(0, 1, 0, 1, 0, 1);
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPushMatrix();
        try {
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, framebuffer);
            GL11.glViewport(0, 0, WIDTH, SIZE);
            GL11.glDisable(GL11.GL_SCISSOR_TEST);
            GL11.glColorMask(true, true, true, true);
            GL11.glDepthMask(true);
            GL11.glClearColor(0f, 0f, 0f, 0f);
            GL11.glClearDepth(1.0);
            GL11.glClear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT);
            // unlit: what is read back is the texture times the colour the renderer sets
            GL11.glEnable(GL11.GL_DEPTH_TEST);
            GL11.glDepthFunc(GL11.GL_LEQUAL);
            GL11.glEnable(GL11.GL_ALPHA_TEST);
            GL11.glAlphaFunc(GL11.GL_GREATER, 0.1f);
            GL11.glDisable(GL11.GL_BLEND);
            GL11.glDisable(GL11.GL_LIGHTING);
            GL11.glDisable(GL11.GL_FOG);
            GL11.glEnable(GL11.GL_CULL_FACE);
            OpenGlHelper.setActiveTexture(OpenGlHelper.lightmapTexUnit);
            GL11.glDisable(GL11.GL_TEXTURE_2D);
            OpenGlHelper.setActiveTexture(OpenGlHelper.defaultTexUnit);
            GL11.glEnable(GL11.GL_TEXTURE_2D);
            for (int view = 0; view < views.length; view++) {
                GL11.glViewport(view * SIZE, 0, SIZE, SIZE);
                GL11.glMatrixMode(GL11.GL_MODELVIEW);
                GL11.glLoadMatrix(views[view]);
                GL11.glColor4f(1f, 1f, 1f, 1f);
                if (renderer != null) renderer.renderTileEntityAt(tile, offsetX, offsetY, offsetZ, 0f);
                else testQuad();
            }
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, framebuffer);
            pixels.clear();
            GL11.glReadPixels(0, 0, WIDTH, SIZE, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, pixels);
            depths.clear();
            GL11.glReadPixels(0, 0, WIDTH, SIZE, GL11.GL_DEPTH_COMPONENT, GL11.GL_FLOAT, depths);
        } catch (Throwable t) {
            failure = t;
        } finally {
            try {
                GL11.glMatrixMode(GL11.GL_MODELVIEW);
                GL11.glPopMatrix();
                GL11.glLoadMatrix(modelView);
                GL11.glMatrixMode(GL11.GL_PROJECTION);
                GL11.glPopMatrix();
                GL11.glLoadMatrix(projection);
                GL11.glMatrixMode(matrixMode);
                // also what a renderer pushed and did not pop
                for (int i = 0; i < 64 && GLSMAttribStack.getAttribDepth() > attribDepth; i++) GL11.glPopAttrib();
                GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, previousFramebuffer);
                GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, previousReadFramebuffer);
                GL11.glViewport(viewport.get(0), viewport.get(1), viewport.get(2), viewport.get(3));
                OpenGlHelper.setActiveTexture(activeTexture);
            } catch (Throwable t) {
                if (failure == null) failure = t;
            }
        }
        int error = GL11.glGetError();
        if (failure != null || error != GL11.GL_NO_ERROR) {
            switchOff(tile, failure != null ? failure.toString() : "OpenGL error 0x" + Integer.toHexString(error), failure);
            return null;
        }
        for (int i = 0; i < rgba.length; i++) {
            int o = i * 4;
            rgba[i] = (pixels.get(o) & 0xff) | (pixels.get(o + 1) & 0xff) << 8 | (pixels.get(o + 2) & 0xff) << 16
                | (pixels.get(o + 3) & 0xff) << 24;
        }
        depths.get(depth);
        int[] model = ViewVoxels.fill(SIZE, rgba, depth);
        if (model == null) {
            drewNothing++;
            // nothing ever shown: the capture probably does not work here
            if (!proven && drewNothing >= 50) {
                switchOff(null, "nothing was ever drawn in " + drewNothing + " captures", null);
                return null;
            }
            return EMPTY;
        }
        captured++;
        proven = true;
        return model;
    }

    // a square across the middle of the block, facing +Z, with the block atlas on it
    private static void testQuad() {
        Minecraft.getMinecraft().getTextureManager().bindTexture(TextureMap.locationBlocksTexture);
        Tessellator tessellator = Tessellator.instance;
        tessellator.startDrawingQuads();
        tessellator.addVertexWithUV(0.0, 0.0, 0.5, 0.0, 1.0);
        tessellator.addVertexWithUV(1.0, 0.0, 0.5, 1.0, 1.0);
        tessellator.addVertexWithUV(1.0, 1.0, 0.5, 1.0, 0.0);
        tessellator.addVertexWithUV(0.0, 1.0, 0.5, 0.0, 0.0);
        tessellator.draw();
    }

    private boolean create() {
        try {
            int previousTexture = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
            int previousFramebuffer = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
            int previousReadFramebuffer = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
            colorTexture = GL11.glGenTextures();
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, colorTexture);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, WIDTH, SIZE, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, (ByteBuffer) null);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, previousTexture);
            depthBuffer = GL30.glGenRenderbuffers();
            GL30.glBindRenderbuffer(GL30.GL_RENDERBUFFER, depthBuffer);
            GL30.glRenderbufferStorage(GL30.GL_RENDERBUFFER, GL14_DEPTH_COMPONENT24, WIDTH, SIZE);
            GL30.glBindRenderbuffer(GL30.GL_RENDERBUFFER, 0);
            framebuffer = GL30.glGenFramebuffers();
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, framebuffer);
            GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, colorTexture, 0);
            GL30.glFramebufferRenderbuffer(GL30.GL_FRAMEBUFFER, GL30.GL_DEPTH_ATTACHMENT, GL30.GL_RENDERBUFFER, depthBuffer);
            int status = GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER);
            GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, previousFramebuffer);
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, previousReadFramebuffer);
            if (status != GL30.GL_FRAMEBUFFER_COMPLETE) {
                switchOff(null, "framebuffer status 0x" + Integer.toHexString(status), null);
                return false;
            }
            return true;
        } catch (Throwable t) {
            switchOff(null, t.toString(), t);
            return false;
        }
    }

    private static final int GL14_DEPTH_COMPONENT24 = 0x81A6;

    private void switchOff(TileEntity tile, String why, Throwable failure) {
        off = true;
        String what = tile == null ? "" : " while drawing " + tile.getClass().getName();
        Boot.LOG.warn(
            "Tile entity renderer capture switched off" + what + " (" + why + "): blocks drawn only by such renderers are plain boxes from now on",
            failure);
    }

    void destroy() {
        try {
            if (framebuffer != 0) GL30.glDeleteFramebuffers(framebuffer);
            if (depthBuffer != 0) GL30.glDeleteRenderbuffers(depthBuffer);
            if (colorTexture != 0) GL11.glDeleteTextures(colorTexture);
        } catch (Throwable t) {
            // nothing more to free
        }
        framebuffer = depthBuffer = colorTexture = 0;
    }
}
