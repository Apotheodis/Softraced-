package dev.softraced.core;

import com.google.gson.*;
import java.io.Reader;

/** config/softraced.json - user settings (shader-pack options like GI distance live in the pack's settings menu). */
public final class SrConfig {
    public static final int PERF_OFF = 0, PERF_BALANCED = 1, PERF_LOW_LATENCY = 2;
    public static final String[] PERF_NAMES = {"Full quality", "Balanced", "Low latency"};
    /** Schema version used to migrate older, excessively expensive saved settings. */
    public int configVersion = 2;
    /** Test/profiling-only override; transient so it is never written to softraced.json. */
    public transient long scanBudgetOverrideNanos;

    /** Lights traced per 16x16 chunk column. */
    public int maxLightsPerChunk = 8;
    /** Hard cap on lights uploaded per frame (4 slots are reserved for handheld and enchantment-glint lights). */
    public int maxLights = 128;
    public boolean handheldLights = true;
    /** 512x128x512 voxel window (32 chunks). Needs the pack option SR_WIDE_WINDOW and roughly 4x the memory/scan time. */
    public boolean wideWindow = false;
    /** Brick columns (8x8 blocks) rescanned per tick: higher = block changes show sooner, costs CPU. */
    public int scanColumnsPerTick = 4;
    /** Radius in blocks around the player of the area where lighting is traced, independent of render distance. Capped by the voxel window
     *  (128 normal, 256 with wideWindow). Smaller = less CPU, faster block updates; blocks and lights outside it are not traced. */
    public int traceRadius = 64;
    /** Performance mode: 0 = off (full quality), 1 = balanced, 2 = low latency. Lower modes do less CPU/upload work per tick (fewer block rescans,
     *  fewer lights, rarer buffer uploads), which reduces stutter and input latency; block changes then show up a little later. */
    public int perfMode = PERF_LOW_LATENCY;
    /** GLFW key code that opens the Softraced settings screen while no other screen is open (75 = K, 0 = disabled). */
    public int settingsKey = 75;
    /** Biome-style green tint on grass and leaves (fixed plains-like colour, not the real per-biome colour). Off by default. */
    public boolean tintFoliage = false;
    /** Use per-face colours and PBR data (LabPBR _s textures) from the active resource pack's block textures. */
    public boolean textureColors = false;
    /** Legacy JSON setting retained for compatibility; forced off until an immutable world-snapshot pipeline is available. */
    /** Legacy config key; the bounded internal pool is automatic and lighting-mode gated. */
    @Deprecated public boolean multiThread = false;
    /** Radius (blocks) used by the /softraced export command. */
    public int exportRadius = 32;
    /** Extra native Softraced light definitions that override the shader pack's. */
    public String userLightsFile = "softraced_lights.json";
    /** Custom 3D block models: block id -> .vox file name (16x16x16 max), relative to config/softraced_models/. */
    public java.util.Map<String, String> blockModels = new java.util.LinkedHashMap<>();
    /** Master switch. When false, Softraced performs no voxel scan, worker preparation, or SSBO upload. */
    public boolean enabled = true;
    /** GPU timestamp queries around Softraced compute passes. Off skips the queries; rendering is unchanged. */
    public boolean gpuProfiling = true;
    /** Extra Softraced diagnostic log lines (config load, lighting-mode and integration changes). */
    public boolean verboseDiagnostics = false;
    /** Minimum ticks between full voxel uploads. 0 = automatic from the CPU update budget. */
    public int uploadIntervalTicks = 0;
    /** Ticks between world-light re-selections. 0 = automatic from the CPU update budget. */
    public int lightReselectIntervalTicks = 0;

