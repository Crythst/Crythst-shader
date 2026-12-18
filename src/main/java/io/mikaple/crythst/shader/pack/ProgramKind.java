package io.mikaple.crythst.shader.pack;

/** Pipeline role of a legacy shader program (Iris / OptiFine naming). */
public enum ProgramKind {
    SETUP(0),
    PREPARE(1),
    SHADOW(2),
    SHADOWCOMP(3),
    GBUFFER(4),
    DEFERRED(5),
    COMPOSITE(6),
    FINAL(7),
    WORLD(8);

    private final int order;

    ProgramKind(int order) {
        this.order = order;
    }

    public int pipelineOrder() {
        return order;
    }

    public static ProgramKind classify(String baseName) {
        String name = baseName.toLowerCase(java.util.Locale.ROOT);
        if (name.equals("setup") || name.startsWith("setup")) {
            return SETUP;
        }
        if (name.equals("prepare") || name.startsWith("prepare")) {
            return PREPARE;
        }
        if (name.startsWith("shadowcomp")) {
            return SHADOWCOMP;
        }
        if (name.equals("shadow") || name.startsWith("shadow_") || name.startsWith("shadow")) {
            return SHADOW;
        }
        if (name.startsWith("gbuffers_")) {
            return GBUFFER;
        }
        if (name.startsWith("deferred")) {
            return DEFERRED;
        }
        if (name.startsWith("composite")) {
            return COMPOSITE;
        }
        if (name.equals("final") || name.startsWith("final_")) {
            return FINAL;
        }
        if (name.startsWith("world")) {
            return WORLD;
        }
        // Legacy OptiFine program names without the gbuffers_ prefix.
        return GBUFFER;
    }
}
