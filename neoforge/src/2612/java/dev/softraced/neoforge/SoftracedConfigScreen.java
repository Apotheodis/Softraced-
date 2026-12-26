package dev.softraced.neoforge;

import dev.softraced.core.SrConfig;
import dev.softraced.core.SrTaskPool;
import dev.softraced.config.SoftracedConfig;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ContainerObjectSelectionList;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.narration.NarratableEntry;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * Jade-inspired Softraced settings screen built only from Minecraft 26.1.2 widgets.
 * Edits a draft copy; Save & Done applies it live and writes config/softraced.json.
 * Cancel discards the draft.
 */
public final class SoftracedConfigScreen extends Screen {
    enum Category { ALL, GENERAL, WORLD, PERFORMANCE, COMPATIBILITY }

    private final Screen parent;
    private final SrConfig draft;
    private final SrConfig defaults = new SrConfig();
    private final Consumer<SrConfig> onSave;
    private final String status;
    private Category category = Category.ALL;
    private String query = "";
    private EditBox search;
    private OptionList list;

    public SoftracedConfigScreen(Screen parent, SrConfig current, Consumer<SrConfig> onSave, String status) {
        super(Component.translatable("softraced.config.title"));
        this.parent = parent;
        this.draft = current.copy();
        this.onSave = onSave;
        this.status = status == null ? "" : status;
    }

    @Override
    protected void init() {
        int header = 52;
        this.search = new EditBox(this.font, this.width / 2 - 100, 22, 200, 18, Component.translatable("softraced.config.search"));
        this.search.setHint(Component.translatable("softraced.config.search"));
        this.search.setValue(this.query);
        this.search.setResponder(value -> {
            this.query = value == null ? "" : value;
            if (this.list != null) this.list.refresh();
        });
        this.addRenderableWidget(this.search);

        Category[] cats = Category.values();
        int tabW = Math.min(78, (this.width - 16) / cats.length - 2);
        int tabsW = cats.length * (tabW + 2) - 2;
        int tabX = (this.width - tabsW) / 2;
        for (int i = 0; i < cats.length; i++) {
            final Category cat = cats[i];
            Button tab = Button.builder(Component.translatable(tabKey(cat)), b -> {
                this.category = cat;
                this.rebuildWidgets();
            }).bounds(tabX + i * (tabW + 2), 42, tabW, 16).build();
            tab.active = this.category != cat;
            this.addRenderableWidget(tab);
        }

        this.list = new OptionList(this.minecraft, this.width, this.height - header - 58, header + 10, 24);
        this.addRenderableWidget(this.list);
        this.list.refresh();

        int by = this.height - 28;
        int bw = 100;
        int gap = 6;
        int total = bw * 3 + gap * 2;
        int bx = (this.width - total) / 2;
        this.addRenderableWidget(Button.builder(Component.translatable("softraced.config.reset_all"), b -> {
            SrConfig fresh = new SrConfig();
            this.draft.copySettingsFrom(fresh);
            this.draft.qualityPreset = "MEDIUM";
            this.list.refresh();
        }).bounds(bx, by, bw, 20).build());
        this.addRenderableWidget(Button.builder(Component.translatable("softraced.config.cancel"), b -> this.onClose())
                .bounds(bx + bw + gap, by, bw, 20).build());
        this.addRenderableWidget(Button.builder(Component.translatable("softraced.config.save"), b -> {
            this.draft.clamp();
            this.onSave.accept(this.draft);
            this.onClose();
        }).bounds(bx + (bw + gap) * 2, by, bw, 20).build());
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        super.extractRenderState(graphics, mouseX, mouseY, partialTick);
        graphics.centeredText(this.font, this.title, this.width / 2, 8, 0xFFFFFFFF);
        if (!this.status.isEmpty()) {
            graphics.centeredText(this.font, this.status, this.width / 2, this.height - 40, 0xFFA0A0A0);
        }
    }

    @Override
    public void onClose() {
        this.minecraft.setScreen(this.parent);
    }

    private static String tabKey(Category cat) {
        return switch (cat) {
            case ALL -> "softraced.config.category.all";
            case GENERAL -> "softraced.config.category.general";
            case WORLD -> "softraced.config.category.world";
            case PERFORMANCE -> "softraced.config.category.performance";
            case COMPATIBILITY -> "softraced.config.category.compatibility";
        };
    }

