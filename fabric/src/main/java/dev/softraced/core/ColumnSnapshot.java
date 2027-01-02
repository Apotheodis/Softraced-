package dev.softraced.core;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;

/**
 * Immutable, Minecraft-world-object-free snapshot of one 8x8xH voxel column plus the one-block
 * west/north halo needed by multi-block model spill checks. Loader adapters copy section palettes
 * and describe unique states on the client thread; dense cell extraction reads only those detached
 * palette copies on bounded CPU workers.
 */
public final class ColumnSnapshot implements WorldView {
    private static final int HALO_WIDTH = 9;
    private static final BlockData AIR_DATA = BlockData.airBlock();
    private final int blockX, blockZ, originY, minY, maxYExclusive;
    private final int startX, startZ, width;
    private final int captureOriginY;
    private final long generation;
    private final Object[] tokens;
    private final BlockData[] states;
    private final int[] stateIds;
    private final float[] fluidHeights;
    private final boolean[] airLayers;

    private static final StateToken AIR_TOKEN = new StateToken(-1);

    private static final class StateToken {
        final int id;
        StateToken(int id) { this.id = id; }
    }

    private ColumnSnapshot(int blockX, int blockZ, int originY, int minY, int maxYExclusive,
                           long generation, Object[] tokens, BlockData[] states, int[] stateIds, float[] fluidHeights,
                           int startX, int startZ, int width, boolean[] airLayers) {
        this.blockX = blockX;
        this.blockZ = blockZ;
        this.originY = originY;
        this.startX = startX;
        this.startZ = startZ;
        this.width = width;
        this.captureOriginY = Math.max(minY, originY - 1);
        this.minY = minY;
        this.maxYExclusive = maxYExclusive;
        this.generation = generation;
        this.tokens = tokens;
        this.states = states;
        this.stateIds = stateIds;
        this.fluidHeights = fluidHeights;
        this.airLayers = airLayers;
    }

    public static ColumnSnapshot capture(WorldView world, int blockX, int blockZ, int originY,
                                          int top, IdentityHashMap<Object, BlockData> descriptionCache,
                                          long generation) {
        return capture(world, blockX, blockZ, originY, top, descriptionCache, generation, true);
    }

    /** Omits the one-block west/north halo when no multi-block model spill checks are needed. */
    public static ColumnSnapshot capture(WorldView world, int blockX, int blockZ, int originY,
                                          int top, IdentityHashMap<Object, BlockData> descriptionCache,
                                          long generation, boolean includeHalo) {
        int minY = world.minY();
        int maxY = world.maxYExclusive();
        int y0 = Math.max(minY, originY - 1);
        int height = Math.max(0, top - y0);
        int width = includeHalo ? HALO_WIDTH : 8;
        int startX = blockX - (includeHalo ? 1 : 0);
        int startZ = blockZ - (includeHalo ? 1 : 0);
        int[] ids = new int[width * width * height];
        float[] heights = new float[ids.length];
        IdentityHashMap<Object, Integer> localIds = new IdentityHashMap<>();
        List<BlockData> descriptions = new ArrayList<>();
        int index = 0;
        // Terrain runs repeat the same state: resolve it once, not once per cell.
        Object lastState = null;
        int lastId = -1;
        BlockData lastData = null;
        boolean lastHasHeight = false;
        boolean lastAir = false;
        List<Boolean> hasHeight = new ArrayList<>();
        boolean[] airLayers = new boolean[Math.max(0, top - originY) >> 3]; // full 8-block layers from originY
        java.util.Arrays.fill(airLayers, true);
        int sectionY = Integer.MIN_VALUE;
        boolean airSection = false;
        planes:
        for (int y = y0; y < top; y++) {
            if ((y >> 4) != sectionY) { // the column is at most 9 wide, so its corners touch every chunk it covers
                sectionY = y >> 4;
                int endX = startX + width - 1, endZ = startZ + width - 1;
                airSection = world.isAirSection(startX, y, startZ) && world.isAirSection(endX, y, startZ)
                        && world.isAirSection(startX, y, endZ) && world.isAirSection(endX, y, endZ);
            }
            int layer = y >= originY ? (y - originY) >> 3 : -1;
            boolean planeAir = true;
            for (int z = startZ; z < startZ + width; z++) {
                for (int x = startX; x < startX + width; x++) {
                    Object state = world.stateAt(x, y, z);
                    if (lastId < 0 || state != lastState) {
                        Integer id = localIds.get(state);
                        if (id == null) {
                            id = descriptions.size();
                            localIds.put(state, id);
                            BlockData data = descriptionCache.get(state);
                            if (data == null) {
                                data = copy(world.describe(state));
                                descriptionCache.put(state, data);
                            }
                            descriptions.add(data);
                            String stateKey = data.stateKey();
                            boolean embeddedFluid = stateKey != null
                                    && (stateKey.contains("waterlogged=true") || stateKey.contains("fluidlogged=true"));
                            hasHeight.add(data.fluid() && !embeddedFluid);
                        }
                        lastState = state;
                        lastId = id;
                        lastData = descriptions.get(lastId);
                        lastHasHeight = hasHeight.get(lastId);
                        lastAir = lastData.air();
                    }
                    ids[index] = lastId;
                    planeAir &= lastAir;
                    heights[index] = lastHasHeight
                            ? Math.max(0f, Math.min(1f, world.fluidHeight(state, lastData, x, y, z))) : 0f;
                    index++;
                    if (airSection) { // one read stands for the whole plane
                        java.util.Arrays.fill(ids, index, index + width * width - 1, lastId);
                        index += width * width - 1;
                        continue planes;
                    }
                }
            }
            if (!planeAir && layer >= 0 && layer < airLayers.length) airLayers[layer] = false;
        }
        Object[] tokens = new Object[descriptions.size()];
        for (int i = 0; i < tokens.length; i++) tokens[i] = new StateToken(i);
        return new ColumnSnapshot(blockX, blockZ, originY, minY, maxY, generation,
                tokens, descriptions.toArray(new BlockData[0]), ids, heights, startX, startZ, width, airLayers);
    }

