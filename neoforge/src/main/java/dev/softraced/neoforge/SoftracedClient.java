package dev.softraced.neoforge;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import dev.softraced.config.SoftracedConfig;
import dev.softraced.core.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;
import net.neoforged.neoforge.common.NeoForge;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/**
 * NeoForge 1.21.1 + Iris glue. All logic (scanning, 3D block shapes, lights, per-chunk limit, handheld lights, .vox models and
 * export) lives in dev.softraced.core.SrEngine; this class only supplies the world, the player, files, and the GL upload.
 * Minecraft calls use the 1.21.1 official (Mojang) names (NeoForge 1.21.1 runs Mojang-mapped: no reobfuscation).
 * STATUS: not compiled against Minecraft here (no NeoForge/MC jars offline) - the first Gradle build is the first compile.
 */
final class SoftracedClient {
    private static SoftracedClient INSTANCE;

    static void init(ModContainer container) {
        INSTANCE = new SoftracedClient();
        SodiumRenderHook.install(() -> { if (INSTANCE != null) INSTANCE.uploader.uploadPending(); });
        NeoForge.EVENT_BUS.register(INSTANCE);
        // "Config" button of this mod in NeoForge's Mods menu
        container.registerExtensionPoint(IConfigScreenFactory.class, (modContainer, parent) -> INSTANCE.settingsScreen(parent));
        SoftracedNeoForge.LOGGER.info("Softraced config screen registered (IConfigScreenFactory) for NeoForge Mods and Better ModList");
        INSTANCE.ensureConfig();
        SoftracedNeoForge.LOGGER.info("Softraced (NeoForge {}) initialised", NeoForgeCompat.MC_VERSION);
    }

    private final SrEngine engine = new SrEngine();
    private final GlUploader uploader = new GlUploader();
    private final Path configDir = FMLPaths.CONFIGDIR.get();
    private String lastPackName;
    private int nativeVoxFingerprint = 1;
    private Object lastLevel;
    private String lastDimensionKey;
    private volatile int failures;
    private boolean configLoaded;

    // ---------------------------------------------------------------- world / player adapters
    private static final class Level implements WorldView {
        final ClientLevel level;
        final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        private final java.util.Map<SectionKey, SectionCopy> sectionCopies = new java.util.HashMap<>();
        private final java.util.IdentityHashMap<BlockState, BlockData> descriptions = new java.util.IdentityHashMap<>();

        Level(ClientLevel level) { this.level = level; }
        public int minY() { return NeoForgeCompat.minY(level); }
        public int maxYExclusive() { return NeoForgeCompat.maxYExclusive(level); }
        @Override public String dimensionKey() { return NeoForgeCompat.dimensionKey(level); }
        @Override public boolean hasSkyLight() { return level.dimensionType().hasSkyLight(); }
        @Override public boolean hasCeiling() { return level.dimensionType().hasCeiling(); }
        @Override public float ambientLight() { return level.dimensionType().ambientLight(); }

        @Override public boolean isAirSection(int x, int y, int z) {
            return level.getChunk(x >> 4, z >> 4).getSection(level.getSectionIndex(y)).hasOnlyAir();
        }

        public Object stateAt(int x, int y, int z) { return level.getBlockState(pos.set(x, y, z)); }
        public BlockData describe(Object state) { return SoftracedClient.describe((BlockState) state, level, null); }

        @Override public float fluidHeight(Object state, BlockData data, int x, int y, int z) {
            if (data == null || !data.fluid()) return 0f;
            float nativeHeight = FluidGeometry.nativeHeight(state, level, pos.set(x, y, z));
            return Float.isFinite(nativeHeight) ? nativeHeight : WorldView.super.fluidHeight(data, x, y, z);
        }

