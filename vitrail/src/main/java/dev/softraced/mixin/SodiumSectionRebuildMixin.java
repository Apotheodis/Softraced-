package dev.softraced.mixin;

import dev.softraced.core.SrHookRouter;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Sodium section rebuild notification. Sodium replaces vanilla terrain rendering, so its
 * RenderSectionManager.scheduleRebuild is the reliable dirty signal for section changes.
 * Same descriptor on Sodium 0.8.x (MC 1.21.11) and 0.9.x (MC 26.3 / 26.4.1). Guarded by SoftracedFabricMixinPlugin.
 */
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.chunk.RenderSectionManager", remap = false)
abstract class SodiumSectionRebuildMixin {
    @Inject(method = "scheduleRebuild(IIIZ)V", at = @At("HEAD"), remap = false, require = 0)
    private void softraced$sectionRebuild(int x, int y, int z, boolean important, CallbackInfo ci) {
        SrHookRouter.sectionDirty(SrHookRouter.Source.SODIUM_REBUILD, x, y, z);
    }
}
