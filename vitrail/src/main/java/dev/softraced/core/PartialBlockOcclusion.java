package dev.softraced.core;

import java.util.List;

/**
 * Wave 9: VoxelShape-aware partial-block light occlusion.
 *
 * <p>A block is a full opaque light occluder only when the loader reports it as a solid render block <em>and</em> its
 * occlusion (or, as a fallback, collision/outline) {@code VoxelShape} fills the whole 1x1x1 cube. Partial or thin blocks
 * (slabs, stairs, fences, fence gates, walls, iron bars, panes, trapdoors, carpets, chains, lanterns, candles, pressure
 * plates, buttons, and modded blocks whose shape does not fill the cube) are therefore voxelized from their shape boxes as
 * partial geometry instead of blocking raytraced light like a full cube.
 *
 * <p>Pure Java (no Minecraft classes) so the decision is unit-testable on every loader. The loader glue measures the shape
 * once per {@code BlockState}; the resulting {@link BlockData} is cached in the existing per-state
 * {@code IdentityHashMap}, so the per-voxel snapshot loop never touches a {@code VoxelShape} and never allocates.
 */
public final class PartialBlockOcclusion {
    private PartialBlockOcclusion() {}

    /** Shapes whose covered volume is at least this fraction of the cube count as full occluders. */
    public static final double FULL_VOLUME = 0.999;
    private static final double EPS = 1.0e-4;

    /** Covered volume of block-local boxes (x0,y0,z0,x1,y1,z1), clamped to the unit cube. Overlaps are not subtracted. */
    public static double coveredVolume(List<double[]> boxes) {
        if (boxes == null || boxes.isEmpty()) return 0.0;
        double v = 0.0;
        for (int i = 0, n = boxes.size(); i < n; i++) {
            double[] b = boxes.get(i);
            if (b == null || b.length < 6) continue;
            double dx = Math.min(1.0, b[3]) - Math.max(0.0, b[0]);
            double dy = Math.min(1.0, b[4]) - Math.max(0.0, b[1]);
            double dz = Math.min(1.0, b[5]) - Math.max(0.0, b[2]);
            if (dx > 0 && dy > 0 && dz > 0) v += dx * dy * dz;
        }
        return Math.min(1.0, v);
    }

    /** True when the boxes cover (essentially) the whole cube. */
    public static boolean isFullCube(List<double[]> boxes) {
        if (boxes == null || boxes.isEmpty()) return false;
        if (boxes.size() == 1) {
            double[] b = boxes.get(0);
            if (b != null && b.length >= 6 && b[0] <= EPS && b[1] <= EPS && b[2] <= EPS
                    && b[3] >= 1.0 - EPS && b[4] >= 1.0 - EPS && b[5] >= 1.0 - EPS) return true;
        }
        return coveredVolume(boxes) >= FULL_VOLUME;
    }

    /**
     * Blocks whose current classification is deliberately preserved: leaves (graphics-dependent solidity), glass/ice
     * (handled by the translucent path) and fluids (lava is an opaque occluder, water is translucent).
     */
    public static boolean preservesLegacyClassification(String key, boolean fluid) {
        if (fluid) return true;
        if (key == null) return false;
        String path = key.substring(key.indexOf(':') + 1);
        return path.contains("leaves") || path.contains("glass") || path.equals("ice") || path.equals("frosted_ice")
                || path.contains("lava") || path.equals("water");
    }

    /**
     * Final opaque-cube decision.
     * @param solidRender   the loader's existing solid-render / opaque-cube result
     * @param shapeMeasured true when {@code shapeBoxes} came from a real VoxelShape query
     * @param shapeBoxes    occlusion shape boxes, or collision/outline boxes when the occlusion shape is unavailable
     */
    public static boolean opaqueCube(boolean solidRender, String key, boolean fluid, boolean shapeMeasured, List<double[]> shapeBoxes) {
        if (!solidRender) return false;
        if (!shapeMeasured || shapeBoxes == null || shapeBoxes.isEmpty()) return true;
        if (preservesLegacyClassification(key, fluid)) return true;
        return isFullCube(shapeBoxes);
    }

    /** Known vanilla partial/thin block families (diagnostics and tests; the shape volume is the authoritative signal). */
    public static boolean knownPartialFamily(String key) {
        if (key == null) return false;
        String p = key.substring(key.indexOf(':') + 1);
        return p.endsWith("_slab") || p.endsWith("_stairs") || p.endsWith("_fence") || p.endsWith("_fence_gate")
                || p.endsWith("_wall") || p.equals("iron_bars") || p.endsWith("_bars") || p.endsWith("_pane")
                || p.endsWith("_trapdoor") || p.endsWith("carpet") || p.equals("chain") || p.endsWith("_chain")
                || p.endsWith("lantern") || p.contains("candle") || p.endsWith("pressure_plate") || p.endsWith("_button")
                || p.equals("button");
    }
}
