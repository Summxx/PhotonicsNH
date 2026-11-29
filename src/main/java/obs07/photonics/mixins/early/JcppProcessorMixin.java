package obs07.photonics.mixins.early;

import java.util.function.Supplier;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import net.coderbot.iris.shaderpack.StringPair;
import net.coderbot.iris.shaderpack.preprocessor.JcppProcessor;
import obs07.photonics.hooks.ShaderHooks;

@Mixin(value = JcppProcessor.class, remap = false)
public class JcppProcessorMixin {

    // after the disk cache, so that cached and fresh results are treated alike
    @Inject(
        method = "glslPreprocessSource([BLjava/util/function/Supplier;Ljava/lang/Iterable;)Ljava/lang/String;",
        at = @At("RETURN"),
        cancellable = true)
    private static void photonics$required(byte[] contentHash, Supplier<String> source, Iterable<StringPair> environmentDefines,
        CallbackInfoReturnable<String> cir) {
        String result = cir.getReturnValue();
        String patched = ShaderHooks.afterPreprocess(result, environmentDefines);
        if (patched != result) cir.setReturnValue(patched);
    }
}
