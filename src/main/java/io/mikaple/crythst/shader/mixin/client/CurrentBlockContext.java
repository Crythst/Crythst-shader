package io.mikaple.crythst.shader.mixin.client;

/** Thread-local block-state id visible while quads are tessellated. */
public final class CurrentBlockContext {
    private static final ThreadLocal<Integer> CURRENT = new ThreadLocal<>();

    private CurrentBlockContext() {
    }

    public static void set(int mcEntity) {
        CURRENT.set(mcEntity);
    }

    public static void clear() {
        CURRENT.remove();
    }

    public static int get() {
        Integer value = CURRENT.get();
        return value == null ? 0 : value;
    }
}
