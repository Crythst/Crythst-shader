package io.mikaple.crythst.shader.ui;

import com.mojang.blaze3d.Blaze3D;
import io.mikaple.crythst.shader.CrythstShader;
import io.mikaple.crythst.shader.compile.AsyncShaderCompiler;
import io.mikaple.crythst.shader.config.ShaderConfig;
import io.mikaple.crythst.shader.pack.PackFormat;
import io.mikaple.crythst.shader.pack.ShaderPack;
import io.mikaple.crythst.shader.pack.ShaderPackDiscoverer;
import io.mikaple.crythst.shader.pack.ShaderProperties;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ObjectSelectionList;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Iris-style shader pack selection screen.
 */
public final class ShaderPackScreen extends Screen {
    private final Screen lastScreen;
    private final List<ShaderPack> packs = new ArrayList<>();
    private String selectedId;
    private PackList list;
    private PackEntry selectedEntry;
    private Button settingsButton;
    private int listWidth = 320;
    private int descriptionY;
    private int statusY;

    public ShaderPackScreen(Screen lastScreen) {
        super(Component.translatable("crythst_shader.shader_packs.title"));
        this.lastScreen = lastScreen;
        String applied = ShaderConfig.get().selectedPack;
        this.selectedId = applied == null ? "" : applied.trim();
    }

    @Override
    protected void init() {
        this.packs.clear();
        this.packs.addAll(ShaderPackDiscoverer.discover(ShaderConfig.shaderPacksDirectory()));

        int gap = 8;
        int footerRow2Y = this.height - 26;
        int footerRow1Y = footerRow2Y - 24;
        this.statusY = footerRow1Y - 12;
        this.descriptionY = this.statusY - 22;
        int listTop = 32;
        int listBottom = this.descriptionY - 6;
        int listHeight = Math.max(40, listBottom - listTop);
        this.listWidth = Math.max(80, Math.min(360, this.width - 60));
        int listX = (this.width - this.listWidth) / 2;

        PackList newList = new PackList(this.listWidth, listHeight, listTop, 24);
        this.list = this.addRenderableWidget(newList);

        List<PackEntry> entries = new ArrayList<>();
        PackEntry offEntry = new PackEntry(null);
        entries.add(offEntry);
        for (ShaderPack pack : this.packs) {
            entries.add(new PackEntry(pack));
        }
        newList.replaceEntries(entries);
        newList.updateSizeAndPosition(this.listWidth, listHeight, listX, listTop);

        int row1Width = Math.max(20, Math.min(150,
                (Math.max(40, this.width - 20) - gap * 2) / 3));
        int row1Total = row1Width * 3 + gap * 2;
        int row1X = (this.width - row1Total) / 2;
        Button doneButton = Button.builder(
                        Component.translatable("crythst_shader.shader_packs.done"),
                        button -> this.applyAndClose())
                .pos(row1X, footerRow1Y)
                .width(row1Width)
                .build();
        this.addRenderableWidget(doneButton);
        this.settingsButton = Button.builder(
                        Component.translatable("crythst_shader.shader_packs.settings"),
                        button -> this.openSettings())
                .pos(row1X + row1Width + gap, footerRow1Y)
                .width(row1Width)
                .build();
        this.addRenderableWidget(this.settingsButton);
        Button cancelButton = Button.builder(
                        Component.translatable("crythst_shader.shader_packs.cancel"),
                        button -> this.cancel())
                .pos(row1X + 2 * (row1Width + gap), footerRow1Y)
                .width(row1Width)
                .build();
        this.addRenderableWidget(cancelButton);

        int row2Width = Math.max(20, Math.min(200,
                (Math.max(40, this.width - 20) - gap) / 2));
        int row2Total = row2Width * 2 + gap;
        int row2X = (this.width - row2Total) / 2;
        Button openButton = Button.builder(
                        Component.translatable("crythst_shader.shader_packs.open_folder"),
                        button -> this.openPackFolder())
                .pos(row2X, footerRow2Y)
                .width(row2Width)
                .build();
        this.addRenderableWidget(openButton);
        Button refreshButton = Button.builder(
                        Component.translatable("crythst_shader.shader_packs.refresh"),
                        button -> this.refreshPacks())
                .pos(row2X + row2Width + gap, footerRow2Y)
                .width(row2Width)
                .build();
        this.addRenderableWidget(refreshButton);

        PackEntry selected = offEntry;
        for (PackEntry entry : entries) {
            if (entry.id.equals(this.selectedId)) {
                selected = entry;
                break;
            }
        }
        if (selected == offEntry) {
            this.selectedId = "";
        }
        this.selectEntry(selected);
    }

    private void selectEntry(PackEntry entry) {
        if (entry == null) {
            return;
        }
        if (this.list != null) {
            this.list.setSelected(entry);
            this.list.setFocused(entry);
        }
        this.onSelectionChanged(entry);
    }

