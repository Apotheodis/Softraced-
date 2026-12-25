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
    public static final int SCHEMA_VERSION = 3;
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

    // ---- GPU & Performance
    /** CPU preparation pool worker cap; 0 = automatic (cores - 2, clamped 1..4). */
    public int workerThreads = 0;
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
        c.clamp();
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
