package io.mikaple.crythst.shader.compile;

import io.mikaple.crythst.shader.pack.ProgramStage;

/**
 * One failed shader stage.
 *
 * @param programName logical program name (for example {@code gbuffers_terrain})
 * @param stage       failed pipeline stage
 * @param file        source file, or {@code null} when unknown
 * @param line        source line, or {@code -1} when unknown
 * @param message     human readable error message
 */
public record CompileError(String programName, ProgramStage stage, String file, int line,
                           String message) {
    public CompileError {
        if (message == null || message.isBlank()) {
            message = "unknown compile error";
        }
        if (file == null) {
            file = "";
        }
    }

    /** Short description suitable for status displays. */
    public String describe() {
        StringBuilder builder = new StringBuilder();
        builder.append(programName == null ? "<unknown>" : programName);
        if (stage != null) {
            builder.append(" [").append(stage.name().toLowerCase(java.util.Locale.ROOT)).append(']');
        }
        if (file != null && !file.isEmpty()) {
            builder.append(": ").append(file);
            if (line > 0) {
                builder.append(':').append(line);
            }
        }
        builder.append(" - ").append(message);
        return builder.toString();
    }
}
