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

        // ---- Wave 8B: quality presets, CUSTOM dirty tracking, JSON compatibility, memory budget
        SrConfig nq = new SrConfig();
        check(SoftracedConfig.presetOf(nq) == SoftracedConfig.QualityPreset.MEDIUM && nq.memoryBudgetMb == 64, "fresh config defaults to the MEDIUM preset");
        SoftracedConfig.applyQualityPreset(nq, SoftracedConfig.QualityPreset.LOW);
        check(nq.lightingScale == 50 && nq.restirPreset == 0 && nq.cpuWorkers == 1 && nq.memoryBudgetMb == 32, "LOW preset applies 0.50x scale, BASIC ReSTIR, 1 worker, 32 MB");
        SoftracedConfig.applyQualityPreset(nq, SoftracedConfig.QualityPreset.HIGH);
        check(nq.lightingScale == 100 && nq.restirPreset == 2 && nq.cpuWorkers == 4 && nq.memoryBudgetMb == 128, "HIGH preset applies 1.00x scale, Photonics ReSTIR, 4 workers, 128 MB");
        SoftracedConfig.applyQualityPreset(nq, SoftracedConfig.QualityPreset.MEDIUM);
        check(nq.lightingScale == 75 && nq.restirPreset == 1 && nq.cpuWorkers == 0 && nq.memoryBudgetMb == 64, "MEDIUM preset applies balanced values");
        nq.memoryBudgetMb = 48;
        SoftracedConfig.noteCoupledEdit(nq);
        check(SoftracedConfig.presetOf(nq) == SoftracedConfig.QualityPreset.CUSTOM && nq.lightingScale == 75, "manual coupled edit switches to CUSTOM without clobbering values");
        SoftracedConfig.applyQualityPreset(nq, SoftracedConfig.QualityPreset.CUSTOM);
        check(nq.memoryBudgetMb == 48, "selecting CUSTOM keeps current values");
        nq.clamp();
        check(SoftracedConfig.presetOf(nq) == SoftracedConfig.QualityPreset.CUSTOM, "clamp preserves CUSTOM");
        check(SoftracedConfig.presetOf(SoftracedConfig.parse(new java.io.StringReader("{\"configVersion\": 2, \"traceRadius\": 64}"))) == SoftracedConfig.QualityPreset.MEDIUM,
                "config without qualityPreset and default values is MEDIUM");
        SrConfig legacyWorkers = SoftracedConfig.parse(new java.io.StringReader("{\"configVersion\": 2, \"cpuWorkers\": 3}"));
        check(SoftracedConfig.presetOf(legacyWorkers) == SoftracedConfig.QualityPreset.CUSTOM && legacyWorkers.cpuWorkers == 3, "config without qualityPreset and edited workers is CUSTOM");
        SrConfig stalePreset = SoftracedConfig.parse(new java.io.StringReader("{\"qualityPreset\": \"LOW\", \"lightingScale\": 50, \"restirPreset\": 0, \"cpuWorkers\": 2, \"memoryBudgetMb\": 32}"));
        check(SoftracedConfig.presetOf(stalePreset) == SoftracedConfig.QualityPreset.CUSTOM && stalePreset.cpuWorkers == 2, "stored preset with hand-edited coupled value loads as CUSTOM");
        SrConfig lowSaved = new SrConfig();
        SoftracedConfig.applyQualityPreset(lowSaved, SoftracedConfig.QualityPreset.LOW);
        SrConfig lowLoaded = SoftracedConfig.parse(new java.io.StringReader(SoftracedConfig.toPrettyJson(lowSaved)));
        check(SoftracedConfig.presetOf(lowLoaded) == SoftracedConfig.QualityPreset.LOW && lowLoaded.memoryBudgetMb == 32 && lowLoaded.lightingScale == 50 && lowLoaded.cpuWorkers == 1,
                "LOW preset round-trips through softraced.json");
        SrConfig copied = lowSaved.copy();
        copied.copySettingsFrom(lowSaved);
        check(copied.memoryBudgetMb == 32 && copied.qualityPreset.equals("LOW") && copied.cpuWorkers == 1, "copy and copySettingsFrom keep preset fields");
        check(SoftracedConfig.parse(new java.io.StringReader("{\"memoryBudgetMb\": 4}")).memoryBudgetMb == 16, "memoryBudgetMb clamps to minimum 16");
        check(SoftracedConfig.parse(new java.io.StringReader("{\"memoryBudgetMb\": 9999}")).memoryBudgetMb == 256, "memoryBudgetMb clamps to maximum 256");
        check(SoftracedConfig.parse(new java.io.StringReader("{\"qualityPreset\": \"ULTRA\"}")).qualityPreset.equals("CUSTOM"), "unknown preset name falls back to CUSTOM");
        SoftracedConfig.applyRuntime(lowSaved);
        check(SoftracedConfig.memoryBudgetBytes() == 32L * 1024L * 1024L && SoftracedConfig.runtimeCpuWorkers() == 1, "runtime memory budget and worker cap follow the LOW preset");
        check(lowSaved.memoryBudgetSectionCap() == 16, "LOW memory budget caps queued sections at 16");
        SoftracedConfig.applyRuntime(new SrConfig());
        check(SoftracedConfig.memoryBudgetBytes() == 64L * 1024L * 1024L, "runtime memory budget restored to MEDIUM");
        check(dev.softraced.core.SrStagingHandoff.fittingPrefix(new long[]{6_000_000L, 6_000_000L, 6_000_000L, 20_000_000L}, 16L * 1024L * 1024L) == 2, "staging prefix keeps only payloads within the memory budget");
        check(dev.softraced.core.SrStagingHandoff.fittingPrefix(new long[]{40_000_000L, 1_000L}, 16L * 1024L * 1024L) == 1, "staging always keeps one oversized payload for forward progress");
        check(!new dev.softraced.core.SrEngine().pendingQueueAtCapacity(), "empty pending queue is never at capacity");
        check(SoftracedConfig.nextQualityPreset(lowSaved, 1) == SoftracedConfig.QualityPreset.MEDIUM, "preset cycle LOW -> MEDIUM");


        // ---- Wave 8C: preset -> shaderpack option sync ----
        {
            java.util.Map<String, String> low = ShaderOptionSync.desiredOptions(0, 50);
            check("1".equals(low.get("SR_LIGHTING_MODE")) && "50".equals(low.get("SR_LIGHTING_SCALE")) && !low.containsKey("SR_RESTIR_PRESET"),
                    "LOW maps to SR_LIGHTING_MODE=1, SR_LIGHTING_SCALE=50 and leaves SR_RESTIR_PRESET alone");
            java.util.Map<String, String> med = ShaderOptionSync.desiredOptions(1, 75);
            check("2".equals(med.get("SR_LIGHTING_MODE")) && "1".equals(med.get("SR_RESTIR_PRESET")) && "75".equals(med.get("SR_LIGHTING_SCALE")),
                    "MEDIUM maps to SR_LIGHTING_MODE=2, SR_RESTIR_PRESET=1, SR_LIGHTING_SCALE=75");
            java.util.Map<String, String> high = ShaderOptionSync.desiredOptions(2, 100);
            check("2".equals(high.get("SR_LIGHTING_MODE")) && "2".equals(high.get("SR_RESTIR_PRESET")) && "100".equals(high.get("SR_LIGHTING_SCALE")),
                    "HIGH maps to SR_LIGHTING_MODE=2, SR_RESTIR_PRESET=2, SR_LIGHTING_SCALE=100");
            check("75".equals(ShaderOptionSync.desiredOptions(1, 80).get("SR_LIGHTING_SCALE")) && "2".equals(ShaderOptionSync.desiredOptions(9, 100).get("SR_RESTIR_PRESET")),
                    "shader option mapping snaps scale and clamps restirPreset");

            Path packs = Files.createTempDirectory("softraced-shader-sync");
            Path opts = packs.resolve("Softraced.zip.txt");
            String original = "#Iris option file\nshadowMapResolution=512\nSR_LIGHTING_MODE=0\nBLOOM_ENABLED=false\nSR_LIGHTING_SCALE = 100\nSR_MOD_PERF_MODE=2\n";
            Files.writeString(opts, original);
            check(ShaderOptionSync.sync(opts, 2, 100) == ShaderOptionSync.Result.UPDATED, "HIGH sync updates an existing options file");
            String afterHigh = Files.readString(opts);
            check(afterHigh.equals("#Iris option file\nshadowMapResolution=512\nSR_LIGHTING_MODE=2\nBLOOM_ENABLED=false\nSR_LIGHTING_SCALE = 100\nSR_MOD_PERF_MODE=2\nSR_RESTIR_PRESET=2\n"),
                    "HIGH sync rewrites only managed keys in place and appends the missing SR_RESTIR_PRESET");
            check(ShaderOptionSync.sync(opts, 2, 100) == ShaderOptionSync.Result.UNCHANGED && Files.readString(opts).equals(afterHigh),
                    "repeating the same preset sync is idempotent");
            check(ShaderOptionSync.sync(opts, 0, 50) == ShaderOptionSync.Result.UPDATED, "LOW sync updates the options file");
            check(Files.readString(opts).equals("#Iris option file\nshadowMapResolution=512\nSR_LIGHTING_MODE=1\nBLOOM_ENABLED=false\nSR_LIGHTING_SCALE = 50\nSR_MOD_PERF_MODE=2\nSR_RESTIR_PRESET=2\n"),
                    "LOW sync sets BASIC mode and 50 scale while preserving SR_RESTIR_PRESET and every other option");
            check(ShaderOptionSync.sync(opts, 1, 75) == ShaderOptionSync.Result.UPDATED
                    && Files.readString(opts).equals("#Iris option file\nshadowMapResolution=512\nSR_LIGHTING_MODE=2\nBLOOM_ENABLED=false\nSR_LIGHTING_SCALE = 75\nSR_MOD_PERF_MODE=2\nSR_RESTIR_PRESET=1\n"),
                    "MEDIUM sync sets ReSTIR balanced preset and 75 scale");

            Path crlf = packs.resolve("crlf.txt");
            Files.writeString(crlf, "A=1\r\n# SR_LIGHTING_MODE=0\r\nSR_LIGHTING_SCALE:25\r\nB=2");
            ShaderOptionSync.sync(crlf, 1, 75);
            check(Files.readString(crlf).equals("A=1\r\n# SR_LIGHTING_MODE=0\r\nSR_LIGHTING_SCALE:75\r\nB=2\r\nSR_LIGHTING_MODE=2\r\nSR_RESTIR_PRESET=1\r\n"),
                    "CRLF endings, comments mentioning a key, colon separators and a missing final newline are preserved");

            Path dup = packs.resolve("dup.txt");
            Files.writeString(dup, "SR_LIGHTING_MODE=1\nSR_LIGHTING_MODE=0\n");
            ShaderOptionSync.sync(dup, 2, 100);
            check(Files.readString(dup).equals("SR_LIGHTING_MODE=2\nSR_LIGHTING_MODE=2\nSR_RESTIR_PRESET=2\nSR_LIGHTING_SCALE=100\n"),
                    "duplicate managed keys are all updated so the last-wins value matches");

            Path fresh = packs.resolve("fresh.txt");
            check(ShaderOptionSync.sync(fresh, 0, 50) == ShaderOptionSync.Result.UPDATED
                    && Files.readString(fresh).equals("SR_LIGHTING_MODE=1\nSR_LIGHTING_SCALE=50\n"),
                    "missing options file is created with only the managed keys");
            check(ShaderOptionSync.sync(null, 1, 75) == ShaderOptionSync.Result.NO_PACK, "no active pack fails open");
            check(ShaderOptionSync.sync(packs.resolve("missing-dir").resolve("x.txt"), 1, 75) == ShaderOptionSync.Result.NO_PACK, "missing shaderpacks directory fails open");
            check(ShaderOptionSync.sync(packs, 1, 75) == ShaderOptionSync.Result.FAILED, "directory in place of the options file fails open");
            Path ro = packs.resolve("readonly.txt");
            Files.writeString(ro, "SR_LIGHTING_MODE=0\n");
            if (ro.toFile().setWritable(false) && !Files.isWritable(ro)) {
                check(ShaderOptionSync.sync(ro, 2, 100) == ShaderOptionSync.Result.FAILED && Files.readString(ro).equals("SR_LIGHTING_MODE=0\n"),
                        "read-only options file fails open and stays untouched");
                ro.toFile().setWritable(true);
            }
            try (var s = Files.list(packs)) {
                check(s.noneMatch(p -> p.getFileName().toString().endsWith(".tmp")), "sync leaves no temporary files behind");
            }
        }

        // ---- Wave 9: enchanted-item light strength ----
        {
            check(new SrConfig().enchantedItemLightStrength == 1.0f, "enchantedItemLightStrength defaults to 1.0");
            check(SrConfig.parse(new java.io.StringReader("{}")).enchantedItemLightStrength == 1.0f, "configs written before Wave 9 keep the default 1.0");
            check(SrConfig.parse(new java.io.StringReader("{\"enchantedItemLightStrength\":-3}")).enchantedItemLightStrength == 0.0f, "enchantedItemLightStrength below 0 clamps to 0");
            check(SrConfig.parse(new java.io.StringReader("{\"enchantedItemLightStrength\":9.5}")).enchantedItemLightStrength == 2.0f, "enchantedItemLightStrength above 2 clamps to 2");
            check(SrConfig.parse(new java.io.StringReader("{\"enchantedItemLightStrength\":\"bad\"}")).enchantedItemLightStrength == 1.0f, "mistyped enchantedItemLightStrength falls back to 1.0");
            Path w9Dir = Files.createTempDirectory("softraced-wave9");
            for (float w9V : new float[]{0.0f, 1.0f, 2.0f, 1.25f}) {
                SrConfig w9C = new SrConfig();
                w9C.enchantedItemLightStrength = w9V;
                SoftracedConfig.save(w9Dir, w9C);
                SrConfig w9Back = SoftracedConfig.load(w9Dir).config();
                check(w9Back.enchantedItemLightStrength == w9V && w9Back.qualityPreset.equals(w9C.qualityPreset),
                        "enchantedItemLightStrength " + w9V + " survives a save/load round trip without changing the quality preset");
            }
            SrConfig w9Src = new SrConfig();
            w9Src.enchantedItemLightStrength = 0.5f;
            SrConfig w9Dst = new SrConfig();
            w9Dst.copySettingsFrom(w9Src);
            check(w9Dst.enchantedItemLightStrength == 0.5f, "settings-screen copy preserves enchantedItemLightStrength");
        }
        if (fails != 0) {
            System.out.println(fails + " failure(s)");
            System.exit(1);
        }
        System.out.println("SoftracedConfigSelfTest passed");
    }
}
