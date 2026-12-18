package io.mikaple.crythst.shader;

import io.mikaple.crythst.shader.lang.PreprocessedSource;
import io.mikaple.crythst.shader.lang.Preprocessor;
import io.mikaple.crythst.shader.pack.PackSource;
import io.mikaple.crythst.shader.pack.ShaderPack;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PreprocessorTest {
    @TempDir
    Path temp;

    @Test
    void expandsMacrosIncludesAndConditionals() throws Exception {
        Path shaders = temp.resolve("shaders");
        Files.createDirectories(shaders.resolve("lib"));
        Files.writeString(shaders.resolve("lib/math.glsl"), """
                #ifndef MATH_GLSL
                #define MATH_GLSL
                #define SATURATE(x) clamp(x, 0.0, 1.0)
                #endif
                """);
        Files.writeString(shaders.resolve("test.fsh"), """
                #version 330 compatibility
                #include "lib/math.glsl"
                #define SCALE 2
                #define JOIN(a, b) a ## b
                #if defined(IRIS) && MC_VERSION >= 26000
                float value = SATURATE(SCALE);
                int JOIN(my, Var) = 1;
                #else
                float value = -1.0;
                #endif
                #if 0
                broken code ###
                #endif
                """);

        try (PackSource source = PackSource.directory(temp)) {
            PreprocessedSource result = new Preprocessor(source)
                    .define("IRIS", "1")
                    .define("MC_VERSION", "26004")
                    .process("shaders/test.fsh");
            assertTrue(result.source().contains("clamp ( SCALE , 0.0 , 1.0 )")
                    || result.source().contains("clamp ( 2 , 0.0 , 1.0 )"));
            assertTrue(result.source().contains("myVar"));
            assertFalse(result.source().contains("broken code"));
            assertTrue(result.includedFiles().contains("shaders/lib/math.glsl"));
            assertTrue(result.version() == 330);
        }
    }

    @Test
    void resolvesRelativeIncludesAndMojImport() throws Exception {
        Path shaders = temp.resolve("shaders");
        Files.createDirectories(shaders.resolve("lib"));
        Files.writeString(shaders.resolve("lib/constants.glsl"), "#define PI 3.14159\n");
        Files.writeString(shaders.resolve("main.vsh"), """
                #version 120
                #moj_import <lib/constants.glsl>
                float x = PI;
                """);
        try (PackSource source = PackSource.directory(temp)) {
            PreprocessedSource result = new Preprocessor(source).process("shaders/main.vsh");
            assertTrue(result.source().contains("3.14159"));
        }
    }
}
