package obs07.photonics.mixins.early;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.coderbot.iris.shaderpack.include.IncludeGraph;
import net.coderbot.iris.shaderpack.include.IncludeProcessor;
import obs07.photonics.hooks.ShaderHooks;

@Mixin(value = IncludeProcessor.class, remap = false)
public class IncludeProcessorMixin {

    @Inject(method = "<init>", at = @At("RETURN"))
    private void photonics$created(IncludeGraph graph, CallbackInfo ci) {
        ShaderHooks.processorCreated(this);
    }
}
