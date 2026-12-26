package dev.softraced.config;

import dev.softraced.core.SrConfig;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Minecraft-independent model of the Jade-style settings screen: categorized option rows editing copies of
 * {@link SrConfig} and {@link SoftracedConfig}, with live search across every category.
 */
public final class ConfigMenuModel {
    public enum Category {
        GENERAL("general"), WORLD_SYNC("world_sync"), PERFORMANCE("performance"), COMPATIBILITY("compatibility");
        public final String id;
        Category(String id) { this.id = id; }
    }

    public enum Kind { TOGGLE, CYCLE, INT }

    /** One editable option row. */
    public static final class Option {
        public final String id;
        public final Category category;
        public final Kind kind;
        public final int step, min, max;
        public final int legacyEntry; // SettingsModel entry id when the shader pack can control it, else -1
        private final java.util.function.ToIntFunction<ConfigMenuModel> getter;
        private final java.util.function.ObjIntConsumer<ConfigMenuModel> setter;
        private final int defaultValue;
        private final String[] cycleKeys;

        Option(String id, Category category, Kind kind, int step, int min, int max, int legacyEntry, int defaultValue, String[] cycleKeys,
               java.util.function.ToIntFunction<ConfigMenuModel> getter, java.util.function.ObjIntConsumer<ConfigMenuModel> setter) {
            this.id = id; this.category = category; this.kind = kind; this.step = step; this.min = min; this.max = max;
            this.legacyEntry = legacyEntry; this.defaultValue = defaultValue; this.cycleKeys = cycleKeys;
            this.getter = getter; this.setter = setter;
        }
        public String[] cycleKeys() { return cycleKeys; }
        public int defaultValue() { return defaultValue; }
    }

    private static final List<Option> OPTIONS = new ArrayList<>();

    private static void toggle(String id, Category c, int legacy, boolean def,
                               java.util.function.Predicate<ConfigMenuModel> get, java.util.function.ObjIntConsumer<ConfigMenuModel> set) {
        OPTIONS.add(new Option(id, c, Kind.TOGGLE, 1, 0, 1, legacy, def ? 1 : 0, null, m -> get.test(m) ? 1 : 0, set));
    }

    private static void integer(String id, Category c, int legacy, int step, int min, int max, int def,
                                java.util.function.ToIntFunction<ConfigMenuModel> get, java.util.function.ObjIntConsumer<ConfigMenuModel> set) {
        OPTIONS.add(new Option(id, c, Kind.INT, step, min, max, legacy, def, null, get, set));
    }

    private static void cycle(String id, Category c, int legacy, String[] keys, int def,
                              java.util.function.ToIntFunction<ConfigMenuModel> get, java.util.function.ObjIntConsumer<ConfigMenuModel> set) {
        OPTIONS.add(new Option(id, c, Kind.CYCLE, 1, 0, keys.length - 1, legacy, def, keys, get, set));
    }

