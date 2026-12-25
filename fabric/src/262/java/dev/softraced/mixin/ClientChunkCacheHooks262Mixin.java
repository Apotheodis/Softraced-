package dev.softraced.mixin;

import dev.softraced.core.SrHookRouter;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundLevelChunkPacketData;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Map;
import java.util.function.Consumer;

/**
 * Minecraft 26.2 client chunk load/unload notifications, so newly streamed chunks are voxelized without
 * waiting for the sweep. 26.2 signature (verified with javap on the 26.2 client):
 * replaceWithPacketData(int, int, FriendlyByteBuf, Map, Consumer), drop(ChunkPos). 26.3 changed the first method
 * to take a ClientboundLevelChunkPacketData, which is why this mixin is separate from the 26.3 one.
 * require = 0 keeps the game running if a renderer mod removes a method.
 */
@Mixin(value = ClientChunkCache.class, remap = false)
abstract class ClientChunkCacheHooks262Mixin {
    @Inject(method = "replaceWithPacketData(IILnet/minecraft/network/FriendlyByteBuf;Ljava/util/Map;Ljava/util/function/Consumer;)Lnet/minecraft/world/level/chunk/LevelChunk;",
            at = @At("RETURN"), remap = false, require = 0)
    private void softraced$chunkLoaded(int x, int z, FriendlyByteBuf buf, Map<Heightmap.Types, long[]> heightmaps,
                                       Consumer<ClientboundLevelChunkPacketData.BlockEntityTagOutput> consumer,
                                       CallbackInfoReturnable<LevelChunk> cir) {
        SrHookRouter.chunkColumnDirty(SrHookRouter.Source.MINECRAFT_CHUNK_LOAD, x, z);
    }

    @Inject(method = "drop(Lnet/minecraft/world/level/ChunkPos;)V", at = @At("HEAD"), remap = false, require = 0)
    private void softraced$chunkDropped(ChunkPos pos, CallbackInfo ci) {
        if (pos != null) SrHookRouter.chunkColumnDirty(SrHookRouter.Source.MINECRAFT_CHUNK_DROP, pos.x(), pos.z());
    }
}
