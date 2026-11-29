package obs07.photonics.mixins.early;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import net.coderbot.iris.gl.shader.StandardMacros;
import net.coderbot.iris.shaderpack.StringPair;
import obs07.photonics.hooks.ShaderHooks;

@Mixin(value = StandardMacros.class, remap = false)
public class StandardMacrosMixin {

    // PHOTONICS must be visible to shaders.properties as well, so it goes with the standard defines
    @Inject(method = "createStandardEnvironmentDefines", at = @At("RETURN"), cancellable = true)
    private static void photonics$defines(CallbackInfoReturnable<Iterable<StringPair>> cir) {
        cir.setReturnValue(ShaderHooks.standardDefines(cir.getReturnValue()));
    }
}
