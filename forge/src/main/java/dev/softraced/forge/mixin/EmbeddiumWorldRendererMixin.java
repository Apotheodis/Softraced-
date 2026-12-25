package dev.softraced.forge.mixin;

import dev.softraced.core.SodiumRenderHook;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Embeddium 0.3.x retains Sodium's legacy renderer package on Forge 1.20.1. */
@Pseudo
@Mixin(targets = "me.jellysquid.mods.sodium.client.render.SodiumWorldRenderer", remap = false)
abstract class EmbeddiumWorldRendererMixin {
    @Inject(method = "drawChunkLayer", at = @At("HEAD"), remap = false, require = 0)
    private void softraced$beforeTerrainLayer(CallbackInfo ci) {
        SodiumRenderHook.onTerrainLayer();
    }
}