    private boolean visible(Option option) {
        if (this.category != Category.ALL && option.category != this.category) return false;
        String q = this.query.trim().toLowerCase(Locale.ROOT);
        if (q.isEmpty()) return true;
        String hay = (option.name().getString() + " " + option.tooltip().getString() + " " + Component.translatable(tabKey(option.category)).getString()).toLowerCase(Locale.ROOT);
        return hay.contains(q);
    }

    private List<Option> options() {
        List<Option> all = new ArrayList<>();
        all.add(Option.toggle(Category.GENERAL, "softraced.config.enabled", "softraced.config.enabled.tooltip",
                () -> draft.enabled, v -> draft.enabled = v, () -> defaults.enabled));
        all.add(Option.cycle(Category.GENERAL, "softraced.config.settings_key", "softraced.config.settings_key.tooltip",
                () -> keyName(draft.settingsKey), () -> draft.settingsKey = nextKey(draft.settingsKey),
                () -> draft.settingsKey == defaults.settingsKey, () -> draft.settingsKey = defaults.settingsKey,
                () -> keyName(defaults.settingsKey)));
        all.add(Option.toggle(Category.GENERAL, "softraced.config.handheld", "softraced.config.handheld.tooltip",
                () -> draft.handheldLights, v -> draft.handheldLights = v, () -> defaults.handheldLights));
        all.add(Option.cycle(Category.GENERAL, "softraced.config.export_radius", "softraced.config.export_radius.tooltip",
                () -> Integer.toString(draft.exportRadius), () -> draft.exportRadius = next(EXPORT_STEPS, draft.exportRadius),
                () -> draft.exportRadius == defaults.exportRadius, () -> draft.exportRadius = defaults.exportRadius,
                () -> Integer.toString(defaults.exportRadius)));

        all.add(Option.cycle(Category.WORLD, "softraced.config.trace_radius", "softraced.config.trace_radius.tooltip",
                () -> draft.traceRadius + " blocks", () -> draft.traceRadius = next(TRACE_STEPS, draft.traceRadius),
                () -> draft.traceRadius == defaults.traceRadius, () -> draft.traceRadius = defaults.traceRadius,
                () -> defaults.traceRadius + " blocks"));
        all.add(Option.toggle(Category.WORLD, "softraced.config.wide_window", "softraced.config.wide_window.tooltip",
                () -> draft.wideWindow, v -> draft.wideWindow = v, () -> defaults.wideWindow));
        all.add(Option.cycle(Category.WORLD, "softraced.config.scan", "softraced.config.scan.tooltip",
                () -> Integer.toString(draft.scanColumnsPerTick), () -> draft.scanColumnsPerTick = next(SCAN_STEPS, draft.scanColumnsPerTick),
                () -> draft.scanColumnsPerTick == defaults.scanColumnsPerTick, () -> draft.scanColumnsPerTick = defaults.scanColumnsPerTick,
                () -> Integer.toString(defaults.scanColumnsPerTick)));
        all.add(Option.cycle(Category.WORLD, "softraced.config.lights_per_chunk", "softraced.config.lights_per_chunk.tooltip",
                () -> Integer.toString(draft.maxLightsPerChunk), () -> draft.maxLightsPerChunk = next(LIGHT_STEPS, draft.maxLightsPerChunk),
                () -> draft.maxLightsPerChunk == defaults.maxLightsPerChunk, () -> draft.maxLightsPerChunk = defaults.maxLightsPerChunk,
                () -> Integer.toString(defaults.maxLightsPerChunk)));
        all.add(Option.toggle(Category.WORLD, "softraced.config.tint", "softraced.config.tint.tooltip",
                () -> draft.tintFoliage, v -> draft.tintFoliage = v, () -> defaults.tintFoliage));
        all.add(Option.toggle(Category.WORLD, "softraced.config.textures", "softraced.config.textures.tooltip",
                () -> draft.textureColors, v -> draft.textureColors = v, () -> defaults.textureColors));

        all.add(Option.cycle(Category.WORLD, "!Enchanted Item Light Strength", "!Scales the violet glint light of enchanted held and offhand items from 0.00 (off) to 2.00 in steps of 0.25. 1.00 is the default. Independent of the quality preset.",
                () -> String.format(java.util.Locale.ROOT, "%.2f", SrConfig.clampEnchantedItemLightStrength(draft.enchantedItemLightStrength)),
                () -> { float v = SrConfig.clampEnchantedItemLightStrength(draft.enchantedItemLightStrength) + 0.25f; draft.enchantedItemLightStrength = v > 2.0f + 1e-4f ? 0f : Math.min(2.0f, Math.round(v * 100f) / 100f); },
                () -> draft.enchantedItemLightStrength == defaults.enchantedItemLightStrength,
                () -> draft.enchantedItemLightStrength = defaults.enchantedItemLightStrength,
                () -> "1.00"));
        all.add(Option.cycle(Category.PERFORMANCE, "!Quality Preset", "!Low: 50% lighting, BASIC ReSTIR, 1 worker, 32 MB. Medium: 75%, Balanced ReSTIR, auto workers, 64 MB. High: 100%, Photonics ReSTIR parity, 4 workers, 128 MB. Editing a coupled option switches to Custom.",
                () -> presetLabel(SoftracedConfig.presetOf(draft)),
                () -> SoftracedConfig.applyQualityPreset(draft, SoftracedConfig.nextQualityPreset(draft, 1)),
                () -> SoftracedConfig.presetOf(draft) == SoftracedConfig.QualityPreset.MEDIUM,
                () -> SoftracedConfig.applyQualityPreset(draft, SoftracedConfig.QualityPreset.MEDIUM),
                () -> "Medium"));
        all.add(Option.cycle(Category.PERFORMANCE, "!Lighting Resolution Scale", "!Lighting resolution targeted by the quality preset: 50%, 75% or 100%. Changing it switches the preset to Custom.",
                () -> draft.lightingScale + "%",
                () -> { draft.lightingScale = draft.lightingScale == 50 ? 75 : draft.lightingScale == 75 ? 100 : 50; SoftracedConfig.noteCoupledEdit(draft); },
                () -> draft.lightingScale == defaults.lightingScale,
                () -> { draft.lightingScale = defaults.lightingScale; SoftracedConfig.noteCoupledEdit(draft); },
                () -> defaults.lightingScale + "%"));
        all.add(Option.cycle(Category.PERFORMANCE, "!ReSTIR Quality", "!ReSTIR quality targeted by the preset: BASIC / Lightweight, Balanced ReSTIR, or Photonics ReSTIR parity.",
                () -> restirLabel(draft.restirPreset),
                () -> { draft.restirPreset = (draft.restirPreset + 1) % 3; SoftracedConfig.noteCoupledEdit(draft); },
                () -> draft.restirPreset == defaults.restirPreset,
                () -> { draft.restirPreset = defaults.restirPreset; SoftracedConfig.noteCoupledEdit(draft); },
                () -> restirLabel(defaults.restirPreset)));
        all.add(Option.cycle(Category.PERFORMANCE, "!Memory Budget (MB)", "!Caps queued section snapshots and staged SSBO upload bytes (16-256 MB). Changing it switches the preset to Custom.",
                () -> draft.memoryBudgetMb + " MB",
                () -> { draft.memoryBudgetMb = next(MEMORY_STEPS, draft.memoryBudgetMb); SoftracedConfig.noteCoupledEdit(draft); },
                () -> draft.memoryBudgetMb == defaults.memoryBudgetMb,
                () -> { draft.memoryBudgetMb = defaults.memoryBudgetMb; SoftracedConfig.noteCoupledEdit(draft); },
                () -> defaults.memoryBudgetMb + " MB"));
        all.add(Option.cycle(Category.PERFORMANCE, "!CPU Workers", "!CPU preparation worker cap. Auto follows the processor count. Changing it switches the quality preset to Custom.",
                () -> draft.cpuWorkers == 0 ? "Auto (" + SrTaskPool.automaticWorkerCount() + ")" : Integer.toString(draft.cpuWorkers),
                () -> { draft.cpuWorkers = next(WORKER_STEPS, draft.cpuWorkers); SoftracedConfig.noteCoupledEdit(draft); },
                () -> draft.cpuWorkers == defaults.cpuWorkers,
                () -> { draft.cpuWorkers = defaults.cpuWorkers; SoftracedConfig.noteCoupledEdit(draft); },
                () -> "Auto (" + SrTaskPool.automaticWorkerCount() + ")"));
        all.add(Option.cycle(Category.PERFORMANCE, "softraced.config.perf_mode", "softraced.config.perf_mode.tooltip",
                () -> SrConfig.PERF_NAMES[Math.max(0, Math.min(2, draft.perfMode))],
                () -> draft.perfMode = (draft.perfMode + 1) % 3,
                () -> draft.perfMode == defaults.perfMode, () -> draft.perfMode = defaults.perfMode,
                () -> SrConfig.PERF_NAMES[defaults.perfMode]));
        all.add(Option.cycle(Category.PERFORMANCE, "softraced.config.max_lights", "softraced.config.max_lights.tooltip",
                () -> Integer.toString(draft.maxLights), () -> draft.maxLights = next(GLOBAL_LIGHT_STEPS, draft.maxLights),
                () -> draft.maxLights == defaults.maxLights, () -> draft.maxLights = defaults.maxLights,
                () -> Integer.toString(defaults.maxLights)));
        all.add(Option.cycle(Category.PERFORMANCE, "softraced.config.upload_interval", "softraced.config.upload_interval.tooltip",
                () -> intervalLabel(draft.uploadIntervalTicks), () -> draft.uploadIntervalTicks = next(UPLOAD_STEPS, draft.uploadIntervalTicks),
                () -> draft.uploadIntervalTicks == defaults.uploadIntervalTicks, () -> draft.uploadIntervalTicks = defaults.uploadIntervalTicks,
                () -> intervalLabel(defaults.uploadIntervalTicks)));
        all.add(Option.cycle(Category.PERFORMANCE, "softraced.config.light_reselect", "softraced.config.light_reselect.tooltip",
                () -> intervalLabel(draft.lightReselectIntervalTicks), () -> draft.lightReselectIntervalTicks = next(RESELECT_STEPS, draft.lightReselectIntervalTicks),
                () -> draft.lightReselectIntervalTicks == defaults.lightReselectIntervalTicks, () -> draft.lightReselectIntervalTicks = defaults.lightReselectIntervalTicks,
                () -> intervalLabel(defaults.lightReselectIntervalTicks)));

        all.add(Option.toggle(Category.COMPATIBILITY, "softraced.config.gpu_profiling", "softraced.config.gpu_profiling.tooltip",
                () -> draft.gpuProfiling, v -> draft.gpuProfiling = v, () -> defaults.gpuProfiling));
        all.add(Option.toggle(Category.COMPATIBILITY, "softraced.config.verbose", "softraced.config.verbose.tooltip",
                () -> draft.verboseDiagnostics, v -> draft.verboseDiagnostics = v, () -> defaults.verboseDiagnostics));
        return all;
    }

