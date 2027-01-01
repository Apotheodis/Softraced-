package dev.softraced.config;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.softraced.core.SrConfig;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * Expanded Softraced runtime options stored in the same {@code config/softraced.json} as {@link SrConfig}.
 * The legacy {@link SrConfig} keys are preserved verbatim on every save; only the keys owned here are rewritten.
 * Loader-independent (Gson + java.nio only) so it is unit-testable without Minecraft.
 */
public final class SoftracedConfig {
    public static final int SCHEMA_VERSION = 4;
    public static final String FILE_NAME = "softraced.json";

    // ---- General
    /** Master toggle. When off, Softraced publishes an inactive scene and performs no scanning or SSBO uploads. */
    public boolean enabled = true;
    /** When off, only shader packs that ship shaders/softraced_integration.json are accepted (legacy SSBO-only packs stay idle). */
    public boolean autoDetectShaderpack = true;
    public boolean showStartupBanner = true;
    /** Low-core / mobile safety: at most one CPU pool worker, half the section scan budget, pending queue capped at 8. */
    public boolean mobileSafeMode = false;

    // ---- Voxel & World Sync
    /** Maximum section snapshots committed into the voxel grid per processing pass (dirty-section rebuild limit). */
    public int dirtySectionRebuildLimit = 16;
    /** Maximum captured/pending section snapshots queued before scanning pauses (backpressure). */
    public int pendingSnapshotLimit = 16;
    /** Ticks between world-light re-selections; 0 = follow the CPU performance mode (4 / 6 / 10). */
    public int lightReselectIntervalTicks = 0;
    /** Create automatic traced lights for emissive blocks that have no explicit light definition. */
    public boolean emissiveBlockSync = true;
    /** Voxelize glass, ice and water as translucent (light passes through). Off = treat them as opaque occluders. */
    public boolean translucentBlockSync = true;
    /**
     * Wave 9: strength of the warm/violet light emitted by enchanted (glinting) held and offhand items, clamped to [0.0, 2.0].
     * 1.0 = default, 0.0 disables enchanted-item glint light. Independent of the quality preset.
     */
    public float enchantedItemLightStrength = ENCHANTED_ITEM_LIGHT_DEFAULT;

    // ---- GPU & Performance
    /** CPU preparation pool worker cap; 0 = automatic, sized from available cores (1..4 workers). */
    public int workerThreads = 0;
    /**
     * Performance quality preset: LOW, MEDIUM, HIGH or CUSTOM. Applying LOW/MEDIUM/HIGH rewrites the coupled fields
     * ({@link #lightingScale}, {@link #restirPreset}, {@link #workerThreads}, {@link #memoryBudgetMb}) deterministically;
     * editing any coupled field by hand switches the preset to CUSTOM without touching the other values.
     */
    public String qualityPreset = QualityPreset.MEDIUM.name();
    /** Lighting resolution scale targeted by the quality preset: 50, 75 or 100 percent. */
    public int lightingScale = 75;
    /** ReSTIR quality targeted by the preset: 0 = BASIC/Lightweight, 1 = Balanced ReSTIR, 2 = Photonics ReSTIR parity. */
    public int restirPreset = 1;
    /** Memory budget in MiB for queued section snapshots and staged SSBO uploads; clamped to [16, 256]. */
    public int memoryBudgetMb = 64;
    /** Minimum ticks between full/dirty voxel buffer uploads; 0 = follow the CPU performance mode. */
    public int uploadIntervalTicks = 0;
    /** Per-upload SSBO byte budget in KiB; 0 = unlimited. Buffers beyond the budget are deferred to the next upload. */
    public int ssboUploadBudgetKiB = 0;
    /** Defer SSBO writes while a RenderPearl render pass is open (Minecraft 26.3 OpenGL/Vulkan backends). */
    public boolean deferSsboOutsideRenderPass = true;
    /** Number of samples per rolling telemetry window (scan, packing, upload timings). */
    public int telemetrySamplingInterval = 120;

