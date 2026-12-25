package dev.softraced.client;

import dev.softraced.core.BlockData;
import dev.softraced.core.TextureColors;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;

/** Reads block textures of the active resource pack (per-face colours, LabPBR _s materials) and attaches them to BlockData. Client thread only. */
final class BlockTextures {
    private BlockTextures() {}
    private static final Map<String, Object[]> CACHE = new HashMap<>();   // block id -> [faces (int[]) or null, material (float[]) or null]

    private static final TextureColors.Source SOURCE = new TextureColors.Source() {
      @Override public String loadText(String ns, String path) {
        try {
            var res = Minecraft.getInstance().getResourceManager().getResource(Identifier.fromNamespaceAndPath(ns, path));
            if (res.isEmpty()) return null;
            try (InputStream in = res.get().open()) { return new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8); }
        } catch (Exception | LinkageError e) { return null; }
      }
      @Override public TextureColors.Tex load(String ns, String path) {
        try {
            var res = Minecraft.getInstance().getResourceManager().getResource(Identifier.fromNamespaceAndPath(ns, "textures/" + path + ".png"));
            if (res.isEmpty()) return null;
            try (InputStream in = res.get().open()) {
                BufferedImage img = ImageIO.read(in);
                if (img == null) return null;
                int w = img.getWidth(), h = img.getHeight();
                int[] px = new int[w * h];
                img.getRGB(0, 0, w, h, px, 0, w);
                return new TextureColors.Tex(w, h, px);
            }
        } catch (Exception | LinkageError e) { return null; }
      }
    };

    /** Forget everything (after a resource pack change: /softraced reload). */
    static void clear() { CACHE.clear(); }

    /**
     * Reads native Minecraft resource-pack models from
     * assets/<namespace>/softraced_models/<block path>.vox.
     * ResourceManager has already applied pack priority, so each resource id resolves
     * to the highest-priority enabled resource-pack entry.
     */
    static Map<String, byte[]> readNativeVoxModels() {
        var result = new java.util.LinkedHashMap<String, byte[]>();
        try {
            var resources = Minecraft.getInstance().getResourceManager()
                    .listResources("softraced_models", id -> id.getPath().endsWith(".vox"));
            for (var entry : resources.entrySet()) {
                String key = dev.softraced.core.VoxResourcePath.key(entry.getKey().getNamespace(), entry.getKey().getPath());
                if (key == null) continue;
                try (InputStream in = entry.getValue().open()) {
                    result.put(key, in.readAllBytes());
                } catch (Exception | LinkageError ignored) {
                    // An unreadable optional model must not prevent other resource-pack models from loading.
                }
            }
        } catch (Exception | LinkageError ignored) {
            // Resource packs may be unavailable during early startup or shutdown.
        }
        return result;
    }

    static BlockData apply(BlockData d) {
        if (d.air()) return d;
        Object[] t = CACHE.computeIfAbsent(d.key(), k -> new Object[]{TextureColors.faces(SOURCE, k), TextureColors.material(SOURCE, k)});
        return t[0] == null && t[1] == null ? d : d.withTextures((int[]) t[0], (float[]) t[1]);
    }

    /**
     * Recolours an emitter from the runtime resource-pack texture average (per-face colours already attached
     * to the block), multiplied by the block colour tint, then the map colour. Does not consult a vanilla block list.
     */
    static BlockData applyEmissiveColor(BlockData d, net.minecraft.world.level.block.state.BlockState state) {
        if (d == null || d.air() || d.emission() <= 0) return d;
        int texture = -1;
        if (d.faceColors() != null && d.faceColors().length == 6) {
            long r = 0, g = 0, b = 0;
            for (int c : d.faceColors()) { r += (c >> 16) & 255; g += (c >> 8) & 255; b += c & 255; }
            texture = (int) ((r / 6) << 16 | (g / 6) << 8 | (b / 6));
        }
        int tint = blockTint(state);
        int rgb = dev.softraced.core.SrEmissiveColor.resolveRgb(texture, tint, d.mapColor());
        if (rgb < 0) return d;
        int[] faces = new int[]{rgb, rgb, rgb, rgb, rgb, rgb};
        return d.withTextures(faces, d.material());
    }

    private static int blockTint(net.minecraft.world.level.block.state.BlockState state) {
        try {
            var source = Minecraft.getInstance().getBlockColors().getTintSource(state, 0);
            if (source == null) return -1;
            int tint = source.color(state);
            return tint < 0 ? -1 : tint & 0xFFFFFF;
        } catch (RuntimeException | LinkageError ignored) {
            return -1;
        }
    }
}
