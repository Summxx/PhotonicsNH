package obs07.photonics.mixins.early;

import java.util.List;

import org.embeddedt.embeddium.impl.gl.shader.ShaderBindingContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.coderbot.iris.celeritas.CeleritasTerrainPipeline;
import net.coderbot.iris.celeritas.IrisCeleritasChunkShaderInterface;
import net.coderbot.iris.gl.blending.BlendModeOverride;
import net.coderbot.iris.gl.blending.BufferBlendOverride;
import net.coderbot.iris.uniforms.custom.CustomUniforms;
import obs07.photonics.hooks.RenderHooks;

@Mixin(value = IrisCeleritasChunkShaderInterface.class, remap = false)
public class ChunkShaderInterfaceMixin {

    // terrain programs are not built by ProgramBuilder
    @Inject(method = "<init>", at = @At("RETURN"))
    private void photonics$blocks(int handle, ShaderBindingContext context, CeleritasTerrainPipeline pipeline, boolean isShadowPass,
        BlendModeOverride blendModeOverride, List<BufferBlendOverride> bufferOverrides, CustomUniforms customUniforms,
        CallbackInfo ci) {
        RenderHooks.bindBlocks(handle);
    }
}
