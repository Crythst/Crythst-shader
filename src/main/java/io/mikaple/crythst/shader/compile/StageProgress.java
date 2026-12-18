package io.mikaple.crythst.shader.compile;

/** Progress snapshot emitted after each compiled shader stage. */
public record StageProgress(
        String programName,
        String stageName,
        int totalStages,
        int completedStages,
        int cachedStages,
        int compiledStages,
        int failedStages,
        String currentProgram,
        String currentStage,
        String error
) {
}