        @Override public WorldView copyForWorker(int blockX, int blockZ, int originY, int top, boolean includeHalo,
                                                    java.util.function.Function<Object, BlockData> describer) {
            int width = includeHalo ? 9 : 8;
            int startX = blockX - (includeHalo ? 1 : 0);
            int startZ = blockZ - (includeHalo ? 1 : 0);
            int y0 = Math.max(minY(), originY - 1);
            if (top <= y0) return null;
            int minChunkX = startX >> 4;
            int maxChunkX = (startX + width - 1) >> 4;
            int minChunkZ = startZ >> 4;
            int maxChunkZ = (startZ + width - 1) >> 4;
            int minSectionY = y0 >> 4;
            // ColumnSnapshot fluid-height evaluation reads y + 1 at its uppermost captured cell.
            // Copy that one-block upper halo too, clamped at the dimension ceiling.
            int copyTop = Math.min(maxYExclusive(), top + 1);
            int maxSectionY = (copyTop - 1) >> 4;
            int chunkWidth = maxChunkX - minChunkX + 1;
            int chunkDepth = maxChunkZ - minChunkZ + 1;
            int sectionCount = maxSectionY - minSectionY + 1;
            SectionCopy[] copies = new SectionCopy[chunkWidth * chunkDepth * sectionCount];
            for (int sectionY = minSectionY; sectionY <= maxSectionY; sectionY++) {
                for (int chunkZ = minChunkZ; chunkZ <= maxChunkZ; chunkZ++) {
                    for (int chunkX = minChunkX; chunkX <= maxChunkX; chunkX++) {
                        SectionCopy section = copySection(chunkX, sectionY, chunkZ, describer);
                        int index = ((sectionY - minSectionY) * chunkDepth + (chunkZ - minChunkZ)) * chunkWidth
                                + (chunkX - minChunkX);
                        copies[index] = section;
                    }
                }
            }
            return new PaletteWorldView(minY(), maxYExclusive(), minChunkX, minChunkZ, minSectionY,
                    chunkWidth, chunkDepth, sectionCount, copies, new java.util.IdentityHashMap<>(descriptions));
        }

        private SectionCopy copySection(int chunkX, int sectionY, int chunkZ, java.util.function.Function<Object, BlockData> describer) {
            SectionKey key = new SectionKey(chunkX, sectionY, chunkZ);
            SectionCopy cached = sectionCopies.get(key);
            if (cached != null) return cached;
            var chunk = level.getChunk(chunkX, chunkZ);
            var section = chunk.getSection(level.getSectionIndex(sectionY << 4));
            net.minecraft.world.level.chunk.PalettedContainer<BlockState> states = section.getStates().copy();
            // Visit palette entries only. getAll() walks all 4096 cells; maybeHas() returns true without
            // visiting anything for a global palette, and only that case needs the full walk.
            if (states.maybeHas(state -> { descriptions.computeIfAbsent(state, describer); return false; }))
                states.getAll(state -> { descriptions.computeIfAbsent(state, describer); });
            SectionCopy copied = new SectionCopy(states, section.hasOnlyAir());
            sectionCopies.put(key, copied);
            return copied;
        }

        private record SectionKey(int chunkX, int sectionY, int chunkZ) {}
        private record SectionCopy(net.minecraft.world.level.chunk.PalettedContainer<BlockState> states, boolean allAir) {}

        /** Detached read-only view: no ClientLevel, chunk, mutable BlockPos, texture manager, or live registry lookup. */
        private static final class PaletteWorldView implements WorldView {
            private static final BlockState AIR_STATE = net.minecraft.world.level.block.Blocks.AIR.defaultBlockState();
            private static final BlockData AIR_DATA = BlockData.airBlock();
            private final int minY, maxYExclusive, minChunkX, minChunkZ, minSectionY;
            private final int chunkWidth, chunkDepth, sectionCount;
            private final SectionCopy[] sections;
            private final java.util.IdentityHashMap<BlockState, BlockData> descriptions;

            PaletteWorldView(int minY, int maxYExclusive, int minChunkX, int minChunkZ, int minSectionY,
                             int chunkWidth, int chunkDepth, int sectionCount, SectionCopy[] sections,
                             java.util.IdentityHashMap<BlockState, BlockData> descriptions) {
                this.minY = minY; this.maxYExclusive = maxYExclusive;
                this.minChunkX = minChunkX; this.minChunkZ = minChunkZ; this.minSectionY = minSectionY;
                this.chunkWidth = chunkWidth; this.chunkDepth = chunkDepth; this.sectionCount = sectionCount;
                this.sections = sections; this.descriptions = descriptions;
            }

