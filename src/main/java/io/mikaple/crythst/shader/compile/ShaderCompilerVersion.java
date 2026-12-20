package io.mikaple.crythst.shader.compile;

/**
 * Version string of the GLSL -> IR -> SPIR-V pipeline.
 *
 * <p>Bump this whenever lowering, semantic analysis or SPIR-V emission
 * changes in a way that invalidates previously cached binaries.</p>
 */
public final class ShaderCompilerVersion {
    public static final String VERSION = "17";

    private ShaderCompilerVersion() {
    }
}
