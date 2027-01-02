package dev.softraced.config;

import dev.softraced.core.SrConfig;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Plain-main tests for the expanded Softraced configuration and settings-menu model. */
public final class SoftracedConfigSelfTest {
    static int fails;

    static void check(boolean ok, String what) {
        if (ok) System.out.println("ok   " + what);
        else { fails++; System.out.println("FAIL " + what); }
    }

    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("softraced-config-test");
        Path file = dir.resolve("softraced.json");

        SrConfig legacy = new SrConfig();
        legacy.traceRadius = 48;
        legacy.maxLights = 64;
        SoftracedConfig expanded = new SoftracedConfig();
        expanded.enabled = false;
        expanded.workerThreads = 3;
        expanded.dirtySectionRebuildLimit = 7;
        expanded.mobileSafeMode = true;
        expanded.ssboUploadBudgetKiB = 512;
        SoftracedConfig.save(file, legacy, expanded);
        String saved = Files.readString(file);
        check(saved.contains("\n"), "saved JSON is pretty-printed");
        check(!Files.exists(dir.resolve("softraced.json.tmp")), "atomic write leaves no temp file");
        SrConfig loadedLegacy = SoftracedConfig.loadLegacy(file);
        SoftracedConfig loaded = SoftracedConfig.load(file);
        check(loadedLegacy.traceRadius == 48 && loadedLegacy.maxLights == 64, "legacy SrConfig keys survive merged save");
        check(!loaded.enabled && loaded.workerThreads == 3 && loaded.dirtySectionRebuildLimit == 7 && loaded.mobileSafeMode && loaded.ssboUploadBudgetKiB == 512,
                "expanded keys round-trip through save/load");
        check(saved.contains("\"schemaVersion\": 4"), "schema version written");

        SoftracedConfig bad = SoftracedConfig.parse("{ this is not json");
        check(bad.enabled && bad.workerThreads == 0 && bad.dirtySectionRebuildLimit == 16, "corrupt JSON falls back to defaults");
        SoftracedConfig arr = SoftracedConfig.parse("[1,2]");
        check(arr.enabled, "non-object JSON falls back to defaults");
        Files.writeString(file, "{broken");
        check(SoftracedConfig.load(file).telemetrySamplingInterval == 120, "corrupt file on disk falls back to defaults");

        SoftracedConfig c = SoftracedConfig.parse("{\"workerThreads\": 99, \"dirtySectionRebuildLimit\": 0, \"pendingSnapshotLimit\": -5, \"telemetrySamplingInterval\": 1, \"ssboUploadBudgetKiB\": 3, \"enabled\": \"nope\"}");
        check(c.workerThreads == 8, "workerThreads clamped to 8");
        check(c.dirtySectionRebuildLimit == 1 && c.pendingSnapshotLimit == 1, "rebuild and queue limits clamped to >= 1");
        check(c.telemetrySamplingInterval == 10, "telemetry interval clamped to >= 10");
        check(c.ssboUploadBudgetKiB == 64, "small non-zero upload budget clamped to 64 KiB");
        check(c.enabled, "mistyped boolean keeps default");

        SoftracedConfig m = new SoftracedConfig();
        m.workerThreads = 6;
        check(m.effectiveWorkerThreads(4) == 6, "explicit worker cap applied");
        m.mobileSafeMode = true;
        check(m.effectiveWorkerThreads(4) == 1, "mobile safe mode caps workers at 1");
        check(m.effectiveScanColumns(4) == 2 && m.effectivePendingSnapshotLimit() == 8, "mobile safe mode halves scan budget and caps queue");
        m.workerThreads = 0;
        check(new SoftracedConfig().effectiveWorkerThreads(3) == 3, "workerThreads 0 uses automatic count");
        SoftracedConfig strict = new SoftracedConfig();
        check(strict.acceptsLegacyShaderpack(), "legacy packs accepted by default");
        strict.autoDetectShaderpack = false;
        check(!strict.acceptsLegacyShaderpack(), "autoDetectShaderpack off rejects legacy packs");
        strict.autoDetectShaderpack = true;
        strict.irisBridgeStrictMode = true;
        check(!strict.acceptsLegacyShaderpack(), "strict mode rejects legacy packs");

