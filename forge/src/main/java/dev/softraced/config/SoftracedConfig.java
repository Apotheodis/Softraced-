package dev.softraced.config;

import com.google.gson.*;
import dev.softraced.core.SrConfig;
import dev.softraced.core.SrTaskPool;

import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;

/**
 * Persistent {@code config/softraced.json} for Forge 1.20.1.
 *
 * <p>All options are top-level keys of {@link SrConfig}. The expanded keys match the NeoForge schema
 * ({@code enabled}, {@code gpuProfiling}, {@code verboseDiagnostics}, {@code uploadIntervalTicks},
 * {@code lightReselectIntervalTicks}) plus Forge runtime knobs {@code cpuWorkers},
 * {@code uploadLatencyDiagnostics} and {@code cpuPoolDiagnostics}. Files written by older versions load unchanged.
 * Unknown top-level keys are preserved across saves. Writes are atomic (temp file + move). Corrupt files are moved to
 * {@code softraced.json.corrupt} and replaced with defaults. No Minecraft classes are referenced, so this is unit-testable.
 */
public final class SoftracedConfig {
    public static final String FILE_NAME = "softraced.json";
    public static final int CPU_WORKERS_AUTO = 0;
    public static final int CPU_WORKERS_MAX = 8;

    public static final int MEMORY_BUDGET_MIN_MB = 16;
    public static final int MEMORY_BUDGET_MAX_MB = 256;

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

    public static QualityPreset presetOf(SrConfig c) { return QualityPreset.parse(c.qualityPreset, QualityPreset.CUSTOM); }

    /** Applies LOW/MEDIUM/HIGH deterministically. CUSTOM only marks the preset and keeps every value. */
    public static void applyQualityPreset(SrConfig c, QualityPreset preset) {
        if (c == null || preset == null) return;
        if (preset != QualityPreset.CUSTOM) {
            c.lightingScale = preset.lightingScale;
            c.restirPreset = preset.restirPreset;
            c.cpuWorkers = preset.workerThreads;
            c.memoryBudgetMb = preset.memoryBudgetMb;
        }
        c.qualityPreset = preset.name();
    }

    public static boolean matchesPreset(SrConfig c, QualityPreset preset) {
        return preset != null && preset != QualityPreset.CUSTOM && c.lightingScale == preset.lightingScale
                && c.restirPreset == preset.restirPreset && c.cpuWorkers == preset.workerThreads
                && c.memoryBudgetMb == preset.memoryBudgetMb;
    }

    /** After a manual edit of a coupled field, a named preset that no longer matches becomes CUSTOM. */
    public static void noteCoupledEdit(SrConfig c) {
        QualityPreset p = presetOf(c);
        if (p != QualityPreset.CUSTOM && !matchesPreset(c, p)) c.qualityPreset = QualityPreset.CUSTOM.name();
    }

    /**
     * Load-time reconciliation. Files without {@code qualityPreset} are classified from their coupled values
     * (defaults classify as MEDIUM); a stored named preset whose coupled values were edited by hand becomes CUSTOM.
     */
    public static void reconcileQualityPreset(SrConfig c, String stored) {
        if (stored == null) {
            c.qualityPreset = QualityPreset.CUSTOM.name();
            for (QualityPreset p : new QualityPreset[]{QualityPreset.MEDIUM, QualityPreset.LOW, QualityPreset.HIGH})
                if (matchesPreset(c, p)) { c.qualityPreset = p.name(); break; }
        } else {
            c.qualityPreset = QualityPreset.parse(stored, QualityPreset.CUSTOM).name();
            noteCoupledEdit(c);
        }
    }

    public static QualityPreset nextQualityPreset(SrConfig c, int direction) {
        QualityPreset[] all = QualityPreset.values();
        return all[Math.floorMod(presetOf(c).ordinal() + (direction < 0 ? -1 : 1), all.length)];
    }

    private static volatile int runtimeMemoryBudgetMb = 64;
    /** Memory budget in bytes used by the Forge engine queue and upload staging (live value). */
    public static long memoryBudgetBytes() { return (long) Math.max(MEMORY_BUDGET_MIN_MB, Math.min(MEMORY_BUDGET_MAX_MB, runtimeMemoryBudgetMb)) * 1024L * 1024L; }

    /** Engine settings plus the expanded runtime options. */
    public SrConfig engine;
    /** Top-level keys written by other tools/versions; written back unchanged. */
    private JsonObject unknown = new JsonObject();

    // ---- live runtime switches read by the Forge runtime (render thread, worker, CPU pool) ----
    private static volatile boolean gpuProfilingEnabled = true;
    private static volatile boolean uploadDiagnosticsEnabled = true;
    private static volatile boolean poolDiagnosticsEnabled = true;

    public static boolean gpuProfilingEnabled() { return gpuProfilingEnabled; }
    public static boolean uploadDiagnosticsEnabled() { return uploadDiagnosticsEnabled; }
    public static boolean poolDiagnosticsEnabled() { return poolDiagnosticsEnabled; }

    public SoftracedConfig() { this.engine = new SrConfig(); }

    public SoftracedConfig copy() { return parse(toJson()); }

    public void clamp() { engine.clamp(); }

    /** Resets every user-facing option to its default (custom model mappings and light file name are kept). */
    public void resetToDefaults() { engine.copySettingsFrom(new SrConfig()); }

