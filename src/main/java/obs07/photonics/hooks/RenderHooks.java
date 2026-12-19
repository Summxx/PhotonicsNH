package obs07.photonics.hooks;

import org.lwjgl.opengl.GL43;

import com.gtnewhorizons.angelica.glsm.backend.BackendManager;
import com.gtnewhorizons.angelica.glsm.texture.InternalTextureFormat;

import net.coderbot.iris.Iris;
import net.coderbot.iris.gl.image.ImageHolder;
import net.coderbot.iris.gl.sampler.SamplerHolder;
import net.coderbot.iris.gl.uniform.DynamicUniformHolder;
import net.coderbot.iris.gl.uniform.UniformUpdateFrequency;
import net.coderbot.iris.postprocess.BufferFlipper;
import net.coderbot.iris.postprocess.ProgramBuildContext;
import net.coderbot.iris.shaderpack.ProgramSet;
import net.coderbot.iris.shaderpack.ShaderPack;
import obs07.photonics.shader.Tuning;
import obs07.photonics.core.Boot;
import obs07.photonics.core.GlSupport;
import obs07.photonics.mixins.early.ShaderPackAccessor;
import obs07.photonics.runtime.Engine;
import obs07.photonics.shader.Directives;
import obs07.photonics.shader.StorageBindings;

// Program building and frame side, render thread.
public final class RenderHooks {

    private static final String[] BLOCKS = StorageBindings.BLOCKS;
    // targets of the lighting pass that programs read as radiosity_<name> and prev_radiosity_<name>
    private static final String[] TARGETS = { "position", "normal", "direct", "direct_soft" };
    // the same for the RESTIR passes, then the targets of its denoiser, read as <name> and prev_<name>
    // (indices in RestirTargets). Position and normal are shared with the basic mode
    private static final String[] RESTIR_TARGETS = { "reservoirs", "lighting", "lighting_variance", "lighting_samples" };
    private static final String[] DENOISE_TARGETS = { "denoise_color", "denoise_variance" };
    private static volatile boolean samplersHooked;
    private static final String[] IMAGES = { "gi_x", "gi_y", "gi_z", "gi_w", "gi_d" };
    private static final int INVALID_INDEX = -1;
    private static final java.util.Set<String> reported = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static int boundBlocks;

    private RenderHooks() {}

    public static void addUniforms(DynamicUniformHolder uniforms) {
        if (Tuning.skip("uniforms")) return;
        try {
            Engine engine = Engine.INSTANCE;
            uniforms.uniform3f(UniformUpdateFrequency.PER_FRAME, "world_offset", engine::worldOffset);
            uniforms.uniform3f(UniformUpdateFrequency.PER_FRAME, "world_min_voxel", engine::worldMinVoxel);
            uniforms.uniform3f(UniformUpdateFrequency.PER_FRAME, "world_max_voxel", engine::worldMaxVoxel);
            uniforms.uniform3f(UniformUpdateFrequency.PER_FRAME, "rt_camera_position", engine::rtCameraPosition);
            uniforms.uniform3d(UniformUpdateFrequency.PER_FRAME, "world_camera_position", engine::worldCameraPosition);
            uniforms.uniform1i(UniformUpdateFrequency.PER_FRAME, "ph_light_count", engine::lightCount);
            uniforms.uniformMatrix(UniformUpdateFrequency.PER_FRAME, "modelview_projection", engine::modelviewProjection);
            uniforms.uniformMatrix(UniformUpdateFrequency.PER_FRAME, "previous_modelview_projection", engine::previousModelviewProjection);
            uniforms.uniformMatrix(UniformUpdateFrequency.PER_FRAME, "direction_transformation_matrix_in", engine::directionMatrix);
            uniforms.uniform3d(UniformUpdateFrequency.PER_FRAME, "previous_world_camera_position", engine::previousWorldCameraPosition);
            uniforms.uniform2i(UniformUpdateFrequency.PER_FRAME, "ph_half_offset", engine::passOffset);
            uniforms.uniform2i(UniformUpdateFrequency.PER_FRAME, "ph_half_previous", engine::passPreviousOffset);
            uniforms.uniform2i(UniformUpdateFrequency.PER_FRAME, "ph_full_size", engine::screenSize);
            // read at every use of a program: the denoiser is drawn several times a frame
            uniforms.uniform1i("atrous_iteration", engine::atrousIteration, net.coderbot.iris.gl.state.ValueUpdateNotifier.NONE);
        } catch (Throwable t) {
            report("uniforms", t);
        }
    }