    /** Performance quality preset: LOW, MEDIUM, HIGH or CUSTOM (see {@link dev.softraced.config.SoftracedConfig.QualityPreset}). */
    public String qualityPreset = "MEDIUM";
    /** Lighting resolution scale targeted by the quality preset: 50, 75 or 100 percent. */
    public int lightingScale = 75;
    /** ReSTIR quality targeted by the preset: 0 = BASIC/Lightweight, 1 = Balanced ReSTIR, 2 = Photonics ReSTIR parity. */
    public int restirPreset = 1;
    /** Memory budget in MiB for queued section snapshots and staged SSBO uploads; clamped to [16, 256]. */
    public int memoryBudgetMb = 64;
    /**
     * Wave 9: strength of the warm/violet light emitted by enchanted (glinting) held and offhand items, clamped to [0.0, 2.0].
     * 1.0 = default, 0.0 disables enchanted-item glint light. Independent of the quality preset.
     */
    public float enchantedItemLightStrength = 1.0f;
    public static final float ENCHANTED_ITEM_LIGHT_MIN = 0.0f, ENCHANTED_ITEM_LIGHT_MAX = 2.0f, ENCHANTED_ITEM_LIGHT_DEFAULT = 1.0f;
    /** Clamps the enchanted-item light strength to [0, 2]; NaN / infinite values fall back to the default 1.0. */
    public static float clampEnchantedItemLightStrength(float v) {
        if (!Float.isFinite(v)) return ENCHANTED_ITEM_LIGHT_DEFAULT;
        return Math.max(ENCHANTED_ITEM_LIGHT_MIN, Math.min(ENCHANTED_ITEM_LIGHT_MAX, v));
    }
    /** Raw qualityPreset read from JSON; null when the file predates the option. Not serialized. */
    public transient String qualityPresetStored;
    /** CPU preparation pool size. 0 = automatic (1..4 by available processors), 1..8 = fixed. */
    public int cpuWorkers = 0;
    /** Periodic snapshot-to-upload and publish-to-upload latency percentile logs. */
    public boolean uploadLatencyDiagnostics = true;
    /** Periodic CPU preparation pool statistics. */
    public boolean cpuPoolDiagnostics = true;

    /** Values set by the active shader pack's own settings menu (see PackOptions); they win over the file values but are never saved. */
    public transient java.util.Map<String, Integer> overlay = new java.util.HashMap<>();
    public int perf() { return overlay.getOrDefault("perf", perfMode); }
    public int trace() { return overlay.getOrDefault("trace", traceRadius); }
    public int lightsPerChunk() { return overlay.getOrDefault("lights", maxLightsPerChunk); }
    public boolean handheld() { return overlay.containsKey("handheld") ? overlay.get("handheld") != 0 : handheldLights; }
    public boolean tintFoliage() { return overlay.containsKey("tint") ? overlay.get("tint") != 0 : tintFoliage; }
    public boolean textureColors() { return overlay.containsKey("tex") ? overlay.get("tex") != 0 : textureColors; }
    public int scan() { return overlay.getOrDefault("scan", scanColumnsPerTick); }
    /** Active shaderpack mode: 0 = off, 1 = lightweight direct tracing, 2 = ReSTIR + GI. */
    public int lightingMode() { return Math.max(0, Math.min(2, overlay.getOrDefault("lightingMode", 2))); }

