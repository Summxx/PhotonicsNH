package obs07.photonics.mixins.early;

import java.nio.file.Path;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

import com.google.common.collect.ImmutableList;

import net.coderbot.iris.shaderpack.ShaderPack;
import net.coderbot.iris.shaderpack.include.AbsolutePackPath;
import obs07.photonics.hooks.ShaderHooks;

@Mixin(value = ShaderPack.class, remap = false)
public class ShaderPackMixin {

    // the files of the Photonics passes are read with the pack's own programs
    @ModifyArg(
        method = "<init>(Ljava/nio/file/Path;Ljava/util/Map;Ljava/lang/Iterable;)V",
        at = @At(
            value = "INVOKE",
            target = "Lnet/coderbot/iris/shaderpack/include/IncludeGraph;<init>(Ljava/nio/file/Path;Lcom/google/common/collect/ImmutableList;)V"),
        index = 1,
        require = 0)
    private ImmutableList<AbsolutePackPath> photonics$passFiles(Path root, ImmutableList<AbsolutePackPath> starts) {
        return ShaderHooks.startPaths(root, starts);
    }
}
