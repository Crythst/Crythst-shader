package io.mikaple.crythst.shader.compile;

import io.mikaple.crythst.shader.pack.ProgramKind;
import io.mikaple.crythst.shader.pack.ProgramStage;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;

/** All successfully compiled stages of one legacy shader program. */
public final class CompiledProgram {
    private final String name;
    private final ProgramKind kind;
    private final Map<ProgramStage, CompiledStage> stages;

    public CompiledProgram(String name, ProgramKind kind, Map<ProgramStage, CompiledStage> stages) {
        this.name = Objects.requireNonNull(name, "name");
        this.kind = Objects.requireNonNull(kind, "kind");
        EnumMap<ProgramStage, CompiledStage> copy = new EnumMap<>(ProgramStage.class);
        if (stages != null) {
            for (Map.Entry<ProgramStage, CompiledStage> entry : stages.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    copy.put(entry.getKey(), entry.getValue());
                }
            }
        }
        this.stages = Collections.unmodifiableMap(copy);
    }

    public String name() {
        return name;
    }

    public ProgramKind kind() {
        return kind;
    }

    public Map<ProgramStage, CompiledStage> stages() {
        return stages;
    }

    /** A program is complete when it provides both a vertex and a fragment stage. */
    public boolean complete() {
        return stages.containsKey(ProgramStage.VERTEX)
                && stages.containsKey(ProgramStage.FRAGMENT);
    }

    public CompiledStage stage(ProgramStage stage) {
        return stage == null ? null : stages.get(stage);
    }

    public boolean hasStage(ProgramStage stage) {
        return stage != null && stages.containsKey(stage);
    }

    @Override
    public String toString() {
        return name + " (" + kind + ", " + stages.keySet() + ")";
    }
}