    // ---- Compatibility & Diagnostics
    /** Reject legacy shader packs that omit the integration manifest, even when auto-detection is on. */
    public boolean irisBridgeStrictMode = false;
    /** Log every SSBO upload submission (the first upload is always logged). */
    public boolean logSsboUploads = false;
    /** Emit rolling CPU/upload telemetry summaries. */
    public boolean debugTelemetry = true;
    /** Allow the Iris 26.3 shader source-provider wrapper (in-memory GLSL compatibility transforms). */
    public boolean allowSourceProviderInjection = true;

    public static final float ENCHANTED_ITEM_LIGHT_MIN = 0.0f;
    public static final float ENCHANTED_ITEM_LIGHT_MAX = 2.0f;
    public static final float ENCHANTED_ITEM_LIGHT_DEFAULT = 1.0f;
    /** Clamps the enchanted-item light strength to [0, 2]; NaN / infinite values fall back to the default 1.0. */
    public static float clampEnchantedItemLightStrength(float v) {
        if (!Float.isFinite(v)) return ENCHANTED_ITEM_LIGHT_DEFAULT;
        return Math.max(ENCHANTED_ITEM_LIGHT_MIN, Math.min(ENCHANTED_ITEM_LIGHT_MAX, v));
    }

    public static final int MEMORY_BUDGET_MIN_MB = 16;
    public static final int MEMORY_BUDGET_MAX_MB = 256;
    /** Conservative retained-bytes estimate for one queued section (snapshot + worker capture copy + geometry scratch). */
    public static final long ESTIMATED_QUEUED_SECTION_BYTES = 2L * 1024L * 1024L;

    /** One-click performance quality presets. */
    public enum QualityPreset {
        LOW(50, 0, 1, 32), MEDIUM(75, 1, 0, 64), HIGH(100, 2, 4, 128), CUSTOM(-1, -1, -1, -1);
        public final int lightingScale, restirPreset, workerThreads, memoryBudgetMb;
        QualityPreset(int lightingScale, int restirPreset, int workerThreads, int memoryBudgetMb) {
            this.lightingScale = lightingScale; this.restirPreset = restirPreset;
            this.workerThreads = workerThreads; this.memoryBudgetMb = memoryBudgetMb;
        }
        public static QualityPreset parse(String name, QualityPreset fallback) {
            if (name == null) return fallback;
            try { return valueOf(name.trim().toUpperCase(java.util.Locale.ROOT)); }
            catch (IllegalArgumentException e) { return fallback; }
        }
    }

    public QualityPreset preset() { return QualityPreset.parse(qualityPreset, QualityPreset.CUSTOM); }

    /** Applies LOW/MEDIUM/HIGH deterministically. CUSTOM only marks the preset and keeps every value. */
    public void applyQualityPreset(QualityPreset preset) {
        if (preset == null) return;
        if (preset != QualityPreset.CUSTOM) {
            lightingScale = preset.lightingScale;
            restirPreset = preset.restirPreset;
            workerThreads = preset.workerThreads;
            memoryBudgetMb = preset.memoryBudgetMb;
        }
        qualityPreset = preset.name();
    }

    /** True when the coupled fields equal the values the given named preset writes. */
    public boolean matchesPreset(QualityPreset preset) {
        return preset != null && preset != QualityPreset.CUSTOM && lightingScale == preset.lightingScale
                && restirPreset == preset.restirPreset && workerThreads == preset.workerThreads
                && memoryBudgetMb == preset.memoryBudgetMb;
    }

    /** Call after a manual edit of a coupled field: a named preset that no longer matches becomes CUSTOM. */
    public void noteCoupledEdit() {
        QualityPreset p = preset();
        if (p != QualityPreset.CUSTOM && !matchesPreset(p)) qualityPreset = QualityPreset.CUSTOM.name();
    }

