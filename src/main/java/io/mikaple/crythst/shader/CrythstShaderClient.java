package io.mikaple.crythst.shader;

import com.mojang.blaze3d.platform.InputConstants;
import io.mikaple.crythst.shader.compile.AsyncShaderCompiler;
import io.mikaple.crythst.shader.config.ShaderConfig;
import io.mikaple.crythst.shader.pack.ShaderPack;
import io.mikaple.crythst.shader.pack.ShaderPackDiscoverer;
import io.mikaple.crythst.shader.render.ShaderRenderBridge;
import io.mikaple.crythst.shader.ui.CompileProgressHud;
import io.mikaple.crythst.shader.ui.ShaderPackScreen;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Client entrypoint: Iris-style shader pack UI, automatic asynchronous
 * compilation on world join, progress HUD and the Vulkan render bridge.
 */
public final class CrythstShaderClient implements ClientModInitializer {
    public static final KeyMapping.Category KEY_CATEGORY =
            KeyMapping.Category.register(Identifier.fromNamespaceAndPath(
                    CrythstShader.MOD_ID, "main"));
    // Default bindings mirror Iris: R reload, K toggle shaders, O shader pack selection,
    // unbound wireframe toggle.
    private static final KeyMapping RELOAD_SHADERS = KeyMappingHelper.registerKeyMapping(
            new KeyMapping("key.crythst_shader.reload", InputConstants.Type.KEYBOARD,
                    InputConstants.KEY_R, KEY_CATEGORY));
    private static final KeyMapping TOGGLE_SHADERS = KeyMappingHelper.registerKeyMapping(
            new KeyMapping("key.crythst_shader.toggleShaders", InputConstants.Type.KEYBOARD,
                    InputConstants.KEY_K, KEY_CATEGORY));
    private static final KeyMapping SHADER_PACK_SELECTION = KeyMappingHelper.registerKeyMapping(
            new KeyMapping("key.crythst_shader.shaderPackSelection", InputConstants.Type.KEYBOARD,
                    InputConstants.KEY_O, KEY_CATEGORY));
    private static final KeyMapping WIREFRAME = KeyMappingHelper.registerKeyMapping(
            new KeyMapping("key.crythst_shader.wireframe", InputConstants.Type.KEYBOARD,
                    InputConstants.UNKNOWN.getValue(), KEY_CATEGORY));
    private static final AtomicBoolean WORLD_COMPILE_STARTED = new AtomicBoolean();

    @Override
    public void onInitializeClient() {
        ShaderConfig config = ShaderConfig.load();
        ShaderRenderBridge.register();
        CompileProgressHud.register();

        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> {
            WORLD_COMPILE_STARTED.set(false);
            ShaderConfig latest = ShaderConfig.load();
            if (latest.enabled && latest.autoCompileOnJoin) {
                startCompilationForSelectedPack(latest, "world join", false);
            }
        });
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) ->
                WORLD_COMPILE_STARTED.set(false));

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (SHADER_PACK_SELECTION.consumeClick()) {
                openShaderPackScreen(client);
            }
            while (TOGGLE_SHADERS.consumeClick()) {
                ShaderConfig latest = ShaderConfig.load();
                latest.enabled = !latest.enabled;
                ShaderConfig.save(latest);
                if (client.player != null) {
                    client.player.sendOverlayMessage(Component.translatable(latest.enabled
                            ? "crythst_shader.shaders.enabled" : "crythst_shader.shaders.disabled"));
                }
                if (latest.enabled) {
                    startCompilationForSelectedPack(latest, "toggle keybind", false);
                } else {
                    ShaderRenderBridge.runtime().releaseActive();
                }
            }
            while (RELOAD_SHADERS.consumeClick()) {
                ShaderConfig latest = ShaderConfig.load();
                startCompilationForSelectedPack(latest, "reload keybind", true);
                if (client.player != null) {
                    client.player.sendOverlayMessage(
                            Component.translatable("crythst_shader.shaders.reloaded"));
                }
            }
            while (WIREFRAME.consumeClick()) {
                boolean next = !ShaderRenderBridge.runtime().isWireframeEnabled();
                ShaderRenderBridge.runtime().setWireframeEnabled(next);
                ShaderRenderBridge.runtime().releaseActive();
                if (client.player != null) {
                    client.player.sendOverlayMessage(Component.translatable(next
                            ? "crythst_shader.wireframe.on" : "crythst_shader.wireframe.off"));
                }
            }
            // Fallback: some launchers/world loaders do not fire JOIN before the
            // first tick with a live level; start exactly once when the level appears.
            if (client.level != null && client.player != null
                    && WORLD_COMPILE_STARTED.compareAndSet(false, true)) {
                ShaderConfig latest = ShaderConfig.load();
                if (latest.enabled && latest.autoCompileOnJoin) {
                    startCompilationForSelectedPack(latest, "level ready", false);
                }
            }
        });

        if (config.enabled && config.compileOnStartup && !config.selectedPack.isBlank()) {
            startCompilationForSelectedPack(config, "startup", false);
        }
        CrythstShader.LOGGER.info("Crythst Shader client initialised (selected pack: {})",
                config.selectedPack.isBlank() ? "<off>" : config.selectedPack);
    }

    private static void openShaderPackScreen(Minecraft client) {
        var current = client.gui.screen();
        client.gui.setScreen(new ShaderPackScreen(current));
    }

    /** Starts async compilation for the pack selected in the config, if any. */
    public static void startCompilationForSelectedPack(ShaderConfig config, String reason, boolean force) {
        if (config.selectedPack == null || config.selectedPack.isBlank()) {
            return;
        }
        Path folder = ShaderConfig.shaderPacksDirectory();
        List<ShaderPack> packs = ShaderPackDiscoverer.discover(folder);
        ShaderPack pack = ShaderPackDiscoverer.findById(packs, config.selectedPack);
        if (pack == null) {
            CrythstShader.LOGGER.warn("Selected shader pack '{}' was not found in {}",
                    config.selectedPack, folder);
            return;
        }
        CrythstShader.LOGGER.info("Starting asynchronous shader compilation for '{}' ({})",
                pack.id(), reason);
        AsyncShaderCompiler.get().compileAsync(pack, config, force);
    }
}
