package dev.softraced.core;

/**
 * Runtime profile of the dimension Softraced is scanning.
 * Height bounds and sky behaviour come from the live level, never from hardcoded vanilla
 * overworld / nether / end ranges, so modded dimensions keep their own minY/maxY and sky rules.
 */
public final class SrDimensionProfile {
    private String key = "";
    private int minY;
    private int maxYExclusive;
    private boolean hasSkyLight = true;
    private boolean hasCeiling;
    private float ambientLight;

    public String key() { return key; }
    public int minY() { return minY; }
    public int maxYExclusive() { return maxYExclusive; }
    public boolean hasSkyLight() { return hasSkyLight; }
    public boolean hasCeiling() { return hasCeiling; }
    public float ambientLight() { return ambientLight; }

    /** True when the dimension identity changed and cached voxels must be dropped. */
    public boolean update(String dimensionKey, int minBuildHeight, int maxBuildHeight,
                          boolean skyLight, boolean ceiling, float ambient) {
        String next = dimensionKey == null ? "" : dimensionKey;
        boolean changed = !next.equals(key);
        key = next;
        minY = minBuildHeight;
        maxYExclusive = Math.max(minBuildHeight, maxBuildHeight);
        hasSkyLight = skyLight;
        hasCeiling = ceiling;
        ambientLight = Float.isFinite(ambient) ? ambient : 0f;
        return changed;
    }

    public void clear() {
        key = "";
        minY = 0;
        maxYExclusive = 0;
        hasSkyLight = true;
        hasCeiling = false;
        ambientLight = 0f;
    }

    /** Clamps a world Y into this dimension's build range. */
    public int clampY(int y) {
        if (maxYExclusive <= minY) return minY;
        if (y < minY) return minY;
        if (y >= maxYExclusive) return maxYExclusive - 1;
        return y;
    }

    /**
     * Sky contribution scale. Dimensions without skylight, or with a ceiling, do not receive
     * open-sky light; ambient light still contributes a floor so caves and nether-like dimensions
     * are not treated as pitch black when the dimension type declares ambient light.
     */
    public float skyContribution() {
        if (!hasSkyLight || hasCeiling) return Math.max(0f, Math.min(1f, ambientLight));
        return 1f;
    }
}
