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
    /** MC 26.3+ / Sodium 0.9.4+: runs per frame outside any active RenderPass before terrain drawing. */
    @Inject(method = "prepareChunkRendering", at = @At("HEAD"), remap = false, require = 0)
    private void softraced$beforeChunkRendering(CallbackInfo ci) {
        SodiumRenderHook.onTerrainLayer();
    }

    /** MC 1.21.x / Sodium 0.8.x: runs before terrain layer drawing (deferred on 26.3+ if a RenderPass is open). */
    @Inject(method = "drawChunkLayer", at = @At("HEAD"), remap = false, require = 0)
    private void softraced$beforeTerrainLayer(CallbackInfo ci) {
        SodiumRenderHook.onTerrainLayer();
    }
}
