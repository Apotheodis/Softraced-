package dev.softraced.forge.mixin;

import dev.softraced.core.SrHookRouter;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Oculus pipeline lifecycle: pipeline construction (shaderpack load/switch), destruction, and the start of
 * world rendering. Guarded by SoftracedMixinPlugin; no reflection is used.
 */
@Pseudo
@Mixin(targets = "net.irisshaders.iris.pipeline.IrisRenderingPipeline", remap = false)
abstract class OculusPipelineLifecycleMixin {
    @Inject(method = "<init>", at = @At("RETURN"), remap = false, require = 0)
    private void softraced$pipelineCreated(CallbackInfo ci) {
        SrHookRouter.pipelineLifecycle(SrHookRouter.Source.OCULUS_PIPELINE_CREATED);
    }

    @Inject(method = "destroy()V", at = @At("HEAD"), remap = false, require = 0)
    private void softraced$pipelineDestroyed(CallbackInfo ci) {
        SrHookRouter.pipelineLifecycle(SrHookRouter.Source.OCULUS_PIPELINE_DESTROYED);
    }

    @Inject(method = "beginLevelRendering()V", at = @At("HEAD"), remap = false, require = 0)
    private void softraced$beginLevelRendering(CallbackInfo ci) {
        SrHookRouter.levelRenderBegin(SrHookRouter.Source.OCULUS_LEVEL_BEGIN);
    }
}
