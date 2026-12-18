package io.mikaple.crythst.shader.pack;

/** Detected shader pack dialect. */
public enum PackFormat {
    /** Iris-flavoured pack (may still contain OptiFine compatibility syntax). */
    IRIS,
    /** Classic OptiFine shader pack. */
    OPTIFINE;

    public String displayName() {
        return this == IRIS ? "Iris" : "OptiFine";
    }
}
