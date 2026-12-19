package obs07.photonics.runtime;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.function.Supplier;

import org.lwjgl.BufferUtils;

import com.gtnewhorizons.angelica.glsm.backend.BackendManager;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;

import com.google.common.collect.ImmutableSet;

import net.coderbot.iris.gl.program.ComputeProgram;
import net.coderbot.iris.gl.program.Program;
import net.coderbot.iris.gl.program.ProgramBuilder;
import net.coderbot.iris.gl.program.ProgramSamplers;
import net.coderbot.iris.gl.state.FogMode;
import net.coderbot.iris.pipeline.WorldRenderingPipeline;
import net.coderbot.iris.postprocess.FullScreenQuadRenderer;
import net.coderbot.iris.postprocess.ProgramBuildContext;
import net.coderbot.iris.rendertarget.RenderTargets;
import net.coderbot.iris.samplers.IrisImages;
import net.coderbot.iris.samplers.IrisSamplers;
import net.coderbot.iris.features.FeatureFlags;
import net.coderbot.iris.uniforms.CommonUniforms;
import net.coderbot.iris.uniforms.custom.CustomUniforms;
import net.minecraft.client.Minecraft;
import obs07.photonics.core.Boot;
import obs07.photonics.hooks.RenderHooks;
import obs07.photonics.hooks.ShaderHooks;
import obs07.photonics.shader.Directives;
import obs07.photonics.shader.HalfRes;
import obs07.photonics.shader.Tuning;
import obs07.photonics.shader.Upsample;

// The passes of the basic lighting mode. The lighting pass traces the indirect rays into the gi images
// and, when lamps are traced, the light of the lamps into its own targets; the indirect pass reads the gi
// images back into the buffer the pack takes its indirect light from. Both are built like a deferred
// program of the pack, and drawn into a framebuffer of their own.
final class LightPasses implements Passes {

    static final String[] NAMES = { "lighting", "rays", "lamps", "indirect", "spread" };
    // targets of the lighting pass in the order of its outputs: position, normal, and with lamps direct, direct_soft
    private static final int[] FORMATS = { GL30.GL_RGBA32F, GL30.GL_RGBA16F, GL30.GL_RGBA16F, GL30.GL_RGBA32F };

    private final RenderTargets renderTargets;
    private final CustomUniforms customUniforms;
    final boolean gi, lamps;
    // the graphics card traces the lamp shadows: the lighting pass leaves the lamps to a pass of their own,
    // drawn after the trace into the lamp targets of the set; place, face and mask are shared with the trace
    final boolean rt;
    private Program lighting, indirect, spread, lampPass;
    // lamp.split: the indirect rays alone, drawn before the lighting pass, which then traces the lamps alone
    private Program indirectRays;
    // on SDL GPU: the image writes of the lighting pass, and the indirect pass, which only writes images
    private SdlSplit lightingWrites, indirectWrites;
    private final int[] lampBuffers = new int[2];
    private int[] shared;
    // screen pixels per pixel of the lighting pass along an axis, and the pass that takes its lamp light to
    // the screen: its framebuffer and two targets, at screen size
    final int scale;
    private int screenBuffer;
    private final int[] screen = new int[2];
    // which of its screen pixels a pixel of the lighting pass stands for, this frame and the one before
    private final org.joml.Vector2i offset = new org.joml.Vector2i(), previousOffset = new org.joml.Vector2i(),
        fullSize = new org.joml.Vector2i();
    // with lamps there are two sets: the one being written and the one of the previous frame
    private final int[] framebuffers;
    private final int[][] textures;
    private int write;
    private int vao, quad;
    private int width, height;
    private GpuTimer timer;
    private final FloatBuffer zero = BufferUtils.createFloatBuffer(4);

    private LightPasses(ProgramBuildContext context, boolean gi, boolean lamps, int scale, boolean rt) {
        this.renderTargets = context.renderTargets();
        this.customUniforms = context.customUniforms();
        this.gi = gi;
        this.lamps = lamps;
        this.scale = scale;
        this.rt = rt;
        this.framebuffers = new int[lamps ? 2 : 1];
        this.textures = new int[framebuffers.length][lamps ? 4 : 2];
    }

