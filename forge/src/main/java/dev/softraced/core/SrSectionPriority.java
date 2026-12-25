package dev.softraced.core;

/**
 * Camera-distance ordering for dirty 8x8 section columns.
 * A sweep marks every in-window column once. Within a sweep the nearest unscanned column
 * is chosen first, so a chunk-load burst fills the area around the camera before distant columns.
 * When the sweep completes it restarts, which keeps distant columns from starving.
 */
public final class SrSectionPriority {
    private SrSectionPriority() {}

    public static long distanceSquared(int columnX, int columnZ, int cameraX, int cameraZ) {
        long dx = (long) columnX + 4L - cameraX;
        long dz = (long) columnZ + 4L - cameraZ;
        return dx * dx + dz * dz;
    }

    /**
     * Nearest column that is eligible and not yet swept. Returns -1 when every eligible column
     * has already been swept. Ties keep the lowest column index for deterministic scans.
     */
    public static int nearestUnswept(boolean[] swept, boolean[] eligible, int cols, int wcols,
                                     int originX, int originZ, int cameraX, int cameraZ) {
        int best = -1;
        long bestDist = Long.MAX_VALUE;
        for (int col = 0; col < cols; col++) {
            if (swept != null && swept[col]) continue;
            if (eligible != null && !eligible[col]) continue;
            int cx = originX + (col % wcols) * 8;
            int cz = originZ + (col / wcols) * 8;
            long dist = distanceSquared(cx, cz, cameraX, cameraZ);
            if (dist < bestDist) {
                bestDist = dist;
                best = col;
            }
        }
        return best;
    }

    public static boolean allSwept(boolean[] swept, int cols) {
        for (int col = 0; col < cols; col++) if (!swept[col]) return false;
        return true;
    }
}
