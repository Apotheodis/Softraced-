package dev.softraced.forge;

import dev.softraced.config.SoftracedSettingsModel;
import dev.softraced.config.SoftracedSettingsModel.Category;
import dev.softraced.config.SoftracedSettingsModel.Option;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSelectionList;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Jade-inspired Softraced settings screen built only from native Minecraft 1.20.1 widgets
 * ({@link Screen}, {@link AbstractSelectionList}, {@link EditBox}, {@link Button}):
 * header + live search, category tabs (All / General / World Sync / Performance / Compatibility), a scrollable option
 * list with value control, per-option reset and hover tooltips (description + default), and a bottom bar with
 * Reset All / Cancel / Save &amp; Done.
 *
 * <p>Edits are made on a copy; "Save &amp; Done" applies them live and writes {@code config/softraced.json} atomically.
 * Cancel or Esc discards unsaved edits.
 */
public final class SoftracedConfigScreen extends Screen {
    private final Screen parent;
    private final SoftracedSettingsModel model;
    private final Consumer<SoftracedSettingsModel> onSave;
    private final String status;

    private Category category;            // null = All
    private String query = "";
    private OptionList list;
    private EditBox search;
    private final List<Button> tabs = new ArrayList<>();

    public SoftracedConfigScreen(Screen parent, SoftracedSettingsModel model, Consumer<SoftracedSettingsModel> onSave, String status) {
        super(Component.translatable("softraced.config.title"));
        this.parent = parent;
        this.model = model;
        this.onSave = onSave;
        this.status = status == null ? "" : status;
    }

    private static final Category[] TAB_ORDER = {null, Category.GENERAL, Category.WORLD_SYNC, Category.PERFORMANCE, Category.COMPATIBILITY};

    private static Component tabLabel(Category c) {
        return Component.translatable(c == null ? "softraced.config.category.all" : "softraced.config.category." + c.id);
    }

    @Override
    protected void init() {
        tabs.clear();
        int contentW = Math.min(420, this.width - 16);
        int left = (this.width - contentW) / 2;

        int searchW = Math.min(150, contentW / 3);
        String previous = search != null ? search.getValue() : query;
        search = new EditBox(this.font, left + contentW - searchW, 20, searchW, 18, Component.translatable("softraced.config.search"));
        search.setHint(Component.translatable("softraced.config.search").withStyle(ChatFormatting.DARK_GRAY));
        search.setValue(previous);
        search.setResponder(s -> { query = s; refreshList(); });
        this.addRenderableWidget(search);

        int tabY = 42, gap = 3;
        int tabW = (contentW - gap * (TAB_ORDER.length - 1)) / TAB_ORDER.length;
        for (int i = 0; i < TAB_ORDER.length; i++) {
            final Category c = TAB_ORDER[i];
            Button b = Button.builder(tabLabel(c), btn -> { category = c; refreshList(); updateTabs(); })
                    .bounds(left + i * (tabW + gap), tabY, tabW, 18).build();
            tabs.add(this.addRenderableWidget(b));
        }
        updateTabs();

        int listTop = tabY + 22;
        int listBottom = this.height - 46;
        list = new OptionList(this.minecraft, this.width, this.height, listTop, listBottom, 24);
        this.addRenderableWidget(list);
        refreshList();

        int by = this.height - 28, bw = (contentW - 8) / 3;
        this.addRenderableWidget(Button.builder(Component.translatable("softraced.config.reset_all"), b -> {
            model.resetAll();
            refreshList();
        }).bounds(left, by, bw, 20).build());
        this.addRenderableWidget(Button.builder(Component.translatable("softraced.config.cancel"), b -> this.onClose())
                .bounds(left + bw + 4, by, bw, 20).build());
        this.addRenderableWidget(Button.builder(Component.translatable("softraced.config.save_done"), b -> {
            onSave.accept(model);
            this.onClose();
        }).bounds(left + 2 * (bw + 4), by, bw, 20).build());
    }

    private void updateTabs() {
        for (int i = 0; i < tabs.size(); i++) tabs.get(i).active = TAB_ORDER[i] != category;
    }

    private void refreshList() {
        if (list == null) return;
        double scroll = list.getScrollAmount();
        list.clear();
        List<Option> visible = model.visible(category, query, o -> optionName(o).getString() + " " + optionDescription(o).getString());
        for (Option o : visible) list.add(list.new OptionEntry(o));
        list.setScrollAmount(scroll);
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        this.renderBackground(g);
        super.render(g, mouseX, mouseY, partialTick);
        g.drawCenteredString(this.font, this.title, this.width / 2, 7, 0xFFFFFF);
        if (list != null && list.children().isEmpty()) {
            g.drawCenteredString(this.font, Component.translatable("softraced.config.no_results"), this.width / 2, (list.getTop() + list.getBottom()) / 2, 0xA0A0A0);
        }
        if (!status.isEmpty()) g.drawCenteredString(this.font, this.font.plainSubstrByWidth(status, this.width - 12), this.width / 2, this.height - 40, 0xA0A0A0);
    }

    @Override
    public void onClose() { this.minecraft.setScreen(parent); }

    @Override
    public boolean isPauseScreen() { return false; }

    // ------------------------------------------------------------------ option list
    private final class OptionList extends net.minecraft.client.gui.components.ContainerObjectSelectionList<OptionList.OptionEntry> {
        OptionList(Minecraft mc, int width, int height, int top, int bottom, int itemHeight) {
            super(mc, width, height, top, bottom, itemHeight);
            this.setRenderBackground(false);
            this.setRenderTopAndBottom(false);
        }

        void clear() { this.clearEntries(); }
        int add(OptionList.OptionEntry e) { return this.addEntry(e); }

