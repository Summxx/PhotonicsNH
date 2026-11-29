package obs07.photonics.mixins.early;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.coderbot.iris.gl.state.FogMode;
import net.coderbot.iris.gl.uniform.DynamicUniformHolder;
import net.coderbot.iris.uniforms.CommonUniforms;
import obs07.photonics.hooks.RenderHooks;

@Mixin(value = CommonUniforms.class, remap = false)
public class CommonUniformsMixin {

    @Inject(method = "addDynamicUniforms", at = @At("TAIL"))
    private static void photonics$uniforms(DynamicUniformHolder uniforms, FogMode fogMode, CallbackInfo ci) {
        RenderHooks.addUniforms(uniforms);
    }
}