    /** Next preset in the cycle LOW -> MEDIUM -> HIGH -> CUSTOM -> LOW. Selecting CUSTOM keeps current values. */
    public QualityPreset nextQualityPreset(int direction) {
        QualityPreset[] all = QualityPreset.values();
        return all[Math.floorMod(preset().ordinal() + (direction < 0 ? -1 : 1), all.length)];
    }

    public long memoryBudgetBytes() { return (long) clamp(memoryBudgetMb, MEMORY_BUDGET_MIN_MB, MEMORY_BUDGET_MAX_MB) * 1024L * 1024L; }

    /**
     * Derived section-count estimate for the retained-memory budget, never below 1.
     * Runtime queue admission compares retained bytes directly with the configured budget.
     */
    public int memoryBudgetSectionCap() {
        return (int) Math.max(1L, Math.min(Integer.MAX_VALUE, memoryBudgetBytes() / ESTIMATED_QUEUED_SECTION_BYTES));
    }

    /** Per-upload SSBO byte budget after applying the memory budget: staged uploads never exceed memoryBudgetMb. */
    public long effectiveUploadBudgetBytes() {
        return Math.min(ssboUploadBudgetBytes(), memoryBudgetBytes());
    }

    private static volatile SoftracedConfig active = new SoftracedConfig();
    private static volatile boolean loaded;

    public static SoftracedConfig active() { return active; }

    public static void setActive(SoftracedConfig config) {
        SoftracedConfig c = config == null ? new SoftracedConfig() : config.copy();
        c.clamp();
        active = c;
        loaded = true;
    }

    public static boolean isLoaded() { return loaded; }

    /** Loads config/softraced.json from Fabric Loader's config dir once; safe to call from mixins before client init. */
    public static synchronized void ensureLoaded() {
        if (loaded) return;
        loaded = true;
        try {
            Path dir = net.fabricmc.loader.api.FabricLoader.getInstance().getConfigDir();
            active = load(dir.resolve(FILE_NAME));
        } catch (Throwable t) {
            active = new SoftracedConfig();
        }
    }

    public void clamp() {
        dirtySectionRebuildLimit = clamp(dirtySectionRebuildLimit, 1, 64);
        pendingSnapshotLimit = clamp(pendingSnapshotLimit, 1, 64);
        lightReselectIntervalTicks = lightReselectIntervalTicks <= 0 ? 0 : clamp(lightReselectIntervalTicks, 1, 200);
        workerThreads = workerThreads <= 0 ? 0 : clamp(workerThreads, 1, 8);
        uploadIntervalTicks = uploadIntervalTicks <= 0 ? 0 : clamp(uploadIntervalTicks, 1, 200);
        ssboUploadBudgetKiB = ssboUploadBudgetKiB <= 0 ? 0 : clamp(ssboUploadBudgetKiB, 64, 65536);
        telemetrySamplingInterval = clamp(telemetrySamplingInterval, 10, 600);
        // Snap to the supported lighting scales (50 / 75 / 100), nearest value wins.
        lightingScale = lightingScale <= 62 ? 50 : lightingScale <= 87 ? 75 : 100;
        restirPreset = clamp(restirPreset, 0, 2);
        memoryBudgetMb = clamp(memoryBudgetMb, MEMORY_BUDGET_MIN_MB, MEMORY_BUDGET_MAX_MB);
        enchantedItemLightStrength = clampEnchantedItemLightStrength(enchantedItemLightStrength);
        qualityPreset = preset().name();
    }

    private static int clamp(int v, int lo, int hi) { return Math.max(lo, Math.min(hi, v)); }

