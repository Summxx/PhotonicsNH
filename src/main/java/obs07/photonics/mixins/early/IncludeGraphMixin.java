package obs07.photonics.mixins.early;

import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import net.coderbot.iris.shaderpack.include.AbsolutePackPath;
import net.coderbot.iris.shaderpack.include.IncludeGraph;
import obs07.photonics.hooks.ShaderHooks;

@Mixin(value = IncludeGraph.class, remap = false)
public class IncludeGraphMixin {

    @Inject(method = "readLater", at = @At("HEAD"))
    private static void photonics$register(Path root, AbsolutePackPath path, CallbackInfoReturnable<CompletableFuture<?>> cir) {
        ShaderHooks.registerInclude(root, path);
    }

    @Inject(method = "readFile", at = @At("HEAD"), cancellable = true)
    private static void photonics$read(Path path, CallbackInfoReturnable<String> cir) {
        String source = ShaderHooks.readInclude(path);
        if (source != null) cir.setReturnValue(source);
    }

    @Inject(method = "readFile", at = @At("RETURN"), cancellable = true)
    private static void photonics$forward(Path path, CallbackInfoReturnable<String> cir) {
        String source = cir.getReturnValue();
        String forwarded = ShaderHooks.forward(source);
        if (forwarded != source) cir.setReturnValue(forwarded);
    }
}
