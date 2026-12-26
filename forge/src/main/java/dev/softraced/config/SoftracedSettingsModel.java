package dev.softraced.config;

import dev.softraced.core.SrConfig;
import dev.softraced.core.SrTaskPool;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Minecraft-independent model of the Softraced settings screen: categorized options bound to real {@link SoftracedConfig}
 * fields, with cycle/toggle stepping, per-option reset, defaults, search and category filtering.
 * Every option maps to a field the Forge runtime actually reads (no placeholder toggles).
 */
public final class SoftracedSettingsModel {
    public enum Category {
        GENERAL("general"), WORLD_SYNC("world_sync"), PERFORMANCE("performance"), COMPATIBILITY("compatibility");
        public final String id;
        Category(String id) { this.id = id; }
    }

    public enum Kind { TOGGLE, CYCLE, STEP }

    /** One editable option. */
    public static final class Option {
        public final String id;
        public final Category category;
        public final Kind kind;
        /** SettingsModel entry id when the shader pack can control this option from its own menu, otherwise -1. */
        public final int packEntry;
        final java.util.function.Function<SoftracedConfig, String> value;
        final java.util.function.Consumer<SoftracedConfig> step;
        final java.util.function.BiPredicate<SoftracedConfig, SoftracedConfig> isDefault;
        final java.util.function.Consumer<SoftracedConfig> reset;
        final java.util.function.Function<SoftracedConfig, String> defaultText;

        Option(String id, Category category, Kind kind, int packEntry,
               java.util.function.Function<SoftracedConfig, String> value,
               java.util.function.Consumer<SoftracedConfig> step,
               java.util.function.Predicate<SoftracedConfig> isDefault,
               java.util.function.Consumer<SoftracedConfig> reset,
               java.util.function.Supplier<String> defaultText) {
            this.id = id; this.category = category; this.kind = kind; this.packEntry = packEntry;
            this.value = value; this.step = step;
            this.isDefault = (c, d) -> isDefault.test(c);
            this.reset = reset;
            this.defaultText = c -> defaultText.get();
        }

        public String nameKey() { return "softraced.config.option." + id; }
        public String descriptionKey() { return "softraced.config.option." + id + ".desc"; }
    }

    private static final int[] LIGHT_STEPS = {5, 10, 20, 40, 60, 100};
    private static final int[] GLOBAL_LIGHT_STEPS = {32, 64, 128, 256, 384, 508};
    private static final int[] TRACE_STEPS = {16, 32, 48, 64, 96, 128, 192, 256};
    private static final int[] SCAN_STEPS = {1, 2, 4, 6, 12, 24, 48, 96};
    private static final int[] EXPORT_STEPS = {8, 16, 32, 48, 64, 96, 128};
    private static final int[] WORKER_STEPS = {0, 1, 2, 3, 4, 6, 8};
    private static final int[] MEMORY_STEPS = {16, 32, 48, 64, 96, 128, 192, 256};
    private static final int[] UPLOAD_STEPS = {0, 5, 8, 12, 20, 40, 60};
    private static final int[] RESELECT_STEPS = {0, 4, 6, 10, 20, 40};
    /** GLFW key codes offered for the settings key: disabled, K, J, O, P, F8, F9, F10, Right Shift. */
    public static final int[] KEY_STEPS = {0, 75, 74, 79, 80, 297, 298, 299, 344};
    private static final String[] KEY_NAMES = {"Disabled", "K", "J", "O", "P", "F8", "F9", "F10", "Right Shift"};

    public final SoftracedConfig edited;
    private final SoftracedConfig defaults = new SoftracedConfig();
    private final boolean runningWide;
    private java.util.Set<Integer> packControlled;
    private final List<Option> options = new ArrayList<>();

    public SoftracedSettingsModel(SoftracedConfig current, boolean runningWide, java.util.Set<Integer> packControlled) {
        this.edited = current.copy();
        this.runningWide = runningWide;
        this.packControlled = packControlled == null ? java.util.Set.of() : packControlled;
        build();
    }

    public void setPackControlled(java.util.Set<Integer> entries) { this.packControlled = entries == null ? java.util.Set.of() : entries; }
    public boolean isPackControlled(Option o) { return o.packEntry >= 0 && packControlled.contains(o.packEntry); }
    public List<Option> options() { return options; }