        ConfigMenuModel model = new ConfigMenuModel(new SrConfig(), new SoftracedConfig(), java.util.Set.of());
        check(ConfigMenuModel.options().size() >= 28, "menu exposes expanded option set");
        check(ConfigMenuModel.filter(ConfigMenuModel.Category.GENERAL, "", null).stream().allMatch(o -> o.category == ConfigMenuModel.Category.GENERAL), "category tab filters rows");
        check(ConfigMenuModel.filter(null, "", null).size() == ConfigMenuModel.options().size(), "All tab shows every option");
        List<ConfigMenuModel.Option> search = ConfigMenuModel.filter(ConfigMenuModel.Category.GENERAL, "worker", null);
        check(search.size() == 1 && search.get(0).id.equals("workerThreads"), "search finds options across categories");
        check(ConfigMenuModel.filter(null, "SSBO", o -> o.id).size() >= 3, "search is case-insensitive");
        check(ConfigMenuModel.filter(null, "zzzz", null).isEmpty(), "search with no match returns empty");
        ConfigMenuModel.Option workers = ConfigMenuModel.options().stream().filter(o -> o.id.equals("workerThreads")).findFirst().orElseThrow();
        check(model.isDefault(workers), "fresh model is at defaults");
        model.activate(workers, 1);
        check(model.get(workers) == 1 && !model.isDefault(workers), "integer step increments");
        model.activate(workers, -1);
        check(model.get(workers) == 0, "integer step decrements");
        model.set(workers, 100);
        check(model.get(workers) == 8, "menu clamps integer input");
        model.reset(workers);
        check(model.isDefault(workers), "per-option reset restores default");
        ConfigMenuModel.Option enabled = ConfigMenuModel.options().stream().filter(o -> o.id.equals("enabled")).findFirst().orElseThrow();
        model.activate(enabled, 1);
        check(model.get(enabled) == 0 && model.anyModified(), "toggle flips value");
        model.resetAll();
        check(!model.anyModified(), "reset all restores defaults");

        ConfigMenuModel locked = new ConfigMenuModel(new SrConfig(), new SoftracedConfig(), java.util.Set.of(1));
        ConfigMenuModel.Option trace = ConfigMenuModel.options().stream().filter(o -> o.id.equals("traceRadius")).findFirst().orElseThrow();
        locked.activate(trace, 1);
        check(locked.isPackControlled(trace) && locked.isDefault(trace), "shader-pack-controlled rows are not edited");


        // ---- Wave 8B: quality presets, CUSTOM dirty tracking, JSON compatibility, memory budget
        SoftracedConfig qp = new SoftracedConfig();
        check(qp.preset() == SoftracedConfig.QualityPreset.MEDIUM && qp.lightingScale == 75 && qp.restirPreset == 1 && qp.workerThreads == 0 && qp.memoryBudgetMb == 64,
                "fresh config defaults to the MEDIUM preset");
        qp.applyQualityPreset(SoftracedConfig.QualityPreset.LOW);
        check(qp.lightingScale == 50 && qp.restirPreset == 0 && qp.workerThreads == 1 && qp.memoryBudgetMb == 32 && qp.preset() == SoftracedConfig.QualityPreset.LOW,
                "LOW preset applies 0.50x scale, BASIC ReSTIR, 1 worker, 32 MB");
        qp.applyQualityPreset(SoftracedConfig.QualityPreset.HIGH);
        check(qp.lightingScale == 100 && qp.restirPreset == 2 && qp.workerThreads == 4 && qp.memoryBudgetMb == 128 && qp.preset() == SoftracedConfig.QualityPreset.HIGH,
                "HIGH preset applies 1.00x scale, Photonics ReSTIR, 4 workers, 128 MB");
        qp.applyQualityPreset(SoftracedConfig.QualityPreset.MEDIUM);
        check(qp.lightingScale == 75 && qp.restirPreset == 1 && qp.workerThreads == 0 && qp.memoryBudgetMb == 64, "MEDIUM preset applies balanced values");
        qp.memoryBudgetMb = 48;
        qp.noteCoupledEdit();
        check(qp.preset() == SoftracedConfig.QualityPreset.CUSTOM && qp.memoryBudgetMb == 48 && qp.lightingScale == 75, "manual coupled edit switches to CUSTOM without clobbering values");
        qp.applyQualityPreset(SoftracedConfig.QualityPreset.CUSTOM);
        check(qp.memoryBudgetMb == 48, "selecting CUSTOM keeps current values");