    private void onSelectionChanged(PackEntry entry) {
        this.selectedEntry = entry;
        this.selectedId = entry.id;
        if (this.settingsButton != null) {
            this.settingsButton.active = entry.pack != null
                    && hasConfigurableOptions(entry.pack);
        }
    }

    private static boolean hasConfigurableOptions(ShaderPack pack) {
        for (ShaderProperties.ShaderOption option : pack.properties().options()) {
            if (option.kind() != ShaderProperties.ShaderOption.Kind.PROFILE) {
                return true;
            }
        }
        return false;
    }

    private void applyAndClose() {
        ShaderConfig config = ShaderConfig.get();
        String id = this.selectedId == null ? "" : this.selectedId.trim();
        config.selectedPack = id;
        ShaderConfig.save(config);
        if (id.isEmpty()) {
            AsyncShaderCompiler compiler = AsyncShaderCompiler.get();
            AsyncShaderCompiler.CompileStatus status = compiler.currentStatus();
            if (status != null && status.state() == AsyncShaderCompiler.State.RUNNING) {
                compiler.cancel();
            }
        } else {
            ShaderPack pack = null;
            if (this.selectedEntry != null && this.selectedEntry.pack != null
                    && this.selectedEntry.pack.id().equals(id)) {
                pack = this.selectedEntry.pack;
            }
            if (pack == null) {
                pack = ShaderPackDiscoverer.findById(this.packs, id);
            }
            if (pack != null) {
                AsyncShaderCompiler.get().compileAsync(pack, config, false);
            }
        }
        this.minecraft.gui.setScreen(this.lastScreen);
    }

    private void cancel() {
        this.minecraft.gui.setScreen(this.lastScreen);
    }

    @Override
    public void onClose() {
        this.cancel();
    }

    private void openSettings() {
        if (this.selectedEntry == null || this.selectedEntry.pack == null) {
            return;
        }
        if (!hasConfigurableOptions(this.selectedEntry.pack)) {
            return;
        }
        this.minecraft.gui.setScreen(
                new ShaderPackSettingsScreen(this, this.selectedEntry.pack));
    }

    private void openPackFolder() {
        Path directory = ShaderConfig.shaderPacksDirectory();
        try {
            Files.createDirectories(directory);
            Blaze3D.openPath(directory.toAbsolutePath());
        } catch (IOException | RuntimeException error) {
            CrythstShader.LOGGER.warn("Could not open shader pack folder {}", directory, error);
        }
    }

    private void refreshPacks() {
        this.rebuildWidgets();
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics) {
        super.extractRenderState(graphics);
        graphics.centeredText(this.font, this.title, this.width / 2, 12, 0xFFFFFFFF);
        if (this.selectedEntry != null) {
            List<FormattedCharSequence> lines = this.font.split(this.selectedEntry.description,
                    Math.max(40, this.listWidth - 24));
            int maxLines = Math.min(2, lines.size());
            for (int i = 0; i < maxLines; i++) {
                graphics.centeredText(this.font, lines.get(i), this.width / 2,
                        this.descriptionY + i * 10, 0xFFCCCCCC);
            }
        }
        this.drawStatusLine(graphics);
    }

    private void drawStatusLine(GuiGraphicsExtractor graphics) {
        AsyncShaderCompiler.CompileStatus status = this.selectedId == null || this.selectedId.isEmpty()
                ? AsyncShaderCompiler.get().currentStatus()
                : AsyncShaderCompiler.get().statusForPack(this.selectedId);
        if (status == null) {
            return;
        }
        String text = null;
        int color = 0xFFFFFFFF;
        switch (status.state()) {
            case RUNNING -> {
                text = Component.translatable("crythst_shader.shader_packs.status.compiling").getString()
                        + " " + status.completedStages() + "/" + status.totalStages();
                if (status.cachedStages() > 0) {
                    text += " (" + status.cachedStages() + " cached)";
                }
                color = 0xFFFFE08A;
            }
            case DONE -> {
                text = Component.translatable("crythst_shader.shader_packs.status.ready").getString();
                color = 0xFF55FF55;
            }
            case FAILED -> {
                text = Component.translatable("crythst_shader.shader_packs.status.error").getString();
                String error = status.lastError();
                if (error != null && !error.isBlank()) {
                    String firstLine = error.strip().lines().findFirst().orElse("");
                    if (!firstLine.isEmpty()) {
                        text += ": " + firstLine;
                    }
                }
                color = 0xFFFF5555;
            }
            default -> {
            }
        }
        if (text != null) {
            String shown = this.font.plainSubstrByWidth(text, Math.max(40, this.width - 24));
            graphics.centeredText(this.font, shown, this.width / 2, this.statusY, color);
        }
    }

    private final class PackList extends ObjectSelectionList<PackEntry> {
        PackList(int width, int height, int y, int itemHeight) {
            super(ShaderPackScreen.this.minecraft, width, height, y, itemHeight);
            this.centerListVertically = false;
        }

