package io.mikaple.crythst.shader.compile;

import io.mikaple.crythst.shader.pack.ProgramStage;

import java.util.Objects;

/** Result of compiling one stage of a shader program. */
public final class CompiledStage {
    private final String programName;
    private final ProgramStage stage;
    private final String cacheKey;
    private final byte[] spirv;
    private final boolean fromCache;
    private final long compileMillis;
    private final String irText;
    private final StageMetadata metadata;

    public CompiledStage(String programName, ProgramStage stage, String cacheKey, byte[] spirv,
                         boolean fromCache, long compileMillis, String irText,
                         StageMetadata metadata) {
        this.programName = Objects.requireNonNull(programName, "programName");
        this.stage = Objects.requireNonNull(stage, "stage");
        this.cacheKey = Objects.requireNonNull(cacheKey, "cacheKey");
        Objects.requireNonNull(spirv, "spirv");
        this.spirv = spirv.clone();
        this.fromCache = fromCache;
        this.compileMillis = Math.max(0L, compileMillis);
        this.irText = irText == null ? "" : irText;
        this.metadata = metadata == null ? StageMetadata.empty() : metadata;
    }

    public String programName() {
        return programName;
    }

    public ProgramStage stage() {
        return stage;
    }

    public String cacheKey() {
        return cacheKey;
    }

    /** Defensive copy of the SPIR-V words (little-endian bytes). */
    public byte[] spirv() {
        return spirv.clone();
    }

    public boolean fromCache() {
        return fromCache;
    }

    public long compileMillis() {
        return compileMillis;
    }

    /** Canonical IR dump, or empty when unknown (for example older cache hits). */
    public String irText() {
        return irText;
    }

    /** Binding/reflection metadata; never {@code null}. */
    public StageMetadata metadata() {
        return metadata;
    }

    @Override
    public String toString() {
        return programName + "[" + stage + "] key=" + cacheKey
                + (fromCache ? " (cached)" : " (" + compileMillis + " ms)");
    }
}
