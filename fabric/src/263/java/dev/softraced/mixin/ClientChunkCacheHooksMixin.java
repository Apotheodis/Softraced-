package dev.softraced.mixin;

import dev.softraced.core.SrHookRouter;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.network.protocol.game.ClientboundLevelChunkPacketData;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Minecraft 26.3 / 26.4.1 client chunk load/unload notifications, so newly streamed chunks are voxelized without
 * waiting for the sweep. 26.x signature: replaceWithPacketData(int, int, ClientboundLevelChunkPacketData), drop(ChunkPos).
 */
@Mixin(value = ClientChunkCache.class, remap = false)
abstract class ClientChunkCacheHooksMixin {
    @Inject(method = "replaceWithPacketData(IILnet/minecraft/network/protocol/game/ClientboundLevelChunkPacketData;)Lnet/minecraft/world/level/chunk/LevelChunk;",
            at = @At("RETURN"), remap = false, require = 0)
    private void softraced$chunkLoaded(int x, int z, ClientboundLevelChunkPacketData data, CallbackInfoReturnable<LevelChunk> cir) {
        SrHookRouter.chunkColumnDirty(SrHookRouter.Source.MINECRAFT_CHUNK_LOAD, x, z);
    }

    @Inject(method = "drop(Lnet/minecraft/world/level/ChunkPos;)V", at = @At("HEAD"), remap = false, require = 0)
    private void softraced$chunkDropped(ChunkPos pos, CallbackInfo ci) {
        if (pos != null) SrHookRouter.chunkColumnDirty(SrHookRouter.Source.MINECRAFT_CHUNK_DROP, pos.x(), pos.z());
    }
}
