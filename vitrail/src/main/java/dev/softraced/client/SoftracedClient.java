package dev.softraced.client;

import dev.softraced.core.*;
import dev.softraced.vitrail.GpuUploader;
import dev.softraced.vitrail.PackFiles;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/**
 * Softraced client entrypoint (this copy: Vitrail 0.13+ / Minecraft 26.2, Vulkan backend; the fabric/ copy is Iris / 26.3). All logic lives in
 * dev.softraced.core.SrEngine (3D block shapes, lights + per-chunk limit, handheld lights, .vox models/export); this class only
 * adapts the world/player and uploads through Iris.
 *
 * STATUS: the Minecraft-facing calls below are written from memory of the 26.x Mojang-named API and were NOT compiled
 * (no Minecraft jar available). Version-fragile members go through Compat (reflection). The Iris-facing part (iris/*) was
 * compile-checked against the real Iris 1.12.3 class files. Expect small signature fixes on the first real build.
 */
public final class SoftracedClient implements ClientModInitializer {
    public static final Logger LOG = LoggerFactory.getLogger("Softraced");

    private static SoftracedClient INSTANCE;
    private final SrEngine engine = new SrEngine();
    private final GpuUploader uploader = new GpuUploader();
    private String lastPackName;
    private int nativeVoxFingerprint = 1;
    private Object lastLevel;
    private String lastDimensionKey;
    private final java.util.concurrent.atomic.AtomicBoolean hookWorldLogged = new java.util.concurrent.atomic.AtomicBoolean();
    private final java.util.concurrent.atomic.AtomicBoolean hookPipelineLogged = new java.util.concurrent.atomic.AtomicBoolean();
    private boolean hookDirtyLogged;
    private volatile int failures;
    private boolean configLoaded;
    private Path configDir;

    @Override
    public void onInitializeClient() {
        try {
            configDir = net.fabricmc.loader.api.FabricLoader.getInstance().getConfigDir();
            loadExpandedConfig();
            INSTANCE = this;
            // Vitrail 26.2: SodiumWorldRenderer.drawChunkLayer runs inside Vitrail's open Vulkan render pass, and
            // VitrailBridge ends any open pass before recording its transfer (GpuRecording.endPass). Draining uploads there
            // left the pass closed, and Vitrail then crashed with "Cannot submit a renderpass if one hasn't been started!".
            // The client tick drains the upload queue outside the pass instead.
            SodiumRenderHook.install(() -> { });
            ClientTickEvents.END_CLIENT_TICK.register(this::tick);
            ClientCommandRegistrationCallback.EVENT.register((dispatcher, ctx) -> dispatcher.register(
                    ClientCommands.literal("softraced")
                            .then(ClientCommands.literal("settings").executes(c -> { openSettingsNext = true; return 1; }))
                            .then(ClientCommands.literal("reload").executes(c -> { ensureConfig(); worker.lock(); try { loadConfig(); BlockTextures.clear(); engine.resetWorld(); uploader.invalidate(); } finally { worker.unlock(); } say("Softraced config and resource-pack textures reloaded"); return 1; }))
                            .then(ClientCommands.literal("export")
                                    .executes(c -> export(engine.config.exportRadius))
                                    .then(ClientCommands.argument("radius", IntegerArgumentType.integer(1, 127)).executes(c -> export(IntegerArgumentType.getInteger(c, "radius")))))));
        } catch (Throwable t) { LOG.error("Softraced could not register its tick hook - disabled", t); return; }
        if (dev.softraced.config.SoftracedConfig.active().showStartupBanner)
            LOG.info("Softraced initialised (voxel window {}x{}x{}, {} pool bricks)", SrLayout.WINDOW_X, SrLayout.WINDOW_Y, SrLayout.WINDOW_Z, SrLayout.MAX_SLOTS);
    }

    private static final class Level implements WorldView {
        final ClientLevel level;
        final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        private final java.util.Map<SectionKey, SectionCopy> sectionCopies = new java.util.HashMap<>();
        private final java.util.IdentityHashMap<BlockState, BlockData> descriptions = new java.util.IdentityHashMap<>();

