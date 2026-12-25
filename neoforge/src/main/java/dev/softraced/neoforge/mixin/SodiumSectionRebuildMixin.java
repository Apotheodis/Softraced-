package dev.softraced.neoforge.mixin;

import dev.softraced.core.SrHookRouter;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Sodium chunk-section rebuild notification. Sodium replaces vanilla terrain rendering, so its
 * RenderSectionManager.scheduleRebuild is the reliable dirty signal for section changes (present with the same
 * signature on Sodium 0.8.15 / 1.21.1 and 0.9.2 / 26.1.2). Guarded by SoftracedNeoForgeMixinPlugin.
 */
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.chunk.RenderSectionManager", remap = false)
abstract class SodiumSectionRebuildMixin {
    @Inject(method = "scheduleRebuild(IIIZ)V", at = @At("HEAD"), remap = false, require = 0)
    private void softraced$sectionRebuild(int x, int y, int z, boolean important, CallbackInfo ci) {
        SrHookRouter.sectionDirty(SrHookRouter.Source.SODIUM_REBUILD, x, y, z);
    }
}