        @Override
        public int getRowWidth() {
            return Math.max(80, Math.min(320, this.getWidth() - 12));
        }

        @Override
        protected void extractSelection(GuiGraphicsExtractor graphics, PackEntry entry, int color) {
            int x = entry.getX();
            int y = entry.getY();
            int right = x + entry.getWidth();
            int bottom = y + entry.getHeight();
            graphics.fill(x, y, right, bottom, 0xFF7AA2F7);
            graphics.fill(x + 1, y + 1, right - 1, bottom - 1, 0x802B3A55);
        }
    }

    private final class PackEntry extends ObjectSelectionList.Entry<PackEntry> {
        private final ShaderPack pack;
        private final String id;
        private final Component name;
        private final Component description;

        PackEntry(ShaderPack pack) {
            this.pack = pack;
            if (pack == null) {
                this.id = "";
                this.name = Component.translatable("crythst_shader.shader_packs.off");
                this.description = Component.translatable(
                        "crythst_shader.shader_packs.off.description");
            } else {
                this.id = pack.id();
                this.name = Component.literal(pack.name());
                String rawDescription = pack.description();
                this.description = rawDescription == null || rawDescription.isBlank()
                        ? Component.literal("") : Component.literal(rawDescription);
            }
        }

        @Override
        public void extractContent(GuiGraphicsExtractor graphics, boolean hovered) {
            Font font = Minecraft.getInstance().font;
            boolean selected = ShaderPackScreen.this.list != null
                    && ShaderPackScreen.this.list.getSelected() == this;
            int nameColor = selected ? 0xFFFFFF55 : (hovered ? 0xFFFFFFFF : 0xFFDDDDDD);
            int textY = this.getContentYMiddle() - 4;
            int left = this.getContentX();
            int right = this.getContentRight();

            boolean compiling = false;
            boolean failed = false;
            double progress = 0.0;
            AsyncShaderCompiler.CompileStatus status = this.pack == null ? null
                    : AsyncShaderCompiler.get().statusForPack(this.pack.id());
            if (this.pack != null && status != null) {
                AsyncShaderCompiler.State state = status.state();
                if (state == AsyncShaderCompiler.State.RUNNING) {
                    compiling = true;
                    progress = Math.max(0.0, Math.min(1.0, status.progress()));
                } else if (state == AsyncShaderCompiler.State.FAILED
                        || (state == AsyncShaderCompiler.State.CANCELLED
                        && status.lastError() != null && !status.lastError().isBlank())) {
                    failed = true;
                }
            }

            String tag = "";
            int tagColor = 0xFFAAAAAA;
            if (this.pack != null) {
                boolean iris = this.pack.format() == PackFormat.IRIS;
                tag = "[" + Component.translatable(iris
                        ? "crythst_shader.shader_packs.iris"
                        : "crythst_shader.shader_packs.optifine").getString() + "]";
                tagColor = iris ? 0xFFE0B84C : 0xFFAAAAAA;
            }
            int tagWidth = tag.isEmpty() ? 0 : font.width(tag);
            int tagX = right - tagWidth;

            String failedText = failed ? "Failed" : "";
            int failedWidth = failed ? font.width(failedText) : 0;
            int pctWidth = compiling ? font.width("100%") : 0;
            int statusReserve = compiling ? 60 + 3 + pctWidth + 4
                    : (failed ? failedWidth + 8 : 0);

            int nameMaxWidth = tagX - 6 - left - statusReserve;
            String shownName = font.plainSubstrByWidth(this.name.getString(),
                    Math.max(8, nameMaxWidth));
            graphics.text(font, shownName, left, textY, nameColor);
            int cursor = left + font.width(shownName) + 6;

            if (compiling) {
                int barWidth = Math.max(16, Math.min(60,
                        tagX - 4 - cursor - pctWidth - 4));
                int barY = textY + 1;
                graphics.fill(cursor, barY, cursor + barWidth, barY + 7, 0xFF404040);
                int filled = (int) Math.round(barWidth * progress);
                if (filled > 0) {
                    graphics.fill(cursor, barY, cursor + filled, barY + 7, 0xFFFFC94D);
                }
                int pct = (int) Math.round(progress * 100.0);
                graphics.text(font, pct + "%", cursor + barWidth + 3, textY, 0xFFCCCCCC);
            } else if (failed && cursor + failedWidth <= tagX - 2) {
                graphics.text(font, failedText, cursor, textY, 0xFFFF5555);
            }

            if (!tag.isEmpty()) {
                graphics.text(font, tag, tagX, textY, tagColor);
            }
        }

        @Override
        public Component getNarration() {
            return this.name;
        }

        @Override
        public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
            if (!event.isLeftMouse()) {
                return false;
            }
            selectEntry(this);
            return true;
        }
    }
}
