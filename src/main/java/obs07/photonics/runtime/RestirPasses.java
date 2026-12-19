package obs07.photonics.runtime;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;

import com.google.common.collect.ImmutableSet;

import net.coderbot.iris.gl.program.Program;
import net.coderbot.iris.postprocess.FullScreenQuadRenderer;
import net.coderbot.iris.postprocess.ProgramBuildContext;
import net.coderbot.iris.rendertarget.RenderTargets;
import net.coderbot.iris.uniforms.custom.CustomUniforms;
import net.minecraft.client.Minecraft;
import obs07.photonics.hooks.ShaderHooks;
import obs07.photonics.shader.Directives;

import static obs07.photonics.runtime.RestirTargets.*;

// The passes of the RESTIR lighting mode, in the order of Photonics: sampling, the setup of the spatial reuse
// and its three passes, lighting, accumulation, the indirect pass, then the denoiser drawn several times.
// Photonics binds its seven targets for every pass and lets the reuse passes read the reservoirs they write.
// Here a pass draws into a framebuffer of the targets it writes only, and never reads a texture that
// framebuffer holds: the reuse passes swap the reservoirs with a texture of their own, and the light of the
// frame goes through one more texture before it is accumulated.
final class RestirPasses implements Passes {

    static final String[] NAMES = { "sampling", "reuse", "lighting", "accumulation", "indirect", "denoise" };

    private static final int[] FORMATS = { GL30.GL_RGBA32F, GL30.GL_RGBA16F, GL30.GL_RGBA32F, GL30.GL_RGBA32F, GL30.GL_RGBA32F, GL30.GL_R16F };
    // bytes per pixel on the graphics card: two sets, the two textures of a frame, two sets of the denoiser
    static final int PIXEL_BYTES = 2 * (16 + 8 + 16 + 16 + 16 + 2) + 2 * 16 + 2 * (8 + 2);
    // the gi images follow the size of these passes: five R32UI images of two layers
    private static final int GI_BYTES = 5 * 4 * 2;
    // what the graphics card must keep free besides
    private static final long RESERVE = 256L << 20;
    private static final int GPU_MEMORY_INFO_CURRENT_AVAILABLE_VIDMEM_NVX = 0x9049;
    private static final int GL_OUT_OF_MEMORY = 0x0505;

    private final RenderTargets renderTargets;
    private final CustomUniforms customUniforms;
    private final boolean gi;
    // draws of the denoiser a frame, 0 without it
    final int denoiserDraws;
    private Program sampling, setup, lighting, accumulation, indirect, denoising;
    private final Program[] reuse = new Program[3];
    // on SDL GPU: the image writes of the lighting pass, and the indirect pass, which only writes images
    private SdlSplit lightingWrites, indirectWrites;
    private final int[][] textures = new int[2][6];
    // the reservoirs between the reuse passes, and the light of this frame before it is accumulated
    private int reservoirs, frameLight;
    private final int[][] denoise = new int[2][2];
    // per set: framebuffers of sampling, setup, the second reuse pass, lighting and accumulation
    private final int[] samplingBuffer = new int[2], setupBuffer = new int[2], reuseBuffer = new int[2], lightingBuffer = new int[2],
        accumulationBuffer = new int[2];
    // the first and third reuse passes write the reservoirs between them
    private int betweenBuffer;
    private final int[] denoiseBuffer = new int[2];
    private int write, denoiseWrite;
    private int stage = PACK;
    private int iteration;
    private int vao, quad;
    private int width, height;
    private GpuTimer timer;
    private final FloatBuffer zero = BufferUtils.createFloatBuffer(4);
    // a reservoir that holds no light
    private final FloatBuffer empty = BufferUtils.createFloatBuffer(4);

    private RestirPasses(ProgramBuildContext context, boolean gi, int denoiserDraws) {
        this.renderTargets = context.renderTargets();
        this.customUniforms = context.customUniforms();
        this.gi = gi;
        this.denoiserDraws = denoiserDraws;
        empty.put(new float[] { -1f, 0f, 0f, 0f }).flip();
    }

