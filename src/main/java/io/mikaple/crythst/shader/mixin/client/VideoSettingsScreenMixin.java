package io.mikaple.crythst.shader.mixin.client;

import io.mikaple.crythst.shader.ui.ShaderPackScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.OptionsList;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.VideoSettingsScreen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Adds a "Shaders" section with a button opening the shader pack screen to
 * the vanilla video settings screen.
 */
@Mixin(VideoSettingsScreen.class)
public abstract class VideoSettingsScreenMixin {
    @Inject(method = "addOptions", at = @At("TAIL"))
    private void crythst$addShaderPackOptions(CallbackInfo ci) {
        OptionsList list = ((OptionsSubScreenAccessor) this).crythstShader$getList();
        if (list == null) {
            return;
        }
        Screen parent = (Screen) (Object) this;
        list.addHeader(Component.translatable("options.crythst_shader.header"));
        Button button = Button.builder(
                        Component.translatable("options.crythst_shader.button"),
                        pressed -> Minecraft.getInstance().gui.setScreen(
                                new ShaderPackScreen(parent)))
                .width(310)
                .build();
        list.addBig(button);
    }
}
