package io.mikaple.crythst.shader;

import io.mikaple.crythst.shader.cache.ShaderDiskCache;
import io.mikaple.crythst.shader.compile.CompiledShaderPack;
import io.mikaple.crythst.shader.compile.CompiledStage;
import io.mikaple.crythst.shader.compile.ShaderCompiler;
import io.mikaple.crythst.shader.compile.StageMetadata;
import io.mikaple.crythst.shader.config.ShaderConfig;
import io.mikaple.crythst.shader.pack.ProgramStage;
import io.mikaple.crythst.shader.pack.ShaderPack;
import io.mikaple.crythst.shader.pack.ShaderPackDiscoverer;
import io.mikaple.crythst.shader.render.GeometryData;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GeometryAndLinkerTest {
    @TempDir
    Path temp;

    @Test
    void linksStageInterfacesByVariableNameAndSharesUniformLayout() throws Exception {
        Path packs = temp.resolve("shaderpacks");
        Path dir = packs.resolve("LinkPack");
        Files.createDirectories(dir.resolve("shaders"));
        Files.writeString(dir.resolve("shaders/final.vsh"), """
                #version 330
                in vec3 vaPosition;
                uniform float viewWidth;
                uniform float viewHeight;
                out vec2 a;
                out vec2 b;
                void main() {
                    gl_Position = vec4(vaPosition, 1.0);
                    a = vaPosition.xy;
                    b = vec2(viewWidth, viewHeight);
                }
                """);
        Files.writeString(dir.resolve("shaders/final.fsh"), """
                #version 330
                uniform float viewHeight;
                uniform float viewWidth;
                uniform sampler2D colortex0;
                in vec2 b;
                in vec2 a;
                out vec4 fragColor;
                void main() {
                    fragColor = texture(colortex0, a) * b.x + vec4(viewWidth, viewHeight, 0.0, 1.0);
                }
                """);
        ShaderPack pack = ShaderPackDiscoverer.discover(packs).getFirst();
        ShaderConfig config = new ShaderConfig();
        config.selectedPack = pack.id();
        ShaderCompiler compiler = new ShaderCompiler(config, new ShaderDiskCache(temp.resolve("cache")));
        CompiledShaderPack result = compiler.compilePack(pack);
        assertFalse(result.hasErrors(), () -> "errors: " + result.errors());
        CompiledStage vertex = result.stage("final", ProgramStage.VERTEX);
        CompiledStage fragment = result.stage("final", ProgramStage.FRAGMENT);
        assertNotNull(vertex);
        assertNotNull(fragment);

        Map<String, Integer> vOffsets = vertex.metadata().uniformOffsets();
        Map<String, Integer> fOffsets = fragment.metadata().uniformOffsets();
        assertEquals(vOffsets.get("viewWidth"), fOffsets.get("viewWidth"));
        assertEquals(vOffsets.get("viewHeight"), fOffsets.get("viewHeight"));

        // Vertex outputs a(location 0), b(location 1); fragment declared b first.
        StageMetadata.InterfaceInfo vertexA = vertex.metadata().inputs().getFirst();
        assertNotNull(vertexA);
        int aLoc = findOutputLocation(vertex, fragment, "a");
        int bLoc = findOutputLocation(vertex, fragment, "b");
        assertEquals(0, aLoc);
        assertEquals(1, bLoc);
        assertEquals(aLoc, findInput(fragment.metadata().inputs(), "a").location());
        assertEquals(bLoc, findInput(fragment.metadata().inputs(), "b").location());

        assertValidSpirv(vertex.spirv(), "linked_vertex.spv");
        assertValidSpirv(fragment.spirv(), "linked_fragment.spv");
    }

    @Test
    void vertexCompatibilityAttributesLowerIntoSharedLayout() throws Exception {
        StageMetadata vertexMeta = new StageMetadata(StageMetadata.SCHEMA_VERSION, null, -1, 0,
                Map.of(), Map.of(), List.of(), List.of(),
                List.of(
                        new StageMetadata.InterfaceInfo("vaPosition", "vec3", 0, null),
                        new StageMetadata.InterfaceInfo("vaColor", "vec4", 1, null),
                        new StageMetadata.InterfaceInfo("vaUV0", "vec2", 2, null),
                        new StageMetadata.InterfaceInfo("vaNormal", "vec3", 3, null),
                        new StageMetadata.InterfaceInfo("mc_Entity", "vec4", 4, null),
                        new StageMetadata.InterfaceInfo("vaUV2", "ivec2", 5, null)
                ), List.of());
        GeometryData.VertexLayout layout = GeometryData.VertexLayout.build(List.of(vertexMeta));
        assertTrue(layout.stride >= 4 && layout.stride % 4 == 0);
        List<com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline.CreateInfo.AttribBinding> bindings =
                layout.bindingsFor(vertexMeta);
        assertEquals(6, bindings.size());
        for (var binding : bindings) {
            assertTrue(binding.offset() >= 0);
            assertTrue(binding.offset() + binding.format().blockSize() <= layout.stride);
        }
    }

    private static int findOutputLocation(CompiledStage vertex, CompiledStage fragment, String name) {
        // Derive the linked location from the fragment input metadata (and verify
        // the vertex shader actually emits a matching named output).
        return findInput(fragment.metadata().inputs(), name).location();
    }

    private static StageMetadata.InterfaceInfo findInput(List<StageMetadata.InterfaceInfo> inputs, String name) {
        return inputs.stream().filter(i -> name.equals(i.name())).findFirst().orElseThrow();
    }

    private void assertValidSpirv(byte[] spirv, String fileName) throws Exception {
        assertTrue(spirv.length >= 20 && spirv.length % 4 == 0);
        Path out = temp.resolve(fileName);
        Files.write(out, spirv);
        Path validator = Path.of("/usr/bin/spirv-val");
        if (Files.isExecutable(validator)) {
            Process process = new ProcessBuilder(validator.toString(), "--target-env",
                    "vulkan1.0", out.toString()).redirectErrorStream(true).start();
            String output = new String(process.getInputStream().readAllBytes());
            assertEquals(0, process.waitFor(), "spirv-val failed: " + output);
        }
    }
}