    public static SrConfig parse(Reader r) {
        SrConfig c = new SrConfig();
        JsonObject o = JsonParser.parseReader(r).getAsJsonObject();
        int savedVersion = o.has("configVersion") ? o.get("configVersion").getAsInt() : 0;
        if (o.has("maxLightsPerChunk")) c.maxLightsPerChunk = o.get("maxLightsPerChunk").getAsInt();
        if (o.has("maxLights")) c.maxLights = o.get("maxLights").getAsInt();
        if (o.has("wideWindow")) c.wideWindow = o.get("wideWindow").getAsBoolean();
        if (o.has("handheldLights")) c.handheldLights = o.get("handheldLights").getAsBoolean();
        if (o.has("scanColumnsPerTick")) c.scanColumnsPerTick = o.get("scanColumnsPerTick").getAsInt();
        if (o.has("traceRadius")) c.traceRadius = o.get("traceRadius").getAsInt();
        if (o.has("tintFoliage")) c.tintFoliage = o.get("tintFoliage").getAsBoolean();
        if (o.has("textureColors")) c.textureColors = o.get("textureColors").getAsBoolean();
        if (o.has("multiThread")) c.multiThread = o.get("multiThread").getAsBoolean();
        if (o.has("perfMode")) c.perfMode = o.get("perfMode").getAsInt();
        if (o.has("settingsKey")) c.settingsKey = o.get("settingsKey").getAsInt();
        if (o.has("exportRadius")) c.exportRadius = o.get("exportRadius").getAsInt();
        if (o.has("userLightsFile")) c.userLightsFile = o.get("userLightsFile").getAsString();
        if (o.has("blockModels")) for (var e : o.getAsJsonObject("blockModels").entrySet()) c.blockModels.put(e.getKey(), e.getValue().getAsString());
        if (o.has("enabled")) c.enabled = o.get("enabled").getAsBoolean();
        if (o.has("gpuProfiling")) c.gpuProfiling = o.get("gpuProfiling").getAsBoolean();
        if (o.has("verboseDiagnostics")) c.verboseDiagnostics = o.get("verboseDiagnostics").getAsBoolean();
        if (o.has("uploadIntervalTicks")) c.uploadIntervalTicks = o.get("uploadIntervalTicks").getAsInt();
        if (o.has("lightReselectIntervalTicks")) c.lightReselectIntervalTicks = o.get("lightReselectIntervalTicks").getAsInt();
        if (o.has("lightingScale")) try { c.lightingScale = o.get("lightingScale").getAsInt(); } catch (RuntimeException ignored) { }
        if (o.has("restirPreset")) try { c.restirPreset = o.get("restirPreset").getAsInt(); } catch (RuntimeException ignored) { }
        if (o.has("memoryBudgetMb")) try { c.memoryBudgetMb = o.get("memoryBudgetMb").getAsInt(); } catch (RuntimeException ignored) { }
        // Backward compatibility: files written before Wave 9 lack this key and keep the default 1.0.
        if (o.has("enchantedItemLightStrength")) try {
            float v = o.get("enchantedItemLightStrength").getAsFloat();
            if (Float.isFinite(v)) c.enchantedItemLightStrength = v;
        } catch (RuntimeException ignored) { }
        String storedQualityPreset = null;
        if (o.has("qualityPreset")) try { storedQualityPreset = o.get("qualityPreset").getAsString(); } catch (RuntimeException ignored) { }
        c.qualityPresetStored = storedQualityPreset;
        if (o.has("cpuWorkers")) c.cpuWorkers = o.get("cpuWorkers").getAsInt();
        if (o.has("uploadLatencyDiagnostics")) c.uploadLatencyDiagnostics = o.get("uploadLatencyDiagnostics").getAsBoolean();
        if (o.has("cpuPoolDiagnostics")) c.cpuPoolDiagnostics = o.get("cpuPoolDiagnostics").getAsBoolean();
        if (savedVersion < 2) {
            // One-time migration: old defaults scanned a much larger area and performed texture I/O on every first-seen block.
            c.maxLightsPerChunk = Math.min(c.maxLightsPerChunk, 8);
            c.maxLights = Math.min(c.maxLights, 128);
            c.scanColumnsPerTick = Math.min(c.scanColumnsPerTick, 4);
            c.traceRadius = Math.min(c.traceRadius, 64);
            c.perfMode = Math.max(c.perfMode, PERF_LOW_LATENCY);
            c.textureColors = false;
        }
        c.configVersion = 2;
        c.clamp();
        dev.softraced.config.SoftracedConfig.reconcileQualityPreset(c, storedQualityPreset);
        return c;
    }

    public void clamp() {
        maxLightsPerChunk = Math.max(1, Math.min(100, maxLightsPerChunk));
        maxLights = Math.max(1, Math.min(SrLayout.MAX_LIGHTS - SceneState.HANDHELD_SLOTS, maxLights));
        scanColumnsPerTick = Math.max(1, Math.min(256, scanColumnsPerTick));
        exportRadius = Math.max(1, Math.min(128, exportRadius));
        traceRadius = Math.max(16, Math.min(256, traceRadius));
        perfMode = Math.max(PERF_OFF, Math.min(PERF_LOW_LATENCY, perfMode));
        settingsKey = Math.max(0, Math.min(348, settingsKey));
        uploadIntervalTicks = Math.max(0, Math.min(60, uploadIntervalTicks));
        lightReselectIntervalTicks = Math.max(0, Math.min(40, lightReselectIntervalTicks));
        cpuWorkers = Math.max(0, Math.min(8, cpuWorkers));
        // ClientLevel and resource-manager access are client-thread-only.
        multiThread = false; // Ignore the legacy user toggle; worker-pool scheduling is automatic.
        lightingScale = lightingScale <= 62 ? 50 : lightingScale <= 87 ? 75 : 100;
        restirPreset = Math.max(0, Math.min(2, restirPreset));
        memoryBudgetMb = Math.max(16, Math.min(256, memoryBudgetMb));
        enchantedItemLightStrength = clampEnchantedItemLightStrength(enchantedItemLightStrength);
        qualityPreset = dev.softraced.config.SoftracedConfig.QualityPreset.parse(qualityPreset, dev.softraced.config.SoftracedConfig.QualityPreset.CUSTOM).name();
    }

