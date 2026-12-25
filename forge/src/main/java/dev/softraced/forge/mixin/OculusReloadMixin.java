package dev.softraced.forge.mixin;

import dev.softraced.core.SrHookRouter;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Oculus shader reload entry point (F3+R / shaderpack selection). Guarded by SoftracedMixinPlugin. */
@Pseudo
@Mixin(targets = "net.irisshaders.iris.Iris", remap = false)
abstract class OculusReloadMixin {
    @Inject(method = "reload()V", at = @At("HEAD"), remap = false, require = 0)
    private static void softraced$reload(CallbackInfo ci) {
        SrHookRouter.pipelineLifecycle(SrHookRouter.Source.OCULUS_PIPELINE_DESTROYED);
    }
}