    static LightPasses build(Directives directives, ProgramBuildContext context, ImmutableSet<Integer> flipped, int dimension) {
        RenderHooks.forgetCacheFailure();
        LightPasses pass = sized(directives, context, flipped, dimension);
        if (RenderHooks.cacheFailed() && !ShaderHooks.cacheBlocked()) {
            Boot.LOG.warn("The lighting pass has no image unit left for the lamp cache: built again without it");
            ShaderHooks.blockCache();
            pass.destroy();
            pass = sized(directives, context, flipped, dimension);
        }
        return pass;
    }

    private static LightPasses sized(Directives directives, ProgramBuildContext context, ImmutableSet<Integer> flipped, int dimension) {
        boolean gi = directives.giActive, lamps = directives.lampsTraced;
        // the settings shape the pass sources, and these are built before the engine reads them for the pack
        Tuning.load(Minecraft.getMinecraft().mcDataDir);
        // the smaller lighting pass and the pass that spreads it only make sense for the blend of the mod
        boolean blend = lamps && Tuning.blendRays > 0;
        int scale = blend ? Tuning.lampScale : 1;
        boolean spread = blend && (scale > 1 || Tuning.lampFilter > 0f);
        if (lamps && Engine.INSTANCE.rays.ready(blend)) {
            try {
                return build(directives, context, flipped, dimension, spread ? scale : 1, spread, true, false);
            } catch (RuntimeException | Error e) {
                Engine.INSTANCE.rays.fail("the passes around its trace could not be built", e, false);
            }
        }
        if (spread) {
            try {
                return drawn(directives, context, flipped, dimension, scale, true);
            } catch (RuntimeException | Error e) {
                Boot.LOG.warn("The smaller lighting pass or the pass that spreads it could not be built, lamps are traced at full size: {}", e.toString());
            }
        }
        return drawn(directives, context, flipped, dimension, 1, false);
    }

    // the lighting pass that traces the lamps itself: in two programs with lamp.split, else (or when those fail) in one
    private static LightPasses drawn(Directives directives, ProgramBuildContext context, ImmutableSet<Integer> flipped, int dimension,
        int scale, boolean spread) {
        if (Tuning.lampSplit && directives.giActive && directives.lampsTraced && !BackendManager.RENDER_BACKEND.isSDLGPU()) {
            try {
                return build(directives, context, flipped, dimension, scale, spread, false, true);
            } catch (RuntimeException | Error e) {
                Boot.LOG.warn("lamp.split: the two lighting passes could not be built, one pass instead: {}", e.toString());
            }
        }
        return build(directives, context, flipped, dimension, scale, spread, false, false);
    }

