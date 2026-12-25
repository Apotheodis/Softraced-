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
