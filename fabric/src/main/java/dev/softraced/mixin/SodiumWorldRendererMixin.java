package dev.softraced.mixin;

import dev.softraced.core.SodiumRenderHook;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Render-thread synchronization point for modern Sodium (Fabric/NeoForge). */
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer", remap = false)
abstract class SodiumWorldRendererMixin {
    @Inject(method = "drawChunkLayer", at = @At("HEAD"), remap = false, require = 0)
    private void softraced$beforeTerrainLayer(CallbackInfo ci) {
        SodiumRenderHook.onTerrainLayer();
    }
}