    static {
        SrConfig d = new SrConfig();
        SoftracedConfig x = new SoftracedConfig();
        // General
        toggle("enabled", Category.GENERAL, -1, x.enabled, m -> m.expanded.enabled, (m, v) -> m.expanded.enabled = v != 0);
        toggle("autoDetectShaderpack", Category.GENERAL, -1, x.autoDetectShaderpack, m -> m.expanded.autoDetectShaderpack, (m, v) -> m.expanded.autoDetectShaderpack = v != 0);
        toggle("showStartupBanner", Category.GENERAL, -1, x.showStartupBanner, m -> m.expanded.showStartupBanner, (m, v) -> m.expanded.showStartupBanner = v != 0);
        toggle("mobileSafeMode", Category.GENERAL, -1, x.mobileSafeMode, m -> m.expanded.mobileSafeMode, (m, v) -> m.expanded.mobileSafeMode = v != 0);
        cycle("perfMode", Category.GENERAL, 0, new String[]{"perf.full", "perf.balanced", "perf.low_latency"}, d.perfMode, m -> m.legacy.perfMode, (m, v) -> m.legacy.perfMode = v);
        toggle("wideWindow", Category.GENERAL, 5, d.wideWindow, m -> m.legacy.wideWindow, (m, v) -> m.legacy.wideWindow = v != 0);
        integer("settingsKey", Category.GENERAL, -1, 1, 0, 348, d.settingsKey, m -> m.legacy.settingsKey, (m, v) -> m.legacy.settingsKey = v);

        // Voxel & World Sync
        integer("scanColumnsPerTick", Category.WORLD_SYNC, 4, 1, 1, 256, d.scanColumnsPerTick, m -> m.legacy.scanColumnsPerTick, (m, v) -> m.legacy.scanColumnsPerTick = v);
        integer("dirtySectionRebuildLimit", Category.WORLD_SYNC, -1, 1, 1, 64, x.dirtySectionRebuildLimit, m -> m.expanded.dirtySectionRebuildLimit, (m, v) -> m.expanded.dirtySectionRebuildLimit = v);
        integer("pendingSnapshotLimit", Category.WORLD_SYNC, -1, 1, 1, 64, x.pendingSnapshotLimit, m -> m.expanded.pendingSnapshotLimit, (m, v) -> m.expanded.pendingSnapshotLimit = v);
        integer("traceRadius", Category.WORLD_SYNC, 1, 8, 16, 256, d.traceRadius, m -> m.legacy.traceRadius, (m, v) -> m.legacy.traceRadius = v);
        integer("maxLightsPerChunk", Category.WORLD_SYNC, 2, 1, 1, 100, d.maxLightsPerChunk, m -> m.legacy.maxLightsPerChunk, (m, v) -> m.legacy.maxLightsPerChunk = v);
        integer("maxLights", Category.WORLD_SYNC, 8, 8, 1, 508, d.maxLights, m -> m.legacy.maxLights, (m, v) -> m.legacy.maxLights = v);
        integer("lightReselectIntervalTicks", Category.WORLD_SYNC, -1, 1, 0, 200, x.lightReselectIntervalTicks, m -> m.expanded.lightReselectIntervalTicks, (m, v) -> m.expanded.lightReselectIntervalTicks = v);
        toggle("handheldLights", Category.WORLD_SYNC, 3, d.handheldLights, m -> m.legacy.handheldLights, (m, v) -> m.legacy.handheldLights = v != 0);
        // Wave 9: enchanted-item glint light strength, 0.0..2.0 in steps of 0.1 (stored as tenths for the - value + control).
        integer("enchantedItemLightStrength", Category.WORLD_SYNC, -1, 1, 0, 20, 10,
                m -> Math.round(SoftracedConfig.clampEnchantedItemLightStrength(m.expanded.enchantedItemLightStrength) * 10f),
                (m, v) -> m.expanded.enchantedItemLightStrength = SoftracedConfig.clampEnchantedItemLightStrength(v / 10f));
        toggle("emissiveBlockSync", Category.WORLD_SYNC, -1, x.emissiveBlockSync, m -> m.expanded.emissiveBlockSync, (m, v) -> m.expanded.emissiveBlockSync = v != 0);
        toggle("translucentBlockSync", Category.WORLD_SYNC, -1, x.translucentBlockSync, m -> m.expanded.translucentBlockSync, (m, v) -> m.expanded.translucentBlockSync = v != 0);
        toggle("tintFoliage", Category.WORLD_SYNC, 6, d.tintFoliage, m -> m.legacy.tintFoliage, (m, v) -> m.legacy.tintFoliage = v != 0);
        toggle("textureColors", Category.WORLD_SYNC, 7, d.textureColors, m -> m.legacy.textureColors, (m, v) -> m.legacy.textureColors = v != 0);

        // GPU & Performance
        cycle("qualityPreset", Category.PERFORMANCE, -1, new String[]{"quality.low", "quality.medium", "quality.high", "quality.custom"},
                SoftracedConfig.QualityPreset.MEDIUM.ordinal(), m -> m.expanded.preset().ordinal(),
                (m, v) -> m.expanded.applyQualityPreset(SoftracedConfig.QualityPreset.values()[Math.max(0, Math.min(3, v))]));
        cycle("lightingScale", Category.PERFORMANCE, -1, new String[]{"scale.50", "scale.75", "scale.100"}, 1,
                m -> m.expanded.lightingScale == 50 ? 0 : m.expanded.lightingScale == 100 ? 2 : 1,
                (m, v) -> { m.expanded.lightingScale = v == 0 ? 50 : v == 2 ? 100 : 75; m.expanded.noteCoupledEdit(); });
        cycle("restirPreset", Category.PERFORMANCE, -1, new String[]{"restir.basic", "restir.balanced", "restir.photonics"}, 1,
                m -> m.expanded.restirPreset, (m, v) -> { m.expanded.restirPreset = v; m.expanded.noteCoupledEdit(); });
        integer("memoryBudgetMb", Category.PERFORMANCE, -1, 16, 16, 256, x.memoryBudgetMb, m -> m.expanded.memoryBudgetMb,
                (m, v) -> { m.expanded.memoryBudgetMb = v; m.expanded.noteCoupledEdit(); });
        integer("workerThreads", Category.PERFORMANCE, -1, 1, 0, 8, x.workerThreads, m -> m.expanded.workerThreads, (m, v) -> { m.expanded.workerThreads = v; m.expanded.noteCoupledEdit(); });
        integer("uploadIntervalTicks", Category.PERFORMANCE, -1, 1, 0, 200, x.uploadIntervalTicks, m -> m.expanded.uploadIntervalTicks, (m, v) -> m.expanded.uploadIntervalTicks = v);
        integer("ssboUploadBudgetKiB", Category.PERFORMANCE, -1, 256, 0, 65536, x.ssboUploadBudgetKiB, m -> m.expanded.ssboUploadBudgetKiB, (m, v) -> m.expanded.ssboUploadBudgetKiB = v);
        toggle("deferSsboOutsideRenderPass", Category.PERFORMANCE, -1, x.deferSsboOutsideRenderPass, m -> m.expanded.deferSsboOutsideRenderPass, (m, v) -> m.expanded.deferSsboOutsideRenderPass = v != 0);
        integer("telemetrySamplingInterval", Category.PERFORMANCE, -1, 10, 10, 600, x.telemetrySamplingInterval, m -> m.expanded.telemetrySamplingInterval, (m, v) -> m.expanded.telemetrySamplingInterval = v);

        // Compatibility & Diagnostics
        toggle("irisBridgeStrictMode", Category.COMPATIBILITY, -1, x.irisBridgeStrictMode, m -> m.expanded.irisBridgeStrictMode, (m, v) -> m.expanded.irisBridgeStrictMode = v != 0);
        toggle("logSsboUploads", Category.COMPATIBILITY, -1, x.logSsboUploads, m -> m.expanded.logSsboUploads, (m, v) -> m.expanded.logSsboUploads = v != 0);
        toggle("debugTelemetry", Category.COMPATIBILITY, -1, x.debugTelemetry, m -> m.expanded.debugTelemetry, (m, v) -> m.expanded.debugTelemetry = v != 0);
        toggle("allowSourceProviderInjection", Category.COMPATIBILITY, -1, x.allowSourceProviderInjection, m -> m.expanded.allowSourceProviderInjection, (m, v) -> m.expanded.allowSourceProviderInjection = v != 0);
    }

