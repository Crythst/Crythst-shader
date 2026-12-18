package io.mikaple.crythst.shader;

import io.mikaple.crythst.shader.cache.ShaderDiskCache;
import io.mikaple.crythst.shader.compile.CompiledShaderPack;
import io.mikaple.crythst.shader.compile.CompiledStage;
import io.mikaple.crythst.shader.compile.ShaderCompiler;
import io.mikaple.crythst.shader.compile.StageProgress;
import io.mikaple.crythst.shader.config.ShaderConfig;
import io.mikaple.crythst.shader.lang.Preprocessor;
import io.mikaple.crythst.shader.pack.ProgramStage;
import io.mikaple.crythst.shader.pack.ShaderPack;
import io.mikaple.crythst.shader.pack.ShaderPackDiscoverer;
import io.mikaple.crythst.shader.pack.ShaderProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OptifineOptionsAndTargetsTest {
    @TempDir
    Path temp;

    @Test
    void parsesOptifineOptionsAndSkipsDisabledPrograms() throws Exception {
        Path packs = temp.resolve("shaderpacks");
        Path dir = packs.resolve("OptiLike");
        Files.createDirectories(dir.resolve("shaders/lang"));
        Files.writeString(dir.resolve("shaders/shaders.properties"), """
                screen = <empty> <empty> [World] [Post]
                screen.World = <empty> WAVING LEAVES shadowDistance
                screen.Post = TONEMAP BLOOM_INTENSITY
                sliders = shadowDistance BLOOM_INTENSITY
                program.composite.enabled = false
                texture.noise = image/noise.png
                texture.deferred.colortex4 = texture/cloud.bin TEXTURE_3D RGBA8 128 64 32 RGBA UNSIGNED_BYTE
                """);
        Files.writeString(dir.resolve("shaders/lang/en_US.lang"), """
                option.WAVING = Waving Plants
                option.LEAVES.comment = Leaves wave in wind
                option.TONEMAP = Tone Mapping
                option.shadowDistance = Shadow Distance
                option.BLOOM_INTENSITY = Bloom Intensity
                """);
        Files.writeString(dir.resolve("shaders/settings.glsl"), """
                #define WAVING
                //#define LEAVES
                const float shadowDistance = 192.0; // [64.0 128.0 192.0]
                #define TONEMAP uchimura // [uchimura ACES]
                #define BLOOM_INTENSITY 1.2 // [0.0 0.5 1.0 1.2]
                """);
        Files.writeString(dir.resolve("shaders/final.fsh"), """
                #version 330
                /* DRAWBUFFERS:0 */
                uniform sampler2D colortex0;
                uniform sampler2D colortex1;
                in vec2 texcoord;
                out vec4 fragColor;
                void main() {
                    vec4 c = texture(colortex0, texcoord);
                    float s = texture(colortex1, texcoord).x * 0.0;
                    fragColor = c + s;
                }
                """);
        Files.writeString(dir.resolve("shaders/final.vsh"), """
                #version 330
                in vec3 vaPosition;
                in vec2 vaUV0;
                out vec2 texcoord;
                void main() { gl_Position = vec4(vaPosition, 1.0); texcoord = vaUV0; }
                """);
        Files.writeString(dir.resolve("shaders/composite.fsh"), """
                #version 330
                /* DRAWBUFFERS:1 */
                uniform sampler2D colortex0;
                in vec2 texcoord;
                out vec4 fragColor;
                void main() { fragColor = texture(colortex0, texcoord); }
                """);
        Files.writeString(dir.resolve("shaders/composite.vsh"), """
                #version 330
                in vec3 vaPosition;
                void main() { gl_Position = vec4(vaPosition, 1.0); }
                """);

        ShaderPack pack = ShaderPackDiscoverer.discover(packs).getFirst();
        var packTextures = pack.renderTargets().textures();
        assertEquals("image/noise.png", packTextures.get("noise").path());
        assertEquals("TEXTURE_3D", packTextures.get("deferred.colortex4").type());
        assertEquals("RGBA8", packTextures.get("deferred.colortex4").format());
        assertEquals(128, packTextures.get("deferred.colortex4").width());
        ShaderProperties properties = pack.properties();
        assertEquals(5, properties.options().size());
        ShaderProperties.ShaderOption waving = properties.option("WAVING");
        assertNotNull(waving);
        assertEquals("true", waving.defaultValue());
        assertEquals(ShaderProperties.ShaderOption.Kind.BOOLEAN, waving.kind());
        assertEquals("false", properties.option("LEAVES").defaultValue());
        assertEquals("Leaves wave in wind", properties.option("LEAVES").comment());
        ShaderProperties.ShaderOption tonemap = properties.option("TONEMAP");
        assertEquals(ShaderProperties.ShaderOption.Kind.CYCLE, tonemap.kind());
        assertEquals("uchimura", tonemap.defaultValue());
        assertEquals(List.of("uchimura", "ACES"), tonemap.values());
        ShaderProperties.ShaderOption dist = properties.option("shadowDistance");
        assertEquals(ShaderProperties.ShaderOption.Kind.SLIDER, dist.kind());
        assertEquals("192", dist.defaultValue());
        assertFalse(dist.defineStyle());
        assertTrue(properties.option("BLOOM_INTENSITY").defineStyle());
        assertEquals(1.2, properties.option("BLOOM_INTENSITY").max());

        ShaderConfig config = new ShaderConfig();
        config.selectedPack = pack.id();
        config.setOption(pack.id(), "WAVING", "false");
        config.setOption(pack.id(), "LEAVES", "true");
        config.setOption(pack.id(), "TONEMAP", "ACES");
        config.setOption(pack.id(), "shadowDistance", "128.0");

        Map<String, String> defines = ShaderCompiler.buildDefines(pack, config,
                ProgramStage.FRAGMENT, "final");
        assertFalse(defines.containsKey("WAVING"));
        assertEquals("1", defines.get("LEAVES"));
        assertEquals("ACES", defines.get("TONEMAP"));
        assertEquals("128.0", defines.get("__const_shadowDistance"));

        List<StageProgress> progressEvents = new ArrayList<>();
        ShaderCompiler compiler = new ShaderCompiler(config, new ShaderDiskCache(temp.resolve("cache")));
        CompiledShaderPack result = compiler.compilePack(pack, () -> false, progressEvents::add);
        assertFalse(result.hasErrors(), () -> "errors: " + result.errors());
        assertNull(result.program("composite"), "disabled program must be skipped");
        assertNotNull(result.program("final"));
        CompiledStage finalStage = result.stage("final", ProgramStage.FRAGMENT);
        assertEquals(List.of(0), finalStage.metadata().outputTargets());
        assertEquals(2, result.totalStages());
        assertTrue(progressEvents.size() >= 2);
        assertEquals(2, progressEvents.getLast().completedStages());
        assertEquals(2, progressEvents.getLast().totalStages());
    }

    @Test
    void preprocessorLocksOptionsAndOverridesConst() throws Exception {
        Path dir = temp.resolve("pack");
        Files.createDirectories(dir.resolve("shaders"));
        Files.writeString(dir.resolve("shaders/settings.glsl"), """
                #define WAVING
                const float shadowDistance = 192.0;
                """);
        try (var source = io.mikaple.crythst.shader.pack.PackSource.directory(dir)) {
            var preprocessed = new Preprocessor(source)
                    .define("LEAVES", "1")
                    .lockMacros(List.of("WAVING", "LEAVES", "shadowDistance"))
                    .overrideConst("shadowDistance", "128.0")
                    .process("shaders/settings.glsl");
            String sourceOut = preprocessed.source();
            assertFalse(sourceOut.contains("WAVING"), "locked disabled option must stay undefined");
            assertTrue(sourceOut.contains("const float shadowDistance = 128.0"));
        }
    }

    @Test
    void parsesRenderTargetsAndMultiTargetOutputs() throws Exception {
        Path packs = temp.resolve("shaderpacks2");
        Path dir = packs.resolve("TargetsPack");
        Files.createDirectories(dir.resolve("shaders"));
        Files.writeString(dir.resolve("shaders/settings.glsl"), """
                const int colortex0Format = RGBA16F;
                const int colortex1Format = RGBA8;
                const vec4 colortex0ClearColor = vec4(0.1, 0.2, 0.3, 1.0);
                const bool colortex1Clear = false;
                """);
        Files.writeString(dir.resolve("shaders/composite.fsh"), """
                #version 330
                /* RENDERTARGETS: 0,1 */
                uniform sampler2D colortex0;
                in vec2 texcoord;
                layout(location = 0) out vec4 out0;
                layout(location = 1) out vec4 out1;
                void main() {
                    vec4 c = texture(colortex0, texcoord);
                    out0 = c;
                    out1 = vec4(c.rgb * 0.5, 1.0);
                }
                """);
        Files.writeString(dir.resolve("shaders/composite.vsh"), """
                #version 330
                in vec3 vaPosition;
                in vec2 vaUV0;
                out vec2 texcoord;
                void main() { gl_Position = vec4(vaPosition, 1.0); texcoord = vaUV0; }
                """);
        ShaderPack pack = ShaderPackDiscoverer.discover(packs).getFirst();
        var targets = pack.renderTargets();
        assertEquals("RGBA16F", targets.target(0).format());
        assertEquals("RGBA8", targets.target(1).format());
        assertTrue(targets.target(0).clear());
        assertFalse(targets.target(1).clear());
        assertEquals(0.1f, targets.target(0).clearColor()[0], 0.0001f);
        assertEquals(1.0f, targets.target(0).clearColor()[2] + 0.7f, 0.0001f);

        ShaderConfig config = new ShaderConfig();
        config.selectedPack = pack.id();
        ShaderCompiler compiler = new ShaderCompiler(config, new ShaderDiskCache(temp.resolve("cache2")));
        CompiledShaderPack result = compiler.compilePack(pack);
        assertFalse(result.hasErrors(), () -> "errors: " + result.errors());
        CompiledStage composite = result.stage("composite", ProgramStage.FRAGMENT);
        assertNotNull(composite);
        assertEquals(List.of(0, 1), composite.metadata().outputTargets());
    }
}
