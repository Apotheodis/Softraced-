package dev.softraced.forge;

import com.mojang.brigadier.arguments.IntegerArgumentType;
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
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.minecraftforge.client.event.RegisterClientCommandsEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.client.ConfigScreenHandler;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.loading.FMLPaths;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/**
 * Forge 1.20.1 + Oculus glue. All logic (scanning, 3D block shapes, lights, per-chunk limit, handheld lights, .vox models and
 * export) lives in dev.softraced.core.SrEngine; this class only supplies the world, the player, files, and the GL upload.
 * Minecraft calls use the 1.20.1 official (Mojang) names; ForgeGradle's reobfJar maps them for production.
 * STATUS: not compiled against Minecraft here (no Forge/MC jars offline) - the first Gradle build is the first compile.
 */
final class SoftracedClient {
    private static SoftracedClient INSTANCE;

    static void init() {
        INSTANCE = new SoftracedClient();
        SodiumRenderHook.install(() -> { if (INSTANCE != null) INSTANCE.uploader.uploadPending(); });
        MinecraftForge.EVENT_BUS.register(INSTANCE);
        // "Config" button of this mod in Forge's Mods menu
        ModLoadingContext.get().registerExtensionPoint(ConfigScreenHandler.ConfigScreenFactory.class,
                () -> new ConfigScreenHandler.ConfigScreenFactory((mc, parent) -> INSTANCE.settingsScreen(parent)));
        SoftracedForge.LOGGER.info("Softraced config screen registered (Forge ConfigScreenHandler.ConfigScreenFactory; used by the Forge Mods screen and Better ModList)");
        SoftracedForge.LOGGER.info("Softraced (Forge 1.20.1) initialised");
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
    /** Last loaded/saved persistent configuration (engine settings + expanded runtime options). */
    private dev.softraced.config.SoftracedConfig storedConfig = new dev.softraced.config.SoftracedConfig();

    // ---------------------------------------------------------------- world / player adapters
    private static final class Level implements WorldView {
        final ClientLevel level;
        final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        private final java.util.Map<SectionKey, SectionCopy> sectionCopies = new java.util.HashMap<>();
        private final java.util.IdentityHashMap<BlockState, BlockData> descriptions = new java.util.IdentityHashMap<>();

        Level(ClientLevel level) { this.level = level; }
        public int minY() { return level.getMinBuildHeight(); }
        public int maxYExclusive() { return level.getMaxBuildHeight(); }
        @Override public String dimensionKey() { return level.dimension().location().toString(); }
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
     * Describes a block state. When a live level and position are available, Forge's
     * positional {@code getLightEmission(level, pos)} is used so modded emitters that
     * depend on world context are discovered. Otherwise the state emission is used.
     */
    static BlockData describe(BlockState state, ClientLevel level, BlockPos pos) {
        if (state.isAir()) return BlockData.airBlock();
        var rl = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        String key = rl.toString();
        boolean solid = state.isSolidRender(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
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
                    VoxelShape shape = state.getOcclusionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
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
        BlockData d = new BlockData(key, stateKey(key, state), emission, false, opaque, !state.getFluidState().isEmpty(),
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
    public void onClientTick(TickEvent.ClientTickEvent e) {
        if (e.phase != TickEvent.Phase.END) return;
        pollSettingsKey(Minecraft.getInstance());
        if (failures >= 5) return;
        try { tick(Minecraft.getInstance()); }
        catch (Throwable t) {
            if (++failures == 1 || failures == 5) SoftracedForge.LOGGER.error("Softraced tick failed ({}/5){}", failures, failures == 5 ? " - disabled until restart" : "", t);
        }
    }

    private void tick(Minecraft mc) {
        ClientLevel level = mc.level;
        LocalPlayer player = mc.player;
        if (level == null || player == null || !OculusBridge.available()) {
            worker.start(() -> {});
            if (level == null || player == null) {
                if (lastLevel != null) { lastLevel = null; lastDimensionKey = null; engine.dimension.clear(); uploader.invalidate(); }
            }
            return;
        }
        ensureConfig();
        String activePack = OculusBridge.currentPackName();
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
            if (integrationReady && engine.config.enabled && engine.config.lightingMode() != 0) uploader.tick(engine); // OFF must perform no uploader/SSBO work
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
            if (integrationReady && engine.config.enabled && engine.config.lightingMode() != 0) uploader.tick(engine);
            return;
        }
        try {
            String dimensionKey = level.dimension().location().toString();
            if (level != lastLevel || !dimensionKey.equals(lastDimensionKey)) {
                lastLevel = level;
                lastDimensionKey = dimensionKey;
                engine.onWorldChanged();
                uploader.invalidate();
                SoftracedForge.LOGGER.info("Softraced dimension profile: {} minY={} maxY={} skyLight={} ceiling={} ambient={}",
                        dimensionKey, level.getMinBuildHeight(), level.getMaxBuildHeight(),
                        level.dimensionType().hasSkyLight(), level.dimensionType().hasCeiling(), level.dimensionType().ambientLight());
            }
            if (SrHookRouter.consumeWorldReset()) {
                // LevelRenderer.setLevel fired since the last tick. The identity check above already resets on a
                // real level swap; this only records that the lifecycle hook is live.
                if (hookWorldLogged.compareAndSet(false, true)) SoftracedForge.LOGGER.info("Softraced Minecraft world lifecycle hook active");
            }
            if (SrHookRouter.consumePipelineReload()) {
                // Oculus rebuilt or destroyed its pipeline (shaderpack reload/switch): re-read pack options next.
                optsTimer = 39;
                if (hookPipelineLogged.compareAndSet(false, true)) SoftracedForge.LOGGER.info("Softraced Oculus pipeline lifecycle hook active");
            }
            engine.dimension.update(dimensionKey, level.getMinBuildHeight(), level.getMaxBuildHeight(),
                    level.dimensionType().hasSkyLight(), level.dimensionType().hasCeiling(), level.dimensionType().ambientLight());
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
                if (engine.config.verboseDiagnostics) SoftracedForge.LOGGER.info("Softraced diagnostics: lighting mode {} -> {}", lastLightingMode, lightingMode);
                lastLightingMode = lightingMode;
            }
            boolean enabledNow = engine.config.enabled;
            if (enabledNow != lastEnabled) {
                if (!enabledNow) { engine.resetWorld(); uploader.invalidate(); }
                if (engine.config.verboseDiagnostics || !enabledNow) SoftracedForge.LOGGER.info("Softraced diagnostics: master switch enabled={}", enabledNow);
                lastEnabled = enabledNow;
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
                boolean active = engine.config.enabled && lightingMode != 0;
                engine.scene.enabled = active;
                engine.setAsyncSnapshotProcessing(active);
                if (active) engine.tick(new Level(level), view);
                if (!hookDirtyLogged && (SrHookRouter.count(SrHookRouter.Source.MINECRAFT_SECTION) + SrHookRouter.count(SrHookRouter.Source.MINECRAFT_BLOCK) > 0
                        || SrHookRouter.count(SrHookRouter.Source.EMBEDDIUM_REBUILD) > 0)) {
                    hookDirtyLogged = true;
                    SoftracedForge.LOGGER.info("Softraced dirty-section hooks active: minecraftSections={} minecraftBlocks={} chunkLoads={} embeddiumRebuilds={} oculusLevelBegins={}",
                            SrHookRouter.count(SrHookRouter.Source.MINECRAFT_SECTION), SrHookRouter.count(SrHookRouter.Source.MINECRAFT_BLOCK),
                            SrHookRouter.count(SrHookRouter.Source.MINECRAFT_CHUNK_LOAD), SrHookRouter.count(SrHookRouter.Source.EMBEDDIUM_REBUILD),
                            SrHookRouter.count(SrHookRouter.Source.OCULUS_LEVEL_BEGIN));
                }
            } // one inactive-scene publication; no recurring CPU work.
        } finally {
            worker.unlock();
        }
        if (integrationReady && engine.config.enabled && engine.config.lightingMode() != 0) {
            worker.start(() -> {
                if (!guiActive && integrationReady && engine.config.enabled && engine.config.lightingMode() != 0) {
                    engine.processPendingSnapshots();
                    if (!workerCaptureLogPosted && engine.hasCompletedWorkerCapture()) {
                        workerCaptureLogPosted = true;
                        SoftracedForge.LOGGER.info("Softraced worker-side section palette snapshot capture completed");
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
    private boolean lastEnabled = true;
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
            boolean down = GLFW.glfwGetKey(mc.getWindow().getWindow(), key) == GLFW.GLFW_PRESS;
            if (down && !keyWasDown) mc.setScreen(settingsScreen(null));
            keyWasDown = down;
        } catch (Throwable t) { keyWasDown = false; }
    }

    private Screen settingsScreen(Screen parent) {
        ensureConfig();
        // Edit a snapshot: live engine settings plus the expanded options and the persisted (possibly restart-pending) window size.
        dev.softraced.config.SoftracedConfig current = storedConfig.copy();
        boolean persistedWide = current.engine.wideWindow;
        current.engine = engine.config.copy();
        current.engine.wideWindow = persistedWide;
        return new SoftracedConfigScreen(parent,
                new dev.softraced.config.SoftracedSettingsModel(current, SrLayout.wide(), engine.packControlled()),
                this::saveSettings, packStatus());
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
            if (force && n > 0) SoftracedForge.LOGGER.info("Shader pack controls {} Softraced settings in its own menu", n);
        } catch (IOException | RuntimeException e) { /* keep the previous values */ }
    }

    private void saveSettings(dev.softraced.config.SoftracedSettingsModel m) {

        boolean restart;
        dev.softraced.config.SoftracedConfig edited = m.edited.copy();
        boolean requestedWide = edited.engine.wideWindow;
        worker.lock();
        try {
            restart = engine.applySettings(edited.engine);          // keeps the running window size
            edited.engine.blockModels = engine.config.blockModels;
            edited.engine.userLightsFile = engine.config.userLightsFile;
            edited.engine.wideWindow = requestedWide;               // persisted; applied on next launch
            storedConfig = edited;
            storedConfig.applyRuntime();
        } finally { worker.unlock(); }
        // Wave 8C: mirror the saved quality preset into the active shader pack's option file (fails open).
        try {
            var syncResult = dev.softraced.config.ShaderOptionSync.sync(PackFiles.optionsFile(), storedConfig.engine.restirPreset, storedConfig.engine.lightingScale);
            if (syncResult == dev.softraced.config.ShaderOptionSync.Result.UPDATED) SoftracedForge.LOGGER.info("Softraced preset synced to the active shader pack options; reload shaders to apply it.");
        } catch (Throwable ignored) { /* fail open: never block saving settings */ }
        try {
            storedConfig.save(configDir.resolve("softraced.json"));
            SoftracedForge.LOGGER.info("Softraced config saved to {} (cpuWorkers={}, gpuProfiling={}, uploadLatencyDiagnostics={}, cpuPoolDiagnostics={})",
                    configDir.resolve("softraced.json"), storedConfig.engine.cpuWorkers, storedConfig.engine.gpuProfiling,
                    storedConfig.engine.uploadLatencyDiagnostics, storedConfig.engine.cpuPoolDiagnostics);
        } catch (IOException ex) { SoftracedForge.LOGGER.warn("Could not save softraced.json: {}", ex.toString()); }
        if (restart || requestedWide != SrLayout.wide()) say("Window size changes after you restart Minecraft (and enable \"Wide Voxel Window\" in the shader pack).");
    }

    // ---------------------------------------------------------------- config files (config/softraced.json, softraced_lights.json, softraced_models/*.vox)
    private String readConfigFile(String name) {
        try { Path p = configDir.resolve(name); return Files.isRegularFile(p) ? Files.readString(p, StandardCharsets.UTF_8) : null; }
        catch (IOException e) { return null; }
    }

    private void loadConfig() {
        Path cfg = configDir.resolve("softraced.json");
        var loaded = dev.softraced.config.SoftracedConfig.load(cfg);
        storedConfig = loaded.config();
        try { engine.setConfig(storedConfig.engineReader()); }
        catch (RuntimeException e) { SoftracedForge.LOGGER.warn("Could not apply softraced.json engine settings: {}", e.toString()); }
        storedConfig.applyRuntime();
        if (loaded.recoveredFromCorrupt()) {
            SoftracedForge.LOGGER.warn("config/softraced.json was corrupt ({}); moved it to softraced.json.corrupt and restored defaults", loaded.problem());
        } else if (loaded.problem() != null) {
            SoftracedForge.LOGGER.warn("Softraced config: {}", loaded.problem());
        }
        SoftracedForge.LOGGER.info("Softraced config {} from {} (cpuWorkers={}, gpuProfiling={}, uploadLatencyDiagnostics={}, cpuPoolDiagnostics={})",
                loaded.created() ? "created with defaults" : "loaded", cfg, storedConfig.engine.cpuWorkers, storedConfig.engine.gpuProfiling,
                storedConfig.engine.uploadLatencyDiagnostics, storedConfig.engine.cpuPoolDiagnostics);
        if (storedConfig.engine.verboseDiagnostics) {
            var c = storedConfig.engine;
            SoftracedForge.LOGGER.info("Softraced diagnostics: enabled={} perfMode={} traceRadius={} scanColumnsPerTick={} gpuProfiling={} uploadIntervalTicks={} lightReselectIntervalTicks={} cpuWorkers={}",
                    c.enabled, c.perfMode, c.traceRadius, c.scanColumnsPerTick, c.gpuProfiling, c.uploadIntervalTicks, c.lightReselectIntervalTicks, c.cpuWorkers);
        }
        engine.loadMaterials(readConfigFile("softraced_materials.json"));
        loadAllModels();
    }

    private void loadAllModels() {
        loadAllModels(BlockTextures.readNativeVoxModels());
    }

    /** Native resource-pack models are lower priority than the active shaderpack, and user config wins over both. */
    private void loadAllModels(Map<String, byte[]> nativeModels) {
        engine.clearModels();
        for (var entry : nativeModels.entrySet()) {
            try { engine.setModel(entry.getKey(), VoxFormat.read(entry.getValue())); }
            catch (RuntimeException ex) { SoftracedForge.LOGGER.warn("Resource-pack model {} failed: {}", entry.getKey(), ex.toString()); }
        }
        nativeVoxFingerprint = nativeVoxFingerprint(nativeModels);
        for (var entry : PackFiles.readVoxModels().entrySet()) {
            try { engine.setModel(entry.getKey(), VoxFormat.read(entry.getValue())); }
            catch (RuntimeException ex) { SoftracedForge.LOGGER.warn("Shader-pack model {} failed: {}", entry.getKey(), ex.toString()); }
        }
        Path models = configDir.resolve("softraced_models");
        for (var entry : engine.config.blockModels.entrySet()) {
            try { engine.setModel(entry.getKey(), VoxFormat.read(Files.readAllBytes(models.resolve(entry.getValue())))); }
            catch (IOException | RuntimeException ex) { SoftracedForge.LOGGER.warn("Custom model {} -> {} failed: {}", entry.getKey(), entry.getValue(), ex.toString()); }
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
        SoftracedForge.LOGGER.info("Reloaded {} native resource-pack voxel models", models.size());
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

    /** "minecraft:campfire[facing=north,lit=true]" - properties alphabetical. */
    private static String stateKey(String blockKey, BlockState state) {
        var values = state.getValues();
        if (values.isEmpty()) return null;
        List<String> parts = new ArrayList<>();
        for (Map.Entry<Property<?>, Comparable<?>> e : values.entrySet()) parts.add(e.getKey().getName() + "=" + valueName(e.getKey(), e.getValue()));
        Collections.sort(parts);
        return blockKey + "[" + String.join(",", parts) + "]";
    }

    @SuppressWarnings("unchecked")
    private static <T extends Comparable<T>> String valueName(Property<T> p, Comparable<?> v) { return p.getName((T) v); }
}
