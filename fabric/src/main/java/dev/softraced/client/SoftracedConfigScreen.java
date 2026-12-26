package dev.softraced.client;

import dev.softraced.config.ConfigMenuModel;
import dev.softraced.config.ConfigMenuModel.Category;
import dev.softraced.config.ConfigMenuModel.Option;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

import java.util.List;
import java.util.function.Consumer;

/**
 * Jade-inspired Softraced settings screen built only from stable native widgets (Button, EditBox, StringWidget, Tooltip),
 * so it renders identically on Minecraft 1.21.11 and 26.3 without touching version-specific GuiGraphics APIs.
 *
 * <ul>
 *   <li>Header: title + live search box (filters across all categories).</li>
 *   <li>Category tabs: All, General, World Sync, Performance, Compatibility.</li>
 *   <li>Scrollable rows (mouse wheel or the scroll buttons): name, control (toggle / cycle / - value +), per-option Reset.</li>
 *   <li>Footer: Reset All, Cancel (discard edits), Save &amp; Done (persist + apply live).</li>
 * </ul>
 */
public final class SoftracedConfigScreen extends Screen {
    private static final int ROW_HEIGHT = 22;
    private static final int SIDEBAR_WIDTH = 92;

    private final Screen parent;
    private final ConfigMenuModel model;
    private final Consumer<ConfigMenuModel> onSave;
    private final String status;
    private Category category;
    private String query = "";
    private int scroll;
    private EditBox search;

    public SoftracedConfigScreen(Screen parent, ConfigMenuModel model, Consumer<ConfigMenuModel> onSave, String status) {
        super(Component.translatable("softraced.config.title"));
        this.parent = parent;
        this.model = model;
        this.onSave = onSave;
        this.status = status == null ? "" : status;
    }

    private static MutableComponent tr(String key, Object... args) { return Component.translatable(key, args); }

    /** Literal labels for the Wave 8B quality-preset rows (no language-file dependency). */
    private static final java.util.Map<String, String> LITERAL_NAMES = java.util.Map.of(
            "qualityPreset", "Quality Preset",
            "lightingScale", "Lighting Resolution Scale",
            "restirPreset", "ReSTIR Quality",
            "memoryBudgetMb", "Memory Budget (MB)",
            "enchantedItemLightStrength", "Enchanted Item Light Strength");
    private static final java.util.Map<String, String> LITERAL_TIPS = java.util.Map.of(
            "qualityPreset", "Low: 50% lighting, BASIC ReSTIR, 1 worker, 32 MB. Medium: 75%, Balanced ReSTIR, auto workers, 64 MB. High: 100%, Photonics ReSTIR parity, 4 workers, 128 MB. Editing a coupled option switches to Custom.",
            "lightingScale", "Lighting resolution targeted by the quality preset: 50%, 75% or 100%. Changing it switches the preset to Custom.",
            "restirPreset", "ReSTIR quality targeted by the preset: BASIC / Lightweight, Balanced ReSTIR, or Photonics ReSTIR parity. Changing it switches the preset to Custom.",
            "memoryBudgetMb", "Caps queued section snapshots and staged SSBO upload bytes (16-256 MB). Changing it switches the preset to Custom.",
            "enchantedItemLightStrength", "Scales the violet glint light of enchanted held and offhand items from 0.0 (off) to 2.0. 1.0 is the default. Independent of the quality preset.");
    private static final java.util.Map<String, String> LITERAL_VALUES = java.util.Map.of(
            "quality.low", "Low", "quality.medium", "Medium", "quality.high", "High", "quality.custom", "Custom",
            "scale.50", "50%", "scale.75", "75%", "scale.100", "100%",
            "restir.basic", "BASIC / Lightweight", "restir.balanced", "Balanced ReSTIR", "restir.photonics", "Photonics Parity");

    private static Component optionName(Option option) {
        String literal = LITERAL_NAMES.get(option.id);
        return literal != null ? Component.literal(literal) : tr("softraced.config.option." + option.id);
    }

    private static Component cycleLabel(String key) {
        String literal = LITERAL_VALUES.get(key);
        return literal != null ? Component.literal(literal) : tr("softraced.config." + key);
    }

    private int listTop() { return 50; }
    private int listBottom() { return this.height - 46; }
    private int visibleRows() { return Math.max(1, (listBottom() - listTop()) / ROW_HEIGHT); }

