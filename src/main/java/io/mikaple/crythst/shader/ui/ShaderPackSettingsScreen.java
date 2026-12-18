package io.mikaple.crythst.shader.ui;

import io.mikaple.crythst.shader.compile.AsyncShaderCompiler;
import io.mikaple.crythst.shader.config.ShaderConfig;
import io.mikaple.crythst.shader.pack.ShaderPack;
import io.mikaple.crythst.shader.pack.ShaderProperties;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ObjectSelectionList;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Per-pack option editor opened from {@link ShaderPackScreen}.
 */
public final class ShaderPackSettingsScreen extends Screen {
    private final Screen lastScreen;
    private final ShaderPack pack;
    private final List<ShaderProperties.ShaderOption> options = new ArrayList<>();
    private final List<ShaderProperties.ShaderProfile> profiles = new ArrayList<>();
    private final Map<String, String> working = new LinkedHashMap<>();
    private String workingProfile = "";
    private OptionList list;
    private int listWidth = 320;
    private int commentY;

    public ShaderPackSettingsScreen(Screen lastScreen, ShaderPack pack) {
        super(Component.literal(
                Component.translatable("crythst_shader.options.title").getString()
                        + " - " + pack.name()));
        this.lastScreen = lastScreen;
        this.pack = pack;
        ShaderConfig config = ShaderConfig.get();
        for (ShaderProperties.ShaderOption option : pack.properties().options()) {
            if (option.kind() == ShaderProperties.ShaderOption.Kind.PROFILE) {
                continue;
            }
            this.options.add(option);
            String fallback = option.defaultValue() == null ? "" : option.defaultValue();
            String value = config.option(pack.id(), option.name(), fallback);
            this.working.put(option.name(), value == null ? fallback : value);
        }
        this.profiles.addAll(pack.properties().profiles().values());
        if (!this.profiles.isEmpty()) {
            String configured = config.option(pack.id(), "__profile__",
                    pack.properties().defaultProfile());
            boolean found = false;
            for (ShaderProperties.ShaderProfile profile : this.profiles) {
                if (profile.name().equals(configured)) {
                    found = true;
                    break;
                }
            }
            this.workingProfile = found ? configured : this.profiles.getFirst().name();
        }
    }

    @Override
    protected void init() {
        int gap = 8;
        int buttonY = this.height - 28;
        this.commentY = buttonY - 12;
        int listTop = 32;
        int listHeight = Math.max(40, this.commentY - 4 - listTop);
        this.listWidth = Math.max(80, Math.min(360, this.width - 60));
        int listX = (this.width - this.listWidth) / 2;

        OptionList newList = new OptionList(this.listWidth, listHeight, listTop, 24);
        this.list = this.addRenderableWidget(newList);
        List<OptionEntry> entries = new ArrayList<>();
        if (!this.profiles.isEmpty()) {
            entries.add(new OptionEntry(this.profiles.getFirst().name()));
        }
        for (ShaderProperties.ShaderOption option : this.options) {
            entries.add(new OptionEntry(option));
        }
        newList.replaceEntries(entries);
        newList.updateSizeAndPosition(this.listWidth, listHeight, listX, listTop);

        int buttonWidth = Math.max(20, Math.min(150,
                (Math.max(40, this.width - 20) - gap * 2) / 3));
        int total = buttonWidth * 3 + gap * 2;
        int startX = (this.width - total) / 2;
        Button applyButton = Button.builder(
                        Component.translatable("crythst_shader.options.apply"),
                        button -> this.apply())
                .pos(startX, buttonY)
                .width(buttonWidth)
                .build();
        this.addRenderableWidget(applyButton);
        Button resetButton = Button.builder(
                        Component.translatable("crythst_shader.options.reset"),
                        button -> this.resetDefaults())
                .pos(startX + buttonWidth + gap, buttonY)
                .width(buttonWidth)
                .build();
        this.addRenderableWidget(resetButton);
        Button cancelButton = Button.builder(
                        Component.translatable("crythst_shader.options.cancel"),
                        button -> this.cancel())
                .pos(startX + 2 * (buttonWidth + gap), buttonY)
                .width(buttonWidth)
                .build();
        this.addRenderableWidget(cancelButton);
    }