    private static final int[] EXPORT_STEPS = {8, 16, 32, 48, 64, 96, 128};
    private static final int[] TRACE_STEPS = {16, 32, 48, 64, 96, 128, 192, 256};
    private static final int[] SCAN_STEPS = {1, 2, 4, 6, 12, 24, 48, 96};
    private static final int[] LIGHT_STEPS = {1, 2, 4, 5, 8, 10, 20, 40, 60, 100};
    private static final int[] GLOBAL_LIGHT_STEPS = {32, 64, 128, 256, 384, 508};
    private static final int[] UPLOAD_STEPS = {0, 2, 4, 5, 8, 12, 16, 24, 40, 60};
    private static final int[] RESELECT_STEPS = {0, 1, 2, 4, 6, 10, 20, 40};

    private static int next(int[] steps, int value) {
        for (int step : steps) if (step > value) return step;
        return steps[0];
    }

    private static int nextKey(int key) {
        int[] keys = {75, 79, 80, 76, 297, 0}; // K, O, P, L, F8, disabled
        for (int i = 0; i < keys.length; i++) if (keys[i] == key) return keys[(i + 1) % keys.length];
        return keys[0];
    }

    private static String keyName(int key) {
        return switch (key) {
            case 0 -> "Disabled";
            case 75 -> "K";
            case 76 -> "L";
            case 79 -> "O";
            case 80 -> "P";
            case 297 -> "F8";
            default -> "Key " + key;
        };
    }

