package io.mikaple.crythst.shader.pack;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;

/** One logical shader program, which may contain a vertex and/or fragment stage. */
public final class ShaderProgram {
    private final String name;
    private final ProgramKind kind;
    private final Map<ProgramStage, String> sourceFiles;
    private final Map<ProgramStage, ShaderProgram> variants;
    private final String world;

    public ShaderProgram(String name, ProgramKind kind,
                         Map<ProgramStage, String> sourceFiles) {
        this(name, kind, sourceFiles, "");
    }

    public ShaderProgram(String name, ProgramKind kind,
                         Map<ProgramStage, String> sourceFiles, String world) {
        this.name = name;
        this.kind = kind;
        this.sourceFiles = Collections.unmodifiableMap(new EnumMap<>(sourceFiles));
        EnumMap<ProgramStage, ShaderProgram> empty = new EnumMap<>(ProgramStage.class);
        this.variants = Collections.unmodifiableMap(empty);
        this.world = world == null ? "" : world;
    }

    public String name() {
        return name;
    }

    /** World folder the selected sources came from, or empty for shaders root. */
    public String world() {
        return world;
    }

    public ProgramKind kind() {
        return kind;
    }

    public Map<ProgramStage, String> sourceFiles() {
        return sourceFiles;
    }

    public String sourceFile(ProgramStage stage) {
        return sourceFiles.get(stage);
    }

    public boolean hasStage(ProgramStage stage) {
        return sourceFiles.containsKey(stage);
    }

    public Map<ProgramStage, ShaderProgram> variants() {
        return variants;
    }

    @Override
    public String toString() {
        return name + " (" + kind + ", " + sourceFiles + ")";
    }
}
