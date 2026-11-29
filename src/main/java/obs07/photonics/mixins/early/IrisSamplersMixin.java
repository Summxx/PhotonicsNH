package obs07.photonics.mixins.early;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import it.unimi.dsi.fastutil.objects.Object2ObjectMap;
import net.coderbot.iris.gl.sampler.SamplerHolder;
import net.coderbot.iris.gl.texture.TextureAccess;
import net.coderbot.iris.samplers.IrisSamplers;
import obs07.photonics.hooks.RenderHooks;

@Mixin(value = IrisSamplers.class, remap = false)
public class IrisSamplersMixin {

    @Inject(method = "addCustomTextures", at = @At("TAIL"), require = 0)
    private static void photonics$samplers(SamplerHolder samplers, Object2ObjectMap<String, TextureAccess> customTextures,
        CallbackInfo ci) {
        RenderHooks.addSamplers(samplers);
    }
}