    private static LightPasses build(Directives directives, ProgramBuildContext context, ImmutableSet<Integer> flipped, int dimension,
        int scale, boolean spread, boolean rt, boolean split) {
        boolean gi = directives.giActive, lamps = directives.lampsTraced;
        String vertex = ShaderHooks.passSource(directives, ShaderHooks.GI_VERTEX, dimension);
        String lightingSource = ShaderHooks.passSource(directives, ShaderHooks.GI_LIGHTING, dimension, scale,
            rt ? ShaderHooks.PLACE : split ? ShaderHooks.LAMPS_ALONE : ShaderHooks.WHOLE);
        String raySource = split ? ShaderHooks.passSource(directives, ShaderHooks.GI_LIGHTING, dimension, scale, ShaderHooks.INDIRECT_ALONE) : "";
        if (split && (raySource == null || !raySource.contains("sample_indirect"))) {
            throw new IllegalStateException("the pass of the indirect rays alone has no indirect rays");
        }
        String lampSource = rt ? ShaderHooks.passSource(directives, ShaderHooks.GI_LIGHTING, dimension, scale, ShaderHooks.LAMPS) : "";
        if (rt && (lightingSource == null || lampSource == null || !lightingSource.contains("ph_rt_place") || !lampSource.contains("ph_rt_mask"))) {
            throw new IllegalStateException("the statements of the lighting pass the trace takes the place of were not found");
        }
        String indirectSource = gi ? ShaderHooks.passSource(directives, ShaderHooks.GI_INDIRECT, dimension) : "";
        if (vertex == null || lightingSource == null || indirectSource == null) {
            throw new IllegalStateException("the pack did not read the pass files");
        }
        if (scale > 1 && !HalfRes.applies(ShaderHooks.passSource(directives, ShaderHooks.GI_LIGHTING, dimension, 1))) {
            throw new IllegalStateException("the statements of the lighting pass that place a pixel were not found");
        }
        LightPasses pass = new LightPasses(context, gi, lamps, scale, rt);
        try {
            SdlSplit lightingSplit = SdlSplit.of("photonics_lighting", lightingSource);
            pass.lighting = program("photonics_lighting", vertex, SdlSplit.raster(lightingSplit, lightingSource), context, flipped);
            // it writes the gi images only with indirect light
            if (gi && lightingSplit != null) pass.lightingWrites = lightingSplit.build(context, flipped);
            if (split) pass.indirectRays = program("photonics_indirect_rays", vertex, raySource, context, flipped);
            if (rt) pass.lampPass = program("photonics_lamps", vertex, SdlSplit.raster(SdlSplit.of("photonics_lamps", lampSource), lampSource),
                context, flipped);
            SdlSplit indirectSplit = gi ? SdlSplit.of("photonics_indirect", indirectSource) : null;
            if (indirectSplit != null) pass.indirectWrites = indirectSplit.build(context, flipped);
            else if (gi) pass.indirect = program("photonics_indirect", vertex, indirectSource, context, flipped);
            if (spread) pass.spread = program("photonics_spread", vertex, Upsample.source(scale, Tuning.lampFilter, Tuning.lampYoung), context, flipped);
            pass.createQuad();
            pass.timer = new GpuTimer(NAMES.length);
        } catch (RuntimeException | Error e) {
            pass.destroy();
            throw e;
        }
        return pass;
    }

    // as CompositeRenderer builds a program, without the source transformation: these are core profile sources
    static Program program(String name, String vertex, String fragment, ProgramBuildContext context,
        ImmutableSet<Integer> flipped) {
        ProgramBuilder builder = ProgramBuilder.begin(name, vertex, null, fragment, IrisSamplers.COMPOSITE_RESERVED_TEXTURE_UNITS);
        inputs(builder, context, flipped);
        Program program = builder.build();
        context.customUniforms().mapholderToPass(builder, program);
        return program;
    }

    // the compute program SDL GPU runs before a pass that writes images, with the same inputs
    static ComputeProgram computeProgram(String name, String source, ProgramBuildContext context, ImmutableSet<Integer> flipped) {
        ProgramBuilder builder = ProgramBuilder.beginCompute(name, source, IrisSamplers.COMPOSITE_RESERVED_TEXTURE_UNITS);
        inputs(builder, context, flipped);
        ComputeProgram program = builder.buildCompute();
        context.customUniforms().mapholderToPass(builder, program);
        return program;
    }

