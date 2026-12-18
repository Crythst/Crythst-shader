package io.mikaple.crythst.shader.config;

import io.mikaple.crythst.api.config.ConfigFile;
import io.mikaple.crythst.shader.CrythstShader;
import net.fabricmc.loader.api.FabricLoader;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Persistent configuration for Crythst Shader.
 *
 * <p>Mirrors Iris' model: one active pack id (empty string means "Off"), plus
 * per-pack option values that are fed into the shader preprocessor as
 * {@code #define}s and into the shader pack settings screen.</p>
 */
public final class ShaderConfig {
    /** Selected shader pack id, or empty for no shaders. */
    public String selectedPack = "";
    /** Master switch; when false the pack is discovered but never applied. */
    public boolean enabled = true;
    /** Automatically start asynchronous compilation after joining a world. */
    public boolean autoCompileOnJoin = true;
    /** Start compilation on client startup when a pack is already selected. */
    public boolean compileOnStartup = true;
    /** 0 selects the automatic worker count. */
    public int maxCompileThreads = 0;
    /** Cache directory relative to the Crythst Shader data directory. */
    public String cacheDirectory = "cache";
    /** Per-pack option overrides: pack id -> option name -> value. */
    public Map<String, Map<String, String>> packOptions = new LinkedHashMap<>();
    /** Apply compiled shaders to the level renderer. */
    public boolean applyInGame = true;

    private static volatile ShaderConfig current;

    public static Path dataDirectory() {
        try {
            return FabricLoader.getInstance().getConfigDir().resolve(CrythstShader.MOD_ID);
        } catch (Throwable ignored) {
            // Plain unit tests run without Fabric Loader; keep paths usable there.
            return Path.of(System.getProperty("java.io.tmpdir", "."), CrythstShader.MOD_ID);
        }
    }

    public static Path shaderPacksDirectory() {
        try {
            return FabricLoader.getInstance().getGameDir().resolve("shaderpacks");
        } catch (Throwable ignored) {
            return dataDirectory().resolve("shaderpacks");
        }
    }

    public static ConfigFile<ShaderConfig> file() {
        return ConfigFile.of(dataDirectory().resolve("config.json"), ShaderConfig.class,
                ShaderConfig::new).withSanitizer(ShaderConfig::sanitize);
    }

    public static synchronized ShaderConfig load() {
        if (current == null) {
            current = file().load();
        }
        return current;
    }

    public static ShaderConfig get() {
        return load();
    }

    public static synchronized void save(ShaderConfig config) {
        current = sanitize(config);
        ConfigFile<ShaderConfig> file = file();
        file.load();
        file.set(current);
        file.save();
    }

    public Path cacheDirectory() {
        Path base = dataDirectory();
        String configured = cacheDirectory == null || cacheDirectory.isBlank()
                ? "cache" : cacheDirectory.trim();
        Path resolved = Path.of(configured);
        return resolved.isAbsolute() ? resolved.normalize() : base.resolve(resolved).normalize();
    }

    public String option(String packId, String name, String fallback) {
        Map<String, String> values = packOptions == null ? null : packOptions.get(packId);
        if (values == null) {
            return fallback;
        }
        String value = values.get(name);
        return value == null ? fallback : value;
    }

    public void setOption(String packId, String name, String value) {
        if (packOptions == null) {
            packOptions = new LinkedHashMap<>();
        }
        packOptions.computeIfAbsent(packId, ignored -> new LinkedHashMap<>()).put(name, value);
    }

    public void clearOptions(String packId) {
        if (packOptions != null) {
            packOptions.remove(packId);
        }
    }

    private static ShaderConfig sanitize(ShaderConfig config) {
        if (config == null) {
            return new ShaderConfig();
        }
        if (config.selectedPack == null) {
            config.selectedPack = "";
        }
        config.selectedPack = config.selectedPack.trim();
        if (config.cacheDirectory == null || config.cacheDirectory.isBlank()) {
            config.cacheDirectory = "cache";
        }
        if (config.maxCompileThreads < 0) {
            config.maxCompileThreads = 0;
        }
        if (config.packOptions == null) {
            config.packOptions = new LinkedHashMap<>();
        }
        return config;
    }
}
