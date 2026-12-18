package io.mikaple.crythst.shader.compile;

import io.mikaple.crythst.shader.pack.ProgramStage;
import io.mikaple.crythst.shader.pack.ShaderPack;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Outcome of compiling every supported stage of a shader pack. */
public final class CompiledShaderPack {
    private final String packId;
    private final ShaderPack pack;
    private final List<CompiledProgram> programs;
    private final List<CompileError> errors;
    private final int totalStages;
    private final int cachedStages;
    private final int compiledStages;
    private final int failedStages;
    private final long totalMillis;
    private final boolean cancelled;
    private final Map<String, CompiledProgram> programsByName;

    public CompiledShaderPack(String packId, ShaderPack pack, List<CompiledProgram> programs,
                              List<CompileError> errors, int totalStages, int cachedStages,
                              int compiledStages, int failedStages, long totalMillis,
                              boolean cancelled) {
        this.packId = packId == null ? "" : packId;
        this.pack = pack;
        this.programs = programs == null ? List.of() : List.copyOf(programs);
        this.errors = errors == null ? List.of() : List.copyOf(errors);
        this.totalStages = Math.max(0, totalStages);
        this.cachedStages = Math.max(0, cachedStages);
        this.compiledStages = Math.max(0, compiledStages);
        this.failedStages = Math.max(0, failedStages);
        this.totalMillis = Math.max(0L, totalMillis);
        this.cancelled = cancelled;
        Map<String, CompiledProgram> index = new LinkedHashMap<>();
        for (CompiledProgram program : this.programs) {
            index.putIfAbsent(program.name(), program);
        }
        this.programsByName = Map.copyOf(index);
    }

    public String packId() {
        return packId;
    }

    public ShaderPack pack() {
        return pack;
    }

    public List<CompiledProgram> programs() {
        return programs;
    }

    public List<CompileError> errors() {
        return errors;
    }

    public int totalStages() {
        return totalStages;
    }

    public int cachedStages() {
        return cachedStages;
    }

    public int compiledStages() {
        return compiledStages;
    }

    public int failedStages() {
        return failedStages;
    }

    public long totalMillis() {
        return totalMillis;
    }

    public boolean hasErrors() {
        return !errors.isEmpty() || failedStages > 0;
    }

    /** True when no stage failed (a cancelled partial result is not a success). */
    public boolean success() {
        return failedStages == 0 && !cancelled;
    }

    /** True when compilation stopped early because it was cancelled. */
    public boolean cancelled() {
        return cancelled;
    }

    public CompiledProgram program(String name) {
        return name == null ? null : programsByName.get(name);
    }

    public CompiledStage stage(String program, ProgramStage stage) {
        CompiledProgram compiled = program(program);
        return compiled == null || stage == null ? null : compiled.stage(stage);
    }

    /** All successfully compiled stages in program order. */
    public List<CompiledStage> allStages() {
        List<CompiledStage> result = new ArrayList<>();
        for (CompiledProgram program : programs) {
            result.addAll(program.stages().values());
        }
        return result;
    }

    @Override
    public String toString() {
        return "CompiledShaderPack[" + Objects.toString(packId, "")
                + " total=" + totalStages + " cached=" + cachedStages
                + " compiled=" + compiledStages + " failed=" + failedStages
                + (cancelled ? " cancelled" : "") + "]";
    }
}