    // the lamp cache of the lighting pass did not get an image unit
    private static volatile boolean cacheFailed;

    public static boolean cacheFailed() {
        return cacheFailed;
    }

    public static void forgetCacheFailure() {
        cacheFailed = false;
    }

    public static void addImages(ImageHolder images) {
        if (Tuning.skip("images") || !GlSupport.ok()) return;
        for (int i = 0; i < IMAGES.length; i++) {
            final int index = i;
            try {
                images.addTextureImage(() -> Engine.INSTANCE.image(index), InternalTextureFormat.R32UI, IMAGES[i]);
            } catch (Throwable t) {
                // a program can run out of image units
                report("image " + IMAGES[i], t);
            }
        }
        // last: when a program runs out of image units it is the cache that goes without
        try {
            images.addTextureImage(Engine.INSTANCE::lampCache, InternalTextureFormat.RGBA32UI, "ph_lamp_cache");
        } catch (Throwable t) {
            cacheFailed = true;
            report("image ph_lamp_cache", t);
        }
    }

    // the targets of the lighting pass, for the programs that declare them
    public static void addSamplers(SamplerHolder samplers) {
        if (Tuning.skip("samplers")) return;
        samplersHooked = true;
        for (int i = 0; i < TARGETS.length; i++) {
            final int index = i;
            try {
                samplers.addDynamicSampler(() -> Engine.INSTANCE.radiosity(index, false), "radiosity_" + TARGETS[i]);
                samplers.addDynamicSampler(() -> Engine.INSTANCE.radiosity(index, true), "prev_radiosity_" + TARGETS[i]);
                if (i == 0) addPassSamplers(samplers);
            } catch (Throwable t) {
                // a program that reads lamp light and has no texture unit left for it
                report("sampler radiosity_" + TARGETS[i], t);
                Engine.INSTANCE.passesFailed(true, "a program has no texture unit left for its targets", null);
            }
        }
        try {
            for (int i = 0; i < RESTIR_TARGETS.length; i++) {
                final int index = obs07.photonics.runtime.RestirTargets.SAMPLER_RESERVOIRS + i;
                samplers.addDynamicSampler(() -> Engine.INSTANCE.radiosity(index, false), "radiosity_" + RESTIR_TARGETS[i]);
                samplers.addDynamicSampler(() -> Engine.INSTANCE.radiosity(index, true), "prev_radiosity_" + RESTIR_TARGETS[i]);
            }
            for (int i = 0; i < DENOISE_TARGETS.length; i++) {
                final int index = obs07.photonics.runtime.RestirTargets.SAMPLER_DENOISE_COLOR + i;
                samplers.addDynamicSampler(() -> Engine.INSTANCE.radiosity(index, false), DENOISE_TARGETS[i]);
                samplers.addDynamicSampler(() -> Engine.INSTANCE.radiosity(index, true), "prev_" + DENOISE_TARGETS[i]);
            }
        } catch (Throwable t) {
            report("RESTIR samplers", t);
            Engine.INSTANCE.passesFailed(true, "a program has no texture unit left for the RESTIR targets", null);
        }
    }

    // the targets of the lighting pass as written this frame, for the pass of the mod that spreads them
    private static final String[] PASS_TARGETS = { "position", "normal", "direct", "soft" };