            public int minY() { return minY; }
            public int maxYExclusive() { return maxYExclusive; }

            private SectionCopy sectionAt(int x, int y, int z) {
                int cx = (x >> 4) - minChunkX;
                int cz = (z >> 4) - minChunkZ;
                int sy = (y >> 4) - minSectionY;
                if (cx < 0 || cx >= chunkWidth || cz < 0 || cz >= chunkDepth || sy < 0 || sy >= sectionCount) return null;
                return sections[(sy * chunkDepth + cz) * chunkWidth + cx];
            }

            @Override public Object stateAt(int x, int y, int z) {
                SectionCopy section = sectionAt(x, y, z);
                return section == null ? AIR_STATE : section.states().get(x & 15, y & 15, z & 15);
            }

            @Override public BlockData describe(Object state) {
                return state instanceof BlockState blockState ? descriptions.getOrDefault(blockState, AIR_DATA) : AIR_DATA;
            }

            @Override public boolean isAirSection(int x, int y, int z) {
                SectionCopy section = sectionAt(x, y, z);
                return section != null && section.allAir();
            }

            @Override public float fluidHeight(Object state, BlockData data, int x, int y, int z) {
                if (data == null || !data.fluid()) return 0f;
                BlockData above = describe(stateAt(x, y + 1, z));
                if (above != null && above.fluid() && data.key().equals(above.key())) return 1f;
                float ownHeight = FluidGeometry.nativeOwnHeight(state);
                return Float.isFinite(ownHeight) ? ownHeight : WorldView.super.fluidHeight(data, x, y, z);
            }
        }
    }


    /** Mirrors config textureColors (read by the static describe). */
    private static volatile boolean texturesOn = true;

    static BlockData describe(BlockState state) {
        return describe(state, null, null);
    }

