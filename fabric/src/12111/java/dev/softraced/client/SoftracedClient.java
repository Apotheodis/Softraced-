package dev.softraced.client;

import dev.softraced.core.*;
import dev.softraced.iris.GpuUploader;
import dev.softraced.iris.PackFiles;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.io.Reader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public final class SoftracedClient implements ClientModInitializer {
    public static final Logger LOG = LoggerFactory.getLogger("Softraced");
    private static SoftracedClient INSTANCE;
    private final SrEngine engine = new SrEngine();
    private final GpuUploader uploader = new GpuUploader();
    private volatile boolean guiActive;
    private volatile boolean integrationReady;
    private boolean workerCaptureLogPosted;
    private int lastLightingMode = -1;
    private final SrWorker worker = new SrWorker(50);
    private String lastPackName;
    private Object lastLevel;
    private String lastDimensionKey;
    private final java.util.concurrent.atomic.AtomicBoolean hookWorldLogged = new java.util.concurrent.atomic.AtomicBoolean();
    private final java.util.concurrent.atomic.AtomicBoolean hookPipelineLogged = new java.util.concurrent.atomic.AtomicBoolean();
    private boolean hookDirtyLogged;
    private boolean configLoaded;
    private Path configDir;
    private boolean keyWasDown, openSettingsNext;
    private long optsStamp = -1;
    private int optsTimer;
    private int failures;
    private static volatile boolean texturesOn = true;

    @Override
    public void onInitializeClient() {
        INSTANCE = this;
        SodiumRenderHook.install(() -> { if (INSTANCE != null) INSTANCE.uploader.uploadPending(); });
        configDir = net.fabricmc.loader.api.FabricLoader.getInstance().getConfigDir();
        loadExpandedConfig();
        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, context) -> dispatcher.register(
            ClientCommandManager.literal("softraced")
                .then(ClientCommandManager.literal("settings").executes(source -> { openSettingsNext = true; return 1; }))
                .then(ClientCommandManager.literal("reload").executes(source -> {
                    ensureConfig();
                    worker.lock();
                    try { loadConfig(); BlockTextures.clear(); engine.resetWorld(); uploader.invalidate(); }
                    finally { worker.unlock(); }
                    say("Softraced config and resource-pack textures reloaded");
                    return 1;
                }))
                .then(ClientCommandManager.literal("export")
                    .executes(source -> export(engine.config.exportRadius))
                    .then(ClientCommandManager.argument("radius", IntegerArgumentType.integer(1, 127))
                        .executes(source -> export(IntegerArgumentType.getInteger(source, "radius")))))));
        if (dev.softraced.config.SoftracedConfig.active().showStartupBanner) LOG.info("Softraced Minecraft 1.21.11 foundation initialized");
    }

    private static final class Level implements WorldView {
        final ClientLevel level;
        final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        private final java.util.Map<SectionKey, SectionCopy> sectionCopies = new java.util.HashMap<>();
        private final java.util.IdentityHashMap<BlockState, BlockData> descriptions = new java.util.IdentityHashMap<>();

        Level(ClientLevel level) { this.level = level; }
        public int minY() { return level.getMinY(); }
        public int maxYExclusive() { return level.getMinY() + level.getHeight(); }
        @Override public String dimensionKey() { return level.dimension().identifier().toString(); }
        @Override public boolean hasSkyLight() { return level.dimensionType().hasSkyLight(); }
        @Override public boolean hasCeiling() { return level.dimensionType().hasCeiling(); }
        @Override public float ambientLight() { return level.dimensionType().ambientLight(); }

        @Override public boolean isAirSection(int x, int y, int z) {
            return level.getChunk(x >> 4, z >> 4).getSection(level.getSectionIndex(y)).hasOnlyAir();
        }

        public Object stateAt(int x, int y, int z) { return level.getBlockState(pos.set(x, y, z)); }
        public BlockData describe(Object state) { return SoftracedClient.describe((BlockState) state); }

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


    static BlockData describe(BlockState state) {
        if (state.isAir()) return BlockData.airBlock();
        String key = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
        boolean solid = state.isSolidRender();
        boolean opaque = solid;
        List<double[]> boxes = null;
        if (!solid) {
            VoxelShape shape = state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
            if (shape.isEmpty()) shape = state.getShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);   // signs, heads, lanterns...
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
                    VoxelShape shape = state.getOcclusionShape();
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
        BlockData data = new BlockData(key, stateKey(key, state), SrEmissiveColor.emission(null, state.getLightEmission()), false, opaque,
            !state.getFluidState().isEmpty(), state.getMapColor(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).col, boxes);
        if (texturesOn) data = BlockTextures.apply(data);
        if (data.emission() > 0) data = BlockTextures.applyEmissiveColor(data, state);
        return data;
    }

    private static String stateKey(String key, BlockState state) {
        List<String> properties = new ArrayList<>();
        state.getValues().forEach((property, value) ->
            properties.add(property.getName() + "=" + propertyValueName(property, value)));
        return BlockStateKey.format(key, properties);
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static String propertyValueName(net.minecraft.world.level.block.state.properties.Property property, Comparable value) {
        return property.getName(value);
    }

    private static BlockData held(ItemStack stack) {
        if (stack.isEmpty() || !(stack.getItem() instanceof BlockItem blockItem)) return null;
        return describe(blockItem.getBlock().defaultBlockState());
    }

    private void tick(Minecraft mc) {
        pollSettingsKey(mc);
        ClientLevel level = mc.level;
        var player = mc.player;
        if (level == null || player == null) {
            if (worker.isRunning()) worker.stop();
            engine.setAsyncSnapshotProcessing(false);
            if (lastLevel != null) { lastLevel = null; lastDimensionKey = null; engine.dimension.clear(); uploader.invalidate(); }
            return;
        }
        ensureConfig();
        if (!dev.softraced.config.SoftracedConfig.active().enabled) {
            // Master toggle off: publish an inactive scene so the shader stops tracing, then stay idle.
            if (worker.isRunning()) worker.stop();
            engine.setAsyncSnapshotProcessing(false);
            if (worker.tryLock()) {
                try { engine.scene.enabled = false; } finally { worker.unlock(); }
            }
            if (integrationReady) {
                if (worker.tryLock()) {
                    try { uploader.publishInactiveScene(engine); } finally { worker.unlock(); }
                }
                uploader.tick(engine);
            }
            return;
        }
        uploader.clearInactiveScenePublished();
        String activePack = PackFiles.currentPackName();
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
            return; // No shader pack: leave Softraced's CPU and upload pipeline idle.
        }
        if (!Objects.equals(activePack, lastPackName)) integrationReady = false;
        // Menus still render the 3D world behind their UI. Stop Softraced's compute passes
        // explicitly; skipping scans/uploads alone leaves the previous scene SSBO active.
        if (mc.screen != null) {
            guiActive = true;
            if (worker.tryLock()) {
                try { engine.scene.enabled = false; } finally { worker.unlock(); }
            }
            if (integrationReady && engine.config.lightingMode() != 0) uploader.tick(engine); // OFF must perform no uploader/SSBO work
            return;
        }
        guiActive = false;
        texturesOn = engine.config.textureColors();
        Vec3 look = player.getViewVector(1.0f);
        PlayerView view = new PlayerView(player.getX(), player.getEyeY(), player.getZ(), look.x, look.y, look.z,
                held(player.getMainHandItem()), held(player.getOffhandItem()),
                player.getMainHandItem().hasFoil(), player.getOffhandItem().hasFoil());
        if (!Objects.equals(activePack, lastPackName)) integrationReady = false;
        if (!worker.tryLock()) {
            if (integrationReady && engine.config.lightingMode() != 0) uploader.tick(engine); // no OFF-mode uploader work
            return;
        }
        try {
            String dimensionKey = level.dimension().identifier().toString();
            if (level != lastLevel || !dimensionKey.equals(lastDimensionKey)) {
                lastLevel = level;
                lastDimensionKey = dimensionKey;
                engine.onWorldChanged();
                uploader.invalidate();
                LOG.info("Softraced dimension profile: {} minY={} maxY={} skyLight={} ceiling={} ambient={}",
                        dimensionKey, level.getMinY(), level.getMinY() + level.getHeight(),
                        level.dimensionType().hasSkyLight(), level.dimensionType().hasCeiling(), level.dimensionType().ambientLight());
            }
            if (SrHookRouter.consumeWorldReset()) {
                // LevelRenderer/LevelExtractor.setLevel fired since the last tick. The identity check above already resets on a
                // real level swap; this only records that the lifecycle hook is live.
                if (hookWorldLogged.compareAndSet(false, true)) LOG.info("Softraced Minecraft world lifecycle hook active");
            }
            if (SrHookRouter.consumePipelineReload()) {
                // Iris rebuilt or destroyed its pipeline (shaderpack reload/switch): re-read pack options next.
                optsTimer = 39;
                if (hookPipelineLogged.compareAndSet(false, true)) LOG.info("Softraced Iris pipeline lifecycle hook active");
            }
            engine.dimension.update(dimensionKey, level.getMinY(), level.getMinY() + level.getHeight(),
                    level.dimensionType().hasSkyLight(), level.dimensionType().hasCeiling(), level.dimensionType().ambientLight());
            String pack = activePack;
            if (!Objects.equals(pack, lastPackName)) {
                lastPackName = pack;
                engine.loadPack(PackFiles.read("shaders/softraced_lights.json").orElse(null), readConfigFile("softraced_lights.json"));
                loadAllModels();
                uploader.invalidate();
                refreshPackOptions(true);
            } else if (++optsTimer % 40 == 0) refreshPackOptions(false);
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
                engine.scene.enabled = lightingMode != 0;
                engine.setAsyncSnapshotProcessing(lightingMode != 0);
                if (lightingMode != 0) engine.tick(new Level(level), view);
                if (!hookDirtyLogged && (SrHookRouter.count(SrHookRouter.Source.MINECRAFT_SECTION) + SrHookRouter.count(SrHookRouter.Source.MINECRAFT_BLOCK) > 0
                        || SrHookRouter.count(SrHookRouter.Source.SODIUM_REBUILD) > 0)) {
                    hookDirtyLogged = true;
                    LOG.info("Softraced dirty-section hooks active: minecraftSections={} minecraftBlocks={} chunkLoads={} chunkDrops={} sodiumRebuilds={} irisLevelBegins={}",
                            SrHookRouter.count(SrHookRouter.Source.MINECRAFT_SECTION), SrHookRouter.count(SrHookRouter.Source.MINECRAFT_BLOCK),
                            SrHookRouter.count(SrHookRouter.Source.MINECRAFT_CHUNK_LOAD), SrHookRouter.count(SrHookRouter.Source.MINECRAFT_CHUNK_DROP),
                            SrHookRouter.count(SrHookRouter.Source.SODIUM_REBUILD), SrHookRouter.count(SrHookRouter.Source.IRIS_LEVEL_BEGIN));
                }
            }
        } finally {
            worker.unlock();
        }
        if (integrationReady && engine.config.lightingMode() != 0) {
            worker.start(() -> {
                if (!guiActive && integrationReady && engine.config.lightingMode() != 0) {
                    engine.processPendingSnapshots();
                    if (!workerCaptureLogPosted && engine.hasCompletedWorkerCapture()) {
                        workerCaptureLogPosted = true;
                        LOG.info("Softraced worker-side section palette snapshot capture completed");
                    }
                    uploader.publish(uploader.prepare(engine));
                }
            });
            uploader.tick(engine);
        } else if (worker.isRunning()) worker.stop();
    }

    private void ensureConfig() {
        if (configLoaded) return;
        configLoaded = true;
        loadConfig();
    }

    private String readConfigFile(String name) {
        try {
            Path file = configDir.resolve(name);
            return Files.isRegularFile(file) ? Files.readString(file, StandardCharsets.UTF_8) : null;
        } catch (IOException e) {
            LOG.warn("Could not read {}", name, e);
            return null;
        }
    }

    private void loadConfig() {
        Path file = configDir.resolve("softraced.json");
        try {
            if (Files.isRegularFile(file)) {
                try (Reader reader = Files.newBufferedReader(file)) { engine.setConfig(reader); }
            }
            loadExpandedConfig();
            if (!Files.isRegularFile(file) || !jsonHasExpandedKeys(file))
                dev.softraced.config.SoftracedConfig.save(file, engine.config, dev.softraced.config.SoftracedConfig.active());
        } catch (IOException | RuntimeException e) {
            LOG.warn("Could not read softraced.json", e);
        }
        loadExpandedConfig();
        engine.loadMaterials(readConfigFile("softraced_materials.json"));
        loadAllModels();
    }


    private void loadExpandedConfig() {
        dev.softraced.config.SoftracedConfig.setActive(dev.softraced.config.SoftracedConfig.load(configDir.resolve("softraced.json")));
        dev.softraced.core.SrTaskPool.shared().applyConfiguredWorkerLimit();
    }

    private static boolean jsonHasExpandedKeys(Path file) {
        try {
            var root = com.google.gson.JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8));
            return !root.isJsonObject() || root.getAsJsonObject().has("schemaVersion");
        } catch (IOException | RuntimeException e) { return true; }
    }

    private void saveExpandedSettings(dev.softraced.config.ConfigMenuModel model) {

        boolean restart;
        worker.lock();
        try {
            boolean beforeEmissive = dev.softraced.config.SoftracedConfig.active().emissiveBlockSync;
            boolean beforeTranslucent = dev.softraced.config.SoftracedConfig.active().translucentBlockSync;
            restart = engine.applySettings(model.legacy);
            dev.softraced.config.SoftracedConfig.setActive(model.expanded);
            if (beforeEmissive != model.expanded.emissiveBlockSync || beforeTranslucent != model.expanded.translucentBlockSync) {
                engine.resetWorld();
                uploader.invalidate();
            }
        } finally { worker.unlock(); }
        // Wave 8C: mirror the saved quality preset into the active shader pack's option file (fails open).
        try {
            var syncResult = dev.softraced.config.ShaderOptionSync.sync(dev.softraced.iris.PackFiles.optionsFile(), dev.softraced.config.SoftracedConfig.active().restirPreset, dev.softraced.config.SoftracedConfig.active().lightingScale);
            if (syncResult == dev.softraced.config.ShaderOptionSync.Result.UPDATED) LOG.info("Softraced preset synced to the active shader pack options; reload shaders to apply it.");
        } catch (Throwable ignored) { /* fail open: never block saving settings */ }
        dev.softraced.core.SrTaskPool.shared().applyConfiguredWorkerLimit();
        try { dev.softraced.config.SoftracedConfig.save(configDir.resolve("softraced.json"), engine.config, dev.softraced.config.SoftracedConfig.active()); }
        catch (IOException e) { LOG.warn("Could not save softraced.json", e); }
        if (restart) say("Window size changes after restart");
    }

    private void loadAllModels() {
        engine.clearModels();
        for (var entry : PackFiles.readVoxModels().entrySet()) {
            try { engine.setModel(entry.getKey(), VoxFormat.read(entry.getValue())); }
            catch (RuntimeException ex) { LOG.warn("Shader-pack model {} failed", entry.getKey(), ex); }
        }
        Path models = configDir.resolve("softraced_models");
        for (var entry : engine.config.blockModels.entrySet()) {
            try { engine.setModel(entry.getKey(), VoxFormat.read(Files.readAllBytes(models.resolve(entry.getValue())))); }
            catch (IOException | RuntimeException ex) { LOG.warn("Custom model {} -> {} failed", entry.getKey(), entry.getValue(), ex); }
        }
    }

    private void pollSettingsKey(Minecraft mc) {
        try {
            if (openSettingsNext && mc.screen == null) {
                openSettingsNext = false;
                mc.setScreen(settingsScreen(null));
                return;
            }
            int key = engine.config.settingsKey;
            if (key <= 0 || mc.screen != null) { keyWasDown = false; return; }
            boolean down = GLFW.glfwGetKey(mc.getWindow().handle(), key) == GLFW.GLFW_PRESS;
            if (down && !keyWasDown) mc.setScreen(settingsScreen(null));
            keyWasDown = down;
        } catch (Throwable t) { keyWasDown = false; }
    }

    /** Used by the Mod Menu integration ("Configure" button). */
    static Screen openSettings(Screen parent) { return INSTANCE == null ? parent : INSTANCE.settingsScreen(parent); }

    private Screen settingsScreen(Screen parent) {
        ensureConfig();
        return new SoftracedConfigScreen(parent, new dev.softraced.config.ConfigMenuModel(engine.config, dev.softraced.config.SoftracedConfig.active(), engine.packControlled()),
            this::saveExpandedSettings, packStatus());
    }

    private void refreshPackOptions(boolean force) {
        try {
            Path file = PackFiles.optionsFile();
            long stamp = file != null && Files.isRegularFile(file) ? Files.getLastModifiedTime(file).toMillis() : 0;
            if (!force && stamp == optsStamp) return;
            optsStamp = stamp;
            var defaults = PackOptions.parseDefaults(PackFiles.read("shaders/Settings.glsl").orElse(null));
            var overrides = stamp != 0 ? new HashMap<>(PackOptions.parseOverrides(Files.readString(file, StandardCharsets.UTF_8))) : new HashMap<String, String>();
            // Shaderpack defaults must not override the user's migrated Softraced performance settings.
            overrides.keySet().retainAll(defaults.keySet());
            if (defaults.containsKey(PackOptions.LIGHTING_MODE) && !overrides.containsKey(PackOptions.LIGHTING_MODE)) overrides.put(PackOptions.LIGHTING_MODE, defaults.get(PackOptions.LIGHTING_MODE));
            engine.applyPackOptions(overrides);
        } catch (IOException | RuntimeException ignored) { }
    }

    private void saveSettings(SettingsModel model) {
        worker.lock();
        boolean restart;
        try { restart = model.apply(engine); }
        finally { worker.unlock(); }
        try { dev.softraced.config.SoftracedConfig.save(configDir.resolve("softraced.json"), engine.config, dev.softraced.config.SoftracedConfig.active()); }
        catch (IOException e) { LOG.warn("Could not save softraced.json", e); }
        if (restart) say("Window size changes after restart");
    }

    private String packStatus() {
        return lastPackName == null
            ? "Shader pack: none active"
            : "Shader pack: " + lastPackName;
    }

    private int export(int radius) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) return 0;
        try {
            BlockPos pos = mc.player.blockPosition();
            byte[] vox;
            worker.lock();
            try { vox = engine.exportVox(new Level(mc.level), pos.getX(), pos.getY(), pos.getZ(), radius); }
            finally { worker.unlock(); }
            Path dir = configDir.resolve("softraced_exports");
            Files.createDirectories(dir);
            Path file = dir.resolve("export_" + System.currentTimeMillis() + ".vox");
            Files.write(file, vox);
            say("Exported " + (vox.length / 1024) + " KB to " + file);
            return 1;
        } catch (IOException | RuntimeException e) {
            say("Export failed: " + e);
            return 0;
        }
    }

    private static void say(String message) {
        var player = Minecraft.getInstance().player;
        if (player != null) player.displayClientMessage(Component.literal("[Softraced] " + message), false);
    }
}
