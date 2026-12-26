package dev.softraced.neoforge;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

/** Minecraft 26.1.2 API adapter for NeoForge. */
final class NeoForgeCompat {
    static final String MC_VERSION = "26.1.2";

    private NeoForgeCompat() {}

    static Optional<Resource> getResource(ResourceManager manager, String namespace, String path) {
        return manager.getResource(Identifier.fromNamespaceAndPath(namespace, path));
    }

    /** Wave 9: occlusion VoxelShape (version-specific signature lives in this adapter). */
    static net.minecraft.world.phys.shapes.VoxelShape occlusionShape(BlockState state) {
        return state.getOcclusionShape();
    }

    static boolean isSolidRender(BlockState state) {
        return state.isSolidRender();
    }

    static long windowHandle(Minecraft mc) {
        return mc.getWindow().handle();
    }

    static int minY(ClientLevel level) {
        return level.getMinY();
    }

    static int maxYExclusive(ClientLevel level) {
        return level.getMaxY() + 1;
    }

    /** "minecraft:campfire[facing=north,lit=true]" - properties alphabetical. */
    static String stateKey(String blockKey, BlockState state) {
        Collection<Property<?>> properties = state.getProperties();
        if (properties.isEmpty()) return null;
        List<String> parts = new ArrayList<>(properties.size());
        for (Property<?> property : properties) {
            parts.add(property.getName() + "=" + valueName(property, state));
        }
        Collections.sort(parts);
        return blockKey + "[" + String.join(",", parts) + "]";
    }

    private static <T extends Comparable<T>> String valueName(Property<T> p, BlockState state) {
        return p.getName(state.getValue(p));
    }

    static String dimensionKey(ClientLevel level) {
        return level.dimension().identifier().toString();
    }

    static int chunkX(net.minecraft.world.level.ChunkPos pos) { return pos.x(); }
    static int chunkZ(net.minecraft.world.level.ChunkPos pos) { return pos.z(); }

    /** Average sRGB colour of the baked particle sprite's first frame, or -1 when unavailable. */
    static int particleSpriteAverage(BlockState state, ClientLevel level, BlockPos pos) {
        try {
            var models = Minecraft.getInstance().getModelManager().getBlockStateModelSet();
            var material = level != null && pos != null ? models.getParticleMaterial(state, level, pos) : models.getParticleMaterial(state);
            if (material == null || material.sprite() == null) return -1;
            var image = material.sprite().contents().getOriginalImage();
            if (image == null) return -1;
            int w = image.getWidth(), h = image.getHeight();
            if (w <= 0 || h <= 0) return -1;
            int n = Math.min(w, h);
            double r = 0, g = 0, b = 0, a = 0;
            for (int y = 0; y < n; y++) for (int x = 0; x < n; x++) {
                int px = image.getPixel(x, y);              // 26.x NativeImage.getPixel returns ARGB
                double al = ((px >>> 24) & 255) / 255.0;
                r += ((px >> 16) & 255) * al;
                g += ((px >> 8) & 255) * al;
                b += (px & 255) * al;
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
            var source = Minecraft.getInstance().getBlockColors().getTintSource(state, 0);
            if (source == null) return -1;
            int tint = level != null && pos != null ? source.colorInWorld(state, level, pos) : source.color(state);
            return tint < 0 ? -1 : tint & 0xFFFFFF;
        } catch (RuntimeException | LinkageError ignored) {
            return -1;
        }
    }
}
