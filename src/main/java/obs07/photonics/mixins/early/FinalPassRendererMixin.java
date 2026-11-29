package obs07.photonics.mixins.early;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.coderbot.iris.postprocess.FinalPassRenderer;
import obs07.photonics.hooks.RenderHooks;

@Mixin(value = FinalPassRenderer.class, remap = false)
public class FinalPassRendererMixin {

    @Inject(method = "renderFinalPass", at = @At("HEAD"), require = 0)
    private void photonics$last(CallbackInfo ci) {
        RenderHooks.mark("final");
    }
}