        Level(ClientLevel level) { this.level = level; }
        public int minY() { return Compat.minY(level); }
        public int maxYExclusive() { return Compat.maxY(level) + 1; }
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

    /** Mirrors config textureColors (read by the static describe). */
    private static volatile boolean texturesOn = true;

    static BlockData describe(BlockState state) {
        if (state.isAir()) return BlockData.airBlock();
        String key = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
        boolean solid = Compat.isOpaqueCube(state);
        boolean opaque = solid;
        List<double[]> boxes = solid ? null : Compat.collisionBoxes(state, SrEngine.wantsOutline(key));
        if (solid) {
            // Wave 9: a solid-render block only stays a full opaque light occluder when its VoxelShape fills the cube.
            boolean fluid = Compat.hasFluid(state);
            if (!dev.softraced.core.PartialBlockOcclusion.preservesLegacyClassification(key, fluid)) {
                List<double[]> occ = Compat.occlusionBoxes(state);
                opaque = dev.softraced.core.PartialBlockOcclusion.opaqueCube(true, key, fluid, occ != null, occ);
                if (!opaque) boxes = occ;
            }
        }
        BlockData d = new BlockData(key, stateKey(key, state), SrEmissiveColor.emission(null, state.getLightEmission()), false, opaque, Compat.hasFluid(state), Compat.mapColor(state, null, BlockPos.ZERO), boxes);
        if (texturesOn) d = BlockTextures.apply(d);
        if (d.emission() > 0) d = BlockTextures.applyEmissiveColor(d, state);
        return d;
    }

    private static BlockData held(Object o) {
        if (Compat.isEmptyStack(o) || !(o instanceof net.minecraft.world.item.ItemStack stack) || !(stack.getItem() instanceof BlockItem bi)) return null;
        return describe(bi.getBlock().defaultBlockState());
    }

    private void tick(Minecraft mc) {
        pollSettingsKey(mc);
        if (failures >= 5) return;
        try { tickImpl(mc); }
        catch (Throwable t) {
            if (++failures == 1 || failures == 5) LOG.error("Softraced tick failed ({}/5){}", failures, failures == 5 ? " - disabled until restart" : "", t);
        }
    }

    private void tickImpl(Minecraft mc) {
        ClientLevel level = mc.level;
        var player = mc.player;
        if (level == null || player == null) {
            worker.start(() -> {});
            if (lastLevel != null) { lastLevel = null; lastDimensionKey = null; engine.dimension.clear(); uploader.invalidate(); }
            return;
        }
        ensureConfig();
        if (!dev.softraced.config.SoftracedConfig.active().enabled) {
            // Master toggle off: publish an inactive scene once so the shader stops tracing, then stay idle.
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
            return; // No active shader pack: do not scan, classify, pack, or upload anything.
        }
        if (!Objects.equals(activePack, lastPackName)) integrationReady = false;
        // Menus still render the 3D world behind their UI. Stop the shader's full-screen
        // Softraced passes explicitly; skipping scans/uploads alone leaves the old active
        // scene SSBO in place and keeps all ray-tracing compute passes running.
        if (mc.gui.screen() != null) {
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
        PlayerView view = new PlayerView(player.getX(), player.getEyeY(), player.getZ(), look.x(), look.y(), look.z(),
                held(Compat.mainHand(player)), held(Compat.offHand(player)),
                Compat.hasEnchantmentGlint(Compat.mainHand(player)), Compat.hasEnchantmentGlint(Compat.offHand(player)));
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
                if (hookPipelineLogged.compareAndSet(false, true)) LOG.info("Softraced shader pipeline lifecycle hook active");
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
            } // one inactive-scene publication; no recurring CPU work.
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


    // ---------------------------------------------------------------- settings screen (K key by default; "settingsKey" in softraced.json)
    private boolean keyWasDown, openSettingsNext;

    private void ensureConfig() { if (!configLoaded) { configLoaded = true; loadConfig(); } }

    private void pollSettingsKey(Minecraft mc) {
        try {
            if (openSettingsNext && mc.gui.screen() == null) { openSettingsNext = false; mc.setScreenAndShow(settingsScreen(null)); return; }
            int key = engine.config.settingsKey;
            // Minecraft 26.x: the current screen is mc.gui.screen(), screens are opened with setScreenAndShow, keys polled with InputConstants.isKeyDown
            if (key <= 0 || mc.gui.screen() != null) { keyWasDown = false; return; }
            long wnd = Compat.windowHandle(mc);
            boolean down = wnd != 0 && org.lwjgl.glfw.GLFW.glfwGetKey(wnd, key) == org.lwjgl.glfw.GLFW.GLFW_PRESS;   // 26.2: InputConstants.isKeyDown takes a Window, so poll GLFW directly
            if (down && !keyWasDown) mc.setScreenAndShow(settingsScreen(null));
            keyWasDown = down;
        } catch (Throwable t) { keyWasDown = false; }
    }

    private Screen settingsScreen(Screen parent) {
        ensureConfig();
        return new SoftracedConfigScreen(parent, new dev.softraced.config.ConfigMenuModel(engine.config, dev.softraced.config.SoftracedConfig.active(), engine.packControlled()), this::saveExpandedSettings, packStatus());
    }

    /** Used by the Mod Menu integration ("Configure" button). */
    static Screen openSettings(Screen parent) { return INSTANCE == null ? parent : INSTANCE.settingsScreen(parent); }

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

    private static void say(String msg) { var p = Minecraft.getInstance().player; if (p != null) p.sendSystemMessage(Component.literal("[Softraced] " + msg)); }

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
            if (force && n > 0) LOG.info("Shader pack controls {} Softraced settings in its own menu", n);
        } catch (IOException | RuntimeException e) { /* keep the previous values */ }
    }