    public SoftracedConfig copy() {
        SoftracedConfig c = new SoftracedConfig();
        c.enabled = enabled; c.autoDetectShaderpack = autoDetectShaderpack; c.showStartupBanner = showStartupBanner; c.mobileSafeMode = mobileSafeMode;
        c.dirtySectionRebuildLimit = dirtySectionRebuildLimit; c.pendingSnapshotLimit = pendingSnapshotLimit;
        c.lightReselectIntervalTicks = lightReselectIntervalTicks; c.emissiveBlockSync = emissiveBlockSync; c.translucentBlockSync = translucentBlockSync;
        c.workerThreads = workerThreads; c.uploadIntervalTicks = uploadIntervalTicks; c.ssboUploadBudgetKiB = ssboUploadBudgetKiB;
        c.deferSsboOutsideRenderPass = deferSsboOutsideRenderPass; c.telemetrySamplingInterval = telemetrySamplingInterval;
        c.irisBridgeStrictMode = irisBridgeStrictMode; c.logSsboUploads = logSsboUploads; c.debugTelemetry = debugTelemetry;
        c.allowSourceProviderInjection = allowSourceProviderInjection;
        c.qualityPreset = qualityPreset; c.lightingScale = lightingScale; c.restirPreset = restirPreset; c.memoryBudgetMb = memoryBudgetMb;
        c.enchantedItemLightStrength = enchantedItemLightStrength;
        return c;
    }

    // ---------------------------------------------------------------- derived runtime values
    public int effectiveWorkerThreads(int automatic) {
        int workers = workerThreads > 0 ? workerThreads : automatic;
        if (mobileSafeMode) workers = Math.min(workers, 1);
        return clamp(workers, 1, 8);
    }

    public int effectiveScanColumns(int configured) {
        return mobileSafeMode ? Math.max(1, configured / 2) : Math.max(1, configured);
    }

    public int effectivePendingSnapshotLimit() {
        return mobileSafeMode ? Math.min(pendingSnapshotLimit, 8) : pendingSnapshotLimit;
    }

    public int effectiveLightReselectTicks(int perfDefault) {
        return lightReselectIntervalTicks > 0 ? lightReselectIntervalTicks : perfDefault;
    }

    public int effectiveUploadMinTicks(int perfDefault) {
        int ticks = uploadIntervalTicks > 0 ? Math.max(uploadIntervalTicks, perfDefault) : perfDefault;
        return mobileSafeMode ? ticks * 2 : ticks;
    }

    public long ssboUploadBudgetBytes() { return ssboUploadBudgetKiB <= 0 ? Long.MAX_VALUE : ssboUploadBudgetKiB * 1024L; }

    /** Legacy (manifest-less) shader packs are accepted only with auto-detection on and strict mode off. */
    public boolean acceptsLegacyShaderpack() { return autoDetectShaderpack && !irisBridgeStrictMode; }

    // ---------------------------------------------------------------- JSON
    private static boolean bool(JsonObject o, String key, boolean def) {
        try {
            JsonElement e = o.get(key);
            if (e == null || e.isJsonNull() || !e.isJsonPrimitive()) return def;
            var prim = e.getAsJsonPrimitive();
            if (prim.isBoolean()) return prim.getAsBoolean();
            if (prim.isString() && ("true".equalsIgnoreCase(prim.getAsString()) || "false".equalsIgnoreCase(prim.getAsString())))
                return Boolean.parseBoolean(prim.getAsString());
            return def;
        }
        catch (RuntimeException ex) { return def; }
    }

    private static String string(JsonObject o, String key) {
        try {
            JsonElement e = o.get(key);
            return e == null || e.isJsonNull() || !e.isJsonPrimitive() ? null : e.getAsString();
        } catch (RuntimeException ex) { return null; }
    }

    private static float decimal(JsonObject o, String key, float def) {
        try {
            JsonElement e = o.get(key);
            if (e == null || e.isJsonNull() || !e.isJsonPrimitive()) return def;
            float v = e.getAsFloat();
            return Float.isFinite(v) ? v : def;
        } catch (RuntimeException ex) { return def; }
    }

    private static int integer(JsonObject o, String key, int def) {
        try { JsonElement e = o.get(key); return e == null || e.isJsonNull() ? def : e.getAsInt(); }
        catch (RuntimeException ex) { return def; }
    }

