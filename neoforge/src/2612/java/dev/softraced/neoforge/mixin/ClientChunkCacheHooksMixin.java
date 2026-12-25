package dev.softraced.neoforge.mixin;

import dev.softraced.core.SrHookRouter;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.world.level.ChunkPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Client chunk load/unload notifications, so newly streamed chunks are voxelized without waiting for the sweep.
 * Version-specific because the load method's heightmap argument and the ChunkPos accessors differ between
 * NeoForge 1.21.1 and 26.1.2.
 */
@Mixin(value = ClientChunkCache.class, remap = false)
abstract class ClientChunkCacheHooksMixin {
    @Inject(method = "replaceWithPacketData(IILnet/minecraft/network/FriendlyByteBuf;Ljava/util/Map;Ljava/util/function/Consumer;)Lnet/minecraft/world/level/chunk/LevelChunk;", at = @At("RETURN"), remap = false, require = 0)
    private void softraced$chunkLoaded(int x, int z, net.minecraft.network.FriendlyByteBuf buf, java.util.Map<net.minecraft.world.level.levelgen.Heightmap.Types, long[]> heightmaps,
                                       java.util.function.Consumer<net.minecraft.network.protocol.game.ClientboundLevelChunkPacketData.BlockEntityTagOutput> consumer,
                                       CallbackInfoReturnable<?> cir) {
        if (cir.getReturnValue() != null) SrHookRouter.chunkColumnDirty(SrHookRouter.Source.MINECRAFT_CHUNK_LOAD, x, z);
    }

    @Inject(method = "drop(Lnet/minecraft/world/level/ChunkPos;)V", at = @At("HEAD"), remap = false, require = 0)
    private void softraced$chunkDropped(ChunkPos pos, CallbackInfo ci) {
        if (pos != null) SrHookRouter.chunkColumnDirty(SrHookRouter.Source.MINECRAFT_CHUNK_DROP, pos.x(), pos.z());
    }
}