    /**
     * Describes a block state. When a live level and position are available, NeoForge's
     * positional {@code getLightEmission(level, pos)} is used so modded emitters that
     * depend on world context are discovered. Otherwise the state emission is used.
     */
    static BlockData describe(BlockState state, ClientLevel level, BlockPos pos) {
        if (state.isAir()) return BlockData.airBlock();
        var rl = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        String key = rl.toString();
        boolean solid = NeoForgeCompat.isSolidRender(state);
        boolean opaque = solid;
        List<double[]> boxes = null;
        if (!solid) {
            VoxelShape shape = state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
            if (shape.isEmpty() && SrEngine.wantsOutline(key)) shape = state.getShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);   // signs, heads, lanterns...
            if (!shape.isEmpty()) {
                boxes = new ArrayList<>();
                for (var bb : shape.toAabbs()) boxes.add(new double[]{bb.minX, bb.minY, bb.minZ, bb.maxX, bb.maxY, bb.maxZ});
            }
        } else {
            // Wave 9: a solid-render block only stays a full opaque light occluder when its VoxelShape fills the cube.
            boolean fluid = !state.getFluidState().isEmpty();
            if (!PartialBlockOcclusion.preservesLegacyClassification(key, fluid)) {
                List<double[]> occ = null;
                try {
                    VoxelShape shape = NeoForgeCompat.occlusionShape(state);
                    if (shape == null || shape.isEmpty()) shape = state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
                    if (shape != null && !shape.isEmpty()) {
                        occ = new ArrayList<>();
                        for (var bb : shape.toAabbs()) occ.add(new double[]{bb.minX, bb.minY, bb.minZ, bb.maxX, bb.maxY, bb.maxZ});
                    }
                } catch (RuntimeException | LinkageError ignored) {
                    occ = null;   // fail open: keep the legacy solid classification
                }
                opaque = PartialBlockOcclusion.opaqueCube(true, key, fluid, occ != null, occ);
                if (!opaque) boxes = occ;
            }
        }
        int emission = stateEmission(state, level, pos);
        int mapColor;
        try {
            mapColor = level != null && pos != null
                    ? state.getMapColor(level, pos).col
                    : state.getMapColor(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).col;
        } catch (RuntimeException | LinkageError ignored) {
            mapColor = state.getMapColor(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).col;
        }
        BlockData d = new BlockData(key, NeoForgeCompat.stateKey(key, state), emission, false, opaque, !state.getFluidState().isEmpty(),
                mapColor, boxes);
        if (texturesOn) d = BlockTextures.apply(d);
        if (emission > 0) d = BlockTextures.applyEmissiveColor(d, state, level, pos);
        return d;
    }

    private static int stateEmission(BlockState state, ClientLevel level, BlockPos pos) {
        int fallback;
        try { fallback = state.getLightEmission(); }
        catch (RuntimeException | LinkageError ignored) { fallback = 0; }
        if (level == null) return SrEmissiveColor.emission(null, fallback);
        try {
            BlockPos query = pos != null ? pos : BlockPos.ZERO;
            return SrEmissiveColor.emission(state.getLightEmission(level, query), fallback);
        } catch (RuntimeException | LinkageError ignored) {
            return SrEmissiveColor.emission(null, fallback);
        }
    }

    private static BlockData heldBlock(ItemStack stack) {
        if (stack.isEmpty() || !(stack.getItem() instanceof BlockItem bi)) return null;
        return describe(bi.getBlock().defaultBlockState());
    }

    // ---------------------------------------------------------------- tick
    @SubscribeEvent
    public void onClientTick(ClientTickEvent.Post e) {
        pollSettingsKey(Minecraft.getInstance());
        if (failures >= 5) return;
        try { tick(Minecraft.getInstance()); }
        catch (Throwable t) {
            if (++failures == 1 || failures == 5) SoftracedNeoForge.LOGGER.error("Softraced tick failed ({}/5){}", failures, failures == 5 ? " - disabled until restart" : "", t);
        }
    }

    private void tick(Minecraft mc) {
        ClientLevel level = mc.level;
        LocalPlayer player = mc.player;
        if (level == null || player == null || !IrisBridge.available()) {
            worker.start(() -> {});
            if (level == null || player == null) {
                if (lastLevel != null) { lastLevel = null; lastDimensionKey = null; engine.dimension.clear(); uploader.invalidate(); }
            }
            return;
        }
        ensureConfig();
        String activePack = IrisBridge.currentPackName();
        if (activePack == null) {
            integrationReady = false;
            guiActive = true;
            if (worker.isRunning()) worker.stop();
            engine.setAsyncSnapshotProcessing(false);
            if (lastPackName != null) {
                worker.lock();
                try { lastPackName = null; engine.applyPackOptions(Map.of()); engine.scene.enabled = false; engine.resetWorld(); uploader.invalidate(); }
                finally { worker.unlock(); }
            }
            return; // No active shader pack: no background scanning or buffer preparation.
        }
        if (!Objects.equals(activePack, lastPackName)) integrationReady = false;
        // Menus still render the 3D world behind their UI. Stop Softraced's compute passes
        // explicitly; skipping scans/uploads alone leaves the previous scene SSBO active.
        if (mc.screen != null) {
            guiActive = true;
            if (worker.tryLock()) {
                try { engine.scene.enabled = false; } finally { worker.unlock(); }
            }
            if (integrationReady && (engine.config.enabled && engine.config.lightingMode() != 0)) uploader.tick(engine); // OFF must perform no uploader/SSBO work
            return;
        }
        guiActive = false;
        texturesOn = engine.config.textureColors();
        Vec3 look = player.getViewVector(1.0F);
        PlayerView view = new PlayerView(player.getX(), player.getEyeY(), player.getZ(), look.x, look.y, look.z,
                heldBlock(player.getMainHandItem()), heldBlock(player.getOffhandItem()),
                player.getMainHandItem().hasFoil(), player.getOffhandItem().hasFoil());
        if (!Objects.equals(activePack, lastPackName)) integrationReady = false;
        if (!worker.tryLock()) {
            // The worker may hold the engine lock while packing. SSBO upload uses the lock-free
            // staging handoff, so the render thread still submits whatever was already published.
            if (integrationReady && (engine.config.enabled && engine.config.lightingMode() != 0)) uploader.tick(engine);
            return;
        }
        try {
            String dimensionKey = NeoForgeCompat.dimensionKey(level);
            if (level != lastLevel || !dimensionKey.equals(lastDimensionKey)) {
                lastLevel = level;
                lastDimensionKey = dimensionKey;
                engine.onWorldChanged();
                uploader.invalidate();
                SoftracedNeoForge.LOGGER.info("Softraced dimension profile: {} minY={} maxY={} skyLight={} ceiling={} ambient={}",
                        dimensionKey, NeoForgeCompat.minY(level), NeoForgeCompat.maxYExclusive(level),
                        level.dimensionType().hasSkyLight(), level.dimensionType().hasCeiling(), level.dimensionType().ambientLight());
            }
            engine.dimension.update(dimensionKey, NeoForgeCompat.minY(level), NeoForgeCompat.maxYExclusive(level),
                    level.dimensionType().hasSkyLight(), level.dimensionType().hasCeiling(), level.dimensionType().ambientLight());
            if (SrHookRouter.consumeWorldReset()) {
                // LevelRenderer.setLevel fired since the last tick. The identity check above already resets on a
                // real level swap; this only records that the lifecycle hook is live.
                if (hookWorldLogged.compareAndSet(false, true)) SoftracedNeoForge.LOGGER.info("Softraced Minecraft world lifecycle hook active");
            }
            if (SrHookRouter.consumePipelineReload()) {
                // Iris rebuilt or destroyed its pipeline (shaderpack reload/switch): re-read pack options next.
                optsTimer = 39;
                if (hookPipelineLogged.compareAndSet(false, true)) SoftracedNeoForge.LOGGER.info("Softraced Iris pipeline lifecycle hook active");
            }
            String pack = activePack;
            if (!Objects.equals(pack, lastPackName)) {
                lastPackName = pack;
                engine.loadPack(PackFiles.read("shaders/softraced_lights.json").orElse(null), readConfigFile("softraced_lights.json"));
                loadAllModels();
                uploader.invalidate();
                refreshPackOptions(true);
            } else if (++optsTimer % 40 == 0) { refreshPackOptions(false); refreshNativeVoxModels(); }
            int lightingMode = engine.config.lightingMode();
            if (lightingMode != lastLightingMode) {
                if (lightingMode == 0) { engine.resetWorld(); uploader.invalidate(); }
                lastLightingMode = lightingMode;
            }
            // Do not scan or launch CPU workers for arbitrary shaderpacks. The uploader
            // validates the active Iris/Oculus/Vitrail SSBO contract before world capture.
            boolean compatible = uploader.syncHolder();
            if (!compatible) {
                if (integrationReady) engine.resetWorld();
                integrationReady = false;
                engine.scene.enabled = false;
                engine.setAsyncSnapshotProcessing(false);
            } else {
                integrationReady = true;
                engine.scene.enabled = engine.config.enabled && lightingMode != 0;
                engine.setAsyncSnapshotProcessing(engine.config.enabled && lightingMode != 0);
                if (engine.config.enabled && lightingMode != 0) engine.tick(new Level(level), view);
                if (!hookDirtyLogged && (SrHookRouter.count(SrHookRouter.Source.MINECRAFT_SECTION) + SrHookRouter.count(SrHookRouter.Source.MINECRAFT_BLOCK) > 0
                        || SrHookRouter.count(SrHookRouter.Source.SODIUM_REBUILD) > 0)) {
                    hookDirtyLogged = true;
                    SoftracedNeoForge.LOGGER.info("Softraced dirty-section hooks active: minecraftSections={} minecraftBlocks={} chunkLoads={} chunkDrops={} sodiumRebuilds={} irisLevelBegins={}",
                            SrHookRouter.count(SrHookRouter.Source.MINECRAFT_SECTION), SrHookRouter.count(SrHookRouter.Source.MINECRAFT_BLOCK),
                            SrHookRouter.count(SrHookRouter.Source.MINECRAFT_CHUNK_LOAD), SrHookRouter.count(SrHookRouter.Source.MINECRAFT_CHUNK_DROP),
                            SrHookRouter.count(SrHookRouter.Source.SODIUM_REBUILD), SrHookRouter.count(SrHookRouter.Source.IRIS_LEVEL_BEGIN));
                }
            } // one inactive-scene publication; no recurring CPU work.
        } finally {
            worker.unlock();
        }
        if (integrationReady && (engine.config.enabled && engine.config.lightingMode() != 0)) {
            worker.start(() -> {
                if (!guiActive && integrationReady && (engine.config.enabled && engine.config.lightingMode() != 0)) {
                    engine.processPendingSnapshots();
                    if (!workerCaptureLogPosted && engine.hasCompletedWorkerCapture()) {
                        workerCaptureLogPosted = true;
                        SoftracedNeoForge.LOGGER.info("Softraced worker-side section palette snapshot capture completed");
                    }
                    uploader.publish(uploader.prepare(engine));
                }
            });
            worker.signal();
            uploader.tick(engine);
        } else if (worker.isRunning()) worker.stop();
    }

    // Serializes engine mutations with commands and settings; never runs world access on a worker.
    private volatile boolean guiActive;
    private volatile boolean integrationReady;
    private boolean workerCaptureLogPosted;
    private int lastLightingMode = -1;
    private final SrWorker worker = new SrWorker(50);
    private final java.util.concurrent.atomic.AtomicBoolean hookWorldLogged = new java.util.concurrent.atomic.AtomicBoolean();
    private final java.util.concurrent.atomic.AtomicBoolean hookPipelineLogged = new java.util.concurrent.atomic.AtomicBoolean();
    private boolean hookDirtyLogged;


    // ---------------------------------------------------------------- settings screen (K key, /softraced settings, Mods menu -> Config)
    private boolean keyWasDown, openSettingsNext;

    private void ensureConfig() { if (!configLoaded) { configLoaded = true; loadConfig(); } }

    private void pollSettingsKey(Minecraft mc) {
        try {
            if (openSettingsNext && mc.screen == null) { openSettingsNext = false; mc.setScreen(settingsScreen(null)); return; }
            int key = engine.config.settingsKey;
            if (key <= 0 || mc.screen != null || mc.getWindow() == null) { keyWasDown = false; return; }
            boolean down = GLFW.glfwGetKey(NeoForgeCompat.windowHandle(mc), key) == GLFW.GLFW_PRESS;
            if (down && !keyWasDown) mc.setScreen(settingsScreen(null));
            keyWasDown = down;
        } catch (Throwable t) { keyWasDown = false; }
    }

    private Screen settingsScreen(Screen parent) {
        ensureConfig();
        return new SoftracedConfigScreen(parent, engine.config, this::saveConfig, packStatus());
    }

    private String packStatus() {
        if (lastPackName == null) return "Shader pack: none active (Softraced idle)";
        return "Shader pack: " + lastPackName + (uploader.isLive() ? " - Softraced active" : " - no Softraced support detected")
                + (engine.packControlled().isEmpty() ? "" : " (" + engine.packControlled().size() + " settings from pack menu)");
    }

    // ---- settings that the shader pack shows in its own menu (SR_MOD_* options) ----
    private long optsStamp = -1;
    private int optsTimer;

    private void refreshPackOptions(boolean force) {
        try {
            Path f = PackFiles.optionsFile();
            long st = f != null && Files.isRegularFile(f) ? Files.getLastModifiedTime(f).toMillis() : 0;
            if (!force && st == optsStamp) return;
            optsStamp = st;
            var defs = PackOptions.parseDefaults(PackFiles.read("shaders/Settings.glsl").orElse(null));
            var ov = st != 0 ? new HashMap<>(PackOptions.parseOverrides(Files.readString(f, StandardCharsets.UTF_8))) : new HashMap<String, String>();
            // Shaderpack defaults must not override the user's migrated Softraced performance settings.
            ov.keySet().retainAll(defs.keySet());
            // Use the shaderpack-declared default mode until the player saves an override.
            if (defs.containsKey(PackOptions.LIGHTING_MODE) && !ov.containsKey(PackOptions.LIGHTING_MODE)) ov.put(PackOptions.LIGHTING_MODE, defs.get(PackOptions.LIGHTING_MODE));
            int n = engine.applyPackOptions(ov);
            if (force && n > 0) SoftracedNeoForge.LOGGER.info("Shader pack controls {} Softraced settings in its own menu", n);
        } catch (IOException | RuntimeException e) { /* keep the previous values */ }
    }

    private void saveConfig(SrConfig edited) {
        // Wave 8C: mirror the saved quality preset into the active shader pack's option file (fails open).
        try {
            var syncResult = dev.softraced.config.ShaderOptionSync.sync(PackFiles.optionsFile(), edited.restirPreset, edited.lightingScale);
            if (syncResult == dev.softraced.config.ShaderOptionSync.Result.UPDATED) SoftracedNeoForge.LOGGER.info("Softraced preset synced to the active shader pack options; reload shaders to apply it.");
        } catch (Throwable ignored) { /* fail open: never block saving settings */ }

        boolean restart;
        worker.lock();
        try { restart = engine.applySettings(edited); } finally { worker.unlock(); }
        applyRuntimeFlags();
        try { SoftracedConfig.save(configDir, edited); }
        catch (IOException ex) { SoftracedNeoForge.LOGGER.warn("Could not save softraced.json: {}", ex.toString()); }
        if (restart) say("Window size changes after you restart Minecraft (and enable \"Wide Voxel Window\" in the shader pack).");
    }

    private void applyRuntimeFlags() {
        dev.softraced.config.SoftracedConfig.applyRuntime(engine.config);
        SrTaskPool.shared().applyConfiguredWorkerLimit();
        NeoForgeGpuPassProfiler.setUserEnabled(engine.config.gpuProfiling);
        texturesOn = engine.config.textureColors();
    }

    // ---------------------------------------------------------------- config files (config/softraced.json, softraced_lights.json, softraced_models/*.vox)
    private String readConfigFile(String name) {
        try { Path p = configDir.resolve(name); return Files.isRegularFile(p) ? Files.readString(p, StandardCharsets.UTF_8) : null; }
        catch (IOException e) { return null; }
    }

    private void loadConfig() {
        try {
            SoftracedConfig.LoadResult loaded = SoftracedConfig.load(configDir);
            boolean wide = engine.config.wideWindow;
            var overlay = engine.config.overlay;
            boolean already = configAppliedOnce;
            engine.config = loaded.config();
            engine.config.overlay = overlay;
            if (already) engine.config.wideWindow = wide;
            configAppliedOnce = true;
            engine.applyLayout();
            applyRuntimeFlags();
            if (loaded.recoveredCorrupt()) {
                SoftracedNeoForge.LOGGER.warn("Softraced config/softraced.json was corrupt and was reset to defaults ({})", loaded.note());
            } else {
                SoftracedNeoForge.LOGGER.info("Softraced config {} ({})", loaded.created() ? "created" : "loaded", SoftracedConfig.file(configDir));
            }
            if (engine.config.verboseDiagnostics) {
                SoftracedNeoForge.LOGGER.info("Softraced diagnostics: enabled={} perfMode={} traceRadius={} scanColumnsPerTick={} gpuProfiling={} uploadIntervalTicks={} lightReselectIntervalTicks={}",
                        engine.config.enabled, engine.config.perfMode, engine.config.traceRadius, engine.config.scanColumnsPerTick,
                        engine.config.gpuProfiling, engine.config.uploadIntervalTicks, engine.config.lightReselectIntervalTicks);
            }
        } catch (IOException | RuntimeException e) {
            SoftracedNeoForge.LOGGER.warn("Could not read softraced.json: {}", e.toString());
        }
        engine.loadMaterials(readConfigFile("softraced_materials.json"));
        loadAllModels();
    }

    private boolean configAppliedOnce;

    private void loadAllModels() {
        loadAllModels(BlockTextures.readNativeVoxModels());
    }

    /** Native resource-pack models are lower priority than the active shaderpack, and user config wins over both. */
    private void loadAllModels(Map<String, byte[]> nativeModels) {
        engine.clearModels();
        for (var entry : nativeModels.entrySet()) {
            try { engine.setModel(entry.getKey(), VoxFormat.read(entry.getValue())); }
            catch (RuntimeException ex) { SoftracedNeoForge.LOGGER.warn("Resource-pack model {} failed: {}", entry.getKey(), ex.toString()); }
        }
        nativeVoxFingerprint = nativeVoxFingerprint(nativeModels);
        for (var entry : PackFiles.readVoxModels().entrySet()) {
            try { engine.setModel(entry.getKey(), VoxFormat.read(entry.getValue())); }
            catch (RuntimeException ex) { SoftracedNeoForge.LOGGER.warn("Shader-pack model {} failed: {}", entry.getKey(), ex.toString()); }
        }
        Path models = configDir.resolve("softraced_models");
        for (var entry : engine.config.blockModels.entrySet()) {
            try { engine.setModel(entry.getKey(), VoxFormat.read(Files.readAllBytes(models.resolve(entry.getValue())))); }
            catch (IOException | RuntimeException ex) { SoftracedNeoForge.LOGGER.warn("Custom model {} -> {} failed: {}", entry.getKey(), entry.getValue(), ex.toString()); }
        }
    }

    private static int nativeVoxFingerprint(Map<String, byte[]> models) {
        int hash = 1;
        var keys = new ArrayList<>(models.keySet());
        Collections.sort(keys);
        for (String key : keys) {
            hash = 31 * hash + key.hashCode();
            hash = 31 * hash + Arrays.hashCode(models.get(key));
        }
        return hash;
    }

    /** Detect resource-pack reloads and on-disk model changes without rescanning the world every tick. */
    private void refreshNativeVoxModels() {
        var models = BlockTextures.readNativeVoxModels();
        int fingerprint = nativeVoxFingerprint(models);
        if (fingerprint == nativeVoxFingerprint) return;
        loadAllModels(models);
        engine.resetWorld();
        uploader.invalidate();
        SoftracedNeoForge.LOGGER.info("Reloaded {} native resource-pack voxel models", models.size());
    }

    // ---------------------------------------------------------------- /softraced export [radius]
    @SubscribeEvent
    public void onCommands(RegisterClientCommandsEvent e) {
        e.getDispatcher().register(Commands.literal("softraced")
                .then(Commands.literal("settings").executes(c -> { openSettingsNext = true; return 1; }))
                .then(Commands.literal("reload").executes(c -> { ensureConfig(); worker.lock(); try { loadConfig(); BlockTextures.clear(); engine.resetWorld(); uploader.invalidate(); } finally { worker.unlock(); } say("Softraced config and resource-pack textures reloaded"); return 1; }))
                .then(Commands.literal("export")
                        .executes(c -> export(engine.config.exportRadius))
                        .then(Commands.argument("radius", IntegerArgumentType.integer(1, 127)).executes(c -> export(IntegerArgumentType.getInteger(c, "radius"))))));
    }

    private int export(int radius) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) return 0;
        try {
            BlockPos p = mc.player.blockPosition();
            byte[] vox;
            worker.lock();
            try { vox = engine.exportVox(new Level(mc.level), p.getX(), p.getY(), p.getZ(), radius); } finally { worker.unlock(); }
            Path dir = configDir.resolve("softraced_exports"); Files.createDirectories(dir);
            Path f = dir.resolve("export_" + System.currentTimeMillis() + ".vox");
            Files.write(f, vox);
            say("Exported " + vox.length / 1024 + " KB to " + f);
            return 1;
        } catch (IOException | RuntimeException ex) { say("Export failed: " + ex); return 0; }
    }

    private static void say(String s) { var p = Minecraft.getInstance().player; if (p != null) p.sendSystemMessage(Component.literal("[Softraced] " + s)); }


}
