package dev.softraced.neoforge.mixin;

import dev.softraced.core.SrHookRouter;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Minecraft section/block dirtying and world lifecycle (same method names on 1.21.1 and 26.1.2; NeoForge runs
 * Mojang-mapped at runtime, so no refmap is needed). Notifications are queued lock-free; the client tick drains
 * them into SrEngine. require = 0 keeps the game running if a renderer mod removes a method.
 */
@Mixin(value = LevelRenderer.class, remap = false)
abstract class LevelRendererHooksMixin {
    @Inject(method = "setSectionDirty(III)V", at = @At("HEAD"), remap = false, require = 0)
    private void softraced$sectionDirty(int x, int y, int z, CallbackInfo ci) {
        SrHookRouter.sectionDirty(SrHookRouter.Source.MINECRAFT_SECTION, x, y, z);
    }

    @Inject(method = "setSectionDirtyWithNeighbors(III)V", at = @At("HEAD"), remap = false, require = 0)
    private void softraced$sectionDirtyNeighbors(int x, int y, int z, CallbackInfo ci) {
        SrHookRouter.sectionDirty(SrHookRouter.Source.MINECRAFT_SECTION, x, y, z);
    }

    @Inject(method = "setBlockDirty(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/block/state/BlockState;)V",
            at = @At("HEAD"), remap = false, require = 0)
    private void softraced$blockDirty(BlockPos pos, BlockState oldState, BlockState newState, CallbackInfo ci) {
        if (pos != null) SrHookRouter.blockDirty(SrHookRouter.Source.MINECRAFT_BLOCK, pos.getX(), pos.getY(), pos.getZ());
    }

    @Inject(method = "setLevel(Lnet/minecraft/client/multiplayer/ClientLevel;)V", at = @At("HEAD"), remap = false, require = 0)
    private void softraced$worldChanged(ClientLevel level, CallbackInfo ci) {
        SrHookRouter.worldChanged(SrHookRouter.Source.MINECRAFT_WORLD);
    }
}