    private static String intervalLabel(int ticks) {
        return ticks <= 0 ? "Automatic" : ticks + " ticks";
    }

    private final class OptionList extends ContainerObjectSelectionList<OptionEntry> {
        OptionList(net.minecraft.client.Minecraft minecraft, int width, int height, int y, int itemHeight) {
            super(minecraft, width, height, y, itemHeight);
        }

        void refresh() {
            this.clearEntries();
            for (Option option : options()) {
                if (visible(option)) this.addEntry(new OptionEntry(option));
            }
        }

        @Override
        public int getRowWidth() {
            return Math.min(420, this.width - 24);
        }
    }

    private final class OptionEntry extends ContainerObjectSelectionList.Entry<OptionEntry> {
        private final Option option;
        private final Button control;
        private final Button reset;
        private final List<AbstractWidget> widgets;

        OptionEntry(Option option) {
            this.option = option;
            this.control = Button.builder(option.valueText(), b -> {
                option.activate();
                draft.clamp();
                b.setMessage(option.valueText());
                OptionEntry.this.reset.active = !option.isDefault();
            }).bounds(0, 0, 110, 20).tooltip(Tooltip.create(option.tooltip())).build();
            this.reset = Button.builder(Component.translatable("softraced.config.reset"), b -> {
                option.reset();
                draft.clamp();
                this.control.setMessage(option.valueText());
                b.active = false;
            }).bounds(0, 0, 52, 20).build();
            this.reset.active = !option.isDefault();
            this.widgets = List.of(this.control, this.reset);
        }