    private static int next(int[] steps, int v) {
        for (int s : steps) if (s > v) return s;
        return steps[0];
    }

    private int traceCap(SrConfig c) { return c.wideWindow ? 256 : 128; }

    public static String presetLabel(SoftracedConfig.QualityPreset p) {
        return switch (p) { case LOW -> "Low"; case MEDIUM -> "Medium"; case HIGH -> "High"; case CUSTOM -> "Custom"; };
    }

    public static String restirLabel(int v) {
        return v <= 0 ? "BASIC / Lightweight" : v == 1 ? "Balanced ReSTIR" : "Photonics Parity";
    }

    public static String keyName(int key) {
        for (int i = 0; i < KEY_STEPS.length; i++) if (KEY_STEPS[i] == key) return KEY_NAMES[i];
        return "Key " + key;
    }

    private void build() {
        // ---------------- General
        options.add(new Option("enabled", Category.GENERAL, Kind.TOGGLE, -1,
                c -> onOff(c.engine.enabled),
                c -> c.engine.enabled = !c.engine.enabled,
                c -> c.engine.enabled == defaults.engine.enabled,
                c -> c.engine.enabled = defaults.engine.enabled,
                () -> onOff(defaults.engine.enabled)));
        options.add(new Option("handheld_lights", Category.GENERAL, Kind.TOGGLE, 3,
                c -> onOff(c.engine.handheldLights),
                c -> c.engine.handheldLights = !c.engine.handheldLights,
                c -> c.engine.handheldLights == defaults.engine.handheldLights,
                c -> c.engine.handheldLights = defaults.engine.handheldLights,
                () -> onOff(defaults.engine.handheldLights)));

        options.add(new Option("enchanted_item_light", Category.GENERAL, Kind.STEP, -1,
                c -> String.format(java.util.Locale.ROOT, "%.2f", dev.softraced.core.SrConfig.clampEnchantedItemLightStrength(c.engine.enchantedItemLightStrength)),
                c -> { float v = dev.softraced.core.SrConfig.clampEnchantedItemLightStrength(c.engine.enchantedItemLightStrength) + 0.25f; c.engine.enchantedItemLightStrength = v > 2.0f + 1e-4f ? 0f : Math.min(2.0f, Math.round(v * 100f) / 100f); },
                c -> c.engine.enchantedItemLightStrength == defaults.engine.enchantedItemLightStrength,
                c -> c.engine.enchantedItemLightStrength = defaults.engine.enchantedItemLightStrength,
                () -> "1.00"));
        options.add(new Option("tint_foliage", Category.GENERAL, Kind.TOGGLE, 6,
                c -> onOff(c.engine.tintFoliage),
                c -> c.engine.tintFoliage = !c.engine.tintFoliage,
                c -> c.engine.tintFoliage == defaults.engine.tintFoliage,
                c -> c.engine.tintFoliage = defaults.engine.tintFoliage,
                () -> onOff(defaults.engine.tintFoliage)));
        options.add(new Option("texture_colors", Category.GENERAL, Kind.TOGGLE, 7,
                c -> onOff(c.engine.textureColors),
                c -> c.engine.textureColors = !c.engine.textureColors,
                c -> c.engine.textureColors == defaults.engine.textureColors,
                c -> c.engine.textureColors = defaults.engine.textureColors,
                () -> onOff(defaults.engine.textureColors)));
        options.add(new Option("settings_key", Category.GENERAL, Kind.CYCLE, -1,
                c -> keyName(c.engine.settingsKey),
                c -> {
                    int idx = -1;
                    for (int i = 0; i < KEY_STEPS.length; i++) if (KEY_STEPS[i] == c.engine.settingsKey) idx = i;
                    c.engine.settingsKey = KEY_STEPS[(idx + 1) % KEY_STEPS.length];
                },
                c -> c.engine.settingsKey == defaults.engine.settingsKey,
                c -> c.engine.settingsKey = defaults.engine.settingsKey,
                () -> keyName(defaults.engine.settingsKey)));
        options.add(new Option("export_radius", Category.GENERAL, Kind.STEP, -1,
                c -> c.engine.exportRadius + " blocks",
                c -> c.engine.exportRadius = next(EXPORT_STEPS, c.engine.exportRadius),
                c -> c.engine.exportRadius == defaults.engine.exportRadius,
                c -> c.engine.exportRadius = defaults.engine.exportRadius,
                () -> defaults.engine.exportRadius + " blocks"));

        // ---------------- Voxel & World Sync
        options.add(new Option("trace_radius", Category.WORLD_SYNC, Kind.STEP, 1,
                c -> Math.min(c.engine.traceRadius, traceCap(c.engine)) + " blocks",
                c -> { int cap = traceCap(c.engine), cur = Math.min(c.engine.traceRadius, cap), n = next(TRACE_STEPS, cur); c.engine.traceRadius = n > cap ? TRACE_STEPS[0] : n; },
                c -> c.engine.traceRadius == defaults.engine.traceRadius,
                c -> c.engine.traceRadius = defaults.engine.traceRadius,
                () -> defaults.engine.traceRadius + " blocks"));
        options.add(new Option("scan_columns", Category.WORLD_SYNC, Kind.STEP, 4,
                c -> Integer.toString(c.engine.scanColumnsPerTick),
                c -> c.engine.scanColumnsPerTick = next(SCAN_STEPS, c.engine.scanColumnsPerTick),
                c -> c.engine.scanColumnsPerTick == defaults.engine.scanColumnsPerTick,
                c -> c.engine.scanColumnsPerTick = defaults.engine.scanColumnsPerTick,
                () -> Integer.toString(defaults.engine.scanColumnsPerTick)));
        options.add(new Option("lights_per_chunk", Category.WORLD_SYNC, Kind.STEP, 2,
                c -> Integer.toString(c.engine.maxLightsPerChunk),
                c -> c.engine.maxLightsPerChunk = next(LIGHT_STEPS, c.engine.maxLightsPerChunk),
                c -> c.engine.maxLightsPerChunk == defaults.engine.maxLightsPerChunk,
                c -> c.engine.maxLightsPerChunk = defaults.engine.maxLightsPerChunk,
                () -> Integer.toString(defaults.engine.maxLightsPerChunk)));
        options.add(new Option("wide_window", Category.WORLD_SYNC, Kind.TOGGLE, -1,
                c -> onOff(c.engine.wideWindow) + (c.engine.wideWindow != runningWide ? " (restart)" : ""),
                c -> c.engine.wideWindow = !c.engine.wideWindow,
                c -> c.engine.wideWindow == defaults.engine.wideWindow,
                c -> c.engine.wideWindow = defaults.engine.wideWindow,
                () -> onOff(defaults.engine.wideWindow)));

        // ---------------- GPU & Performance
        options.add(new Option("quality_preset", Category.PERFORMANCE, Kind.CYCLE, -1,
                c -> presetLabel(SoftracedConfig.presetOf(c.engine)),
                c -> SoftracedConfig.applyQualityPreset(c.engine, SoftracedConfig.nextQualityPreset(c.engine, 1)),
                c -> SoftracedConfig.presetOf(c.engine) == SoftracedConfig.QualityPreset.MEDIUM,
                c -> SoftracedConfig.applyQualityPreset(c.engine, SoftracedConfig.QualityPreset.MEDIUM),
                () -> "Medium"));
        options.add(new Option("lighting_scale", Category.PERFORMANCE, Kind.CYCLE, -1,
                c -> c.engine.lightingScale + "%",
                c -> { c.engine.lightingScale = c.engine.lightingScale == 50 ? 75 : c.engine.lightingScale == 75 ? 100 : 50; SoftracedConfig.noteCoupledEdit(c.engine); },
                c -> c.engine.lightingScale == defaults.engine.lightingScale,
                c -> { c.engine.lightingScale = defaults.engine.lightingScale; SoftracedConfig.noteCoupledEdit(c.engine); },
                () -> defaults.engine.lightingScale + "%"));
        options.add(new Option("restir_preset", Category.PERFORMANCE, Kind.CYCLE, -1,
                c -> restirLabel(c.engine.restirPreset),
                c -> { c.engine.restirPreset = (c.engine.restirPreset + 1) % 3; SoftracedConfig.noteCoupledEdit(c.engine); },
                c -> c.engine.restirPreset == defaults.engine.restirPreset,
                c -> { c.engine.restirPreset = defaults.engine.restirPreset; SoftracedConfig.noteCoupledEdit(c.engine); },
                () -> restirLabel(defaults.engine.restirPreset)));
        options.add(new Option("memory_budget", Category.PERFORMANCE, Kind.STEP, -1,
                c -> c.engine.memoryBudgetMb + " MB",
                c -> { c.engine.memoryBudgetMb = next(MEMORY_STEPS, c.engine.memoryBudgetMb); SoftracedConfig.noteCoupledEdit(c.engine); },
                c -> c.engine.memoryBudgetMb == defaults.engine.memoryBudgetMb,
                c -> { c.engine.memoryBudgetMb = defaults.engine.memoryBudgetMb; SoftracedConfig.noteCoupledEdit(c.engine); },
                () -> defaults.engine.memoryBudgetMb + " MB"));
        options.add(new Option("perf_mode", Category.PERFORMANCE, Kind.CYCLE, 0,
                c -> SrConfig.PERF_NAMES[Math.max(0, Math.min(2, c.engine.perfMode))],
                c -> c.engine.perfMode = (c.engine.perfMode + 1) % 3,
                c -> c.engine.perfMode == defaults.engine.perfMode,
                c -> c.engine.perfMode = defaults.engine.perfMode,
                () -> SrConfig.PERF_NAMES[defaults.engine.perfMode]));
        options.add(new Option("max_lights", Category.PERFORMANCE, Kind.STEP, -1,
                c -> Integer.toString(c.engine.maxLights),
                c -> c.engine.maxLights = next(GLOBAL_LIGHT_STEPS, c.engine.maxLights),
                c -> c.engine.maxLights == defaults.engine.maxLights,
                c -> c.engine.maxLights = defaults.engine.maxLights,
                () -> Integer.toString(defaults.engine.maxLights)));
        options.add(new Option("upload_interval", Category.PERFORMANCE, Kind.STEP, -1,
                c -> c.engine.uploadIntervalTicks == 0 ? "Auto" : c.engine.uploadIntervalTicks + " ticks",
                c -> c.engine.uploadIntervalTicks = next(UPLOAD_STEPS, c.engine.uploadIntervalTicks),
                c -> c.engine.uploadIntervalTicks == defaults.engine.uploadIntervalTicks,
                c -> c.engine.uploadIntervalTicks = defaults.engine.uploadIntervalTicks,
                () -> "Auto"));
        options.add(new Option("light_reselect", Category.PERFORMANCE, Kind.STEP, -1,
                c -> c.engine.lightReselectIntervalTicks == 0 ? "Auto" : c.engine.lightReselectIntervalTicks + " ticks",
                c -> c.engine.lightReselectIntervalTicks = next(RESELECT_STEPS, c.engine.lightReselectIntervalTicks),
                c -> c.engine.lightReselectIntervalTicks == defaults.engine.lightReselectIntervalTicks,
                c -> c.engine.lightReselectIntervalTicks = defaults.engine.lightReselectIntervalTicks,
                () -> "Auto"));
        options.add(new Option("cpu_workers", Category.PERFORMANCE, Kind.STEP, -1,
                c -> c.engine.cpuWorkers == SoftracedConfig.CPU_WORKERS_AUTO ? "Auto (" + SrTaskPool.automaticWorkerCount() + ")" : Integer.toString(c.engine.cpuWorkers),
                c -> { c.engine.cpuWorkers = next(WORKER_STEPS, c.engine.cpuWorkers); SoftracedConfig.noteCoupledEdit(c.engine); },
                c -> c.engine.cpuWorkers == defaults.engine.cpuWorkers,
                c -> { c.engine.cpuWorkers = defaults.engine.cpuWorkers; SoftracedConfig.noteCoupledEdit(c.engine); },
                () -> "Auto (" + SrTaskPool.automaticWorkerCount() + ")"));

        // ---------------- Compatibility & Diagnostics
        options.add(new Option("verbose_diagnostics", Category.COMPATIBILITY, Kind.TOGGLE, -1,
                c -> onOff(c.engine.verboseDiagnostics),
                c -> c.engine.verboseDiagnostics = !c.engine.verboseDiagnostics,
                c -> c.engine.verboseDiagnostics == defaults.engine.verboseDiagnostics,
                c -> c.engine.verboseDiagnostics = defaults.engine.verboseDiagnostics,
                () -> onOff(defaults.engine.verboseDiagnostics)));
        options.add(new Option("gpu_pass_profiling", Category.COMPATIBILITY, Kind.TOGGLE, -1,
                c -> onOff(c.engine.gpuProfiling),
                c -> c.engine.gpuProfiling = !c.engine.gpuProfiling,
                c -> c.engine.gpuProfiling == defaults.engine.gpuProfiling,
                c -> c.engine.gpuProfiling = defaults.engine.gpuProfiling,
                () -> onOff(defaults.engine.gpuProfiling)));
        options.add(new Option("upload_latency_diagnostics", Category.COMPATIBILITY, Kind.TOGGLE, -1,
                c -> onOff(c.engine.uploadLatencyDiagnostics),
                c -> c.engine.uploadLatencyDiagnostics = !c.engine.uploadLatencyDiagnostics,
                c -> c.engine.uploadLatencyDiagnostics == defaults.engine.uploadLatencyDiagnostics,
                c -> c.engine.uploadLatencyDiagnostics = defaults.engine.uploadLatencyDiagnostics,
                () -> onOff(defaults.engine.uploadLatencyDiagnostics)));
        options.add(new Option("cpu_pool_diagnostics", Category.COMPATIBILITY, Kind.TOGGLE, -1,
                c -> onOff(c.engine.cpuPoolDiagnostics),
                c -> c.engine.cpuPoolDiagnostics = !c.engine.cpuPoolDiagnostics,
                c -> c.engine.cpuPoolDiagnostics == defaults.engine.cpuPoolDiagnostics,
                c -> c.engine.cpuPoolDiagnostics = defaults.engine.cpuPoolDiagnostics,
                () -> onOff(defaults.engine.cpuPoolDiagnostics)));
    }

