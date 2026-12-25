package dev.softraced.mixin;

import dev.softraced.core.SrHookRouter;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Minecraft 1.21.11 section/block dirtying and world lifecycle on LevelRenderer. Notifications are queued lock-free;
 * the client tick drains them into SrEngine. require = 0 keeps the game running if a renderer mod removes a method.
 * Method names are intermediary (production namespace on 1.21.11); the parameter types are only used by the handler.
 */
@Mixin(targets = "net.minecraft.class_761", remap = false)
abstract class LevelRendererHooksMixin {
    /** LevelRenderer.setSectionDirty(int, int, int) */
    @Inject(method = "method_8571(III)V", at = @At("HEAD"), remap = false, require = 0)
    private void softraced$sectionDirty(int x, int y, int z, CallbackInfo ci) {
        SrHookRouter.sectionDirty(SrHookRouter.Source.MINECRAFT_SECTION, x, y, z);
    }

    /** LevelRenderer.setSectionDirtyWithNeighbors(int, int, int) */
    @Inject(method = "method_18145(III)V", at = @At("HEAD"), remap = false, require = 0)
    private void softraced$sectionDirtyNeighbors(int x, int y, int z, CallbackInfo ci) {
        SrHookRouter.sectionDirty(SrHookRouter.Source.MINECRAFT_SECTION, x, y, z);
    }

    /** LevelRenderer.setBlockDirty(BlockPos, BlockState, BlockState) */
    @Inject(method = "method_21596(Lnet/minecraft/class_2338;Lnet/minecraft/class_2680;Lnet/minecraft/class_2680;)V",
            at = @At("HEAD"), remap = false, require = 0)
    private void softraced$blockDirty(BlockPos pos, BlockState oldState, BlockState newState, CallbackInfo ci) {
        if (pos != null) SrHookRouter.blockDirty(SrHookRouter.Source.MINECRAFT_BLOCK, pos.getX(), pos.getY(), pos.getZ());
    }

    /** LevelRenderer.setLevel(ClientLevel) */
    @Inject(method = "method_3244(Lnet/minecraft/class_638;)V", at = @At("HEAD"), remap = false, require = 0)
    private void softraced$worldChanged(ClientLevel level, CallbackInfo ci) {
        SrHookRouter.worldChanged(SrHookRouter.Source.MINECRAFT_WORLD);
    }
}
