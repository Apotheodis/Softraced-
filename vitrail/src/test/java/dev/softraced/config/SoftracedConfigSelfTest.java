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
        check(saved.contains("\"schemaVersion\": 3"), "schema version written");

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

        if (fails > 0) { System.out.println(fails + " config test(s) failed"); System.exit(1); }
        System.out.println("SoftracedConfigSelfTest passed");
    }
}
