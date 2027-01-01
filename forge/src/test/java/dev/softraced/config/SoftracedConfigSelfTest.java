package dev.softraced.config;

import dev.softraced.core.SrTaskPool;
import dev.softraced.core.SrConfig;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;

/** Plain-main tests for the persistent Softraced config and the settings-screen model (no Minecraft needed). */
public final class SoftracedConfigSelfTest {
    static int fails = 0;
    static void check(boolean c, String what) { if (!c) { fails++; System.out.println("FAIL: " + what); } else System.out.println("ok:   " + what); }

    public static void main(String[] a) throws Exception {
        Path dir = Files.createTempDirectory("softraced-config-test");
        Path file = dir.resolve("softraced.json");

        // missing file -> defaults written
        var created = SoftracedConfig.load(file);
        check(created.created() && Files.isRegularFile(file), "missing config is created with defaults");
        String defaults = Files.readString(file);
        check(defaults.contains("\n  \"configVersion\""), "config is pretty-printed");
        check(defaults.contains("\"cpuWorkers\"") && defaults.contains("\"gpuProfiling\""), "expanded runtime options are written");

        // round trip
        SoftracedConfig c = new SoftracedConfig();
        c.engine.maxLights = 256;
        c.engine.traceRadius = 96;
        c.engine.handheldLights = false;
        c.engine.settingsKey = 79;
        c.engine.exportRadius = 48;
        c.engine.blockModels.put("minecraft:chest", "chest.vox");
        c.engine.cpuWorkers = 2;
        c.engine.gpuProfiling = false;
        c.engine.uploadLatencyDiagnostics = false;
        c.engine.cpuPoolDiagnostics = false;
        c.save(file);
        var loaded = SoftracedConfig.load(file);
        SoftracedConfig r = loaded.config();
        check(!loaded.created() && !loaded.recoveredFromCorrupt(), "existing config loads without recovery");
        check(r.engine.maxLights == 256 && r.engine.traceRadius == 96 && !r.engine.handheldLights, "engine settings round-trip");
        check(r.engine.settingsKey == 79 && r.engine.exportRadius == 48, "settings key and export radius round-trip");
        check("chest.vox".equals(r.engine.blockModels.get("minecraft:chest")), "custom block model mappings survive save/load");
        check(r.engine.cpuWorkers == 2 && !r.engine.gpuProfiling && !r.engine.uploadLatencyDiagnostics && !r.engine.cpuPoolDiagnostics, "expanded options round-trip");
        check(!Files.exists(dir.resolve("softraced.json.tmp")), "atomic save leaves no temp file");

        // legacy file without new keys keeps defaults for them
        Files.writeString(file, "{\n  \"configVersion\": 2,\n  \"maxLights\": 64,\n  \"futureOption\": \"keep-me\"\n}\n");
        SoftracedConfig legacy = SoftracedConfig.load(file).config();
        check(legacy.engine.maxLights == 64 && legacy.engine.cpuWorkers == 0 && legacy.engine.gpuProfiling, "legacy softraced.json loads with new option defaults");
        legacy.save(file);
        check(Files.readString(file).contains("keep-me"), "unknown keys are preserved on save");

        // bounds clamping
        SoftracedConfig clamp = SoftracedConfig.parse("{\"configVersion\":2,\"cpuWorkers\":99,\"maxLights\":99999,\"traceRadius\":1,\"scanColumnsPerTick\":0}");
        check(clamp.engine.cpuWorkers == SoftracedConfig.CPU_WORKERS_MAX, "cpuWorkers clamps to 8");
        check(SoftracedConfig.parse("{\"cpuWorkers\":-4}").engine.cpuWorkers == 0, "negative cpuWorkers clamps to auto");
        check(clamp.engine.traceRadius == 16 && clamp.engine.scanColumnsPerTick == 1, "engine bounds are clamped");
        SoftracedConfig wrongTypes = SoftracedConfig.parse("{\"cpuWorkers\":\"many\",\"gpuProfiling\":{}}");
        check(wrongTypes.engine.cpuWorkers == 0 && wrongTypes.engine.gpuProfiling, "wrong-typed expanded options fall back to defaults");

        // corrupt JSON recovery
        Files.writeString(file, "{ this is not json ");
        var corrupt = SoftracedConfig.load(file);
        check(corrupt.recoveredFromCorrupt(), "corrupt JSON is detected");
        check(Files.isRegularFile(dir.resolve("softraced.json.corrupt")), "corrupt file is moved aside");
        check(corrupt.config().engine.maxLights == new SoftracedConfig().engine.maxLights, "corrupt JSON restores defaults");
        SoftracedConfig rewritten = SoftracedConfig.load(file).config();
        check(!SoftracedConfig.load(file).recoveredFromCorrupt() && rewritten.engine.cpuWorkers == 0, "rewritten defaults load cleanly");
        Files.writeString(file, "[1,2,3]");
        check(SoftracedConfig.load(file).recoveredFromCorrupt(), "non-object JSON root is treated as corrupt");

        // runtime apply
        SoftracedConfig rt = new SoftracedConfig();
        rt.engine.cpuWorkers = 1; rt.engine.gpuProfiling = false; rt.engine.uploadLatencyDiagnostics = false; rt.engine.cpuPoolDiagnostics = false;
        rt.applyRuntime();
        check(SrTaskPool.shared().workerCount() == 1, "cpuWorkers=1 resizes the shared CPU pool");
        check(!SoftracedConfig.gpuProfilingEnabled() && !SoftracedConfig.uploadDiagnosticsEnabled() && !SoftracedConfig.poolDiagnosticsEnabled(), "diagnostic switches apply live");
        rt.engine.cpuWorkers = 3; rt.engine.gpuProfiling = true; rt.engine.uploadLatencyDiagnostics = true; rt.engine.cpuPoolDiagnostics = true;
        rt.applyRuntime();
        check(SrTaskPool.shared().workerCount() == 3, "cpuWorkers=3 grows the shared CPU pool");
        rt.engine.cpuWorkers = 0;
        rt.applyRuntime();
        check(SrTaskPool.shared().workerCount() == SrTaskPool.automaticWorkerCount(), "cpuWorkers=0 restores the automatic worker count");

        // settings model
        SoftracedSettingsModel m = new SoftracedSettingsModel(new SoftracedConfig(), false, java.util.Set.of());
        check(m.options().size() == 24, "settings model exposes 24 options (including Wave 9 enchanted-item light strength)");
        for (var cat : SoftracedSettingsModel.Category.values())
            check(!m.visible(cat, "", o -> "").isEmpty(), "category " + cat.id + " has options");
        check(m.visible(null, "worker", o -> o.id).size() == 1, "search finds CPU workers");
        check(m.visible(SoftracedSettingsModel.Category.GENERAL, "worker", o -> o.id).isEmpty(), "search respects the selected category");
        var workers = m.options().stream().filter(o -> o.id.equals("cpu_workers")).findFirst().orElseThrow();
        check(m.isDefault(workers), "cpu workers starts at default");
        m.step(workers);
        check(!m.isDefault(workers) && m.edited.engine.cpuWorkers == 1, "stepping cpu workers selects 1");
        m.reset(workers);
        check(m.isDefault(workers) && m.edited.engine.cpuWorkers == 0, "per-option reset restores default");
        var trace = m.options().stream().filter(o -> o.id.equals("trace_radius")).findFirst().orElseThrow();
        for (int i = 0; i < 20; i++) { m.step(trace); if (m.edited.engine.traceRadius > 128) { check(false, "trace radius exceeded normal window cap"); break; } }
        check(m.edited.engine.traceRadius <= 128, "trace radius stays within the normal window cap");
        m.edited.engine.perfMode = 0; m.edited.engine.cpuPoolDiagnostics = false;
        m.resetAll();
        check(m.edited.engine.perfMode == 2 && m.edited.engine.cpuPoolDiagnostics, "reset all restores defaults");

        SoftracedSettingsModel locked = new SoftracedSettingsModel(new SoftracedConfig(), false, java.util.Set.of(0));
        var perf = locked.options().stream().filter(o -> o.id.equals("perf_mode")).findFirst().orElseThrow();
        locked.step(perf);
        check(locked.edited.engine.perfMode == 2, "shader-pack-controlled option cannot be changed");


        // ---- Wave 8B: quality presets, CUSTOM dirty tracking, JSON compatibility, memory budget
        dev.softraced.core.SrConfig fq = new dev.softraced.core.SrConfig();
        check(SoftracedConfig.presetOf(fq) == SoftracedConfig.QualityPreset.MEDIUM && fq.memoryBudgetMb == 64, "fresh config defaults to the MEDIUM preset");
        SoftracedConfig.applyQualityPreset(fq, SoftracedConfig.QualityPreset.LOW);
        check(fq.lightingScale == 50 && fq.restirPreset == 0 && fq.cpuWorkers == 1 && fq.memoryBudgetMb == 32, "LOW preset applies 0.50x scale, BASIC ReSTIR, 1 worker, 32 MB");
        SoftracedConfig.applyQualityPreset(fq, SoftracedConfig.QualityPreset.HIGH);
        check(fq.lightingScale == 100 && fq.restirPreset == 2 && fq.cpuWorkers == 4 && fq.memoryBudgetMb == 128, "HIGH preset applies 1.00x scale, Photonics ReSTIR, 4 workers, 128 MB");
        SoftracedConfig.applyQualityPreset(fq, SoftracedConfig.QualityPreset.MEDIUM);
        check(fq.lightingScale == 75 && fq.restirPreset == 1 && fq.cpuWorkers == 0 && fq.memoryBudgetMb == 64, "MEDIUM preset applies balanced values");
        fq.memoryBudgetMb = 48;
        SoftracedConfig.noteCoupledEdit(fq);
        check(SoftracedConfig.presetOf(fq) == SoftracedConfig.QualityPreset.CUSTOM && fq.lightingScale == 75, "manual coupled edit switches to CUSTOM without clobbering values");
        SoftracedConfig.applyQualityPreset(fq, SoftracedConfig.QualityPreset.CUSTOM);
        check(fq.memoryBudgetMb == 48, "selecting CUSTOM keeps current values");
        fq.clamp();
        check(SoftracedConfig.presetOf(fq) == SoftracedConfig.QualityPreset.CUSTOM, "clamp preserves CUSTOM");

        SoftracedConfig legacyDefaults = SoftracedConfig.parse("{\"configVersion\": 2, \"traceRadius\": 64}");
        check(SoftracedConfig.presetOf(legacyDefaults.engine) == SoftracedConfig.QualityPreset.MEDIUM, "config without qualityPreset and default values is MEDIUM");
        SoftracedConfig legacyWorkers = SoftracedConfig.parse("{\"configVersion\": 2, \"cpuWorkers\": 3}");
        check(SoftracedConfig.presetOf(legacyWorkers.engine) == SoftracedConfig.QualityPreset.CUSTOM && legacyWorkers.engine.cpuWorkers == 3, "config without qualityPreset and edited workers is CUSTOM");
        SoftracedConfig stalePreset = SoftracedConfig.parse("{\"qualityPreset\": \"LOW\", \"lightingScale\": 50, \"restirPreset\": 0, \"cpuWorkers\": 2, \"memoryBudgetMb\": 32}");
        check(SoftracedConfig.presetOf(stalePreset.engine) == SoftracedConfig.QualityPreset.CUSTOM && stalePreset.engine.cpuWorkers == 2, "stored preset with hand-edited coupled value loads as CUSTOM");
        dev.softraced.core.SrConfig lowSaved = new dev.softraced.core.SrConfig();
        SoftracedConfig.applyQualityPreset(lowSaved, SoftracedConfig.QualityPreset.LOW);
        SoftracedConfig lowHolder = new SoftracedConfig();
        lowHolder.engine = lowSaved;
        SoftracedConfig lowLoaded = SoftracedConfig.parse(lowHolder.toJson());
        check(SoftracedConfig.presetOf(lowLoaded.engine) == SoftracedConfig.QualityPreset.LOW && lowLoaded.engine.memoryBudgetMb == 32 && lowLoaded.engine.lightingScale == 50 && lowLoaded.engine.cpuWorkers == 1,
                "LOW preset round-trips through softraced.json");
        check(SoftracedConfig.parse("{\"memoryBudgetMb\": 4}").engine.memoryBudgetMb == 16, "memoryBudgetMb clamps to minimum 16");
        check(SoftracedConfig.parse("{\"memoryBudgetMb\": 9999}").engine.memoryBudgetMb == 256, "memoryBudgetMb clamps to maximum 256");
        check(SoftracedConfig.parse("{\"qualityPreset\": \"ULTRA\"}").engine.qualityPreset.equals("CUSTOM"), "unknown preset name falls back to CUSTOM");
        SoftracedConfig lowCfg = new SoftracedConfig();
        SoftracedConfig.applyQualityPreset(lowCfg.engine, SoftracedConfig.QualityPreset.LOW);
        lowCfg.applyRuntime();
        check(SoftracedConfig.memoryBudgetBytes() == 32L * 1024L * 1024L, "runtime memory budget follows the LOW preset");
        check(lowCfg.engine.memoryBudgetSectionCap() == 16, "LOW memory budget caps queued sections at 16");
        SoftracedConfig.applyQualityPreset(lowCfg.engine, SoftracedConfig.QualityPreset.MEDIUM);
        lowCfg.applyRuntime();
        check(SoftracedConfig.memoryBudgetBytes() == 64L * 1024L * 1024L, "runtime memory budget restored to MEDIUM");
        check(dev.softraced.core.SrStagingHandoff.fittingPrefix(new long[]{6_000_000L, 6_000_000L, 6_000_000L, 20_000_000L}, 16L * 1024L * 1024L) == 2, "staging prefix keeps only payloads within the memory budget");
        check(dev.softraced.core.SrStagingHandoff.fittingPrefix(new long[]{40_000_000L, 1_000L}, 16L * 1024L * 1024L) == 1, "staging always keeps one oversized payload for forward progress");
        check(!new dev.softraced.core.SrEngine().pendingQueueAtCapacity(), "empty pending queue is never at capacity");

        SoftracedSettingsModel presetModel = new SoftracedSettingsModel(new SoftracedConfig(), false, java.util.Set.of());
        var presetOpt = presetModel.options().stream().filter(o -> o.id.equals("quality_preset")).findFirst().orElseThrow();
        var memOpt = presetModel.options().stream().filter(o -> o.id.equals("memory_budget")).findFirst().orElseThrow();
        check(presetModel.valueText(presetOpt).equals("Medium"), "settings model shows MEDIUM preset by default");
        presetModel.step(presetOpt);
        check(presetModel.edited.engine.qualityPreset.equals("HIGH") && presetModel.edited.engine.memoryBudgetMb == 128 && presetModel.edited.engine.cpuWorkers == 4, "settings cycle MEDIUM -> HIGH applies HIGH");
        presetModel.step(presetOpt);
        check(presetModel.edited.engine.qualityPreset.equals("CUSTOM") && presetModel.edited.engine.memoryBudgetMb == 128, "settings cycle HIGH -> CUSTOM keeps values");
        presetModel.step(memOpt);
        check(presetModel.edited.engine.memoryBudgetMb == 192 && presetModel.edited.engine.qualityPreset.equals("CUSTOM"), "editing memory budget keeps CUSTOM");
        presetModel.resetAll();
        check(presetModel.edited.engine.qualityPreset.equals("MEDIUM") && presetModel.edited.engine.memoryBudgetMb == 64, "reset all restores MEDIUM preset");


        // ---- Wave 8C: preset -> shaderpack option sync ----
        {
            java.util.Map<String, String> low = ShaderOptionSync.desiredOptions(0, 50);
            check("1".equals(low.get("SR_LIGHTING_MODE")) && "50".equals(low.get("SR_LIGHTING_SCALE")) && !low.containsKey("SR_RESTIR_PRESET"),
                    "LOW maps to SR_LIGHTING_MODE=1, SR_LIGHTING_SCALE=50 and leaves SR_RESTIR_PRESET alone");
            java.util.Map<String, String> med = ShaderOptionSync.desiredOptions(1, 75);
            check("2".equals(med.get("SR_LIGHTING_MODE")) && "0".equals(med.get("SR_RESTIR_PRESET")) && "75".equals(med.get("SR_LIGHTING_SCALE")),
                    "MEDIUM maps to SR_LIGHTING_MODE=2, SR_RESTIR_PRESET=0, SR_LIGHTING_SCALE=75");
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
                    && Files.readString(opts).equals("#Iris option file\nshadowMapResolution=512\nSR_LIGHTING_MODE=2\nBLOOM_ENABLED=false\nSR_LIGHTING_SCALE = 75\nSR_MOD_PERF_MODE=2\nSR_RESTIR_PRESET=0\n"),
                    "MEDIUM sync sets ReSTIR balanced preset and 75 scale");

            Path crlf = packs.resolve("crlf.txt");
            Files.writeString(crlf, "A=1\r\n# SR_LIGHTING_MODE=0\r\nSR_LIGHTING_SCALE:25\r\nB=2");
            ShaderOptionSync.sync(crlf, 1, 75);
            check(Files.readString(crlf).equals("A=1\r\n# SR_LIGHTING_MODE=0\r\nSR_LIGHTING_SCALE:75\r\nB=2\r\nSR_LIGHTING_MODE=2\r\nSR_RESTIR_PRESET=0\r\n"),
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
                SoftracedConfig w9Wrapper = new SoftracedConfig();
                w9Wrapper.engine = w9C;
                w9Wrapper.save(w9Dir.resolve("softraced.json"));
                SrConfig w9Back = SoftracedConfig.load(w9Dir.resolve("softraced.json")).config().engine;
                check(w9Back.enchantedItemLightStrength == w9V && w9Back.qualityPreset.equals(w9C.qualityPreset),
                        "enchantedItemLightStrength " + w9V + " survives a save/load round trip without changing the quality preset");
            }
            SrConfig w9Src = new SrConfig();
            w9Src.enchantedItemLightStrength = 0.5f;
            SrConfig w9Dst = new SrConfig();
            w9Dst.copySettingsFrom(w9Src);
            check(w9Dst.enchantedItemLightStrength == 0.5f, "settings-screen copy preserves enchantedItemLightStrength");
            boolean w9Listed = false;
            for (SoftracedSettingsModel.Option o : new SoftracedSettingsModel(new SoftracedConfig(), false, null).options()) if (o.id.equals("enchanted_item_light")) w9Listed = true;
            check(w9Listed, "settings screen exposes the enchanted-item light strength control");
        }
        if (fails > 0) { System.out.println(fails + " failure(s)"); System.exit(1); }
        System.out.println("SoftracedConfigSelfTest: all checks passed");
    }
}
