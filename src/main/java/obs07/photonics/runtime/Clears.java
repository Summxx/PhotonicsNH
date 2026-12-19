package obs07.photonics.runtime;

import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.HashMap;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;

import com.gtnewhorizons.angelica.glsm.backend.BackendManager;

// Clears one output of the bound framebuffer. SDL GPU has no glClearBuffer: there the output is cleared alone
// with glClear, so the draw buffers of each framebuffer are kept here.
final class Clears {

    private static final HashMap<Integer, int[]> drawBuffers = new HashMap<>();
    private static final FloatBuffer previousColor = BufferUtils.createFloatBuffer(16);

    private Clears() {}

    static void drawBuffers(int framebuffer, IntBuffer buffers) {
        int[] copy = new int[buffers.remaining()];
        for (int i = 0; i < copy.length; i++) copy[i] = buffers.get(buffers.position() + i);
        drawBuffers.put(framebuffer, copy);
        GL20.glDrawBuffers(buffers);
    }

    static void color(int location, FloatBuffer value) {
        if (!BackendManager.RENDER_BACKEND.isSDLGPU()) {
            GL30.glClearBuffer(GL11.GL_COLOR, location, value);
            return;
        }
        int[] buffers = drawBuffers.get(GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING));
        if (buffers == null || location >= buffers.length) return;
        IntBuffer one = BufferUtils.createIntBuffer(buffers.length);
        for (int i = 0; i < buffers.length; i++) one.put(i == location ? buffers[i] : GL11.GL_NONE);
        one.flip();
        GL20.glDrawBuffers(one);
        one.clear();
        one.put(buffers).flip();
        previousColor.clear();
        GL11.glGetFloat(GL11.GL_COLOR_CLEAR_VALUE, previousColor);
        GL11.glClearColor(value.get(0), value.get(1), value.get(2), value.get(3));
        GL11.glClear(GL11.GL_COLOR_BUFFER_BIT);
        GL11.glClearColor(previousColor.get(0), previousColor.get(1), previousColor.get(2), previousColor.get(3));
        GL20.glDrawBuffers(one);
    }
}
