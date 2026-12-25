package dev.softraced.forge.mixin;

import dev.softraced.core.SrHookRouter;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Relocated Embeddium namespace fallback. Only applied when the legacy RenderSectionManager is absent. */
@Pseudo
@Mixin(targets = "org.embeddedt.embeddium.impl.render.chunk.RenderSectionManager", remap = false)
abstract class EmbeddiumSectionRebuildAltMixin {
    @Inject(method = "scheduleRebuild(IIIZ)V", at = @At("HEAD"), remap = false, require = 0)
    private void softraced$sectionRebuild(int x, int y, int z, boolean important, CallbackInfo ci) {
        SrHookRouter.sectionDirty(SrHookRouter.Source.EMBEDDIUM_REBUILD, x, y, z);
    }
}