        ConfigMenuModel pm = new ConfigMenuModel(new SrConfig(), new SoftracedConfig(), java.util.Set.of());
        ConfigMenuModel.Option presetRow = ConfigMenuModel.options().stream().filter(o -> o.id.equals("qualityPreset")).findFirst().orElseThrow();
        ConfigMenuModel.Option memRow = ConfigMenuModel.options().stream().filter(o -> o.id.equals("memoryBudgetMb")).findFirst().orElseThrow();
        ConfigMenuModel.Option scaleRow = ConfigMenuModel.options().stream().filter(o -> o.id.equals("lightingScale")).findFirst().orElseThrow();
        check(pm.get(presetRow) == SoftracedConfig.QualityPreset.MEDIUM.ordinal() && pm.qualityPresetLabel().equals("Medium"), "menu shows MEDIUM by default");
        pm.activate(presetRow, 1);
        check(pm.expanded.preset() == SoftracedConfig.QualityPreset.HIGH && pm.expanded.memoryBudgetMb == 128 && pm.expanded.lightingScale == 100, "menu cycle MEDIUM -> HIGH applies HIGH");
        pm.activate(presetRow, 1);
        check(pm.expanded.preset() == SoftracedConfig.QualityPreset.CUSTOM && pm.expanded.memoryBudgetMb == 128, "menu cycle HIGH -> CUSTOM keeps values");
        pm.activate(presetRow, 1);
        check(pm.expanded.preset() == SoftracedConfig.QualityPreset.LOW && pm.expanded.workerThreads == 1, "menu cycle CUSTOM -> LOW applies LOW");
        pm.activate(memRow, 1);
        check(pm.expanded.memoryBudgetMb == 48 && pm.expanded.preset() == SoftracedConfig.QualityPreset.CUSTOM, "editing memory budget in menu switches to CUSTOM");
        pm.activate(presetRow, -1);
        check(pm.expanded.preset() == SoftracedConfig.QualityPreset.HIGH, "menu cycle backwards CUSTOM -> HIGH");
        pm.activate(scaleRow, 1);
        check(pm.expanded.preset() == SoftracedConfig.QualityPreset.CUSTOM, "editing lighting scale in menu switches to CUSTOM");
        pm.resetAll();
        check(pm.expanded.preset() == SoftracedConfig.QualityPreset.MEDIUM && !pm.anyModified(), "reset all restores MEDIUM defaults");

        SoftracedConfig legacyFile = SoftracedConfig.parse("{\"workerThreads\": 0, \"traceRadius\": 64}");
        check(legacyFile.preset() == SoftracedConfig.QualityPreset.MEDIUM && legacyFile.memoryBudgetMb == 64, "config without qualityPreset and default values is MEDIUM");
        SoftracedConfig legacyEdited = SoftracedConfig.parse("{\"workerThreads\": 3}");
        check(legacyEdited.preset() == SoftracedConfig.QualityPreset.CUSTOM && legacyEdited.workerThreads == 3, "config without qualityPreset and edited workers is CUSTOM");
        SoftracedConfig stale = SoftracedConfig.parse("{\"qualityPreset\": \"LOW\", \"lightingScale\": 50, \"restirPreset\": 0, \"workerThreads\": 2, \"memoryBudgetMb\": 32}");
        check(stale.preset() == SoftracedConfig.QualityPreset.CUSTOM && stale.workerThreads == 2, "stored preset with hand-edited coupled value loads as CUSTOM");
        SoftracedConfig badPreset = SoftracedConfig.parse("{\"qualityPreset\": \"ULTRA\"}");
        check(badPreset.preset() == SoftracedConfig.QualityPreset.CUSTOM, "unknown preset name falls back to CUSTOM");
        SoftracedConfig rt = new SoftracedConfig();
        rt.applyQualityPreset(SoftracedConfig.QualityPreset.LOW);
        String rtJson = SoftracedConfig.mergeJson(null, new SrConfig(), rt);
        SoftracedConfig rtBack = SoftracedConfig.parse(rtJson);
        check(rtBack.preset() == SoftracedConfig.QualityPreset.LOW && rtBack.lightingScale == 50 && rtBack.restirPreset == 0 && rtBack.workerThreads == 1 && rtBack.memoryBudgetMb == 32,
                "LOW preset round-trips through softraced.json");
        check(SoftracedConfig.parse("{\"memoryBudgetMb\": 4}").memoryBudgetMb == 16, "memoryBudgetMb clamps to minimum 16");
        SoftracedConfig clampMb = SoftracedConfig.parse("{\"memoryBudgetMb\": 9999}");
        check(clampMb.memoryBudgetMb == 256 && clampMb.memoryBudgetBytes() == 256L * 1024L * 1024L, "memoryBudgetMb clamps to maximum 256");
        SoftracedConfig lowMb = new SoftracedConfig();
        lowMb.applyQualityPreset(SoftracedConfig.QualityPreset.LOW);
        check(lowMb.memoryBudgetSectionCap() == 16 && new SoftracedConfig().memoryBudgetSectionCap() == 32, "memory budget derives queued-section caps (LOW 16, MEDIUM 32)");
        check(lowMb.effectiveUploadBudgetBytes() == 32L * 1024L * 1024L, "staging upload budget is capped by memoryBudgetMb");
        lowMb.ssboUploadBudgetKiB = 1024;
        check(lowMb.effectiveUploadBudgetBytes() == 1024L * 1024L, "tighter ssboUploadBudgetKiB still wins");
        check(SoftracedConfig.parse("{\"lightingScale\": 90}").lightingScale == 100 && SoftracedConfig.parse("{\"lightingScale\": 60}").lightingScale == 50, "lightingScale snaps to 50/75/100");