    static RestirPasses build(Directives directives, ProgramBuildContext context, ImmutableSet<Integer> flipped, int dimension) {
        RestirPasses pass = new RestirPasses(context, directives.giActive, directives.denoiserDraws());
        try {
            String vertex = source(directives, ShaderHooks.GI_VERTEX, dimension);
            pass.sampling = program("photonics_restir_sampling", vertex, source(directives, ShaderHooks.RESTIR_SAMPLING, dimension), context, flipped);
            pass.setup = program("photonics_restir_setup", vertex, source(directives, ShaderHooks.RESTIR_SETUP, dimension), context, flipped);
            for (int i = 0; i < 3; i++) {
                pass.reuse[i] = program("photonics_restir_reuse" + i, vertex, source(directives, ShaderHooks.RESTIR_REUSE[i], dimension), context, flipped);
            }
            String lightingSource = source(directives, ShaderHooks.RESTIR_LIGHTING, dimension);
            SdlSplit lightingSplit = SdlSplit.of("photonics_restir_lighting", lightingSource);
            pass.lighting = LightPasses.program("photonics_restir_lighting", vertex, SdlSplit.raster(lightingSplit, lightingSource),
                context, flipped);
            // it writes the gi images only when indirect light has a pass of its own
            boolean separateGi = directives.giActive && !directives.combinedGi();
            if (separateGi && lightingSplit != null) pass.lightingWrites = lightingSplit.build(context, flipped);
            pass.accumulation = program("photonics_restir_accumulation", vertex,
                source(directives, ShaderHooks.RESTIR_ACCUMULATION, dimension), context, flipped);
            // with the indirect rays combined into the lamp light there is no indirect pass, as in Photonics
            if (separateGi) {
                String indirectSource = source(directives, ShaderHooks.GI_INDIRECT, dimension);
                SdlSplit indirectSplit = SdlSplit.of("photonics_restir_indirect", indirectSource);
                if (indirectSplit != null) pass.indirectWrites = indirectSplit.build(context, flipped);
                else pass.indirect = LightPasses.program("photonics_restir_indirect", vertex, indirectSource, context, flipped);
            }
            if (pass.denoiserDraws > 0) {
                pass.denoising = program("photonics_restir_denoising", vertex,
                    source(directives, ShaderHooks.RESTIR_DENOISING, dimension), context, flipped);
            }
            pass.createQuad();
            pass.timer = new GpuTimer(NAMES.length);
        } catch (RuntimeException | Error e) {
            pass.destroy();
            throw e;
        }
        return pass;
    }

    private static String source(Directives directives, String file, int dimension) {
        String source = ShaderHooks.restirSource(directives, file, dimension);
        if (source == null) throw new IllegalStateException("the pack did not read " + file);
        return source;
    }

    // a pass that writes no image it needs: on SDL GPU it is drawn without its image writes
    private static Program program(String name, String vertex, String fragment, ProgramBuildContext context, ImmutableSet<Integer> flipped) {
        return LightPasses.program(name, vertex, SdlSplit.raster(SdlSplit.of(name, fragment), fragment), context, flipped);
    }

    // why the targets cannot be made at this size, null when they can or when the card does not say
    static String memoryProblem(int w, int h) {
        long free = freeMemory();
        long need = (long) w * h * (PIXEL_BYTES + GI_BYTES);
        if (free < 0 || free >= need + RESERVE) return null;
        return String.format(java.util.Locale.ROOT, "not enough memory on the graphics card, %d MiB free, %d MiB needed at %dx%d", free >> 20,
            (need + RESERVE) >> 20, w, h);
    }

    // free memory of the graphics card in bytes (NVIDIA only), -1 when it is not known
    static long freeMemory() {
        while (GL11.glGetError() != GL11.GL_NO_ERROR) {
            // errors of others are not ours
        }
        int kib = GL11.glGetInteger(GPU_MEMORY_INFO_CURRENT_AVAILABLE_VIDMEM_NVX);
        if (GL11.glGetError() != GL11.GL_NO_ERROR || kib <= 0) return -1;
        return (long) kib << 10;
    }