    private static void addPassSamplers(SamplerHolder samplers) {
        for (int i = 0; i < PASS_TARGETS.length; i++) {
            final int index = i;
            samplers.addDynamicSampler(() -> Engine.INSTANCE.passTarget(index), "ph_half_" + PASS_TARGETS[i]);
        }
        // which lamps each pixel sees, when the graphics card traces their shadows
        samplers.addDynamicSampler(() -> Engine.INSTANCE.rayMask(), "ph_rt_mask");
    }

    // a part of the frame begins, for the frame timer
    public static void mark(String part) {
        if (Tuning.skip("timer")) return;
        try {
            Engine.INSTANCE.mark(part);
        } catch (Throwable t) {
            report("frame timer", t);
        }
    }

    public static boolean samplersHooked() {
        return samplersHooked;
    }

    // points the Photonics storage blocks of a freshly built program at their binding points
    public static void bindBlocks(int program) {
        if (program <= 0 || BackendManager.RENDER_BACKEND.isSDLGPU() || !GlSupport.ok()) return;
        try {
            int[] indices = Engine.bindings();
            for (int i = 0; i < BLOCKS.length; i++) {
                int block = GL43.glGetProgramResourceIndex(program, GL43.GL_SHADER_STORAGE_BLOCK, BLOCKS[i]);
                if (block == INVALID_INDEX) continue;
                GL43.glShaderStorageBlockBinding(program, block, indices[i]);
                boundBlocks++;
            }
        } catch (Throwable t) {
            report("storage block bindings", t);
        }
    }

    public static int boundBlocks() {
        return boundBlocks;
    }

    private static void report(String what, Throwable t) {
        if (reported.add(what)) Boot.LOG.error("Photonics could not set up " + what, t);
    }

    private static Directives directivesOf(ShaderPack pack) {
        if (pack == null) return null;
        Object properties = ((ShaderPackAccessor) pack).photonics$getShaderProperties();
        return properties instanceof PhotonicsProperties ? ((PhotonicsProperties) properties).photonics$directives() : null;
    }

    public static void pipelineCreated(Object pipeline, ProgramSet programs) {
        Directives directives = null;
        try {
            directives = directivesOf(programs.getPack());
        } catch (Throwable t) {
            Boot.LOG.error("Cannot read the Photonics state of the shader pack", t);
        }
        Engine.INSTANCE.pipelineCreated(pipeline, directives);
    }

    // the pipeline is about to build its deferred programs: the passes of the mod are built first
    public static void buildGi(Object pipeline, BufferFlipper flipper, ProgramBuildContext context) {
        Directives directives = null;
        try {
            directives = directivesOf(Iris.getCurrentPack().orElse(null));
            if (directives == null || !directives.isEnabled() || !directives.passesActive()) return;
            if ((directives.giActive && ShaderHooks.giBlocked()) || (directives.lampsTraced && ShaderHooks.lampsBlocked())
                || (directives.restirActive && ShaderHooks.restirBlocked())) return;
            Engine.INSTANCE.buildGi(pipeline, context, flipper.snapshot(), directives, Iris.getCurrentDimensionId());
        } catch (Throwable t) {
            Engine.INSTANCE.passesFailed(directives != null && directives.lampsTraced, "its passes could not be built", t);
        }
    }

    // the pack being used asks for the RESTIR passes: what fails first with lamp light is RESTIR
    public static boolean restirWanted() {
        try {
            Directives directives = directivesOf(Iris.getCurrentPack().orElse(null));
            return directives != null && directives.restirActive;
        } catch (Throwable t) {
            return false;
        }
    }

    public static void runGi(Object pipeline) {
        Engine.INSTANCE.runGi(pipeline);
    }

    public static void pipelineDestroyed(Object pipeline) {
        Engine.INSTANCE.pipelineDestroyed(pipeline);
    }

    public static void beginFrame(Object pipeline) {
        Engine.INSTANCE.beginFrame(pipeline);
    }

    public static void afterShadows() {
        if (Tuning.skip("blocks")) return;
        Engine.INSTANCE.afterShadows();
    }
}
