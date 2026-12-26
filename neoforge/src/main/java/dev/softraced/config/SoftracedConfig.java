package dev.softraced.config;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.softraced.core.SrConfig;

import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * Persistent {@code config/softraced.json} for NeoForge 1.21.1.
 * Pretty-printed, atomically replaced, bounds-clamped, and recovered from corrupt JSON
 * without touching the shader-pack option overlay (those values are never saved).
 */
public final class SoftracedConfig {
    public static final String FILE_NAME = "softraced.json";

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
    private static volatile int runtimeCpuWorkers = 0;
    /** Memory budget in bytes used by the NeoForge engine queue and upload staging (live value). */
    public static long memoryBudgetBytes() { return (long) Math.max(MEMORY_BUDGET_MIN_MB, Math.min(MEMORY_BUDGET_MAX_MB, runtimeMemoryBudgetMb)) * 1024L * 1024L; }
    public static int runtimeCpuWorkers() { return runtimeCpuWorkers; }
    /** Publishes the live memory budget and worker cap from the active config. */
    public static void applyRuntime(SrConfig c) {
        if (c == null) return;
        runtimeMemoryBudgetMb = c.memoryBudgetMb;
        runtimeCpuWorkers = c.cpuWorkers;
    }

    private SoftracedConfig() {}

    public static Path file(Path configDir) {
        return configDir.resolve(FILE_NAME);
    }

    /** Result of a load: the clamped config plus whether defaults were written or a corrupt file was quarantined. */
    public record LoadResult(SrConfig config, boolean created, boolean recoveredCorrupt, String note) {}

    public static LoadResult load(Path configDir) throws IOException {
        Files.createDirectories(configDir);
        Path cfg = file(configDir);
        if (!Files.isRegularFile(cfg)) {
            SrConfig defaults = new SrConfig();
            defaults.clamp();
            save(configDir, defaults);
            return new LoadResult(defaults, true, false, "created defaults");
        }
        String text = Files.readString(cfg, StandardCharsets.UTF_8);
        try {
            SrConfig parsed = SrConfig.parse(new StringReader(text));
            parsed.clamp();
            return new LoadResult(parsed, false, false, "loaded");
        } catch (RuntimeException corrupt) {
            Path quarantine = configDir.resolve(FILE_NAME + ".corrupt");
            try {
                Files.move(cfg, quarantine, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException ignored) {
                // Keep going: defaults still replace the unreadable file below.
            }
            SrConfig defaults = new SrConfig();
            defaults.clamp();
            save(configDir, defaults);
            return new LoadResult(defaults, false, true, "corrupt JSON recovered: " + corrupt);
        }
    }

    /** Applies a parsed reader onto a fresh config. Used by tests and by callers that already have text. */
    public static SrConfig parse(Reader reader) {
        SrConfig parsed = SrConfig.parse(reader);
        parsed.clamp();
        return parsed;
    }

    public static String toPrettyJson(SrConfig config) {
        config.clamp();
        JsonObject tree = JsonParser.parseString(config.toJson()).getAsJsonObject();
        return new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(tree) + "\n";
    }

    /** Writes {@code config/softraced.json} via a sibling temp file and an atomic replace when the filesystem supports it. */
    public static void save(Path configDir, SrConfig config) throws IOException {
        Files.createDirectories(configDir);
        Path target = file(configDir);
        Path tmp = configDir.resolve(FILE_NAME + ".tmp");
        Files.writeString(tmp, toPrettyJson(config), StandardCharsets.UTF_8);
        try {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException ex) {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