    // corners in 0..1 on attribute 0, as the vertex shader of the passes expects
    private void createQuad() {
        FloatBuffer corners = BufferUtils.createFloatBuffer(12);
        corners.put(new float[] { 1f, 1f, 0f, 0f, 1f, 0f, 1f, 0f, 0f, 0f, 0f, 0f }).flip();
        int previousArray = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING);
        int previousBuffer = GL11.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING);
        vao = GL30.glGenVertexArrays();
        GL30.glBindVertexArray(vao);
        quad = GL15.glGenBuffers();
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, quad);
        GL15.glBufferData(GL15.GL_ARRAY_BUFFER, corners, GL15.GL_STATIC_DRAW);
        GL20.glEnableVertexAttribArray(0);
        GL20.glVertexAttribPointer(0, 3, GL11.GL_FLOAT, false, 12, 0L);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, previousBuffer);
        GL30.glBindVertexArray(previousArray);
    }

    private static int texture(int format, int w, int h, boolean linear) {
        int id = GL11.glGenTextures();
        int filter = linear ? GL11.GL_LINEAR : GL11.GL_NEAREST;
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, id);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, filter);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, filter);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, format, w, h, 0, format == GL30.GL_R16F ? GL11.GL_RED : GL11.GL_RGBA, GL11.GL_FLOAT,
            (ByteBuffer) null);
        return id;
    }

    // the texture of a target, for the set and the denoiser set given
    private int id(int target, int set, int denoiseSet) {
        if (target == NOTHING) return 0;
        if (target < PREVIOUS) return textures[set][target];
        if (target < BETWEEN) return textures[set ^ 1][target - PREVIOUS];
        if (target == BETWEEN) return reservoirs;
        if (target == FRAME_LIGHT) return frameLight;
        if (denoiserDraws == 0) return 0;
        return target < DENOISED_PREVIOUS ? denoise[denoiseSet][target - DENOISED] : denoise[denoiseSet ^ 1][target - DENOISED_PREVIOUS];
    }

    // the framebuffer of a pass for a set and a denoiser set
    private int framebuffer(int stage, int set, int denoiseSet) {
        int[] outputs = outputs(stage);
        int[] ids = new int[outputs.length];
        for (int i = 0; i < outputs.length; i++) ids[i] = id(outputs[i], set, denoiseSet);
        return framebuffer(ids);
    }

    // a framebuffer whose output location i goes to targets[i], none where it is 0
    private static int framebuffer(int... targets) {
        int id = GL30.glGenFramebuffers();
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, id);
        IntBuffer buffers = BufferUtils.createIntBuffer(targets.length);
        int attachment = 0;
        for (int target : targets) {
            if (target == 0) {
                buffers.put(GL11.GL_NONE);
                continue;
            }
            GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0 + attachment, GL11.GL_TEXTURE_2D, target, 0);
            buffers.put(GL30.GL_COLOR_ATTACHMENT0 + attachment++);
        }
        buffers.flip();
        Clears.drawBuffers(id, buffers);
        int status = GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER);
        if (status != GL30.GL_FRAMEBUFFER_COMPLETE) {
            GL30.glDeleteFramebuffers(id);
            throw new IllegalStateException("framebuffer status 0x" + Integer.toHexString(status));
        }
        return id;
    }

    private void resize(int w, int h) {
        deleteTargets();
        String memory = memoryProblem(w, h);
        if (memory != null) throw new IllegalStateException(memory);
        int previousTexture = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        int previousDraw = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        int previousRead = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        try {
            for (int[] set : textures) for (int i = 0; i < set.length; i++) set[i] = texture(FORMATS[i], w, h, false);
            reservoirs = texture(FORMATS[R], w, h, false);
            frameLight = texture(FORMATS[L], w, h, false);
            if (denoiserDraws > 0) {
                // the pack reads the denoised light filtered, as Photonics makes these two
                for (int[] set : denoise) {
                    set[0] = texture(GL30.GL_RGBA16F, w, h, true);
                    set[1] = texture(GL30.GL_R16F, w, h, true);
                }
            }
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, previousTexture);
            GL11.glColorMask(true, true, true, true);
            for (int s = 0; s < 2; s++) {
                samplingBuffer[s] = framebuffer(SAMPLING, s, 0);
                setupBuffer[s] = framebuffer(SETUP, s, 0);
                reuseBuffer[s] = framebuffer(REUSE1, s, 0);
                lightingBuffer[s] = framebuffer(LIGHTING, s, 0);
                accumulationBuffer[s] = framebuffer(ACCUMULATION, s, 0);
                // nothing is read before it is written once
                clear(samplingBuffer[s], 0, 1, 2);
                clear(setupBuffer[s], 5);
                clear(accumulationBuffer[s], 3, 4);
            }
            betweenBuffer = framebuffer(REUSE0, 0, 0);
            clear(betweenBuffer, 2);
            clear(lightingBuffer[0], 3);
            if (denoiserDraws > 0) {
                for (int s = 0; s < 2; s++) {
                    denoiseBuffer[s] = framebuffer(DENOISE, 0, s);
                    clear(denoiseBuffer[s], 0, 1);
                }
            }
        } finally {
            GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, previousDraw);
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, previousRead);
        }
        int error = GL11.glGetError();
        if (error == GL_OUT_OF_MEMORY) throw new IllegalStateException("out of memory on the graphics card at " + w + "x" + h);
        width = w;
        height = h;
    }

    // draw buffers of a framebuffer to zero, the reservoirs to no light (output location 2)
    private void clear(int framebuffer, int... locations) {
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, framebuffer);
        for (int location : locations) Clears.color(location, location == R ? empty : zero);
    }

    @Override
    public boolean gi() {
        return gi;
    }

    @Override
    public boolean lamps() {
        return true;
    }

    @Override
    public boolean restir() {
        return true;
    }

    @Override
    public String[] names() {
        return NAMES;
    }

    @Override
    public GpuTimer timer() {
        return timer;
    }

    @Override
    public int width() {
        return width;
    }

    @Override
    public int height() {
        return height;
    }

    // the iteration of the denoiser being drawn, for its uniform
    int iteration() {
        return iteration;
    }

    @Override
    public int texture(int index, boolean previous) {
        return width == 0 ? 0 : id(target(stage, index, previous), write, denoiseWrite);
    }

    @Override
    public boolean prepare() {
        int w = renderTargets.getCurrentWidth(), h = renderTargets.getCurrentHeight();
        if (w == width && h == height) return false;
        resize(w, h);
        return true;
    }

    private void draw(int stage, Program program, int framebuffer) {
        // before use(): that is where the samplers read their texture
        this.stage = stage;
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, framebuffer);
        program.use();
        customUniforms.push(program);
        GL11.glDrawArrays(GL11.GL_TRIANGLE_STRIP, 0, 4);
    }

    // the image writes of a pass on SDL GPU, run before it is drawn
    private void writes(int stage, SdlSplit split) {
        // before the dispatch, which uses the program: that is where the samplers read their texture
        this.stage = stage;
        split.dispatch(width, height, customUniforms);
    }

    // draws the passes; called where the pack's deferred programs are about to run
    @Override
    public void render() {
        while (GL11.glGetError() != GL11.GL_NO_ERROR) {
            // errors of others are not ours
        }
        Engine engine = Engine.INSTANCE;
        GL11.glDisable(GL11.GL_BLEND);
        GL11.glDisable(GL11.GL_ALPHA_TEST);
        FullScreenQuadRenderer.INSTANCE.begin();
        try {
            GL30.glBindVertexArray(vao);
            // what was written last frame becomes the previous set
            write ^= 1;
            GL11.glViewport(0, 0, width, height);
            GL11.glColorMask(true, true, true, true);
            // the passes leave the pixels out of the world as they are: those must not keep an old frame
            clear(samplingBuffer[write], 0, 1, 2);
            clear(setupBuffer[write], 5);
            clear(betweenBuffer, 2);
            timer.begin();
            engine.frames.mark("ph sampling");
            draw(SAMPLING, sampling, samplingBuffer[write]);
            timer.mark();
            engine.frames.mark("ph reuse");
            draw(SETUP, setup, setupBuffer[write]);
            draw(REUSE0, reuse[0], betweenBuffer);
            draw(REUSE1, reuse[1], reuseBuffer[write]);
            draw(REUSE2, reuse[2], betweenBuffer);
            timer.mark();
            engine.frames.mark("ph lighting");
            if (lightingWrites != null) writes(LIGHTING, lightingWrites);
            draw(LIGHTING, lighting, lightingBuffer[write]);
            timer.mark();
            engine.frames.mark("ph accumulation");
            draw(ACCUMULATION, accumulation, accumulationBuffer[write]);
            timer.mark();
            if (indirect != null) {
                // the indirect pass has no colour output: it writes the pack's buffer as an image
                engine.frames.mark("ph indirect");
                GL11.glColorMask(false, false, false, false);
                draw(INDIRECT, indirect, betweenBuffer);
                GL11.glColorMask(true, true, true, true);
                if (renderTargets.getRenderTargetCount() > 15) renderTargets.get(15).markBothDirty();
            } else if (indirectWrites != null) {
                engine.frames.mark("ph indirect");
                writes(INDIRECT, indirectWrites);
                if (renderTargets.getRenderTargetCount() > 15) renderTargets.get(15).markBothDirty();
            }
            timer.mark();
            if (denoising != null) {
                engine.frames.mark("ph denoise");
                for (iteration = -1; iteration < denoiserDraws - 1; iteration++) {
                    denoiseWrite ^= 1;
                    draw(DENOISE, denoising, denoiseBuffer[denoiseWrite]);
                }
            }
            timer.mark();
            engine.frames.mark("deferred");
        } finally {
            stage = PACK;
            GL11.glColorMask(true, true, true, true);
            Program.unbind();
            FullScreenQuadRenderer.end();
            Minecraft.getMinecraft().getFramebuffer().bindFramebuffer(true);
        }
        int error = GL11.glGetError();
        if (error != GL11.GL_NO_ERROR) throw new IllegalStateException("OpenGL error 0x" + Integer.toHexString(error));
    }

    private static void deleteFramebuffers(int[] ids) {
        for (int i = 0; i < ids.length; i++) {
            if (ids[i] != 0) GL30.glDeleteFramebuffers(ids[i]);
            ids[i] = 0;
        }
    }

    private static void deleteTextures(int[] ids) {
        for (int i = 0; i < ids.length; i++) {
            if (ids[i] != 0) GL11.glDeleteTextures(ids[i]);
            ids[i] = 0;
        }
    }

    private void deleteTargets() {
        for (int[] ids : new int[][] { samplingBuffer, setupBuffer, reuseBuffer, lightingBuffer, accumulationBuffer, denoiseBuffer }) {
            deleteFramebuffers(ids);
        }
        if (betweenBuffer != 0) GL30.glDeleteFramebuffers(betweenBuffer);
        betweenBuffer = 0;
        for (int[] set : textures) deleteTextures(set);
        for (int[] set : denoise) deleteTextures(set);
        if (reservoirs != 0) GL11.glDeleteTextures(reservoirs);
        if (frameLight != 0) GL11.glDeleteTextures(frameLight);
        reservoirs = frameLight = 0;
        width = height = 0;
    }

    @Override
    public void destroy() {
        deleteTargets();
        if (timer != null) timer.destroy();
        timer = null;
        for (Program program : new Program[] { sampling, setup, reuse[0], reuse[1], reuse[2], lighting, accumulation, indirect, denoising }) {
            if (program != null) program.destroy();
        }
        sampling = setup = lighting = accumulation = indirect = denoising = null;
        reuse[0] = reuse[1] = reuse[2] = null;
        if (lightingWrites != null) lightingWrites.destroy();
        if (indirectWrites != null) indirectWrites.destroy();
        lightingWrites = indirectWrites = null;
        if (vao != 0) GL30.glDeleteVertexArrays(vao);
        if (quad != 0) GL15.glDeleteBuffers(quad);
        vao = quad = 0;
    }
}