    private List<Option> visible() {
        return ConfigMenuModel.filter(category, query, o -> optionName(o).getString()
                + " " + (LITERAL_TIPS.containsKey(o.id) ? LITERAL_TIPS.get(o.id) : tr("softraced.config.tooltip." + o.id).getString()));
    }

    @Override
    protected void init() {
        int margin = 8;
        int contentLeft = margin + SIDEBAR_WIDTH + 6;
        int contentRight = this.width - margin - 14;

        this.addRenderableWidget(new StringWidget(margin, 6, SIDEBAR_WIDTH + 80, 12, this.title, this.font));
        int searchW = Math.max(80, Math.min(200, this.width / 3));
        search = new EditBox(this.font, this.width - margin - searchW, 4, searchW, 18, tr("softraced.config.search"));
        search.setHint(tr("softraced.config.search"));
        search.setMaxLength(64);
        search.setValue(query);
        search.setResponder(value -> {
            if (!value.equals(query)) {
                query = value;
                scroll = 0;
                this.rebuildWidgets();
                if (search != null) this.setFocused(search);
            }
        });
        this.addRenderableWidget(search);

        // Category sidebar
        int tabY = listTop();
        addTab(null, margin, tabY);
        for (Category c : Category.values()) {
            tabY += 22;
            addTab(c, margin, tabY);
        }
        StringWidget statusWidget = new StringWidget(margin, this.height - 40, this.width - 2 * margin, 10, Component.literal(status), this.font);
        this.addRenderableWidget(statusWidget);

        // Option rows
        List<Option> rows = visible();
        int visibleRows = visibleRows();
        scroll = Math.max(0, Math.min(scroll, Math.max(0, rows.size() - visibleRows)));
        int resetW = 44;
        int controlW = Math.max(70, Math.min(120, (contentRight - contentLeft) / 3));
        int resetX = contentRight - resetW;
        int controlX = resetX - 4 - controlW;
        for (int i = 0; i < visibleRows && scroll + i < rows.size(); i++) {
            Option option = rows.get(scroll + i);
            int y = listTop() + i * ROW_HEIGHT;
            boolean locked = model.isPackControlled(option);
            StringWidget name = new StringWidget(contentLeft, y + 1, Math.max(20, controlX - contentLeft - 4), 18,
                    optionName(option), this.font);
            name.setTooltip(Tooltip.create(tooltip(option, locked)));
            this.addRenderableWidget(name);
            addControl(option, controlX, y, controlW, locked);
            Button reset = Button.builder(tr("softraced.config.reset"), b -> { model.reset(option); this.rebuildWidgets(); })
                    .bounds(resetX, y, resetW, 20)
                    .tooltip(Tooltip.create(tr("softraced.config.reset.tooltip")))
                    .build();
            reset.active = !locked && !model.isDefault(option);
            this.addRenderableWidget(reset);
        }
        if (rows.isEmpty()) {
            this.addRenderableWidget(new StringWidget(contentLeft, listTop() + 6, contentRight - contentLeft, 12, tr("softraced.config.no_results"), this.font));
        }

        // Scroll buttons
        int scrollX = this.width - margin - 12;
        Button up = Button.builder(Component.literal("\u25B2"), b -> scrollBy(-1)).bounds(scrollX, listTop(), 12, 20).build();
        Button down = Button.builder(Component.literal("\u25BC"), b -> scrollBy(1)).bounds(scrollX, Math.max(listTop() + 22, listBottom() - 20), 12, 20).build();
        up.active = scroll > 0;
        down.active = scroll + visibleRows < rows.size();
        this.addRenderableWidget(up);
        this.addRenderableWidget(down);

        // Footer
        int by = this.height - 26;
        int bw = Math.min(110, (this.width - 2 * margin - 8) / 3);
        int total = bw * 3 + 8;
        int bx = (this.width - total) / 2;
        Button resetAll = Button.builder(tr("softraced.config.reset_all"), b -> { model.resetAll(); this.rebuildWidgets(); })
                .bounds(bx, by, bw, 20).build();
        resetAll.active = model.anyModified();
        this.addRenderableWidget(resetAll);
        this.addRenderableWidget(Button.builder(tr("softraced.config.cancel"), b -> this.onClose()).bounds(bx + bw + 4, by, bw, 20).build());
        this.addRenderableWidget(Button.builder(tr("softraced.config.save_done"), b -> { onSave.accept(model); this.onClose(); })
                .bounds(bx + 2 * (bw + 4), by, bw, 20).build());
    }

