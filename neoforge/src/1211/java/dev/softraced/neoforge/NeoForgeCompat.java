package dev.softraced.neoforge;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Minecraft 1.21.1 API adapter for NeoForge. */
final class NeoForgeCompat {
    static final String MC_VERSION = "1.21.1";

    private NeoForgeCompat() {}

    static Optional<Resource> getResource(ResourceManager manager, String namespace, String path) {
        return manager.getResource(ResourceLocation.fromNamespaceAndPath(namespace, path));
    }

    /** Wave 9: occlusion VoxelShape (version-specific signature lives in this adapter). */
    static net.minecraft.world.phys.shapes.VoxelShape occlusionShape(BlockState state) {
        return state.getOcclusionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
    }

    static boolean isSolidRender(BlockState state) {
        return state.isSolidRender(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
    }

    static long windowHandle(Minecraft mc) {
        return mc.getWindow().getWindow();
    }

    static int minY(ClientLevel level) {
        return level.getMinBuildHeight();
    }

    static int maxYExclusive(ClientLevel level) {
        return level.getMaxBuildHeight();
    }

    /** "minecraft:campfire[facing=north,lit=true]" - properties alphabetical. */
    static String stateKey(String blockKey, BlockState state) {
        var values = state.getValues();
        if (values.isEmpty()) return null;
        List<String> parts = new ArrayList<>(values.size());
        for (Map.Entry<Property<?>, Comparable<?>> e : values.entrySet()) {
            parts.add(e.getKey().getName() + "=" + valueName(e.getKey(), e.getValue()));
        }
        Collections.sort(parts);
        return blockKey + "[" + String.join(",", parts) + "]";
    }

    @SuppressWarnings("unchecked")
    private static <T extends Comparable<T>> String valueName(Property<T> p, Comparable<?> v) {
        return p.getName((T) v);
    }

    static String dimensionKey(ClientLevel level) {
        return level.dimension().location().toString();
    }

    static int chunkX(net.minecraft.world.level.ChunkPos pos) { return pos.x; }
    static int chunkZ(net.minecraft.world.level.ChunkPos pos) { return pos.z; }

    /** Average sRGB colour of the baked particle sprite's first frame, or -1 when unavailable. */
    static int particleSpriteAverage(BlockState state, ClientLevel level, BlockPos pos) {
        try {
            var sprite = Minecraft.getInstance().getBlockRenderer().getBlockModelShaper().getParticleIcon(state);
            if (sprite == null) return -1;
            var image = sprite.contents().getOriginalImage();
            if (image == null) return -1;
            int w = image.getWidth(), h = image.getHeight();
            if (w <= 0 || h <= 0) return -1;
            int n = Math.min(w, h);
            double r = 0, g = 0, b = 0, a = 0;
            for (int y = 0; y < n; y++) for (int x = 0; x < n; x++) {
                int px = image.getPixelRGBA(x, y);          // NativeImage stores ABGR on 1.21.1
                double al = ((px >>> 24) & 255) / 255.0;
                r += (px & 255) * al;
                g += ((px >> 8) & 255) * al;
                b += ((px >> 16) & 255) * al;
                a += al;
            }
            if (a < n * n * 0.2) return -1;
            return (Math.round((float) (r / a)) << 16) | (Math.round((float) (g / a)) << 8) | Math.round((float) (b / a));
        } catch (RuntimeException | LinkageError ignored) {
            return -1;
        }
    }

    /** BlockColors tint (0xRRGGBB) or -1 when the block has no tint. */
    static int blockTint(BlockState state, ClientLevel level, BlockPos pos) {
        try {
            var colors = Minecraft.getInstance().getBlockColors();
            int tint = level != null && pos != null ? colors.getColor(state, level, pos, 0) : colors.getColor(state, null, null, 0);
            return tint < 0 ? -1 : tint & 0xFFFFFF;
        } catch (RuntimeException | LinkageError ignored) {
            return -1;
        }
    }
}