    private static BlockData copy(BlockData d) {
        if (d == null) return BlockData.airBlock();
        List<double[]> boxes = null;
        if (d.boxes() != null) {
            boxes = new ArrayList<>(d.boxes().size());
            for (double[] box : d.boxes()) boxes.add(box == null ? null : box.clone());
        }
        int[] faces = d.faceColors() == null ? null : d.faceColors().clone();
        float[] material = d.material() == null ? null : d.material().clone();
        return new BlockData(d.key(), d.stateKey(), d.emission(), d.air(), d.opaqueCube(),
                d.fluid(), d.mapColor(), boxes, faces, material);
    }

    @Override public int minY() { return minY; }
    @Override public int maxYExclusive() { return maxYExclusive; }

    @Override public Object stateAt(int x, int y, int z) {
        int id = stateIndexAt(x, y, z);
        return id < 0 ? AIR_TOKEN : tokens[id];
    }

    /** Dense state id at a coordinate, or -1 for the out-of-snapshot air handle. */
    int stateIndexAt(int x, int y, int z) {
        int ix = x - startX, iz = z - startZ, iy = y - captureOriginY;
        if (ix < 0 || ix >= width || iz < 0 || iz >= width || iy < 0
                || iy >= stateIds.length / (width * width)) return -1;
        return stateIds[(iy * width + iz) * width + ix];
    }

    /** Dense index of a handle returned by {@link #stateAt}; -1 for the out-of-snapshot air handle. */
    static int indexOf(Object state) { return state instanceof StateToken token ? token.id : -1; }

    /** True if the 8-block layer starting at y (a multiple of 8 above originY) was captured entirely as air. */
    boolean isAirLayer(int y) {
        int layer = (y - originY) >> 3;
        return layer >= 0 && layer < airLayers.length && airLayers[layer];
    }

    @Override public BlockData describe(Object state) {
        if (!(state instanceof StateToken token) || token.id < 0 || token.id >= states.length)
            return AIR_DATA;
        return states[token.id];
    }

    BlockData describeIndex(int id) {
        return id < 0 || id >= states.length ? AIR_DATA : states[id];
    }

    @Override public float fluidHeightAt(int x, int y, int z) {
        int ix = x - startX, iz = z - startZ, iy = y - captureOriginY;
        if (ix < 0 || ix >= width || iz < 0 || iz >= width || iy < 0
                || iy >= fluidHeights.length / (width * width)) return 0f;
        return fluidHeights[(iy * width + iz) * width + ix];
    }

    public int blockX() { return blockX; }
    public int blockZ() { return blockZ; }
    public int originY() { return originY; }
    public long generation() { return generation; }
    /** Immutable block descriptions captured on the client thread; safe for parallel CPU geometry preparation. */
    public BlockData[] descriptions() { return states.clone(); }

    /** Approximate heap bytes retained by this immutable snapshot (arrays + references + object headers). */
    public long estimatedRetainedBytes() {
        long bytes = 96L;
        if (tokens != null) bytes += 16L + 4L * tokens.length + 24L * tokens.length; // references + token objects
        if (states != null) bytes += 16L + 4L * states.length;                     // references to shared BlockData
        if (stateIds != null) bytes += 16L + 4L * stateIds.length;
        if (fluidHeights != null) bytes += 16L + 4L * fluidHeights.length;
        if (airLayers != null) bytes += 16L + airLayers.length;
        return bytes;
    }
    public int uniqueStateCount() { return states.length; }
    public int capturedCellCount() { return stateIds.length; }
}
