package io.mikaple.crythst.shader.lang;

/** Failure while preprocessing, parsing, lowering or emitting a shader. */
public class ShaderCompileException extends RuntimeException {
    private final String file;
    private final int line;

    public ShaderCompileException(String message) {
        this(message, null, 0);
    }

    public ShaderCompileException(String message, String file, int line) {
        super(file == null || file.isEmpty()
                ? message
                : file + (line > 0 ? ":" + line : "") + ": " + message);
        this.file = file;
        this.line = line;
    }

    public ShaderCompileException(String message, Throwable cause) {
        super(message, cause);
        this.file = null;
        this.line = 0;
    }

    public String file() {
        return file;
    }

    public int line() {
        return line;
    }
}
