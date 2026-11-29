package obs07.photonics.mixins.early;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import net.coderbot.iris.gl.program.ComputeProgram;
import net.coderbot.iris.gl.program.Program;
import net.coderbot.iris.gl.program.ProgramBuilder;
import obs07.photonics.hooks.RenderHooks;

@Mixin(value = ProgramBuilder.class, remap = false)
public class ProgramBuilderMixin {

    @Shadow
    @Final
    private int program;

    @Inject(method = "build", at = @At("RETURN"))
    private void photonics$blocks(CallbackInfoReturnable<Program> cir) {
        RenderHooks.bindBlocks(this.program);
    }

    @Inject(method = "buildCompute", at = @At("RETURN"))
    private void photonics$computeBlocks(CallbackInfoReturnable<ComputeProgram> cir) {
        RenderHooks.bindBlocks(this.program);
    }
}
