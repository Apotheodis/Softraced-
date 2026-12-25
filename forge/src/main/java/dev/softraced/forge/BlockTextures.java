package dev.softraced.forge;

import dev.softraced.core.BlockData;
import dev.softraced.core.TextureColors;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;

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
            var res = Minecraft.getInstance().getResourceManager().getResource(new ResourceLocation(ns, path));
            if (res.isEmpty()) return null;
            try (InputStream in = res.get().open()) { return new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8); }
        } catch (Exception | LinkageError e) { return null; }
      }
      @Override public TextureColors.Tex load(String ns, String path) {
        try {
            var res = Minecraft.getInstance().getResourceManager().getResource(new ResourceLocation(ns, "textures/" + path + ".png"));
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

    /**
     * Recolours an emitter from the baked particle sprite average, then BlockColors tint,
     * then the map colour already stored on the block. Does not consult a vanilla block list.
     */
    static BlockData applyEmissiveColor(BlockData d, net.minecraft.world.level.block.state.BlockState state,
                                        net.minecraft.client.multiplayer.ClientLevel level, net.minecraft.core.BlockPos pos) {
        if (d == null || d.air() || d.emission() <= 0) return d;
        int sprite = spriteAverage(state);
        int texture = -1;
        if (d.faceColors() != null && d.faceColors().length == 6) {
            long r = 0, g = 0, b = 0;
            for (int c : d.faceColors()) { r += (c >> 16) & 255; g += (c >> 8) & 255; b += c & 255; }
            texture = (int) ((r / 6) << 16 | (g / 6) << 8 | (b / 6));
        }
        int source = sprite >= 0 ? sprite : texture;
        int tint = blockTint(state, level, pos);
        int rgb = dev.softraced.core.SrEmissiveColor.resolveRgb(source, tint, d.mapColor());
        if (rgb < 0) return d;
        int[] faces = new int[]{rgb, rgb, rgb, rgb, rgb, rgb};
        return d.withTextures(faces, d.material());
    }

    private static int spriteAverage(net.minecraft.world.level.block.state.BlockState state) {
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
                int px = image.getPixelRGBA(x, y);
                // NativeImage stores pixels as ABGR.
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

    private static int blockTint(net.minecraft.world.level.block.state.BlockState state,
                                 net.minecraft.client.multiplayer.ClientLevel level, net.minecraft.core.BlockPos pos) {
        try {
            var colors = Minecraft.getInstance().getBlockColors();
            int tint = level != null && pos != null
                    ? colors.getColor(state, level, pos, 0)
                    : colors.getColor(state, null, null, 0);
            return tint < 0 ? -1 : tint & 0xFFFFFF;
        } catch (RuntimeException | LinkageError ignored) {
            return -1;
        }
    }

    static BlockData apply(BlockData d) {
        if (d.air()) return d;
        Object[] t = CACHE.computeIfAbsent(d.key(), k -> new Object[]{TextureColors.faces(SOURCE, k), TextureColors.material(SOURCE, k)});
        return t[0] == null && t[1] == null ? d : d.withTextures((int[]) t[0], (float[]) t[1]);
    }
}
