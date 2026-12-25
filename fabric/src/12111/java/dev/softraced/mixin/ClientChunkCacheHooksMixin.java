package dev.softraced.mixin;

import dev.softraced.core.SrHookRouter;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundLevelChunkPacketData;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Map;
import java.util.function.Consumer;

/**
 * Minecraft 1.21.11 client chunk load/unload notifications, so newly streamed chunks are voxelized without waiting
 * for the sweep. 1.21.11 signature: replaceWithPacketData(int, int, FriendlyByteBuf, Map, Consumer), drop(ChunkPos).
 * Target and method names are intermediary (production namespace on 1.21.11).
 */
@Mixin(targets = "net.minecraft.class_631", remap = false)
abstract class ClientChunkCacheHooksMixin {
    /** ClientChunkCache.replaceWithPacketData(int, int, FriendlyByteBuf, Map, Consumer) */
    @Inject(method = "method_16020(IILnet/minecraft/class_2540;Ljava/util/Map;Ljava/util/function/Consumer;)Lnet/minecraft/class_2818;",
            at = @At("RETURN"), remap = false, require = 0)
    private void softraced$chunkLoaded(int x, int z, FriendlyByteBuf buf, Map<?, ?> heightmaps,
                                       Consumer<ClientboundLevelChunkPacketData.BlockEntityTagOutput> consumer,
                                       CallbackInfoReturnable<LevelChunk> cir) {
        SrHookRouter.chunkColumnDirty(SrHookRouter.Source.MINECRAFT_CHUNK_LOAD, x, z);
    }

    /** ClientChunkCache.drop(ChunkPos) */
    @Inject(method = "method_2859(Lnet/minecraft/class_1923;)V", at = @At("HEAD"), remap = false, require = 0)
    private void softraced$chunkDropped(ChunkPos pos, CallbackInfo ci) {
        if (pos != null) SrHookRouter.chunkColumnDirty(SrHookRouter.Source.MINECRAFT_CHUNK_DROP, pos.x, pos.z);
    }
}