    private void onOptionClicked(OptionEntry entry, double mouseX) {
        if (entry.profileEntry) {
            if (this.profiles.isEmpty()) {
                return;
            }
            int current = 0;
            for (int i = 0; i < this.profiles.size(); i++) {
                if (this.profiles.get(i).name().equals(this.workingProfile)) {
                    current = i;
                    break;
                }
            }
            ShaderProperties.ShaderProfile next =
                    this.profiles.get((current + 1) % this.profiles.size());
            this.workingProfile = next.name();
            for (Map.Entry<String, String> override : next.values().entrySet()) {
                if (this.working.containsKey(override.getKey())) {
                    this.working.put(override.getKey(), override.getValue());
                }
            }
            return;
        }
        ShaderProperties.ShaderOption option = entry.option;
        String fallback = option.defaultValue() == null ? "" : option.defaultValue();
        String current = this.working.getOrDefault(option.name(), fallback);
        if (option.kind() == ShaderProperties.ShaderOption.Kind.SLIDER) {
            double min = option.min();
            double max = option.max();
            if (max <= min) {
                return;
            }
            double usable = Math.max(1, entry.getContentWidth());
            double fraction = Math.max(0.0,
                    Math.min(1.0, (mouseX - entry.getContentX()) / usable));
            double raw = min + fraction * (max - min);
            double step = option.step();
            if (step > 0.0) {
                raw = min + Math.round((raw - min) / step) * step;
            }
            raw = Math.max(min, Math.min(max, raw));
            this.working.put(option.name(), formatNumber(raw));
        } else {
            List<String> values = option.values();
            if (values == null || values.isEmpty()) {
                values = List.of("true", "false");
            }
            int index = values.indexOf(current);
            String next = values.get((index + 1) % values.size());
            this.working.put(option.name(), next);
        }
    }

    private void apply() {
        ShaderConfig config = ShaderConfig.get();
        for (ShaderProperties.ShaderOption option : this.options) {
            String fallback = option.defaultValue() == null ? "" : option.defaultValue();
            String value = this.working.getOrDefault(option.name(), fallback);
            config.setOption(this.pack.id(), option.name(), value == null ? fallback : value);
        }
        if (!this.profiles.isEmpty()) {
            config.setOption(this.pack.id(), "__profile__", this.workingProfile);
        }
        ShaderConfig.save(config);
        if (this.pack.id().equals(config.selectedPack)) {
            AsyncShaderCompiler.get().compileAsync(this.pack, config, false);
        }
        this.minecraft.gui.setScreen(this.lastScreen);
    }

    private void resetDefaults() {
        if (!this.profiles.isEmpty()) {
            this.workingProfile = this.pack.properties().defaultProfile();
            for (ShaderProperties.ShaderProfile profile : this.profiles) {
                if (profile.name().equals(this.workingProfile)) {
                    this.working.putAll(profile.values());
                    break;
                }
            }
        }
        for (ShaderProperties.ShaderOption option : this.options) {
            this.working.put(option.name(),
                    option.defaultValue() == null ? "" : option.defaultValue());
        }
    }

    private void cancel() {
        this.minecraft.gui.setScreen(this.lastScreen);
    }

    @Override
    public void onClose() {
        this.cancel();
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics) {
        super.extractRenderState(graphics);
        graphics.centeredText(this.font, this.title, this.width / 2, 12, 0xFFFFFFFF);
        OptionEntry entry = null;
        if (this.list != null) {
            entry = this.list.hoveredEntry();
            if (entry == null) {
                entry = this.list.getSelected();
            }
        }
        if (entry != null && entry.option != null) {
            String comment = entry.option.comment();
            if (comment != null && !comment.isBlank()) {
                String shown = this.font.plainSubstrByWidth(comment.strip(),
                        Math.max(40, this.width - 24));
                int x = Math.max(4, (this.width - this.listWidth) / 2 + 4);
                graphics.text(this.font, shown, x, this.commentY, 0xFFAAAAAA);
            }
        }
    }

    private static String displayValue(String value) {
        if (value == null) {
            return "";
        }
        if (value.equalsIgnoreCase("true")) {
            return Component.translatable("crythst_shader.options.true").getString();
        }
        if (value.equalsIgnoreCase("false")) {
            return Component.translatable("crythst_shader.options.false").getString();
        }
        return value;
    }

    private static String formatNumber(double value) {
        if (Math.abs(value - Math.rint(value)) < 1e-6) {
            return Long.toString(Math.round(value));
        }
        String text = String.format(Locale.ROOT, "%.4f", value);
        int end = text.length();
        while (end > 0 && text.charAt(end - 1) == '0') {
            end--;
        }
        if (end > 0 && text.charAt(end - 1) == '.') {
            end--;
        }
        return text.substring(0, end);
    }

