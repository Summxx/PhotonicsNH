package obs07.photonics.mixins.early;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.gtnewhorizons.angelica.rendering.celeritas.AngelicaRenderSectionManager;

import obs07.photonics.runtime.Engine;

@Mixin(value = AngelicaRenderSectionManager.class, remap = false)
public class AngelicaSectionManagerMixin {

    @Inject(method = "destroy", at = @At("HEAD"))
    private void photonics$cleared(CallbackInfo ci) {
        Engine.INSTANCE.sectionsCleared();
    }
}
