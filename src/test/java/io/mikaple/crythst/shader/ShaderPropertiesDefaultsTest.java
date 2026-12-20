package io.mikaple.crythst.shader;

import io.mikaple.crythst.shader.compile.ShaderCompiler;
import io.mikaple.crythst.shader.config.ShaderConfig;
import io.mikaple.crythst.shader.pack.ShaderPack;
import io.mikaple.crythst.shader.pack.ShaderPackDiscoverer;
import io.mikaple.crythst.shader.pack.ShaderProgram;
import io.mikaple.crythst.shader.pack.ShaderProperties;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ShaderPropertiesDefaultsTest {
    @TempDir
    Path temp;

    @Test
    void parsesTrailingCommentsBracketsAndOverrides() throws Exception {
        Path packs = temp.resolve("shaderpacks");
        Path dir = packs.resolve("CommentsPack");
        Files.createDirectories(dir.resolve("shaders"));
        Files.writeString(dir.resolve("shaders/shaders.properties"), """
                screen = <empty> <empty> [Test] [Quality]
                screen.Test = VOLUMETRIC_FOG REFLECTION_FILTER SVGF_ENABLED COLORED_VOLUMETRIC_FOG VF_MAX_SAMPLES shadowMapResolution PARALLAX_DEPTH INLINE_COMMENT BLOCK_ONLY OVERRIDDEN OVERRIDDEN_BOOL
                screen.Quality = QUALITY
                screen.QUALITY = cycle Quality
                option.VF_MAX_SAMPLES.default = 8
                option.OVERRIDDEN.default = 42
                option.OVERRIDDEN_BOOL.default = false
                option.QUALITY.values = low medium high
                option.QUALITY.default = medium
                """);
        Files.writeString(dir.resolve("shaders/settings.glsl"), """
                #define VOLUMETRIC_FOG // Enables volumetric fog
                #define REFLECTION_FILTER // Enables reflection filter
                #define SVGF_ENABLED // Enables spatiotemporal variance-guided filtering
                // #define COLORED_VOLUMETRIC_FOG // Enables fog stained glass tint
                #define VF_MAX_SAMPLES 16 // Maximum sample count of volumetric fog. [2 4 8 16 32]
                const int shadowMapResolution = 2048; // [1024 2048 4096]
                #define PARALLAX_DEPTH 0.25 // Parallax depth. [0.05 0.1 0.25][0.01 0.02 0.5]
                #define INLINE_COMMENT 5 /* inline block comment */ // [5 6]
                #define BLOCK_ONLY /* comment */ 7 // [7 8]
                /* #define BLOCKED_OPTION */
                #define OVERRIDDEN 7 // [7 42]
                #define OVERRIDDEN_BOOL
                """);
        Files.writeString(dir.resolve("shaders/final.fsh"), """
                #version 330
                out vec4 fragColor;
                void main() { fragColor = vec4(1.0); }
                """);
        Files.writeString(dir.resolve("shaders/final.vsh"), """
                #version 330
                in vec3 vaPosition;
                void main() { gl_Position = vec4(vaPosition, 1.0); }
                """);

        ShaderPack pack = ShaderPackDiscoverer.discover(packs).getFirst();
        ShaderProperties properties = pack.properties();

        assertEquals("true", properties.option("VOLUMETRIC_FOG").defaultValue());
        assertEquals("true", properties.option("REFLECTION_FILTER").defaultValue());
        assertEquals("true", properties.option("SVGF_ENABLED").defaultValue());
        assertEquals("false", properties.option("COLORED_VOLUMETRIC_FOG").defaultValue());
        assertNull(properties.option("BLOCKED_OPTION"));

        ShaderProperties.ShaderOption samples = properties.option("VF_MAX_SAMPLES");
        assertEquals("8", samples.defaultValue());
        assertEquals(List.of("2", "4", "8", "16", "32"), samples.values());

        ShaderProperties.ShaderOption resolution = properties.option("shadowMapResolution");
        assertEquals("2048", resolution.defaultValue());
        assertFalse(resolution.defineStyle());
        assertEquals(List.of("1024", "2048", "4096"), resolution.values());

        ShaderProperties.ShaderOption parallax = properties.option("PARALLAX_DEPTH");
        assertEquals("0.25", parallax.defaultValue());
        assertEquals(List.of("0.05", "0.1", "0.25"), parallax.values(),
                "only the first [...] value list should be used");

        assertEquals("5", properties.option("INLINE_COMMENT").defaultValue());
        assertEquals("7", properties.option("BLOCK_ONLY").defaultValue());

        assertEquals("42", properties.option("OVERRIDDEN").defaultValue());
        assertEquals(List.of("7", "42"), properties.option("OVERRIDDEN").values());
        assertEquals("false", properties.option("OVERRIDDEN_BOOL").defaultValue());

        ShaderProperties.ShaderOption quality = properties.option("QUALITY");
        assertNotNull(quality);
        assertEquals("medium", quality.defaultValue());
        assertEquals(List.of("low", "medium", "high"), quality.values());
    }

    @Test
    void revelationDefaultOptionsAndProgramsAreEnabled() throws Exception {
        Path archive = Path.of(
                "/home/mikaple/.minecraft/versions/26.4.1-Fabric/shaderpacks/Revelation-dev (3).zip");
        Assumptions.assumeTrue(Files.isRegularFile(archive),
                "Revelation pack not available at " + archive);
        List<ShaderPack> packs = ShaderPackDiscoverer.discover(archive.getParent());
        ShaderPack pack = ShaderPackDiscoverer.findById(packs, "Revelation-dev (3)");
        assertNotNull(pack, "Revelation pack should be discovered");
        ShaderProperties properties = pack.properties();

        for (String name : List.of(
                "VOLUMETRIC_FOG", "UW_VOLUMETRIC_FOG", "TAA_ENABLED", "CLOUDS",
                "CLOUD_TAAU_ENABLED", "CLOUD_SHADOWS", "BLOOM", "MOTION_BLUR",
                "SSILVB_ENABLED", "REFLECTION_FILTER", "SVGF_ENABLED")) {
            ShaderProperties.ShaderOption option = properties.option(name);
            assertNotNull(option, "missing option " + name);
            assertEquals("true", option.defaultValue(), name + " should default to true");
        }
        ShaderProperties.ShaderOption colored = properties.option("COLORED_VOLUMETRIC_FOG");
        assertNotNull(colored);
        assertEquals("false", colored.defaultValue());

        ShaderProperties.ShaderOption samples = properties.option("VF_MAX_SAMPLES");
        assertNotNull(samples);
        assertEquals("16", samples.defaultValue());
        assertEquals(ShaderProperties.ShaderOption.Kind.SLIDER, samples.kind());
        assertEquals(2.0, samples.min());
        assertEquals(500.0, samples.max());

        ShaderProperties.ShaderOption resolution = properties.option("shadowMapResolution");
        assertNotNull(resolution);
        assertEquals("2048", resolution.defaultValue());
        assertFalse(resolution.defineStyle());
        assertEquals(ShaderProperties.ShaderOption.Kind.SLIDER, resolution.kind());
        assertEquals(1024.0, resolution.min());
        assertEquals(32768.0, resolution.max());

        ShaderProperties.ShaderOption parallax = properties.option("PARALLAX_DEPTH");
        assertNotNull(parallax);
        assertEquals("0.25", parallax.defaultValue());
        assertEquals(ShaderProperties.ShaderOption.Kind.SLIDER, parallax.kind());
        assertEquals(0.05, parallax.min(), 1e-9);
        assertEquals(1.0, parallax.max(), 1e-9,
                "second [...] bracket list must be ignored");
        assertEquals(0.05, parallax.step(), 1e-9);

        var cloudOrigin = pack.renderTargets().image("cloudOriginImg");
        assertNotNull(cloudOrigin, "active image.cloudOriginImg declaration should be parsed");
        assertEquals(0.5f, cloudOrigin.width(), 1e-6f,
                "CLOUD_TAAU_SCALE=2 should select the 0.5 scale image declaration");
        assertEquals(0.5f, cloudOrigin.height(), 1e-6f);
        var cloudShadow = pack.renderTargets().image("cloudShadowImg");
        assertNotNull(cloudShadow);
        assertEquals(512, cloudShadow.resolveWidth(1920));
        assertEquals(512, cloudShadow.resolveHeight(1080));
        assertNull(properties.values().get("program.world0/composite11.enabled"),
                "inactive #if branch should not disable auto-exposure compute programs");

        ShaderConfig config = new ShaderConfig();
        config.selectedPack = pack.id();
        for (String name : List.of("composite", "deferred7")) {
            ShaderProgram program = findProgram(pack, name);
            assertNotNull(program, "program " + name + " should exist");
            assertTrue(ShaderCompiler.isProgramEnabled(pack, config, program),
                    name + " should be enabled with default options");
        }
        for (String name : List.of("deferred2", "deferred3", "composite8")) {
            ShaderProgram program = findProgram(pack, name);
            if (program != null) {
                assertTrue(ShaderCompiler.isProgramEnabled(pack, config, program),
                        name + " should be enabled with default options");
            }
        }
    }

    private static ShaderProgram findProgram(ShaderPack pack, String name) {
        for (ShaderProgram program : pack.programs()) {
            if (program.name().equals(name)) {
                return program;
            }
        }
        return null;
    }
}