        @Override public int getRowWidth() { return Math.min(420, this.width - 16); }
        @Override protected int getScrollbarPosition() { return this.getRowLeft() + this.getRowWidth() + 4; }

    private final class OptionEntry extends net.minecraft.client.gui.components.ContainerObjectSelectionList.Entry<OptionEntry> {
        private final Option option;
        private final Button valueButton;
        private final Button resetButton;

        OptionEntry(Option option) {
            this.option = option;
            this.valueButton = Button.builder(Component.literal(model.valueText(option)), b -> {
                model.step(option);
                refreshButtons();
            }).bounds(0, 0, 110, 20).build();
            this.resetButton = Button.builder(Component.translatable("softraced.config.reset"), b -> {
                model.reset(option);
                refreshButtons();
            }).bounds(0, 0, 46, 20).tooltip(net.minecraft.client.gui.components.Tooltip.create(Component.translatable("softraced.config.reset.tooltip"))).build();
            refreshButtons();
        }

        private void refreshButtons() {
            boolean locked = model.isPackControlled(option);
            MutableComponent v = Component.literal(model.valueText(option));
            if (locked) v = v.append(Component.translatable("softraced.config.pack_controlled")).withStyle(ChatFormatting.GRAY);
            valueButton.setMessage(v);
            valueButton.active = !locked;
            resetButton.active = !locked && !model.isDefault(option);
        }

        private Component tooltip() {
            return Component.empty()
                    .append(optionName(option).copy().withStyle(ChatFormatting.YELLOW)).append("\n")
                    .append(optionDescription(option).copy().withStyle(ChatFormatting.GRAY)).append("\n")
                    .append(Component.translatable("softraced.config.default", model.defaultText(option)).withStyle(ChatFormatting.DARK_GRAY))
                    .append(model.isPackControlled(option)
                            ? Component.literal("\n").append(Component.translatable("softraced.config.pack_controlled.tooltip").withStyle(ChatFormatting.GOLD))
                            : Component.empty());
        }

        @Override
        public void render(GuiGraphics g, int index, int top, int left, int width, int height, int mouseX, int mouseY, boolean hovered, float partialTick) {
            int resetW = 46, valueW = 110, gap = 4;
            int resetX = left + width - resetW;
            int valueX = resetX - gap - valueW;
            int y = top + 2;
            valueButton.setX(valueX); valueButton.setY(y); valueButton.setWidth(valueW);
            resetButton.setX(resetX); resetButton.setY(y); resetButton.setWidth(resetW);

            MutableComponent name = optionName(option).copy();
            if (!model.isDefault(option)) name = name.withStyle(ChatFormatting.ITALIC);
            String label = font.plainSubstrByWidth(name.getString(), Math.max(10, valueX - left - 8));
            g.drawString(font, label, left + 4, top + (height - 8) / 2, model.isPackControlled(option) ? 0xA0A0A0 : 0xFFFFFF, false);

            valueButton.render(g, mouseX, mouseY, partialTick);
            resetButton.render(g, mouseX, mouseY, partialTick);

            if (hovered && mouseX >= left && mouseX < valueX) {
                setTooltipForNextRenderPass(tooltip());
            }
        }

        @Override
        public boolean mouseClicked(double mouseX, double mouseY, int button) {
            if (valueButton.mouseClicked(mouseX, mouseY, button)) return true;
            if (resetButton.mouseClicked(mouseX, mouseY, button)) return true;
            return false;
        }

        @Override
        public boolean mouseReleased(double mouseX, double mouseY, int button) {
            valueButton.mouseReleased(mouseX, mouseY, button);
            resetButton.mouseReleased(mouseX, mouseY, button);
            return false;
        }

        @Override
        public List<? extends net.minecraft.client.gui.narration.NarratableEntry> narratables() {
            return List.of(valueButton, resetButton);
        }

        @Override
        public List<? extends net.minecraft.client.gui.components.events.GuiEventListener> children() {
            return List.of(valueButton, resetButton);
        }
    }
    }

    /** Literal labels for the Wave 8B quality-preset rows (no language-file dependency). */
    static String literalName(String id) {
        return switch (id) {
            case "quality_preset" -> "Quality Preset";
            case "lighting_scale" -> "Lighting Resolution Scale";
            case "restir_preset" -> "ReSTIR Quality";
            case "memory_budget" -> "Memory Budget (MB)";
            case "enchanted_item_light" -> "Enchanted Item Light Strength";
            default -> null;
        };
    }

    static String literalDescription(String id) {
        return switch (id) {
            case "quality_preset" -> "Low: 50% lighting, BASIC ReSTIR, 1 worker, 32 MB. Medium: 75%, Balanced ReSTIR, auto workers, 64 MB. High: 100%, Photonics ReSTIR parity, 4 workers, 128 MB. Editing a coupled option switches to Custom.";
            case "lighting_scale" -> "Lighting resolution targeted by the quality preset. Changing it switches the preset to Custom.";
            case "restir_preset" -> "ReSTIR quality targeted by the preset: BASIC / Lightweight, Balanced ReSTIR, or Photonics ReSTIR parity.";
            case "memory_budget" -> "Caps queued section snapshots and staged SSBO upload bytes (16-256 MB).";
            case "enchanted_item_light" -> "Scales the violet glint light of enchanted held and offhand items from 0.00 (off) to 2.00 in steps of 0.25. 1.00 is the default. Independent of the quality preset.";
            default -> null;
        };
    }

    static Component optionName(Option option) {
        String literal = literalName(option.id);
        return literal != null ? Component.literal(literal) : Component.translatable(option.nameKey());
    }

    static Component optionDescription(Option option) {
        String literal = literalDescription(option.id);
        return literal != null ? Component.literal(literal) : Component.translatable(option.descriptionKey());
    }
}