        @Override
        public void extractContent(GuiGraphicsExtractor graphics, int mouseX, int mouseY, boolean hovering, float partialTick) {
            int left = this.getContentX();
            int top = this.getContentY();
            int width = this.getContentWidth();
            graphics.text(SoftracedConfigScreen.this.font, option.name(), left + 4, top + 6, 0xFFFFFFFF, false);
            this.control.setX(left + width - 168);
            this.control.setY(top + 1);
            this.reset.setX(left + width - 54);
            this.reset.setY(top + 1);
            this.control.extractRenderState(graphics, mouseX, mouseY, partialTick);
            this.reset.extractRenderState(graphics, mouseX, mouseY, partialTick);
        }

        @Override
        public List<? extends GuiEventListener> children() {
            return this.widgets;
        }

        @Override
        public List<? extends NarratableEntry> narratables() {
            return this.widgets;
        }
    }

    private static final class Option {
        final Category category;
        final String nameKey;
        final String tooltipKey;
        final java.util.function.Supplier<String> value;
        final Runnable activate;
        final java.util.function.BooleanSupplier isDefault;
        final Runnable reset;
        final java.util.function.Supplier<String> defaultValue;

        private Option(Category category, String nameKey, String tooltipKey, java.util.function.Supplier<String> value,
                       Runnable activate, java.util.function.BooleanSupplier isDefault, Runnable reset,
                       java.util.function.Supplier<String> defaultValue) {
            this.category = category;
            this.nameKey = nameKey;
            this.tooltipKey = tooltipKey;
            this.value = value;
            this.activate = activate;
            this.isDefault = isDefault;
            this.reset = reset;
            this.defaultValue = defaultValue;
        }

        static Option toggle(Category category, String nameKey, String tooltipKey,
                             java.util.function.BooleanSupplier getter, Consumer<Boolean> setter,
                             java.util.function.BooleanSupplier defaultGetter) {
            return new Option(category, nameKey, tooltipKey,
                    () -> getter.getAsBoolean() ? "ON" : "OFF",
                    () -> setter.accept(!getter.getAsBoolean()),
                    () -> getter.getAsBoolean() == defaultGetter.getAsBoolean(),
                    () -> setter.accept(defaultGetter.getAsBoolean()),
                    () -> defaultGetter.getAsBoolean() ? "ON" : "OFF");
        }

        static Option cycle(Category category, String nameKey, String tooltipKey,
                            java.util.function.Supplier<String> value, Runnable activate,
                            java.util.function.BooleanSupplier isDefault, Runnable reset,
                            java.util.function.Supplier<String> defaultValue) {
            return new Option(category, nameKey, tooltipKey, value, activate, isDefault, reset, defaultValue);
        }

        Component name() { return nameKey.startsWith("!") ? Component.literal(nameKey.substring(1)) : Component.translatable(nameKey); }

        Component valueText() { return Component.literal(value.get()); }

        Component tooltip() {
            return (tooltipKey.startsWith("!") ? Component.literal(tooltipKey.substring(1)) : Component.translatable(tooltipKey)).append(Component.literal("\n")).append(Component.translatable("softraced.config.default", defaultValue.get()));
        }

        boolean isDefault() { return isDefault.getAsBoolean(); }

        void activate() { activate.run(); }

        void reset() { reset.run(); }
    }

    private static final int[] MEMORY_STEPS = {16, 32, 48, 64, 96, 128, 192, 256};
    private static final int[] WORKER_STEPS = {0, 1, 2, 3, 4, 6, 8};

    private static String presetLabel(SoftracedConfig.QualityPreset p) {
        return switch (p) { case LOW -> "Low"; case MEDIUM -> "Medium"; case HIGH -> "High"; case CUSTOM -> "Custom"; };
    }

    private static String restirLabel(int v) {
        return v <= 0 ? "BASIC / Lightweight" : v == 1 ? "Balanced ReSTIR" : "Photonics Parity";
    }
}
