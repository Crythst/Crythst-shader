package io.mikaple.crythst.shader.pack;

/** Shader stages a legacy pack may provide. */
public enum ProgramStage {
    VERTEX("vsh", "vert"),
    FRAGMENT("fsh", "frag"),
    GEOMETRY("gsh", null),
    COMPUTE("csh", null);

    private final String legacyExtension;
    private final String spirvExtension;

    ProgramStage(String legacyExtension, String spirvExtension) {
        this.legacyExtension = legacyExtension;
        this.spirvExtension = spirvExtension;
    }

    public String legacyExtension() {
        return legacyExtension;
    }

    public String spirvExtension() {
        return spirvExtension;
    }

    public static ProgramStage fromLegacyExtension(String extension) {
        for (ProgramStage stage : values()) {
            if (stage.legacyExtension.equals(extension)) {
                return stage;
            }
        }
        return null;
    }

    public boolean supportedByVulkanBackend() {
        return this == VERTEX || this == FRAGMENT || this == COMPUTE;
    }
}
