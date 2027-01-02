package dev.softraced.core;

/**
 * Immutable rigid-body transform describing a moving sub-level or ship frame
 * (such as a Sable sub-level or Valkyrien Skies ship) in the active world.
 *
 * <p>This is a pure, loader-independent core type: optional mod adapters supply
 * captured transforms from the client thread without exposing third-party types
 * to Softraced workers or changing the SSBO ABI.
 */
public final class MovingWorldFrame {
    public final String id;
    public final String dimensionId;
    public final double tx, ty, tz;
    public final double qx, qy, qz, qw;
    public final long revision;

    public MovingWorldFrame(String id, String dimensionId,
                            double tx, double ty, double tz,
                            double qx, double qy, double qz, double qw,
                            long revision) {
        if (id == null || id.isBlank()) throw new IllegalArgumentException("moving-world id must not be blank");
        if (dimensionId == null || dimensionId.isBlank()) {
            throw new IllegalArgumentException("moving-world dimensionId must not be blank");
        }
        if (!Double.isFinite(tx) || !Double.isFinite(ty) || !Double.isFinite(tz)
                || !Double.isFinite(qx) || !Double.isFinite(qy) || !Double.isFinite(qz) || !Double.isFinite(qw)) {
            throw new IllegalArgumentException("moving-world transform components must be finite");
        }
        double norm2 = qx * qx + qy * qy + qz * qz + qw * qw;
        if (!(norm2 > 1.0e-12) || !Double.isFinite(norm2)) {
            throw new IllegalArgumentException("moving-world quaternion must have positive finite norm");
        }
        double invNorm = 1.0 / Math.sqrt(norm2);
        this.id = id;
        this.dimensionId = dimensionId;
        this.tx = tx;
        this.ty = ty;
        this.tz = tz;
        this.qx = qx * invNorm;
        this.qy = qy * invNorm;
        this.qz = qz * invNorm;
        this.qw = qw * invNorm;
        this.revision = revision;
    }

    public static MovingWorldFrame identity(String id, String dimensionId, long revision) {
        return new MovingWorldFrame(id, dimensionId, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0, revision);
    }

    /** Transforms a sub-level/ship-local position into active world coordinates: R * p + t. */
    public double[] localToWorld(double x, double y, double z) {
        double[] rotated = rotate(qx, qy, qz, qw, x, y, z);
        rotated[0] += tx;
        rotated[1] += ty;
        rotated[2] += tz;
        return rotated;
    }

    /** Transforms an active world position back into sub-level/ship-local coordinates: R^T * (p - t). */
    public double[] worldToLocal(double x, double y, double z) {
        return rotate(-qx, -qy, -qz, qw, x - tx, y - ty, z - tz);
    }

    /** Rotates a sub-level/ship-local direction vector into active world coordinates. */
    public double[] localDirectionToWorld(double dx, double dy, double dz) {
        return rotate(qx, qy, qz, qw, dx, dy, dz);
    }

    /** Rotates an active world direction vector into sub-level/ship-local coordinates. */
    public double[] worldDirectionToLocal(double dx, double dy, double dz) {
        return rotate(-qx, -qy, -qz, qw, dx, dy, dz);
    }

    public double translationDistanceSquared(MovingWorldFrame other) {
        double dx = tx - other.tx;
        double dy = ty - other.ty;
        double dz = tz - other.tz;
        return dx * dx + dy * dy + dz * dz;
    }

    /**
     * Cosine of the relative rotation angle between two unit-quaternion orientations.
     * Uses |dot(q1, q2)| so antipodal quaternions (q and -q) report cos = 1.0.
     */
    public double rotationCosine(MovingWorldFrame other) {
        double dot = Math.abs(qx * other.qx + qy * other.qy + qz * other.qz + qw * other.qw);
        if (dot > 1.0) dot = 1.0;
        return Math.max(-1.0, Math.min(1.0, 2.0 * dot * dot - 1.0));
    }

    /**
     * Conservative world-space axis-aligned bounding box of the rotated local box
     * {@code [localMinX,localMinY,localMinZ]..[localMaxX,localMaxY,localMaxZ]}.
     * All eight local corners are rotated into world space; the returned
     * {@code [minX,minY,minZ,maxX,maxY,maxZ]} fully contains the rotated box
     * (may be slightly loose for diagonal rotations, which is safe for culling).
     * @return six doubles: minX, minY, minZ, maxX, maxY, maxZ
     */
    public double[] worldSpaceAABB(double localMinX, double localMinY, double localMinZ,
                                   double localMaxX, double localMaxY, double localMaxZ) {
        double[] cornersX = {localMinX, localMaxX};
        double[] cornersY = {localMinY, localMaxY};
        double[] cornersZ = {localMinZ, localMaxZ};
        double minX = Double.POSITIVE_INFINITY, minY = Double.POSITIVE_INFINITY, minZ = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY, maxZ = Double.NEGATIVE_INFINITY;
        for (double cx : cornersX) for (double cy : cornersY) for (double cz : cornersZ) {
            double[] w = localToWorld(cx, cy, cz);
            if (w[0] < minX) minX = w[0];
            if (w[1] < minY) minY = w[1];
            if (w[2] < minZ) minZ = w[2];
            if (w[0] > maxX) maxX = w[0];
            if (w[1] > maxY) maxY = w[1];
            if (w[2] > maxZ) maxZ = w[2];
        }
        return new double[]{minX, minY, minZ, maxX, maxY, maxZ};
    }

    private static double[] rotate(double qx, double qy, double qz, double qw,
                                   double x, double y, double z) {
        // v' = v + 2 * q_xyz x (q_xyz x v + w * v)
        double tx = 2.0 * (qy * z - qz * y);
        double ty = 2.0 * (qz * x - qx * z);
        double tz = 2.0 * (qx * y - qy * x);
        return new double[]{
            x + qw * tx + (qy * tz - qz * ty),
            y + qw * ty + (qz * tx - qx * tz),
            z + qw * tz + (qx * ty - qy * tx)
        };
    }
}
