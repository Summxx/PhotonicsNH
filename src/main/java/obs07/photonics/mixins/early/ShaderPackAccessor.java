package obs07.photonics.mixins.early;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import net.coderbot.iris.shaderpack.ShaderPack;
import net.coderbot.iris.shaderpack.ShaderProperties;

@Mixin(value = ShaderPack.class, remap = false)
public interface ShaderPackAccessor {

    @Accessor("shaderProperties")
    ShaderProperties photonics$getShaderProperties();
}