        check(dev.softraced.core.SrStagingHandoff.fittingPrefix(new long[]{6_000_000L, 6_000_000L, 6_000_000L, 20_000_000L}, 16L * 1024L * 1024L) == 2,
                "staging prefix keeps only payloads within the memory budget");
        check(dev.softraced.core.SrStagingHandoff.fittingPrefix(new long[]{40_000_000L, 1_000L}, 16L * 1024L * 1024L) == 1,
                "staging always keeps one oversized payload for forward progress");
        check(dev.softraced.core.SrStagingHandoff.budgetReached(32L * 1024L * 1024L, 32L * 1024L * 1024L), "staging budget reached detection");

        dev.softraced.core.SrEngine budgetEngine = new dev.softraced.core.SrEngine();
        check(!budgetEngine.pendingQueueAtCapacity(new SoftracedConfig()), "empty pending queue is never at capacity");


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
            SoftracedConfig w9Fresh = new SoftracedConfig();
            check(w9Fresh.enchantedItemLightStrength == 1.0f, "enchantedItemLightStrength defaults to 1.0");
            check(SoftracedConfig.parse("{}").enchantedItemLightStrength == 1.0f
                    && SoftracedConfig.parse("{\"memoryBudgetMb\":64}").enchantedItemLightStrength == 1.0f,
                    "configs written before Wave 9 (missing enchantedItemLightStrength) keep the default 1.0");
            check(SoftracedConfig.parse("{\"enchantedItemLightStrength\":-0.5}").enchantedItemLightStrength == 0.0f, "enchantedItemLightStrength below 0 clamps to 0");
            check(SoftracedConfig.parse("{\"enchantedItemLightStrength\":7}").enchantedItemLightStrength == 2.0f, "enchantedItemLightStrength above 2 clamps to 2");
            check(SoftracedConfig.parse("{\"enchantedItemLightStrength\":\"oops\"}").enchantedItemLightStrength == 1.0f, "mistyped enchantedItemLightStrength falls back to 1.0");
            check(SoftracedConfig.parse("{\"enchantedItemLightStrength\":0.25}").enchantedItemLightStrength == 0.25f, "in-range enchantedItemLightStrength loads unchanged");
            Path w9Dir = Files.createTempDirectory("softraced-wave9");
            Path w9File = w9Dir.resolve("softraced.json");
            for (float w9V : new float[]{0.0f, 1.0f, 2.0f, 1.5f}) {
                SoftracedConfig w9C = new SoftracedConfig();
                w9C.enchantedItemLightStrength = w9V;
                String w9PresetBefore = w9C.qualityPreset;
                SoftracedConfig.save(w9File, new SrConfig(), w9C);
                SoftracedConfig w9Back = SoftracedConfig.load(w9File);
                check(w9Back.enchantedItemLightStrength == w9V && w9Back.qualityPreset.equals(w9PresetBefore),
                        "enchantedItemLightStrength " + w9V + " survives a save/load round trip without changing the quality preset");
            }
            SoftracedConfig w9Cp = new SoftracedConfig();
            w9Cp.enchantedItemLightStrength = 0.5f;
            check(w9Cp.copy().enchantedItemLightStrength == 0.5f, "copy() preserves enchantedItemLightStrength");
            ConfigMenuModel w9Model = new ConfigMenuModel(new SrConfig(), new SoftracedConfig(), null);
            ConfigMenuModel.Option w9Strength = null;
            for (ConfigMenuModel.Option o : ConfigMenuModel.options()) if (o.id.equals("enchantedItemLightStrength")) w9Strength = o;
            check(w9Strength != null && w9Model.get(w9Strength) == 10, "settings screen exposes the enchanted-item light strength control at 1.0");
            if (w9Strength != null) {
                w9Model.activate(w9Strength, 1);
                check(w9Model.get(w9Strength) == 11 && Math.abs(w9Model.expanded.enchantedItemLightStrength - 1.1f) < 1e-5f, "strength control steps by 0.1");
                w9Model.reset(w9Strength);
                check(w9Model.get(w9Strength) == 10, "strength control resets to 1.0");
            }
        }
        if (fails > 0) { System.out.println(fails + " config test(s) failed"); System.exit(1); }
        System.out.println("SoftracedConfigSelfTest passed");
    }
}