    public static List<Option> options() { return List.copyOf(OPTIONS); }

    public final SrConfig legacy;
    public final SoftracedConfig expanded;
    private final java.util.Set<Integer> packControlled;

    public ConfigMenuModel(SrConfig currentLegacy, SoftracedConfig currentExpanded, java.util.Set<Integer> packControlled) {
        this.legacy = currentLegacy.copy();
        this.expanded = currentExpanded.copy();
        this.packControlled = packControlled == null ? java.util.Set.of() : packControlled;
    }

    public boolean isPackControlled(Option o) { return o.legacyEntry >= 0 && packControlled.contains(o.legacyEntry); }

    public int get(Option o) { return o.getter.applyAsInt(this); }

    public void set(Option o, int value) {
        if (isPackControlled(o)) return;
        o.setter.accept(this, Math.max(o.min, Math.min(o.max, value)));
        legacy.clamp();
        expanded.clamp();
    }

    /** Toggle / cycle to the next value; integer rows step by {@code direction} * step (wrapping at the ends). */
    public void activate(Option o, int direction) {
        int v = get(o);
        switch (o.kind) {
            case TOGGLE -> set(o, v == 0 ? 1 : 0);
            case CYCLE -> set(o, Math.floorMod(v + (direction < 0 ? -1 : 1), o.max + 1));
            case INT -> {
                int n = v + (direction < 0 ? -o.step : o.step);
                if (n > o.max) n = o.min;
                if (n < o.min) n = o.max;
                // Budget steps of 256 from 0 should land on 256, and stepping below the 64 minimum returns to 0 (unlimited).
                if (o.id.equals("ssboUploadBudgetKiB")) {
                    if (direction >= 0) n = v == 0 ? 256 : (v + o.step > o.max ? 0 : v + o.step);
                    else n = v == 0 ? o.max : (v - o.step < 256 ? 0 : v - o.step);
                }
                set(o, n);
            }
        }
    }