    private void saveExpandedSettings(dev.softraced.config.ConfigMenuModel m) {

        boolean restart;
        boolean visualsChanged;
        worker.lock();
        try {
            boolean beforeEmissive = dev.softraced.config.SoftracedConfig.active().emissiveBlockSync;
            boolean beforeTranslucent = dev.softraced.config.SoftracedConfig.active().translucentBlockSync;
            restart = engine.applySettings(m.legacy);
            dev.softraced.config.SoftracedConfig.setActive(m.expanded);
            visualsChanged = beforeEmissive != m.expanded.emissiveBlockSync || beforeTranslucent != m.expanded.translucentBlockSync;
            if (visualsChanged) { engine.resetWorld(); uploader.invalidate(); }
        } finally { worker.unlock(); }
        // Wave 8C: mirror the saved quality preset into the active shader pack's option file (fails open).
        try {
            var syncResult = dev.softraced.config.ShaderOptionSync.sync(dev.softraced.vitrail.PackFiles.optionsFile(), dev.softraced.config.SoftracedConfig.active().restirPreset, dev.softraced.config.SoftracedConfig.active().lightingScale);
            if (syncResult == dev.softraced.config.ShaderOptionSync.Result.UPDATED) LOG.info("Softraced preset synced to the active shader pack options; reload shaders to apply it.");
        } catch (Throwable ignored) { /* fail open: never block saving settings */ }
        dev.softraced.core.SrTaskPool.shared().applyConfiguredWorkerLimit();
        try { dev.softraced.config.SoftracedConfig.save(configDir.resolve("softraced.json"), engine.config, dev.softraced.config.SoftracedConfig.active()); }
        catch (IOException | RuntimeException ex) { LOG.warn("Could not save softraced.json: {}", ex.toString()); }
        if (restart) LOG.info("Wide window changed in settings: restart Minecraft and enable \"Wide Voxel Window\" in the shader pack.");
    }

    private void loadExpandedConfig() {
        Path cfg = configDir.resolve("softraced.json");
        dev.softraced.config.SoftracedConfig.setActive(dev.softraced.config.SoftracedConfig.load(cfg));
        dev.softraced.core.SrTaskPool.shared().applyConfiguredWorkerLimit();
    }

