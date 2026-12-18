package io.mikaple.crythst.shader.ui;

import io.mikaple.crythst.shader.compile.AsyncShaderCompiler;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElement;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

/**
 * Small top-left HUD overlay showing async shader compilation progress and
 * recent failures.
 */
public final class CompileProgressHud implements HudElement {
    private static final Identifier ID = Identifier.fromNamespaceAndPath(
            "crythst_shader", "compile_progress");
    private static final long FAILED_DISPLAY_MILLIS = 10_000L;

    public static void register() {
        HudElementRegistry.addLast(ID, new CompileProgressHud());
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics) {
        AsyncShaderCompiler.CompileStatus status = AsyncShaderCompiler.get().currentStatus();
        if (status == null) {
            return;
        }
        AsyncShaderCompiler.State state = status.state();
        long now = System.currentTimeMillis();
        boolean running = state == AsyncShaderCompiler.State.RUNNING;
        boolean failed = state == AsyncShaderCompiler.State.FAILED
                && status.endTimeMillis() > 0
                && now - status.endTimeMillis() <= FAILED_DISPLAY_MILLIS;
        if (!running && !failed) {
            return;
        }
        Font font = Minecraft.getInstance().font;
        int x = 6;
        int y = 6;
        int width = 180;
        int height = running ? 32 : 22;
        graphics.fill(x, y, x + width, y + height, 0xA8000000);
        graphics.outline(x, y, width, height, 0x80FFFFFF);
        if (running) {
            String text = Component.translatable("crythst_shader.shader_packs.status.compiling").getString()
                    + " " + status.completedStages() + "/" + status.totalStages();
            if (status.cachedStages() > 0) {
                text += " (" + status.cachedStages() + " cached)";
            }
            text = font.plainSubstrByWidth(text, width - 8);
            graphics.text(font, text, x + 4, y + 4, 0xFFFFFFFF);
            int barX = x + 4;
            int barY = y + height - 10;
            int barWidth = width - 8;
            int barHeight = 4;
            graphics.fill(barX, barY, barX + barWidth, barY + barHeight, 0xFF404040);
            double progress = Math.max(0.0, Math.min(1.0, status.progress()));
            int filled = (int) Math.round(barWidth * progress);
            if (filled > 0) {
                graphics.fill(barX, barY, barX + filled, barY + barHeight, 0xFFFFC94D);
            }
        } else {
            String text = Component.translatable("crythst_shader.shader_packs.status.error").getString();
            String error = status.lastError();
            if (error != null && !error.isBlank()) {
                String firstLine = error.strip().lines().findFirst().orElse("");
                if (!firstLine.isEmpty()) {
                    text += ": " + firstLine;
                }
            }
            text = font.plainSubstrByWidth(text, width - 8);
            graphics.text(font, text, x + 4, y + 7, 0xFFFF5555);
        }
    }
}
