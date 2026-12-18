package io.mikaple.crythst.shader;

import io.mikaple.crythst.shader.compile.ShaderCompilerVersion;
import net.fabricmc.api.ModInitializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Shared entrypoint and constants for Crythst Shader.
 *
 * <p>Crythst Shader loads legacy Iris / OptiFine shader packs, lowers their
 * GLSL programs to a backend-neutral intermediate representation, compiles
 * that IR to SPIR-V for the Vulkan (RenderPearl) renderer, and caches the
 * result. Compilation runs asynchronously as soon as the player enters a
 * world.</p>
 */
public final class CrythstShader implements ModInitializer {
    public static final String MOD_ID = "crythst_shader";
    public static final String MOD_NAME = "Crythst Shader";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_NAME);
    public static final String COMPILER_VERSION = ShaderCompilerVersion.VERSION;

    @Override
    public void onInitialize() {
        LOGGER.info("Crythst Shader initialised (compiler {})", COMPILER_VERSION);
    }
}