    private void saveSettings(SettingsModel m) {
        boolean restart;
        worker.lock();
        try { restart = m.apply(engine); } finally { worker.unlock(); }
        try { dev.softraced.config.SoftracedConfig.save(configDir.resolve("softraced.json"), engine.config, dev.softraced.config.SoftracedConfig.active()); }
        catch (IOException | RuntimeException ex) { LOG.warn("Could not save softraced.json: {}", ex.toString()); }
        if (restart) LOG.info("Wide window changed in settings: restart Minecraft and enable \"Wide Voxel Window\" in the shader pack.");
    }

    private String readConfigFile(String name) {
        try { Path p = configDir.resolve(name); return Files.isRegularFile(p) ? Files.readString(p, StandardCharsets.UTF_8) : null; }
        catch (IOException | RuntimeException e) { return null; }
    }

    /** config/softraced.json, config/softraced_lights.json (user light overrides), config/softraced_models/*.vox (custom 3D blocks). */
    private void loadConfig() {
        Path cfg = configDir.resolve("softraced.json");
        try {
            if (Files.isRegularFile(cfg)) { try (Reader r = Files.newBufferedReader(cfg)) { engine.setConfig(r); } }
            loadExpandedConfig();
            if (!Files.isRegularFile(cfg)) dev.softraced.config.SoftracedConfig.save(cfg, engine.config, dev.softraced.config.SoftracedConfig.active());
            else if (!jsonHasExpandedKeys(cfg)) dev.softraced.config.SoftracedConfig.save(cfg, engine.config, dev.softraced.config.SoftracedConfig.active());
        } catch (IOException | RuntimeException e) { LOG.warn("Could not read softraced.json: {}", e.toString()); }
        loadExpandedConfig();
        engine.loadMaterials(readConfigFile("softraced_materials.json"));
        loadAllModels();
    }

    private static boolean jsonHasExpandedKeys(Path cfg) {
        try {
            var root = com.google.gson.JsonParser.parseString(Files.readString(cfg, StandardCharsets.UTF_8));
            return !root.isJsonObject() || root.getAsJsonObject().has("schemaVersion");
        } catch (IOException | RuntimeException e) { return true; }
    }

    private void loadAllModels() {
        loadAllModels(BlockTextures.readNativeVoxModels());
    }

    /** Native resource-pack models are lower priority than the active shaderpack, and user config wins over both. */
    private void loadAllModels(Map<String, byte[]> nativeModels) {
        engine.clearModels();
        for (var entry : nativeModels.entrySet()) {
            try { engine.setModel(entry.getKey(), VoxFormat.read(entry.getValue())); }
            catch (RuntimeException ex) { LOG.warn("Resource-pack model {} failed: {}", entry.getKey(), ex.toString()); }
        }
        nativeVoxFingerprint = nativeVoxFingerprint(nativeModels);
        for (var entry : PackFiles.readVoxModels().entrySet()) {
            try { engine.setModel(entry.getKey(), VoxFormat.read(entry.getValue())); }
            catch (RuntimeException ex) { LOG.warn("Shader-pack model {} failed: {}", entry.getKey(), ex.toString()); }
        }
        Path models = configDir.resolve("softraced_models");
        for (var entry : engine.config.blockModels.entrySet()) {
            try { engine.setModel(entry.getKey(), VoxFormat.read(Files.readAllBytes(models.resolve(entry.getValue())))); }
            catch (IOException | RuntimeException ex) { LOG.warn("Custom model {} -> {} failed: {}", entry.getKey(), entry.getValue(), ex.toString()); }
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
        LOG.info("Reloaded {} native resource-pack voxel models", models.size());
    }

    /** "minecraft:campfire[facing=north,lit=true]" - properties are sorted alphabetically. */
    private static String stateKey(String blockKey, BlockState state) {
        var values = Compat.stateValues(state);
        if (values.isEmpty()) return null;
        List<String> parts = new ArrayList<>();
        for (var e : values.entrySet()) parts.add(Compat.propertyName(e.getKey()) + "=" + Compat.propertyValueName(e.getKey(), e.getValue()));
        Collections.sort(parts);
        return blockKey + "[" + String.join(",", parts) + "]";
    }
}
