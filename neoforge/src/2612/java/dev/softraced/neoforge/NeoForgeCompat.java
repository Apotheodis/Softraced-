package dev.softraced.neoforge;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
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
}