    /** Result of {@link #load(Path)}. */
    public record LoadResult(SoftracedConfig config, boolean created, boolean recoveredFromCorrupt, String problem) {}

    /**
     * Loads {@code file}. A missing file is created with defaults. A corrupt/unreadable file is moved aside to
     * {@code softraced.json.corrupt} and replaced with defaults, so a broken edit never prevents startup.
     */
    public static LoadResult load(Path file) {
        if (!Files.isRegularFile(file)) {
            SoftracedConfig c = new SoftracedConfig();
            String problem = null;
            try { c.save(file); } catch (IOException e) { problem = "could not create defaults: " + e; }
            return new LoadResult(c, true, false, problem);
        }
        try {
            return new LoadResult(parse(Files.readString(file, StandardCharsets.UTF_8)), false, false, null);
        } catch (IOException | RuntimeException e) {
            SoftracedConfig c = new SoftracedConfig();
            String problem = e.toString();
            try {
                Files.move(file, file.resolveSibling(file.getFileName() + ".corrupt"), StandardCopyOption.REPLACE_EXISTING);
                c.save(file);
            } catch (IOException moveFailure) {
                problem += "; recovery write failed: " + moveFailure;
            }
            return new LoadResult(c, false, true, problem);
        }
    }

    /** Parses JSON text. Throws for malformed or non-object JSON. */
    public static SoftracedConfig parse(String text) {
        SoftracedConfig c = new SoftracedConfig();
        JsonElement root = JsonParser.parseString(text);
        if (root == null || !root.isJsonObject()) throw new JsonParseException("softraced.json root must be a JSON object");
        JsonObject o = root.getAsJsonObject();
        // Drop known scalar keys whose JSON type is wrong so one bad value falls back to its default
        // instead of quarantining the whole file. Structural errors are still treated as corrupt.
        JsonObject clean = o.deepCopy();
        for (String key : KNOWN_KEYS) {
            if (!clean.has(key)) continue;
            JsonElement v = clean.get(key);
            boolean ok;
            if (BOOLEAN_KEYS.contains(key)) ok = v.isJsonPrimitive() && v.getAsJsonPrimitive().isBoolean();
            else if (key.equals("userLightsFile") || key.equals("qualityPreset")) ok = v.isJsonPrimitive() && v.getAsJsonPrimitive().isString();
            else if (key.equals("blockModels")) ok = v.isJsonObject();
            else ok = v.isJsonPrimitive() && v.getAsJsonPrimitive().isNumber();
            if (!ok) clean.remove(key);
        }
        c.engine = SrConfig.parse(new StringReader(clean.toString()));
        for (var e : o.entrySet()) if (!KNOWN_KEYS.contains(e.getKey())) c.unknown.add(e.getKey(), e.getValue().deepCopy());
        c.clamp();
        return c;
    }

    private static final java.util.Set<String> KNOWN_KEYS = java.util.Set.of(
            "configVersion", "maxLightsPerChunk", "maxLights", "handheldLights", "wideWindow", "scanColumnsPerTick",
            "traceRadius", "perfMode", "settingsKey", "tintFoliage", "textureColors", "multiThread", "exportRadius",
            "userLightsFile", "blockModels", "enabled", "gpuProfiling", "verboseDiagnostics", "uploadIntervalTicks",
            "lightReselectIntervalTicks", "cpuWorkers", "uploadLatencyDiagnostics", "cpuPoolDiagnostics",
            "qualityPreset", "lightingScale", "restirPreset", "memoryBudgetMb", "enchantedItemLightStrength");

    private static final java.util.Set<String> BOOLEAN_KEYS = java.util.Set.of(
            "handheldLights", "wideWindow", "tintFoliage", "textureColors", "multiThread", "enabled", "gpuProfiling",
            "verboseDiagnostics", "uploadLatencyDiagnostics", "cpuPoolDiagnostics");

    /** Pretty-printed JSON. */
    public String toJson() {
        clamp();
        JsonObject o = JsonParser.parseString(engine.toJson()).getAsJsonObject();
        for (var e : unknown.entrySet()) if (!o.has(e.getKey())) o.add(e.getKey(), e.getValue().deepCopy());
        return new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(o) + "\n";
    }

    /** Atomically writes the config: write a sibling temp file, then replace the target. */
    public void save(Path file) throws IOException {
        Path dir = file.toAbsolutePath().getParent();
        if (dir != null) Files.createDirectories(dir);
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(tmp, toJson(), StandardCharsets.UTF_8);
        try {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /** Applies the expanded runtime options to the live Forge runtime. Engine settings are applied by SrEngine. */
    public void applyRuntime() {
        clamp();
        gpuProfilingEnabled = engine.gpuProfiling;
        uploadDiagnosticsEnabled = engine.uploadLatencyDiagnostics;
        poolDiagnosticsEnabled = engine.cpuPoolDiagnostics;
        SrTaskPool.shared().setWorkerCount(engine.cpuWorkers == CPU_WORKERS_AUTO ? SrTaskPool.automaticWorkerCount() : engine.cpuWorkers);
        runtimeMemoryBudgetMb = engine.memoryBudgetMb;
    }

    /** Reader helper for callers that feed SrEngine.setConfig. */
    public Reader engineReader() { return new StringReader(engine.toJson()); }
}
