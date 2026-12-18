package io.mikaple.crythst.shader;

import io.mikaple.crythst.shader.ir.IrModule;
import io.mikaple.crythst.shader.ir.IrType;
import io.mikaple.crythst.shader.ir.IrVariable;
import io.mikaple.crythst.shader.lang.GlslParser;
import io.mikaple.crythst.shader.lang.PreprocessedSource;
import io.mikaple.crythst.shader.lang.SemanticAnalyzer;
import io.mikaple.crythst.shader.pack.ProgramStage;
import io.mikaple.crythst.shader.spirv.SpirvCompiler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IrAndSpirvTest {
    @TempDir
    Path temp;

    private IrModule compileIr(String file, String source, ProgramStage stage) {
        PreprocessedSource pre = new PreprocessedSource(file, source, 330, false, java.util.Set.of());
        IrModule module = GlslParser.parse(pre, stage);
        SemanticAnalyzer.analyze(module);
        return module;
    }

    @Test
    void legacyFragmentShaderLowersToIrAndValidSpirv() throws Exception {
        IrModule module = compileIr("test.fsh", """
                #version 120
                uniform sampler2D colortex0;
                uniform float viewWidth;
                uniform float viewHeight;
                varying vec2 texcoord;
                void main() {
                    vec4 color = texture2D(colortex0, texcoord);
                    float luma = dot(color.rgb, vec3(0.299, 0.587, 0.114));
                    gl_FragColor = vec4(color.rgb * luma, color.a);
                }
                """, ProgramStage.FRAGMENT);

        assertNotNull(module.entryPoint());
        assertEquals(1, module.globals.stream().filter(v -> v.kind == IrVariable.Kind.SAMPLER).count());
        // uniforms are packed into the generated UBO
        assertTrue(module.packedUniformBinding >= 0);
        assertEquals(2, module.uniforms().size());
        assertEquals(1, module.inputs().stream().filter(v -> v.builtin == null).count());

        byte[] spirv = SpirvCompiler.compile(module);
        assertValidSpirv(spirv, "legacy_fragment.spv");
    }

    @Test
    void vertexAndControlFlowCompile() throws Exception {
        IrModule module = compileIr("test.vsh", """
                #version 330
                in vec3 vaPosition;
                in vec4 vaColor;
                in vec2 vaUV0;
                uniform mat4 modelViewProjectionMatrix;
                out vec4 vColor;
                out vec2 vUV;
                void main() {
                    vec4 pos = vec4(vaPosition, 1.0);
                    for (int i = 0; i < 2; i++) {
                        pos.xyz += vaPosition * float(i) * 0.0;
                    }
                    gl_Position = modelViewProjectionMatrix * pos;
                    vColor = vaColor;
                    vUV = vaUV0;
                }
                """, ProgramStage.VERTEX);
        byte[] spirv = SpirvCompiler.compile(module);
        assertValidSpirv(spirv, "test_vertex.spv");
    }

    @Test
    void structsFunctionsAndSwizzleAssignmentCompile() throws Exception {
        IrModule module = compileIr("test2.fsh", """
                #version 330
                struct Light { vec3 direction; vec3 color; };
                uniform Light sun;
                uniform sampler2D colortex0;
                in vec2 texcoord;
                out vec4 fragColor;
                float luminance(vec3 c) {
                    return dot(c, vec3(0.2126, 0.7152, 0.0722));
                }
                void main() {
                    vec4 c = texture(colortex0, texcoord);
                    c.rgb = c.rgb * sun.color + sun.direction * 0.1;
                    float l = luminance(c.rgb);
                    if (l < 0.01) {
                        c.rgb = vec3(0.0);
                    } else {
                        c.rgb = mix(c.rgb, vec3(l), 0.5);
                    }
                    fragColor = c;
                }
                """, ProgramStage.FRAGMENT);
        byte[] spirv = SpirvCompiler.compile(module);
        assertValidSpirv(spirv, "test_struct.spv");
    }

    private void assertValidSpirv(byte[] spirv, String fileName) throws Exception {
        assertTrue(spirv.length >= 20 && spirv.length % 4 == 0);
        ByteBuffer buffer = ByteBuffer.wrap(spirv).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(0x07230203, buffer.getInt());
        int version = buffer.getInt();
        assertEquals(0x00010000, version);
        buffer.getInt(); // generator
        int bound = buffer.getInt();
        assertTrue(bound > 0);
        assertEquals(0, buffer.getInt()); // schema
        Path out = temp.resolve(fileName);
        Files.write(out, spirv);
        Path validator = Path.of("/usr/bin/spirv-val");
        if (Files.isExecutable(validator)) {
            Process process = new ProcessBuilder(validator.toString(), "--target-env", "vulkan1.0", out.toString())
                    .redirectErrorStream(true).start();
            String output = new String(process.getInputStream().readAllBytes());
            assertEquals(0, process.waitFor(), "spirv-val failed: " + output);
        }
        // Ensure no external validator is required for tests; still check IR type helper.
        assertNotNull(IrType.FLOAT4.glslName());
    }
}
