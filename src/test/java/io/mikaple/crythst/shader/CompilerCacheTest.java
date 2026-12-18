package io.mikaple.crythst.shader;

import io.mikaple.crythst.shader.cache.ShaderDiskCache;
import io.mikaple.crythst.shader.compile.CompiledShaderPack;
import io.mikaple.crythst.shader.compile.CompiledStage;
import io.mikaple.crythst.shader.compile.ShaderCompiler;
import io.mikaple.crythst.shader.config.ShaderConfig;
import io.mikaple.crythst.shader.pack.ProgramStage;
import io.mikaple.crythst.shader.pack.ShaderPack;
import io.mikaple.crythst.shader.pack.ShaderPackDiscoverer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CompilerCacheTest {
    @TempDir
    Path temp;

    @Test
    void compilesPackWritesCacheAndReusesIt() throws Exception {
        Path packs = temp.resolve("shaderpacks");
        Path dir = packs.resolve("CachePack");
        Files.createDirectories(dir.resolve("shaders"));
        Files.writeString(dir.resolve("shaders/shaders.properties"), """
                screen.TONEMAP=<empty> Tonemap
                option.TONEMAP.default=true
                """);
        Files.writeString(dir.resolve("shaders/final.fsh"), """
                #version 330
                uniform sampler2D colortex0;
                uniform float viewWidth;
                uniform float viewHeight;
                in vec2 texcoord;
                out vec4 fragColor;
                void main() {
                    vec4 c = texture(colortex0, texcoord);
                    #ifdef TONEMAP
                    c.rgb = c.rgb / (vec3(1.0) + c.rgb);
                    #endif
                    fragColor = c;
                }
                """);
        Files.writeString(dir.resolve("shaders/final.vsh"), """
                #version 330
                in vec3 vaPosition;
                in vec2 vaUV0;
                out vec2 texcoord;
                void main() {
                    gl_Position = vec4(vaPosition, 1.0);
                    texcoord = vaUV0;
                }
                """);
        ShaderPack pack = ShaderPackDiscoverer.discover(packs).getFirst();

        ShaderConfig config = new ShaderConfig();
        config.selectedPack = pack.id();
        ShaderDiskCache cache = new ShaderDiskCache(temp.resolve("cache"));
        ShaderCompiler compiler = new ShaderCompiler(config, cache);

        CompiledShaderPack first = compiler.compilePack(pack);
        assertFalse(first.hasErrors(), () -> "compile errors: " + first.errors());
        assertEquals(2, first.compiledStages());
        assertEquals(0, first.cachedStages());
        CompiledStage fragment = first.stage("final", ProgramStage.FRAGMENT);
        assertNotNull(fragment);
        assertNotNull(fragment.metadata());
        assertTrue(fragment.metadata().uniformOffsets().containsKey("viewWidth"));
        assertTrue(fragment.metadata().samplers().size() >= 1);
        assertFalse(fragment.fromCache());

        CompiledShaderPack second = compiler.compilePack(pack);
        assertFalse(second.hasErrors());
        assertEquals(0, second.compiledStages());
        assertEquals(2, second.cachedStages());
        assertTrue(second.stage("final", ProgramStage.FRAGMENT).fromCache());
    }
}