    private final class OptionList extends ObjectSelectionList<OptionEntry> {
        OptionList(int width, int height, int y, int itemHeight) {
            super(ShaderPackSettingsScreen.this.minecraft, width, height, y, itemHeight);
            this.centerListVertically = false;
        }

        @Override
        public int getRowWidth() {
            return Math.max(80, Math.min(320, this.getWidth() - 12));
        }

        OptionEntry hoveredEntry() {
            return this.getHovered();
        }
    }

    private final class OptionEntry extends ObjectSelectionList.Entry<OptionEntry> {
        private final ShaderProperties.ShaderOption option;
        private final boolean profileEntry;

        OptionEntry(ShaderProperties.ShaderOption option) {
            this.option = option;
            this.profileEntry = false;
        }

        OptionEntry(String profileName) {
            this.option = null;
            this.profileEntry = true;
        }

        @Override
        public void extractContent(GuiGraphicsExtractor graphics, boolean hovered) {
            Font font = Minecraft.getInstance().font;
            boolean selected = ShaderPackSettingsScreen.this.list != null
                    && ShaderPackSettingsScreen.this.list.getSelected() == this;
            int labelColor = selected ? 0xFFFFFF55 : (hovered ? 0xFFFFFFFF : 0xFFDDDDDD);
            int valueColor = selected ? 0xFFFFFFFF : 0xFFFFE08A;
            String value;
            String display;
            String label;
            if (this.profileEntry) {
                value = ShaderPackSettingsScreen.this.workingProfile;
                display = value;
                label = Component.translatable("crythst_shader.options.profile").getString();
            } else {
                String fallback = this.option.defaultValue() == null
                        ? "" : this.option.defaultValue();
                value = ShaderPackSettingsScreen.this.working.getOrDefault(
                        this.option.name(), fallback);
                display = displayValue(value);
                label = this.option.label() == null || this.option.label().isBlank()
                        ? this.option.name() : this.option.label();
            }
            int textY = this.getContentYMiddle() - 4;
            int left = this.getContentX();
            int right = this.getContentRight();
            int valueWidth = font.width(display);
            int valueX = right - valueWidth;
            graphics.text(font, display, valueX, textY, valueColor);
            int maxLabelWidth = valueX - left - 8;
            String shownLabel = font.plainSubstrByWidth(label, Math.max(8, maxLabelWidth));
            graphics.text(font, shownLabel, left, textY, labelColor);

            if (!this.profileEntry && this.option.kind() == ShaderProperties.ShaderOption.Kind.SLIDER) {
                double min = this.option.min();
                double max = this.option.max();
                double fraction = 0.0;
                if (max > min) {
                    try {
                        double numeric = Double.parseDouble(value == null ? "" : value.trim());
                        fraction = Math.max(0.0, Math.min(1.0, (numeric - min) / (max - min)));
                    } catch (NumberFormatException ignored) {
                        fraction = 0.0;
                    }
                }
                int barY = this.getContentBottom() - 2;
                graphics.fill(left, barY, right, barY + 1, 0x60FFFFFF);
                int fillEnd = left + (int) Math.round((right - left) * fraction);
                if (fillEnd > left) {
                    graphics.fill(left, barY, fillEnd, barY + 1, 0xFFFFC94D);
                }
            }
        }

        @Override
        public Component getNarration() {
            if (this.profileEntry) {
                return Component.literal("Profile: " + ShaderPackSettingsScreen.this.workingProfile);
            }
            String fallback = this.option.defaultValue() == null
                    ? "" : this.option.defaultValue();
            String value = ShaderPackSettingsScreen.this.working.getOrDefault(
                    this.option.name(), fallback);
            String label = this.option.label() == null || this.option.label().isBlank()
                    ? this.option.name() : this.option.label();
            return Component.literal(label + ": " + displayValue(value));
        }

        @Override
        public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
            if (!event.isLeftMouse()) {
                return false;
            }
            if (ShaderPackSettingsScreen.this.list != null) {
                ShaderPackSettingsScreen.this.list.setSelected(this);
                ShaderPackSettingsScreen.this.list.setFocused(this);
            }
            ShaderPackSettingsScreen.this.onOptionClicked(this, event.x());
            return true;
        }
    }
}
