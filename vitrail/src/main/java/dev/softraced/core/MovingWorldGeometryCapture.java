package dev.softraced.core;

import java.util.ArrayList;
import java.util.List;

/**
 * Pure-core helper for capturing rotated moving-world block geometry into the
 * axis-aligned voxel grid. Given a {@link MovingWorldFrame} and a local
 * axis-aligned block box, it computes the conservative set of world-space
 * brick coordinates that the rotated box overlaps. Adapters call this on the
 * client thread when a sub-level/ship revision changes, then inject the
 * resulting cells into {@link VoxelGrid} via {@link VoxelGrid#setKind} /
 * {@link VoxelGrid#setFluid}. No third-party mod types are referenced and the
 * SSBO ABI is unchanged.
 */
public final class MovingWorldGeometryCapture {
    private MovingWorldGeometryCapture() {}

    /** Brick size in blocks (matches {@link VoxelGrid#BRICK}). */
    public static final int BRICK = 8;

    /**
     * Returns the conservative world-space brick coordinates overlapped by the
     * rotated local box {@code [localMinX,localMinY,localMinZ]..[localMaxX,localMaxY,localMaxZ]}.
     * Each entry is a packed brick coordinate {@code (bx << 40) | (by << 20) | bz}
     * where bx/by/bz are brick indices relative to {@code origin}. The result is
     * conservative: every brick that could contain any part of the rotated box
     * is included (some may be slightly loose, which is safe for capture).
     */
    public static List<Long> worldBricksCovered(MovingWorldFrame frame, int originX, int originY, int originZ,
                                                 double localMinX, double localMinY, double localMinZ,
                                                 double localMaxX, double localMaxY, double localMaxZ) {
        if (frame == null) throw new IllegalArgumentException("frame must not be null");
        double[] aabb = frame.worldSpaceAABB(localMinX, localMinY, localMinZ, localMaxX, localMaxY, localMaxZ);
        int minBrickX = floorDiv((int) Math.floor(aabb[0]) - originX, BRICK);
        int minBrickY = floorDiv((int) Math.floor(aabb[1]) - originY, BRICK);
        int minBrickZ = floorDiv((int) Math.floor(aabb[2]) - originZ, BRICK);
        int maxBrickX = floorDiv((int) Math.floor(aabb[3]) - originX, BRICK);
        int maxBrickY = floorDiv((int) Math.floor(aabb[4]) - originY, BRICK);
        int maxBrickZ = floorDiv((int) Math.floor(aabb[5]) - originZ, BRICK);
        long spanX = (long) maxBrickX - minBrickX + 1;
        long spanY = (long) maxBrickY - minBrickY + 1;
        long spanZ = (long) maxBrickZ - minBrickZ + 1;
        long count = spanX * spanY;
        if (count > Integer.MAX_VALUE - 8 || spanZ > (Integer.MAX_VALUE - 8) / count) {
            throw new IllegalArgumentException("moving-world box covers too many bricks");
        }
        List<Long> bricks = new ArrayList<>((int) (count * spanZ));
        for (int y = minBrickY; y <= maxBrickY; y++) {
            for (int z = minBrickZ; z <= maxBrickZ; z++) {
                for (int x = minBrickX; x <= maxBrickX; x++) {
                    bricks.add(packBrick(x, y, z));
                }
            }
        }
        return bricks;
    }

    /** Unpacks a packed brick coordinate into {x, y, z}, preserving negative brick indices. */
    public static int[] unpackBrick(long packed) {
        return new int[]{
            signExtend((int) (packed >>> 40), 22),
            signExtend((int) ((packed >>> 20) & 0xFFFFFL), 20),
            signExtend((int) (packed & 0xFFFFFL), 20)
        };
    }

    /** Converts a brick coordinate to the world-space min block coordinate of that brick. */
    public static int brickToWorld(int brick, int origin) {
        return brick * BRICK + origin;
    }

    /** Packs signed brick coordinates into 22/20/20-bit fields. */
    public static long packBrick(int x, int y, int z) {
        return ((long) (x & 0x3FFFFF) << 40) | ((long) (y & 0xFFFFF) << 20) | (z & 0xFFFFF);
    }

    private static int signExtend(int value, int bits) {
        int shift = 32 - bits;
        return (value << shift) >> shift;
    }

    private static int floorDiv(int a, int b) {
        int q = a / b;
        int r = a % b;
        return (r != 0 && (r < 0) != (b < 0)) ? q - 1 : q;
    }
}