    /** Reads the expanded keys from a parsed softraced.json object. Missing or mistyped keys keep defaults. */
    public static SoftracedConfig fromJson(JsonObject o) {
        SoftracedConfig c = new SoftracedConfig();
        if (o == null) return c;
        c.enabled = bool(o, "enabled", c.enabled);
        c.autoDetectShaderpack = bool(o, "autoDetectShaderpack", c.autoDetectShaderpack);
        c.showStartupBanner = bool(o, "showStartupBanner", c.showStartupBanner);
        c.mobileSafeMode = bool(o, "mobileSafeMode", c.mobileSafeMode);
        c.dirtySectionRebuildLimit = integer(o, "dirtySectionRebuildLimit", c.dirtySectionRebuildLimit);
        c.pendingSnapshotLimit = integer(o, "pendingSnapshotLimit", c.pendingSnapshotLimit);
        c.lightReselectIntervalTicks = integer(o, "lightReselectIntervalTicks", c.lightReselectIntervalTicks);
        c.emissiveBlockSync = bool(o, "emissiveBlockSync", c.emissiveBlockSync);
        c.translucentBlockSync = bool(o, "translucentBlockSync", c.translucentBlockSync);
        c.workerThreads = integer(o, "workerThreads", c.workerThreads);
        c.uploadIntervalTicks = integer(o, "uploadIntervalTicks", c.uploadIntervalTicks);
        c.ssboUploadBudgetKiB = integer(o, "ssboUploadBudgetKiB", c.ssboUploadBudgetKiB);
        c.deferSsboOutsideRenderPass = bool(o, "deferSsboOutsideRenderPass", c.deferSsboOutsideRenderPass);
        c.telemetrySamplingInterval = integer(o, "telemetrySamplingInterval", c.telemetrySamplingInterval);
        c.irisBridgeStrictMode = bool(o, "irisBridgeStrictMode", c.irisBridgeStrictMode);
        c.logSsboUploads = bool(o, "logSsboUploads", c.logSsboUploads);
        c.debugTelemetry = bool(o, "debugTelemetry", c.debugTelemetry);
        c.allowSourceProviderInjection = bool(o, "allowSourceProviderInjection", c.allowSourceProviderInjection);
        c.lightingScale = integer(o, "lightingScale", c.lightingScale);
        c.restirPreset = integer(o, "restirPreset", c.restirPreset);
        c.memoryBudgetMb = integer(o, "memoryBudgetMb", c.memoryBudgetMb);
        // Backward compatibility: files written before Wave 9 lack this key and keep the default 1.0.
        c.enchantedItemLightStrength = decimal(o, "enchantedItemLightStrength", c.enchantedItemLightStrength);
        // Backward compatibility: files without qualityPreset are classified from their coupled values.
        String storedPreset = string(o, "qualityPreset");
        c.clamp();
        if (storedPreset == null) {
            c.qualityPreset = QualityPreset.CUSTOM.name();
            for (QualityPreset p : new QualityPreset[]{QualityPreset.MEDIUM, QualityPreset.LOW, QualityPreset.HIGH})
                if (c.matchesPreset(p)) { c.qualityPreset = p.name(); break; }
        } else {
            c.qualityPreset = QualityPreset.parse(storedPreset, QualityPreset.CUSTOM).name();
            c.noteCoupledEdit();
        }
        return c;
    }