    private static void inputs(ProgramBuilder builder, ProgramBuildContext context, ImmutableSet<Integer> flipped) {
        RenderTargets targets = context.renderTargets();
        WorldRenderingPipeline pipeline = context.pipeline();
        CommonUniforms.addDynamicUniforms(builder, FogMode.OFF);
        context.customUniforms().assignTo(builder);
        ProgramSamplers.CustomTextureSamplerInterceptor samplers = ProgramSamplers
            .customTextureSamplerInterceptor(builder, context.customTextureIds(), ImmutableSet.of());
        Supplier<ImmutableSet<Integer>> resolved = () -> targets.parityResolve(flipped);
        IrisSamplers.addRenderTargetSamplers(samplers, resolved, targets, true, pipeline);
        IrisSamplers.addCustomImages(samplers, context.customImages());
        IrisSamplers.addCustomTextures(samplers, context.irisCustomTextures());
        IrisImages.addRenderTargetImages(builder, resolved, targets);
        IrisImages.addCustomImages(builder, context.customImages());
        IrisSamplers.addNoiseSampler(samplers, context.noiseTexture());
        IrisSamplers.addCompositeSamplers(samplers, targets);
        if (IrisSamplers.hasShadowSamplers(samplers)) {
            IrisSamplers.addShadowSamplers(
                samplers,
                context.shadowTargetsSupplier().get(),
                null,
                pipeline != null && pipeline.hasFeature(FeatureFlags.SEPARATE_HARDWARE_SAMPLERS));
            IrisImages.addShadowColorImages(builder, context.shadowTargetsSupplier().get(), null);
        }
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

    private void resize(int w, int h) {
        deleteTargets();
        int passWidth = (w + scale - 1) / scale, passHeight = (h + scale - 1) / scale;
        // first: it may fail, and nothing of the state of the game is touched yet
        if (rt) shared = Engine.INSTANCE.rays.targets(passWidth, passHeight);
        int previousTexture = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        int previousDraw = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        int previousRead = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        for (int[] set : textures) for (int i = 0; i < set.length; i++) set[i] = texture(FORMATS[i], passWidth, passHeight);
        // the screen targets: also where the indirect pass is drawn when the lighting pass is smaller
        if (spread != null || scale > 1) for (int i = 0; i < 2; i++) screen[i] = texture(GL30.GL_RGBA16F, w, h);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, previousTexture);
        int status = GL30.GL_FRAMEBUFFER_COMPLETE;
        if (screen[0] != 0) {
            screenBuffer = GL30.glGenFramebuffers();
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, screenBuffer);
            IntBuffer buffers = BufferUtils.createIntBuffer(2);
            for (int i = 0; i < 2; i++) {
                GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0 + i, GL11.GL_TEXTURE_2D, screen[i], 0);
                buffers.put(GL30.GL_COLOR_ATTACHMENT0 + i);
            }
            buffers.flip();
            Clears.drawBuffers(screenBuffer, buffers);
            status = GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER);
            if (status == GL30.GL_FRAMEBUFFER_COMPLETE) clear(2);
        }
        fullSize.set(w, h);
        for (int s = 0; s < framebuffers.length; s++) {
            int count = textures[s].length;
            framebuffers[s] = GL30.glGenFramebuffers();
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, framebuffers[s]);
            IntBuffer buffers = BufferUtils.createIntBuffer(count);
            for (int i = 0; i < count; i++) {
                // with the trace, outputs 2 and 3 of the lighting pass are the place and the face it reads
                int target = rt && i >= 2 ? shared[i - 2] : textures[s][i];
                GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0 + i, GL11.GL_TEXTURE_2D, target, 0);
                buffers.put(GL30.GL_COLOR_ATTACHMENT0 + i);
            }
            buffers.flip();
            Clears.drawBuffers(framebuffers[s], buffers);
            int complete = GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER);
            if (complete != GL30.GL_FRAMEBUFFER_COMPLETE) status = complete;
            else clear(count);
            if (!rt) continue;
            // the lamp pass writes its outputs 2 and 3 into the lamp targets of the set
            lampBuffers[s] = GL30.glGenFramebuffers();
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, lampBuffers[s]);
            IntBuffer lampOutputs = BufferUtils.createIntBuffer(4);
            lampOutputs.put(GL11.GL_NONE).put(GL11.GL_NONE);
            for (int i = 2; i < 4; i++) {
                GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0 + i, GL11.GL_TEXTURE_2D, textures[s][i], 0);
                lampOutputs.put(GL30.GL_COLOR_ATTACHMENT0 + i);
            }
            lampOutputs.flip();
            Clears.drawBuffers(lampBuffers[s], lampOutputs);
            complete = GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER);
            if (complete != GL30.GL_FRAMEBUFFER_COMPLETE) status = complete;
            else clearLamps();
        }
        GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, previousDraw);
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, previousRead);
        if (status != GL30.GL_FRAMEBUFFER_COMPLETE) {
            throw new IllegalStateException("framebuffer status 0x" + Integer.toHexString(status));
        }
        width = w;
        height = h;
    }

    // every target of the bound framebuffer to zero: what the pass does not write must not be read as light
    private void clear(int count) {
        GL11.glColorMask(true, true, true, true);
        for (int i = 0; i < count; i++) Clears.color(i, zero);
    }

    // the two lamp targets of the bound lamp framebuffer
    private void clearLamps() {
        GL11.glColorMask(true, true, true, true);
        for (int i = 2; i < 4; i++) Clears.color(i, zero);
    }

    // the mask of the trace, 0 when the lighting pass traces the lamps itself
    public int mask() {
        return rt && shared != null && Engine.INSTANCE.rays.active() ? shared[2] : 0;
    }

    private static int texture(int format, int w, int h) {
        int id = GL11.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, id);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        // SDL GPU (Vulkan) does not zero a new texture and a clear can be lost: the histories would start as garbage,
        // and the lighting pass counts its lamps from them
        ByteBuffer zeros = BackendManager.RENDER_BACKEND.isSDLGPU() ? BufferUtils.createByteBuffer(w * h * 16) : null;
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, format, w, h, 0, GL11.GL_RGBA, GL11.GL_FLOAT, zeros);
        return id;
    }

    // a target of the lighting pass for the samplers of the pack: the one written this frame, or the one
    // of the frame before; 0 when there is none
    public int texture(int index, boolean previous) {
        if (index >= textures[0].length) return 0;
        if (!lamps) return previous ? 0 : textures[0][index];
        // the pack reads the lamp light where the pass of the mod spread it over the screen
        if (!previous && spread != null && index >= 2) return screen[index - 2];
        return textures[previous ? write ^ 1 : write][index];
    }

    // a target of the lighting pass as it was written this frame, for the pass that spreads it
    public int passTarget(int index) {
        return index < textures[0].length ? textures[lamps ? write : 0][index] : 0;
    }

    public org.joml.Vector2i offset() {
        return offset;
    }

    public org.joml.Vector2i previousOffset() {
        return previousOffset;
    }

    public org.joml.Vector2i fullSize() {
        return fullSize;
    }

    boolean spreads() {
        return spread != null;
    }

    public boolean gi() {
        return gi;
    }

    public boolean lamps() {
        return lamps;
    }

    public boolean rt() {
        return rt;
    }

    public boolean restir() {
        return false;
    }

    public String[] names() {
        return NAMES;
    }

    public GpuTimer timer() {
        return timer;
    }

    public int width() {
        return width;
    }

    public int height() {
        return height;
    }

    // true when the size of the view changed: the gi images must follow
    public boolean prepare() {
        int w = renderTargets.getCurrentWidth(), h = renderTargets.getCurrentHeight();
        if (w == width && h == height) return false;
        resize(w, h);
        return true;
    }

    // draws the passes; called where the pack's deferred programs are about to run
    public void render() {
        while (GL11.glGetError() != GL11.GL_NO_ERROR) {
            // errors of others are not ours
        }
        GL11.glDisable(GL11.GL_BLEND);
        GL11.glDisable(GL11.GL_ALPHA_TEST);
        FullScreenQuadRenderer.INSTANCE.begin();
        try {
            GL30.glBindVertexArray(vao);
            // what was written last frame becomes the previous set
            if (lamps) write ^= 1;
            // The screen pixel each pixel of the pass stands for stays the same one of its square: taking the
            // four in turn would shift the history by half a pixel every frame and blur it a little more each time.
            previousOffset.set(offset);
            if (lightingWrites != null && !obs07.photonics.shader.Tuning.skip("lightingcompute")) lightingWrites.dispatch((width + scale - 1) / scale, (height + scale - 1) / scale, customUniforms);
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, framebuffers[write]);
            GL11.glViewport(0, 0, (width + scale - 1) / scale, (height + scale - 1) / scale);
            if (lamps) clear(textures[write].length);
            GL11.glColorMask(true, true, true, true);
            timer.begin();
            Engine.INSTANCE.frames.mark("ph lighting");
            if (!obs07.photonics.shader.Tuning.skip("lightingdraw")) {
                // with lamp.split this part is the indirect rays alone: they only write images
                Program first = indirectRays != null ? indirectRays : lighting;
                if (indirectRays != null) GL11.glColorMask(false, false, false, false);
                first.use();
                customUniforms.push(first);
                GL11.glDrawArrays(GL11.GL_TRIANGLE_STRIP, 0, 4);
                GL11.glColorMask(true, true, true, true);
            }
            timer.mark();
            if (rt) {
                Engine engine = Engine.INSTANCE;
                engine.frames.mark("ph rays");
                org.joml.Vector3f world = engine.worldOffset();
                engine.rays.trace(net.coderbot.iris.uniforms.SystemTimeUniforms.COUNTER.getAsInt(), engine.lightCount(), scale, offset.x, offset.y,
                    fullSize.x, fullSize.y, world.x, world.y, world.z);
                timer.mark();
                engine.frames.mark("ph lamps");
                GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, lampBuffers[write]);
                clearLamps();
                lampPass.use();
                customUniforms.push(lampPass);
                GL11.glDrawArrays(GL11.GL_TRIANGLE_STRIP, 0, 4);
                timer.mark();
            } else if (indirectRays != null) {
                timer.mark();
                Engine.INSTANCE.frames.mark("ph lamps");
                if (!obs07.photonics.shader.Tuning.skip("lightingdraw")) {
                    lighting.use();
                    customUniforms.push(lighting);
                    GL11.glDrawArrays(GL11.GL_TRIANGLE_STRIP, 0, 4);
                }
                timer.mark();
            } else {
                timer.mark();
                timer.mark();
            }
            if (screenBuffer != 0) {
                GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, screenBuffer);
                GL11.glViewport(0, 0, width, height);
            }
            if (indirect != null) {
                // the indirect pass has no colour output: it writes the pack's buffer as an image
                Engine.INSTANCE.frames.mark("ph indirect");
                GL11.glColorMask(false, false, false, false);
                indirect.use();
                customUniforms.push(indirect);
                GL11.glDrawArrays(GL11.GL_TRIANGLE_STRIP, 0, 4);
                if (renderTargets.getRenderTargetCount() > 15) renderTargets.get(15).markBothDirty();
            } else if (indirectWrites != null && !obs07.photonics.shader.Tuning.skip("indirect")) {
                Engine.INSTANCE.frames.mark("ph indirect");
                indirectWrites.dispatch(width, height, customUniforms);
                if (renderTargets.getRenderTargetCount() > 15) renderTargets.get(15).markBothDirty();
            }
            timer.mark();
            if (spread != null && !obs07.photonics.shader.Tuning.skip("spread")) {
                Engine.INSTANCE.frames.mark("ph spread");
                GL11.glColorMask(true, true, true, true);
                spread.use();
                customUniforms.push(spread);
                GL11.glDrawArrays(GL11.GL_TRIANGLE_STRIP, 0, 4);
            }
            timer.mark();
            Engine.INSTANCE.frames.mark("deferred");
        } finally {
            GL11.glColorMask(true, true, true, true);
            Program.unbind();
            FullScreenQuadRenderer.end();
            Minecraft.getMinecraft().getFramebuffer().bindFramebuffer(true);
        }
        int error = GL11.glGetError();
        if (error != GL11.GL_NO_ERROR) throw new IllegalStateException("OpenGL error 0x" + Integer.toHexString(error));
    }

    private void deleteTargets() {
        if (screenBuffer != 0) GL30.glDeleteFramebuffers(screenBuffer);
        screenBuffer = 0;
        for (int i = 0; i < 2; i++) {
            if (screen[i] != 0) GL11.glDeleteTextures(screen[i]);
            screen[i] = 0;
        }
        // the shared textures belong to the tracer
        shared = null;
        for (int s = 0; s < framebuffers.length; s++) {
            if (lampBuffers[s] != 0) GL30.glDeleteFramebuffers(lampBuffers[s]);
            lampBuffers[s] = 0;
            if (framebuffers[s] != 0) GL30.glDeleteFramebuffers(framebuffers[s]);
            framebuffers[s] = 0;
            for (int i = 0; i < textures[s].length; i++) {
                if (textures[s][i] != 0) GL11.glDeleteTextures(textures[s][i]);
                textures[s][i] = 0;
            }
        }
        width = height = 0;
    }

    public void destroy() {
        deleteTargets();
        if (timer != null) timer.destroy();
        timer = null;
        if (lighting != null) lighting.destroy();
        if (indirect != null) indirect.destroy();
        if (spread != null) spread.destroy();
        if (lampPass != null) lampPass.destroy();
        if (indirectRays != null) indirectRays.destroy();
        lighting = indirect = spread = lampPass = indirectRays = null;
        if (lightingWrites != null) lightingWrites.destroy();
        if (indirectWrites != null) indirectWrites.destroy();
        lightingWrites = indirectWrites = null;
        if (vao != 0) GL30.glDeleteVertexArrays(vao);
        if (quad != 0) GL15.glDeleteBuffers(quad);
        vao = quad = 0;
    }
}