    private void addTab(Category c, int x, int y) {
        boolean selected = category == c && query.trim().isEmpty();
        Component label = c == null ? tr("softraced.config.category.all") : tr("softraced.config.category." + c.id);
        if (selected) label = Component.literal("> ").append(label);
        Button tab = Button.builder(label, b -> { category = c; query = ""; scroll = 0; this.rebuildWidgets(); })
                .bounds(x, y, SIDEBAR_WIDTH, 20).build();
        this.addRenderableWidget(tab);
    }

    private void addControl(Option option, int x, int y, int w, boolean locked) {
        Tooltip tip = Tooltip.create(tooltip(option, locked));
        switch (option.kind) {
            case TOGGLE, CYCLE -> {
                Button b = Button.builder(valueLabel(option), btn -> { model.activate(option, 1); this.rebuildWidgets(); })
                        .bounds(x, y, w, 20).tooltip(tip).build();
                b.active = !locked;
                this.addRenderableWidget(b);
            }
            case INT -> {
                int side = 20;
                Button minus = Button.builder(Component.literal("-"), btn -> { model.activate(option, -1); this.rebuildWidgets(); })
                        .bounds(x, y, side, 20).tooltip(tip).build();
                Button value = Button.builder(valueLabel(option), btn -> { model.activate(option, 1); this.rebuildWidgets(); })
                        .bounds(x + side, y, w - 2 * side, 20).tooltip(tip).build();
                Button plus = Button.builder(Component.literal("+"), btn -> { model.activate(option, 1); this.rebuildWidgets(); })
                        .bounds(x + w - side, y, side, 20).tooltip(tip).build();
                minus.active = !locked;
                value.active = !locked;
                plus.active = !locked;
                this.addRenderableWidget(minus);
                this.addRenderableWidget(value);
                this.addRenderableWidget(plus);
            }
        }
    }

    private Component valueLabel(Option option) {
        int v = model.get(option);
        return switch (option.kind) {
            case TOGGLE -> tr(v != 0 ? "softraced.config.on" : "softraced.config.off");
            case CYCLE -> cycleLabel(option.cycleKeys()[Math.max(0, Math.min(option.cycleKeys().length - 1, v))]);
            case INT -> option.id.equals("enchantedItemLightStrength") ? Component.literal(String.format(java.util.Locale.ROOT, "%.1f", v / 10.0))
                    : v == 0 && (option.id.equals("workerThreads") || option.id.equals("uploadIntervalTicks") || option.id.equals("lightReselectIntervalTicks"))
                    ? tr("softraced.config.auto")
                    : v == 0 && option.id.equals("ssboUploadBudgetKiB") ? tr("softraced.config.unlimited") : Component.literal(Integer.toString(v));
        };
    }

    private Component tooltip(Option option, boolean locked) {
        MutableComponent tip = LITERAL_TIPS.containsKey(option.id) ? Component.literal(LITERAL_TIPS.get(option.id)) : tr("softraced.config.tooltip." + option.id).copy();
        String def = switch (option.kind) {
            case TOGGLE -> tr(option.defaultValue() != 0 ? "softraced.config.on" : "softraced.config.off").getString();
            case CYCLE -> cycleLabel(option.cycleKeys()[option.defaultValue()]).getString();
            case INT -> option.id.equals("enchantedItemLightStrength") ? String.format(java.util.Locale.ROOT, "%.1f", option.defaultValue() / 10.0) : Integer.toString(option.defaultValue());
        };
        tip.append("\n").append(tr("softraced.config.default", def));
        if (locked) tip.append("\n").append(tr("softraced.config.pack_controlled"));
        if (option.id.equals("wideWindow")) tip.append("\n").append(tr("softraced.config.restart_required"));
        return tip;
    }

    private void scrollBy(int rows) {
        int max = Math.max(0, visible().size() - visibleRows());
        int next = Math.max(0, Math.min(max, scroll + rows));
        if (next != scroll) { scroll = next; this.rebuildWidgets(); }
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (scrollY != 0) { scrollBy(scrollY > 0 ? -1 : 1); return true; }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public void onClose() {
        this.minecraft.setScreenAndShow(parent);
    }
}
