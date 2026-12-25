package dev.softraced.forge.mixin;

import dev.softraced.core.SrHookRouter;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundLevelChunkPacketData;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.function.Consumer;

/** Client chunk load/unload notifications, so newly streamed chunks are voxelized without waiting for the sweep. */
@Mixin(ClientChunkCache.class)
abstract class ClientChunkCacheHooksMixin {
    @Inject(method = "replaceWithPacketData(IILnet/minecraft/network/FriendlyByteBuf;Lnet/minecraft/nbt/CompoundTag;Ljava/util/function/Consumer;)Lnet/minecraft/world/level/chunk/LevelChunk;",
            at = @At("RETURN"), require = 0)
    private void softraced$chunkLoaded(int x, int z, FriendlyByteBuf buf, CompoundTag tag,
                                       Consumer<ClientboundLevelChunkPacketData.BlockEntityTagOutput> consumer,
                                       CallbackInfoReturnable<LevelChunk> cir) {
        SrHookRouter.chunkColumnDirty(SrHookRouter.Source.MINECRAFT_CHUNK_LOAD, x, z);
    }

    @Inject(method = "drop(II)V", at = @At("HEAD"), require = 0)
    private void softraced$chunkDropped(int x, int z, CallbackInfo ci) {
        SrHookRouter.chunkColumnDirty(SrHookRouter.Source.MINECRAFT_CHUNK_DROP, x, z);
    }
}
