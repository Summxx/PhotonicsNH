package obs07.photonics.mixins.early;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

import net.coderbot.iris.postprocess.CompositeRenderer;
import obs07.photonics.hooks.RenderHooks;

@Mixin(value = CompositeRenderer.class, remap = false)
public class CompositeRendererMixin {

    // each pass of the pack names itself for the graphics debugger: the frame timer takes the name
    @ModifyArg(
        method = "renderAll",
        at = @At(value = "INVOKE", target = "Lcom/gtnewhorizons/angelica/glsm/GLDebug;pushGroup(Ljava/lang/String;)V"),
        index = 0,
        require = 0)
    private String photonics$pass(String name) {
        RenderHooks.mark(name);
        return name;
    }
}