    public void writeInto(JsonObject o) {
        o.addProperty("schemaVersion", SCHEMA_VERSION);
        o.addProperty("enabled", enabled);
        o.addProperty("autoDetectShaderpack", autoDetectShaderpack);
        o.addProperty("showStartupBanner", showStartupBanner);
        o.addProperty("mobileSafeMode", mobileSafeMode);
        o.addProperty("dirtySectionRebuildLimit", dirtySectionRebuildLimit);
        o.addProperty("pendingSnapshotLimit", pendingSnapshotLimit);
        o.addProperty("lightReselectIntervalTicks", lightReselectIntervalTicks);
        o.addProperty("emissiveBlockSync", emissiveBlockSync);
        o.addProperty("translucentBlockSync", translucentBlockSync);
        o.addProperty("workerThreads", workerThreads);
        o.addProperty("uploadIntervalTicks", uploadIntervalTicks);
        o.addProperty("ssboUploadBudgetKiB", ssboUploadBudgetKiB);
        o.addProperty("deferSsboOutsideRenderPass", deferSsboOutsideRenderPass);
        o.addProperty("telemetrySamplingInterval", telemetrySamplingInterval);
        o.addProperty("irisBridgeStrictMode", irisBridgeStrictMode);
        o.addProperty("logSsboUploads", logSsboUploads);
        o.addProperty("debugTelemetry", debugTelemetry);
        o.addProperty("allowSourceProviderInjection", allowSourceProviderInjection);
        o.addProperty("qualityPreset", preset().name());
        o.addProperty("lightingScale", lightingScale);
        o.addProperty("restirPreset", restirPreset);
        o.addProperty("memoryBudgetMb", memoryBudgetMb);
        o.addProperty("enchantedItemLightStrength", clampEnchantedItemLightStrength(enchantedItemLightStrength));
    }

    /** Parses a whole softraced.json document; corrupt or non-object JSON falls back to defaults. */
    public static SoftracedConfig parse(String json) {
        try {
            JsonElement root = JsonParser.parseString(json);
            return root != null && root.isJsonObject() ? fromJson(root.getAsJsonObject()) : new SoftracedConfig();
        } catch (RuntimeException e) {
            return new SoftracedConfig();
        }
    }

    /** Loads the expanded options. A missing file yields defaults; a corrupt file yields defaults without throwing. */
    public static SoftracedConfig load(Path file) {
        try {
            if (!Files.isRegularFile(file)) return new SoftracedConfig();
            return parse(Files.readString(file, StandardCharsets.UTF_8));
        } catch (IOException | RuntimeException e) {
            return new SoftracedConfig();
        }
    }

    /** Merges the legacy SrConfig keys and the expanded keys into one pretty-printed document. */
    public static String mergeJson(String existingJson, SrConfig legacy, SoftracedConfig expanded) {
        JsonObject merged = new JsonObject();
        if (legacy != null) {
            try { merged = JsonParser.parseString(legacy.toJson()).getAsJsonObject(); } catch (RuntimeException ignored) { }
        }
        if (existingJson != null && !existingJson.isBlank()) {
            try {
                JsonElement root = JsonParser.parseString(existingJson);
                if (root.isJsonObject() && legacy == null) merged = root.getAsJsonObject();
            } catch (RuntimeException ignored) { }
        }
        expanded.copyClamped().writeInto(merged);
        return new GsonBuilder().setPrettyPrinting().create().toJson(merged);
    }

    private SoftracedConfig copyClamped() { SoftracedConfig c = copy(); c.clamp(); return c; }

    /** Atomically writes softraced.json (temp file + rename), preserving every legacy SrConfig key. */
    public static void save(Path file, SrConfig legacy, SoftracedConfig expanded) throws IOException {
        String existing = null;
        try { if (Files.isRegularFile(file)) existing = Files.readString(file, StandardCharsets.UTF_8); } catch (IOException ignored) { }
        String json = mergeJson(existing, legacy, expanded);
        Path parent = file.toAbsolutePath().getParent();
        if (parent != null) Files.createDirectories(parent);
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(tmp, json, StandardCharsets.UTF_8);
        try {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /** Reads a legacy SrConfig from the same file, falling back to defaults when missing or corrupt. */
    public static SrConfig loadLegacy(Path file) {
        try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            return SrConfig.parse(r);
        } catch (IOException | RuntimeException e) {
            return new SrConfig();
        }
    }
}
