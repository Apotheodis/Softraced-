package dev.softraced.config;

import dev.softraced.core.SrConfig;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** Round-trip, bounds clamping, and corrupt-JSON recovery for config/softraced.json. */
public final class SoftracedConfigSelfTest {
    static int fails = 0;

    static void check(boolean condition, String what) {
        if (!condition) {
            fails++;
            System.out.println("FAIL: " + what);
        } else {
            System.out.println("ok:   " + what);
        }
    }

    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("softraced-config-test");
        try {
            SoftracedConfig.LoadResult created = SoftracedConfig.load(dir);
            check(created.created(), "first load creates defaults");
            check(Files.isRegularFile(SoftracedConfig.file(dir)), "config/softraced.json exists after first load");
            String written = Files.readString(SoftracedConfig.file(dir), StandardCharsets.UTF_8);
            check(written.contains("\n  \""), "saved JSON is pretty-printed");
            check(created.config().enabled && created.config().gpuProfiling && !created.config().verboseDiagnostics, "expanded defaults");

            SrConfig edited = created.config();
            edited.enabled = false;
            edited.gpuProfiling = false;
            edited.verboseDiagnostics = true;
            edited.traceRadius = 96;
            edited.uploadIntervalTicks = 8;
            edited.lightReselectIntervalTicks = 6;
            edited.settingsKey = 79;
            edited.exportRadius = 48;
            edited.maxLights = 64;
            SoftracedConfig.save(dir, edited);

            SoftracedConfig.LoadResult round = SoftracedConfig.load(dir);
            check(!round.created() && !round.recoveredCorrupt(), "round-trip load is a normal load");
            check(!round.config().enabled, "enabled round-trips");
            check(!round.config().gpuProfiling, "gpuProfiling round-trips");
            check(round.config().verboseDiagnostics, "verboseDiagnostics round-trips");
            check(round.config().traceRadius == 96, "traceRadius round-trips");
            check(round.config().uploadIntervalTicks == 8, "uploadIntervalTicks round-trips");
            check(round.config().lightReselectIntervalTicks == 6, "lightReselectIntervalTicks round-trips");
            check(round.config().settingsKey == 79, "settingsKey round-trips");
            check(round.config().exportRadius == 48, "exportRadius round-trips");
            check(round.config().maxLights == 64, "maxLights round-trips");
            check(round.config().uploadMinTicks(false) == 8, "upload interval override is used");
            check(round.config().lightReselectTicks() == 6, "light reselect override is used");

            SrConfig wild = new SrConfig();
            wild.traceRadius = 9999;
            wild.maxLightsPerChunk = 0;
            wild.scanColumnsPerTick = -4;
            wild.exportRadius = 1000;
            wild.perfMode = 9;
            wild.settingsKey = 999;
            wild.uploadIntervalTicks = 500;
            wild.lightReselectIntervalTicks = -3;
            wild.maxLights = 9999;
            SoftracedConfig.save(dir, wild);
            SrConfig clamped = SoftracedConfig.load(dir).config();
            check(clamped.traceRadius == 256, "traceRadius clamped to 256");
            check(clamped.maxLightsPerChunk == 1, "maxLightsPerChunk clamped to 1");
            check(clamped.scanColumnsPerTick == 1, "scanColumnsPerTick clamped to 1");
            check(clamped.exportRadius == 128, "exportRadius clamped to 128");
            check(clamped.perfMode == SrConfig.PERF_LOW_LATENCY, "perfMode clamped");
            check(clamped.settingsKey == 348, "settingsKey clamped to 348");
            check(clamped.uploadIntervalTicks == 60, "uploadIntervalTicks clamped to 60");
            check(clamped.lightReselectIntervalTicks == 0, "lightReselectIntervalTicks clamped to 0");
            check(clamped.maxLights <= 508, "maxLights clamped below reserved handheld slots");

            Files.writeString(SoftracedConfig.file(dir), "{ this is not json", StandardCharsets.UTF_8);
            SoftracedConfig.LoadResult recovered = SoftracedConfig.load(dir);
            check(recovered.recoveredCorrupt(), "corrupt JSON is recovered");
            check(recovered.config().enabled && recovered.config().traceRadius == 64, "corrupt JSON restores defaults");
            check(Files.isRegularFile(dir.resolve("softraced.json.corrupt")), "corrupt file is quarantined");
            String restored = Files.readString(SoftracedConfig.file(dir), StandardCharsets.UTF_8);
            check(restored.contains("configVersion"), "defaults rewritten after corruption");

            Files.writeString(SoftracedConfig.file(dir), "[]", StandardCharsets.UTF_8);
            SoftracedConfig.LoadResult notObject = SoftracedConfig.load(dir);
            check(notObject.recoveredCorrupt(), "non-object JSON is recovered");
        } finally {
            try (var walk = Files.walk(dir)) {
                walk.sorted((a, b) -> b.compareTo(a)).forEach(p -> { try { Files.deleteIfExists(p); } catch (Exception ignored) {} });
            }
        }
        if (fails != 0) {
            System.out.println(fails + " failure(s)");
            System.exit(1);
        }
        System.out.println("SoftracedConfigSelfTest passed");
    }
}
