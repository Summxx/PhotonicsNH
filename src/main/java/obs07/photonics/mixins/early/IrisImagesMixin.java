package obs07.photonics.mixins.early;

import java.util.Set;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.coderbot.iris.gl.image.GlImage;
import net.coderbot.iris.gl.image.ImageHolder;
import net.coderbot.iris.samplers.IrisImages;
import obs07.photonics.hooks.RenderHooks;

@Mixin(value = IrisImages.class, remap = false)
public class IrisImagesMixin {

    @Inject(method = "addCustomImages", at = @At("TAIL"))
    private static void photonics$images(ImageHolder images, Set<GlImage> customImages, CallbackInfo ci) {
        RenderHooks.addImages(images);
    }
}
