package obs07.photonics.mixins.early;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.coderbot.iris.shaderpack.ShaderProperties;
import net.coderbot.iris.shaderpack.StringPair;
import net.coderbot.iris.shaderpack.option.ShaderPackOptions;
import obs07.photonics.hooks.PhotonicsProperties;
import obs07.photonics.hooks.ShaderHooks;
import obs07.photonics.shader.Directives;

@Mixin(value = ShaderProperties.class, remap = false)
public class ShaderPropertiesMixin implements PhotonicsProperties {

    @Unique
    private Directives photonics$directives;

    // the list is the one the pack later preprocesses its sources with
    @Inject(
        method = "<init>(Ljava/lang/String;Lnet/coderbot/iris/shaderpack/option/ShaderPackOptions;Ljava/lang/Iterable;)V",
        at = @At("RETURN"))
    private void photonics$directives(String contents, ShaderPackOptions options, Iterable<StringPair> environmentDefines,
        CallbackInfo ci) {
        this.photonics$directives = ShaderHooks.parseDirectives(contents, options, environmentDefines);
        ShaderHooks.appendDefines(this.photonics$directives, environmentDefines);
    }

    @Override
    public Directives photonics$directives() {
        return this.photonics$directives;
    }
}
