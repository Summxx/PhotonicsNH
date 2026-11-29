package obs07.photonics.mixins.early;

import org.embeddedt.embeddium.impl.render.chunk.RenderSectionManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import obs07.photonics.runtime.Engine;

@Mixin(value = RenderSectionManager.class, remap = false)
public class SectionManagerMixin {

    @Inject(method = "onSectionAdded", at = @At("HEAD"))
    private void photonics$added(int x, int y, int z, CallbackInfo ci) {
        Engine.INSTANCE.sectionAdded(x, y, z);
    }

    @Inject(method = "onSectionRemoved", at = @At("HEAD"))
    private void photonics$removed(int x, int y, int z, CallbackInfo ci) {
        Engine.INSTANCE.sectionRemoved(x, y, z);
    }

    // runs on the render thread for every block or light change of a section
    @Inject(method = "scheduleSectionForRebuild", at = @At("HEAD"))
    private void photonics$changed(int x, int y, int z, boolean important, CallbackInfo ci) {
        Engine.INSTANCE.sectionChanged(x, y, z);
    }
}
