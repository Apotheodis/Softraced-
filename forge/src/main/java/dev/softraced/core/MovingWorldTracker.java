package dev.softraced.core;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Tracks active moving sub-level / ship coordinate frames for the current dimension
 * and emits deterministic geometry and ReSTIR-history invalidation signals on
 * registration, translation, rotation, dimension changes, and unloads.
 */
public final class MovingWorldTracker {
    public static final double DEFAULT_TRANSLATION_EPSILON = 1.0e-3;
    public static final double DEFAULT_ROTATION_COS_THRESHOLD = 0.99985; // ~1 degree

    public enum Reason {
        NONE,
        REGISTERED,
        TRANSLATED,
        ROTATED,
        DIMENSION_CHANGED,
        UNLOADED,
        CLEARED
    }

    public record UpdateResult(boolean geometryDirty, boolean historyInvalidated, Reason reason) {
        public static final UpdateResult NO_CHANGE = new UpdateResult(false, false, Reason.NONE);
    }

    private final double translationEpsilonSq;
    private final double rotationCosThreshold;
    private final Map<String, MovingWorldFrame> frames = new LinkedHashMap<>();
    private String activeDimensionId;

    public MovingWorldTracker() {
        this(DEFAULT_TRANSLATION_EPSILON, DEFAULT_ROTATION_COS_THRESHOLD);
    }

    public MovingWorldTracker(double translationEpsilon, double rotationCosThreshold) {
        if (!Double.isFinite(translationEpsilon) || translationEpsilon < 0.0) {
            throw new IllegalArgumentException("translationEpsilon must be finite and non-negative");
        }
        if (!Double.isFinite(rotationCosThreshold) || rotationCosThreshold < -1.0 || rotationCosThreshold > 1.0) {
            throw new IllegalArgumentException("rotationCosThreshold must be in [-1, 1]");
        }
        this.translationEpsilonSq = translationEpsilon * translationEpsilon;
        this.rotationCosThreshold = rotationCosThreshold;
    }

    public UpdateResult update(MovingWorldFrame frame) {
        if (frame == null) throw new IllegalArgumentException("frame must not be null");
        if (activeDimensionId != null && !activeDimensionId.equals(frame.dimensionId)) {
            boolean hadFrames = !frames.isEmpty();
            frames.clear();
            activeDimensionId = frame.dimensionId;
            frames.put(frame.id, frame);
            return new UpdateResult(true, true, hadFrames ? Reason.DIMENSION_CHANGED : Reason.REGISTERED);
        }
        activeDimensionId = frame.dimensionId;
        MovingWorldFrame previous = frames.get(frame.id);
        if (previous == null) {
            frames.put(frame.id, frame);
            return new UpdateResult(true, true, Reason.REGISTERED);
        }
        // Keep the accepted pose as the comparison anchor for sub-threshold jitter.
        // Storing every noisy sample would let transform consumers keep invalidating
        // histories while the tracker reports NO_CHANGE. It would also let many tiny
        // rotations accumulate without ever crossing the threshold.
        if (previous.rotationCosine(frame) < rotationCosThreshold) {
            frames.put(frame.id, frame);
            return new UpdateResult(true, true, Reason.ROTATED);
        }
        if (previous.translationDistanceSquared(frame) > translationEpsilonSq) {
            frames.put(frame.id, frame);
            return new UpdateResult(true, true, Reason.TRANSLATED);
        }
        return UpdateResult.NO_CHANGE;
    }

    public UpdateResult remove(String id) {
        if (id == null || frames.remove(id) == null) return UpdateResult.NO_CHANGE;
        return new UpdateResult(true, true, Reason.UNLOADED);
    }

    public UpdateResult onDimensionChange(String newDimensionId) {
        if (newDimensionId == null || newDimensionId.isBlank()) {
            throw new IllegalArgumentException("newDimensionId must not be blank");
        }
        if (newDimensionId.equals(activeDimensionId)) return UpdateResult.NO_CHANGE;
        boolean hadFrames = !frames.isEmpty();
        frames.clear();
        activeDimensionId = newDimensionId;
        return hadFrames ? new UpdateResult(true, true, Reason.DIMENSION_CHANGED) : UpdateResult.NO_CHANGE;
    }

    public UpdateResult clear() {
        boolean hadFrames = !frames.isEmpty();
        frames.clear();
        activeDimensionId = null;
        return hadFrames ? new UpdateResult(true, true, Reason.CLEARED) : UpdateResult.NO_CHANGE;
    }

    public MovingWorldFrame get(String id) {
        return id == null ? null : frames.get(id);
    }

    public List<MovingWorldFrame> snapshot() {
        return Collections.unmodifiableList(new ArrayList<>(frames.values()));
    }

    public int size() {
        return frames.size();
    }

    /**
     * Transforms local light records into world coordinates using the tracked frame
     * for {@code id}. Derived keys stay deterministic across frames and avoid the
     * four reserved handheld/glint key slots (-1..-4).
     */
    public List<SceneState.LightRec> transformLights(String id, Collection<SceneState.LightRec> localLights) {
        MovingWorldFrame frame = get(id);
        if (frame == null || localLights == null || localLights.isEmpty()) return List.of();
        long namespaceHash = fnv1a64(frame.id);
        List<SceneState.LightRec> transformed = new ArrayList<>(localLights.size());
        for (SceneState.LightRec local : localLights) {
            if (local == null) continue;
            double[] world = frame.localToWorld(local.x(), local.y(), local.z());
            long key = scopedKey(namespaceHash, local.key());
            transformed.add(new SceneState.LightRec(
                    key, (float) world[0], (float) world[1], (float) world[2],
                    local.radius(), local.r(), local.g(), local.b(),
                    local.intensity(), local.handheld(), local.traced()
            ));
        }
        return transformed;
    }

    static long scopedKey(long namespaceHash, long localKey) {
        long z = namespaceHash ^ (localKey + 0x9E3779B97F4A7C15L);
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        z = z ^ (z >>> 31);
        // Never collide with reserved handheld/glint keys (-1..-4).
        if (z >= -4L && z <= -1L) z ^= 0x5A5A5A5A5A5A5A5AL;
        return z;
    }

    private static long fnv1a64(String text) {
        long h = 0xCBF29CE484222325L;
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        for (byte b : bytes) {
            h ^= (b & 0xFFL);
            h *= 0x100000001B3L;
        }
        return h;
    }
}
