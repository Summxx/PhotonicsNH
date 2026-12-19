package obs07.photonics.mixins.early;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Map;
import java.util.concurrent.CompletableFuture;

import com.google.common.collect.ImmutableMap;

import net.coderbot.iris.pipeline.DeferredWorldRenderingPipeline;
import net.coderbot.iris.pipeline.transform.PatchShaderType;
import net.coderbot.iris.postprocess.BufferFlipper;
import net.coderbot.iris.postprocess.ProgramBuildContext;
import net.coderbot.iris.shaderpack.ComputeSource;
import net.coderbot.iris.shaderpack.ProgramSource;
import net.coderbot.iris.shaderpack.texture.TextureStage;
import net.coderbot.iris.shaderpack.ProgramSet;
import obs07.photonics.hooks.RenderHooks;

@Mixin(value = DeferredWorldRenderingPipeline.class, remap = false)
public class PipelineMixin {

    @Inject(method = "<init>", at = @At("RETURN"))
    private void photonics$created(ProgramSet programs, CallbackInfo ci) {
        RenderHooks.pipelineCreated(this, programs);
    }

    @ModifyArg(
        method = "<init>",
        at = @At(
            value = "INVOKE",
            target = "Lnet/coderbot/iris/postprocess/CompositeRenderer;<init>([Lnet/coderbot/iris/shaderpack/ProgramSource;[[Lnet/coderbot/iris/shaderpack/ComputeSource;Lnet/coderbot/iris/postprocess/BufferFlipper;Lnet/coderbot/iris/postprocess/ProgramBuildContext;Lcom/google/common/collect/ImmutableMap;Ljava/util/Map;Ljava/lang/String;Lnet/coderbot/iris/shaderpack/texture/TextureStage;)V"),
        index = 3,
        require = 0)
    private ProgramBuildContext photonics$beforeRenderer(ProgramSource[] sources, ComputeSource[][] computes, BufferFlipper flipper,
        ProgramBuildContext context, ImmutableMap<Integer, Boolean> flips,
        Map<Integer, CompletableFuture<Map<PatchShaderType, String>>> futures, String stage, TextureStage textureStage) {
        if ("deferred".equals(stage)) RenderHooks.buildGi(this, flipper, context);
        return context;
    }

    @Inject(
        method = "beginTranslucents",
        at = @At(value = "INVOKE", target = "Lnet/coderbot/iris/postprocess/CompositeRenderer;renderAll()V"),
        require = 0)
    private void photonics$beforeDeferred(CallbackInfo ci) {
        RenderHooks.runGi(this);
    }

    @Inject(method = "renderShadows", at = @At("HEAD"), require = 0)
    private void photonics$shadows(net.minecraft.client.renderer.EntityRenderer renderer,
        com.gtnewhorizons.angelica.compat.mojang.Camera camera, CallbackInfo ci) {
        RenderHooks.mark("shadow");
    }

    @Inject(method = "renderShadows", at = @At("RETURN"), require = 0)
    private void photonics$world(net.minecraft.client.renderer.EntityRenderer renderer,
        com.gtnewhorizons.angelica.compat.mojang.Camera camera, CallbackInfo ci) {
        RenderHooks.mark("world");
        RenderHooks.afterShadows();
    }

    @Inject(method = "beginTranslucents", at = @At("HEAD"), require = 0)
    private void photonics$hand(CallbackInfo ci) {
        RenderHooks.mark("hand");
    }

    @Inject(method = "beginTranslucents", at = @At("RETURN"), require = 0)
    private void photonics$translucents(CallbackInfo ci) {
        RenderHooks.mark("translucent");
    }

    @Inject(method = "finalizeLevelRendering", at = @At("HEAD"), require = 0)
    private void photonics$composites(CallbackInfo ci) {
        RenderHooks.mark("composites");
    }

    @Inject(method = "finalizeLevelRendering", at = @At("RETURN"), require = 0)
    private void photonics$screen(CallbackInfo ci) {
        RenderHooks.mark("screen");
    }

    @Inject(method = "beginLevelRendering", at = @At("HEAD"))
    private void photonics$frame(CallbackInfo ci) {
        RenderHooks.beginFrame(this);
    }

    @Inject(method = "destroy", at = @At("HEAD"))
    private void photonics$destroyed(CallbackInfo ci) {
        RenderHooks.pipelineDestroyed(this);
    }
}
