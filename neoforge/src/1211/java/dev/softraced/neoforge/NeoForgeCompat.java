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
}