    public boolean isDefault(Option o) { return get(o) == o.defaultValue; }

    public void reset(Option o) {
        if (isPackControlled(o)) return;
        set(o, o.defaultValue);
        if (COUPLED.contains(o.id)) noteCoupledEdit();
    }

    private void noteCoupledEdit() { expanded.noteCoupledEdit(); }

    private static final java.util.Set<String> COUPLED = java.util.Set.of("lightingScale", "restirPreset", "workerThreads", "memoryBudgetMb");

    /** Display label for the quality preset row (literal, independent of language files). */
    public String qualityPresetLabel() {
        return switch (expanded.preset()) {
            case LOW -> "Low";
            case MEDIUM -> "Medium";
            case HIGH -> "High";
            case CUSTOM -> "Custom";
        };
    }

    public void resetAll() {
        for (Option o : OPTIONS) reset(o);
        // Defaults are exactly the MEDIUM preset.
        expanded.qualityPreset = SoftracedConfig.QualityPreset.MEDIUM.name();
    }

    public boolean anyModified() { for (Option o : OPTIONS) if (!isDefault(o)) return true; return false; }

    /**
     * Visible rows. {@code category} null means "All". A non-blank query searches every category and matches the
     * option id, its category id, and any provided localized names (case-insensitive, all whitespace-separated terms).
     */
    public static List<Option> filter(Category category, String query, java.util.function.Function<Option, String> localizedText) {
        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        String[] terms = q.isEmpty() ? new String[0] : q.split("\\s+");
        List<Option> out = new ArrayList<>();
        for (Option o : OPTIONS) {
            if (terms.length == 0 && category != null && o.category != category) continue;
            if (terms.length > 0) {
                String hay = (o.id + " " + o.category.id + " " + (localizedText == null ? "" : localizedText.apply(o)))
                        .toLowerCase(Locale.ROOT).replace('_', ' ');
                String hayRaw = (o.id + " " + o.category.id).toLowerCase(Locale.ROOT);
                boolean all = true;
                for (String t : terms) {
                    String tn = t.replace('_', ' ');
                    if (!hay.contains(tn) && !hayRaw.contains(t)) { all = false; break; }
                }
                if (!all) continue;
            }
            out.add(o);
        }
        return out;
    }
}