    public long memoryBudgetBytes() { return (long) Math.max(16, Math.min(256, memoryBudgetMb)) * 1024L * 1024L; }

    /** Derived section-count estimate; the engine applies retained-byte backpressure directly. */
    public int memoryBudgetSectionCap() { return (int) Math.max(1L, memoryBudgetBytes() / (2L * 1024L * 1024L)); }

    // ---- values actually used by the engine/uploaders (performance mode applied)
    private double perfScale(double off, double balanced, double low) { return perf() == PERF_OFF ? off : perf() == PERF_BALANCED ? balanced : low; }
    /** Brick columns rescanned per tick. */
    public int effScanColumns(boolean wide) { return Math.max(1, (int) Math.round(scan() * (wide ? 3 : 1) * perfScale(1.0, 0.5, 0.25))); }
    /** CPU time budget for scanning; one column is always allowed for forward progress. */
    public long scanBudgetNanos() { return scanBudgetOverrideNanos > 0 ? scanBudgetOverrideNanos : (long) perfScale(8_000_000L, 4_000_000L, 2_000_000L); }
    public int effMaxLightsPerChunk() { return Math.max(1, (int) Math.ceil(lightsPerChunk() * perfScale(1.0, 0.75, 0.5))); }
    public int effMaxLights() { return Math.max(1, (int) Math.ceil(maxLights * perfScale(1.0, 0.75, 0.5))); }
    /** Ticks between world-light re-selections (20 ticks = 1 s). */
    public int lightReselectTicks() { return lightReselectIntervalTicks > 0 ? lightReselectIntervalTicks : (int) perfScale(4, 6, 10); }
    /** Minimum ticks between full voxel uploads to the GPU. */
    public int uploadMinTicks(boolean wide) { return uploadIntervalTicks > 0 ? uploadIntervalTicks : (int) perfScale(5, 8, 12) * (wide ? 2 : 1); }

    /** Effective trace radius for a window that is windowX blocks wide. */
    public int effTraceRadius(int windowX) { return Math.min(trace(), windowX / 2); }

    public SrConfig copy() { return parse(new java.io.StringReader(toJson())); }

    /** Copies the user-facing settings from the settings screen (not blockModels/userLightsFile). */
    public void copySettingsFrom(SrConfig o) {
        maxLightsPerChunk = o.maxLightsPerChunk; maxLights = o.maxLights; handheldLights = o.handheldLights; wideWindow = o.wideWindow;
        scanColumnsPerTick = o.scanColumnsPerTick; traceRadius = o.traceRadius; tintFoliage = o.tintFoliage; textureColors = o.textureColors; multiThread = o.multiThread; perfMode = o.perfMode; settingsKey = o.settingsKey; exportRadius = o.exportRadius;
        enabled = o.enabled; gpuProfiling = o.gpuProfiling; verboseDiagnostics = o.verboseDiagnostics;
        uploadIntervalTicks = o.uploadIntervalTicks; lightReselectIntervalTicks = o.lightReselectIntervalTicks;
        cpuWorkers = o.cpuWorkers;
        qualityPreset = o.qualityPreset; lightingScale = o.lightingScale; restirPreset = o.restirPreset; memoryBudgetMb = o.memoryBudgetMb; enchantedItemLightStrength = o.enchantedItemLightStrength; uploadLatencyDiagnostics = o.uploadLatencyDiagnostics; cpuPoolDiagnostics = o.cpuPoolDiagnostics;
        clamp();
    }

    public String toJson() { return new GsonBuilder().setPrettyPrinting().create().toJson(this); }
}