    private static String onOff(boolean b) { return b ? "ON" : "OFF"; }

    public String valueText(Option o) { return o.value.apply(edited); }
    public String defaultText(Option o) { return o.defaultText.apply(defaults); }
    public boolean isDefault(Option o) { return o.isDefault.test(edited, defaults); }

    public void step(Option o) {
        if (isPackControlled(o)) return;
        o.step.accept(edited);
        edited.clamp();
    }

    public void reset(Option o) {
        if (isPackControlled(o)) return;
        o.reset.accept(edited);
        edited.clamp();
    }

    public void resetAll() {
        // Keep shader-pack-controlled values as they are saved by the user; the pack overlay still wins at runtime.
        var keep = new java.util.HashMap<String, Object>();
        for (Option o : options) if (isPackControlled(o)) keep.put(o.id, o.value.apply(edited));
        boolean wide = edited.engine.wideWindow;
        edited.resetToDefaults();
        edited.engine.qualityPreset = "MEDIUM";
        for (Option o : options) {
            if (!keep.containsKey(o.id)) continue;
            // restore pack-controlled option by stepping until the displayed value matches (bounded)
            for (int i = 0; i < 16 && !o.value.apply(edited).equals(keep.get(o.id)); i++) o.step.accept(edited);
        }
        if (keep.containsKey("wide_window")) edited.engine.wideWindow = wide;
        edited.clamp();
    }

    /** Options visible for a category (null = All) and a case-insensitive search over the supplied display name/description. */
    public List<Option> visible(Category category, String query, java.util.function.Function<Option, String> displayText) {
        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        List<Option> out = new ArrayList<>();
        for (Option o : options) {
            if (category != null && o.category != category) continue;
            if (!q.isEmpty()) {
                String text = (o.id.replace('_', ' ') + " " + displayText.apply(o)).toLowerCase(Locale.ROOT);
                if (!text.contains(q)) continue;
            }
            out.add(o);
        }
        return out;
    }

    public boolean wideWindowChanged() { return edited.engine.wideWindow != runningWide; }

}
