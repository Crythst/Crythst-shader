package io.mikaple.crythst.shader.pack;

import java.util.Arrays;
import java.util.Locale;

/**
 * A typed value produced by {@link CustomUniformProgram}.
 *
 * <p>Instances are immutable from the public API. Array accessors always
 * return fresh copies. Matrices are stored in column-major order (the same
 * layout used by JOML, OpenGL and std140): for an {@code N x N} matrix the
 * element at column {@code c}, row {@code r} is at {@code array[c * N + r]}.
 * This matches Iris' custom-uniform expression semantics, where
 * {@code matrix.2.0} is column 2, component 0 (row 0).</p>
 */
public final class Value {
    /** Supported declared and intermediate value types. */
    public enum Type {
        FLOAT, INT, UINT, BOOL,
        VEC2, VEC3, VEC4,
        IVEC2, IVEC3, IVEC4,
        UVEC2, UVEC3, UVEC4,
        BVEC2, BVEC3, BVEC4,
        MAT2, MAT3, MAT4,
        STRING;

        /** Parses a type name used in {@code variable.<type>.<name>} declarations. */
        public static Type fromDeclarationName(String name) {
            if (name == null) {
                return null;
            }
            return switch (name.trim().toLowerCase(Locale.ROOT)) {
                case "float" -> FLOAT;
                case "int" -> INT;
                case "uint" -> UINT;
                case "bool" -> BOOL;
                case "vec2" -> VEC2;
                case "vec3" -> VEC3;
                case "vec4" -> VEC4;
                case "ivec2" -> IVEC2;
                case "ivec3" -> IVEC3;
                case "ivec4" -> IVEC4;
                case "uvec2" -> UVEC2;
                case "uvec3" -> UVEC3;
                case "uvec4" -> UVEC4;
                case "bvec2" -> BVEC2;
                case "bvec3" -> BVEC3;
                case "bvec4" -> BVEC4;
                case "mat2", "mat2x2" -> MAT2;
                case "mat3", "mat3x3" -> MAT3;
                case "mat4", "mat4x4" -> MAT4;
                default -> null;
            };
        }

        public boolean isVector() {
            return vectorSize() > 0;
        }

        public boolean isMatrix() {
            return matrixSize() > 0;
        }

        public boolean isScalar() {
            return !isVector() && !isMatrix();
        }

        public int vectorSize() {
            return switch (this) {
                case VEC2, IVEC2, UVEC2, BVEC2 -> 2;
                case VEC3, IVEC3, UVEC3, BVEC3 -> 3;
                case VEC4, IVEC4, UVEC4, BVEC4 -> 4;
                default -> 0;
            };
        }

        public int matrixSize() {
            return switch (this) {
                case MAT2 -> 2;
                case MAT3 -> 3;
                case MAT4 -> 4;
                default -> 0;
            };
        }

        /** Number of scalar components for scalars, vectors and matrices. */
        public int componentCount() {
            if (isMatrix()) {
                int n = matrixSize();
                return n * n;
            }
            if (isVector()) {
                return vectorSize();
            }
            return 1;
        }

        public boolean isFloatVector() {
            return this == VEC2 || this == VEC3 || this == VEC4;
        }

        public boolean isIntVector() {
            return this == IVEC2 || this == IVEC3 || this == IVEC4;
        }

        public boolean isUintVector() {
            return this == UVEC2 || this == UVEC3 || this == UVEC4;
        }

        public boolean isBoolVector() {
            return this == BVEC2 || this == BVEC3 || this == BVEC4;
        }

        public boolean isIntegralScalar() {
            return this == INT || this == UINT || this == BOOL;
        }

        public boolean isIntegralVector() {
            return isIntVector() || isUintVector() || isBoolVector();
        }

        public boolean isIntegral() {
            return isIntegralScalar() || isIntegralVector();
        }
    }

    private final Type type;
    private final Object raw;

    private Value(Type type, Object raw) {
        this.type = type;
        this.raw = raw;
    }

    public static Value ofFloat(float value) {
        return new Value(Type.FLOAT, value);
    }

    public static Value ofInt(int value) {
        return new Value(Type.INT, value);
    }

    public static Value ofUint(int value) {
        return new Value(Type.UINT, value);
    }

    public static Value ofBool(boolean value) {
        return new Value(Type.BOOL, value);
    }

    public static Value ofString(String value) {
        return new Value(Type.STRING, value == null ? "" : value);
    }

    /** Creates a vector from 2, 3 or 4 float components (length 1 returns FLOAT). */
    public static Value ofFloatVector(float... components) {
        if (components == null || components.length == 0) {
            return ofFloat(0f);
        }
        return switch (components.length) {
            case 1 -> ofFloat(components[0]);
            case 2 -> new Value(Type.VEC2, components.clone());
            case 3 -> new Value(Type.VEC3, components.clone());
            case 4 -> new Value(Type.VEC4, components.clone());
            default -> throw new IllegalArgumentException("Unsupported float vector length: " + components.length);
        };
    }

    /** Creates a vector from 2, 3 or 4 int components (length 1 returns INT). */
    public static Value ofIntVector(int... components) {
        if (components == null || components.length == 0) {
            return ofInt(0);
        }
        return switch (components.length) {
            case 1 -> ofInt(components[0]);
            case 2 -> new Value(Type.IVEC2, components.clone());
            case 3 -> new Value(Type.IVEC3, components.clone());
            case 4 -> new Value(Type.IVEC4, components.clone());
            default -> throw new IllegalArgumentException("Unsupported int vector length: " + components.length);
        };
    }

    /** Creates an unsigned int vector from 2, 3 or 4 components (length 1 returns UINT). */
    public static Value ofUintVector(int... components) {
        if (components == null || components.length == 0) {
            return ofUint(0);
        }
        return switch (components.length) {
            case 1 -> ofUint(components[0]);
            case 2 -> new Value(Type.UVEC2, components.clone());
            case 3 -> new Value(Type.UVEC3, components.clone());
            case 4 -> new Value(Type.UVEC4, components.clone());
            default -> throw new IllegalArgumentException("Unsupported uint vector length: " + components.length);
        };
    }

    /** Creates a vector from 2, 3 or 4 boolean components (length 1 returns BOOL). */
    public static Value ofBoolVector(boolean... components) {
        if (components == null || components.length == 0) {
            return ofBool(false);
        }
        return switch (components.length) {
            case 1 -> ofBool(components[0]);
            case 2 -> new Value(Type.BVEC2, components.clone());
            case 3 -> new Value(Type.BVEC3, components.clone());
            case 4 -> new Value(Type.BVEC4, components.clone());
            default -> throw new IllegalArgumentException("Unsupported bool vector length: " + components.length);
        };
    }

    /** Creates an N x N matrix from column-major components. */
    public static Value ofFloatMatrix(float[] columnMajor, int n) {
        if (n < 2 || n > 4) {
            throw new IllegalArgumentException("Unsupported matrix size: " + n);
        }
        if (columnMajor == null || columnMajor.length != n * n) {
            throw new IllegalArgumentException("Matrix requires " + (n * n) + " components");
        }
        Type type = switch (n) {
            case 2 -> Type.MAT2;
            case 3 -> Type.MAT3;
            default -> Type.MAT4;
        };
        return new Value(type, columnMajor.clone());
    }

    public Type type() {
        return type;
    }

    /** Raw internal value; arrays are returned as copies by the public API. */
    Object rawInternal() {
        return raw;
    }

    /** Returns the underlying scalar or a copy of the underlying array. */
    public Object raw() {
        if (raw instanceof float[] a) {
            return a.clone();
        }
        if (raw instanceof int[] a) {
            return a.clone();
        }
        if (raw instanceof boolean[] a) {
            return a.clone();
        }
        return raw;
    }

    /** Number of scalar components represented by this value. */
    public int componentCount() {
        return type.componentCount();
    }

    private static float parseFloatOrZero(String text) {
        if (text == null) {
            return 0f;
        }
        try {
            return Float.parseFloat(text.trim());
        } catch (RuntimeException ignored) {
            return 0f;
        }
    }

    /**
     * Returns this value as a float. Vectors/matrices return their first
     * component (use {@link #floatArray()} for all components), booleans map
     * to 1/0, and strings are parsed leniently.
     */
    public float floatValue() {
        if (raw instanceof Float f) {
            return f;
        }
        if (raw instanceof Integer i) {
            return i;
        }
        if (raw instanceof Boolean b) {
            return b ? 1f : 0f;
        }
        if (raw instanceof float[] a) {
            return a.length == 0 ? 0f : a[0];
        }
        if (raw instanceof int[] a) {
            return a.length == 0 ? 0f : a[0];
        }
        if (raw instanceof boolean[] a) {
            return a.length != 0 && a[0] ? 1f : 0f;
        }
        if (raw instanceof String s) {
            return parseFloatOrZero(s);
        }
        return 0f;
    }

    /** Returns this value as an int (float values are truncated). */
    public int intValue() {
        if (raw instanceof Integer i) {
            return i;
        }
        if (raw instanceof Float f) {
            return (int) (float) f;
        }
        if (raw instanceof Boolean b) {
            return b ? 1 : 0;
        }
        if (raw instanceof float[] a) {
            return a.length == 0 ? 0 : (int) a[0];
        }
        if (raw instanceof int[] a) {
            return a.length == 0 ? 0 : a[0];
        }
        if (raw instanceof boolean[] a) {
            return a.length != 0 && a[0] ? 1 : 0;
        }
        if (raw instanceof String s) {
            String t = s.trim();
            try {
                return Integer.parseInt(t);
            } catch (RuntimeException ignored) {
                return (int) parseFloatOrZero(t);
            }
        }
        return 0;
    }

    /** Returns this value as a boolean (non-zero numeric values are true). */
    public boolean booleanValue() {
        if (raw instanceof Boolean b) {
            return b;
        }
        if (raw instanceof Integer i) {
            return i != 0;
        }
        if (raw instanceof Float f) {
            return f != 0f;
        }
        if (raw instanceof float[] a) {
            return a.length != 0 && a[0] != 0f;
        }
        if (raw instanceof int[] a) {
            return a.length != 0 && a[0] != 0;
        }
        if (raw instanceof boolean[] a) {
            return a.length != 0 && a[0];
        }
        if (raw instanceof String s) {
            String t = s.trim();
            if (t.equalsIgnoreCase("true")) {
                return true;
            }
            if (t.equalsIgnoreCase("false")) {
                return false;
            }
            try {
                return Float.parseFloat(t) != 0f;
            } catch (RuntimeException ignored) {
                return !t.isEmpty();
            }
        }
        return false;
    }

    public String stringValue() {
        if (raw instanceof String s) {
            return s;
        }
        if (raw instanceof float[] a) {
            return Arrays.toString(a);
        }
        if (raw instanceof int[] a) {
            return Arrays.toString(a);
        }
        if (raw instanceof boolean[] a) {
            return Arrays.toString(a);
        }
        return String.valueOf(raw);
    }

    /**
     * All components converted to floats. Scalars have length 1, vectors have
     * length 2-4, and matrices have length N*N in column-major order.
     */
    public float[] floatArray() {
        if (raw instanceof Float f) {
            return new float[]{f};
        }
        if (raw instanceof Integer i) {
            return new float[]{i};
        }
        if (raw instanceof Boolean b) {
            return new float[]{b ? 1f : 0f};
        }
        if (raw instanceof float[] a) {
            return a.clone();
        }
        if (raw instanceof int[] a) {
            float[] out = new float[a.length];
            for (int i = 0; i < a.length; i++) {
                out[i] = a[i];
            }
            return out;
        }
        if (raw instanceof boolean[] a) {
            float[] out = new float[a.length];
            for (int i = 0; i < a.length; i++) {
                out[i] = a[i] ? 1f : 0f;
            }
            return out;
        }
        if (raw instanceof String s) {
            return new float[]{parseFloatOrZero(s)};
        }
        return new float[0];
    }

    /** All components converted to ints (floats are truncated). */
    public int[] intArray() {
        if (raw instanceof Integer i) {
            return new int[]{i};
        }
        if (raw instanceof Float f) {
            return new int[]{(int) (float) f};
        }
        if (raw instanceof Boolean b) {
            return new int[]{b ? 1 : 0};
        }
        if (raw instanceof int[] a) {
            return a.clone();
        }
        if (raw instanceof float[] a) {
            int[] out = new int[a.length];
            for (int i = 0; i < a.length; i++) {
                out[i] = (int) a[i];
            }
            return out;
        }
        if (raw instanceof boolean[] a) {
            int[] out = new int[a.length];
            for (int i = 0; i < a.length; i++) {
                out[i] = a[i] ? 1 : 0;
            }
            return out;
        }
        if (raw instanceof String s) {
            String t = s.trim();
            try {
                return new int[]{Integer.parseInt(t)};
            } catch (RuntimeException ignored) {
                return new int[]{(int) parseFloatOrZero(t)};
            }
        }
        return new int[0];
    }

    /** All components converted to booleans (non-zero is true). */
    public boolean[] booleanArray() {
        if (raw instanceof Boolean b) {
            return new boolean[]{b};
        }
        if (raw instanceof Integer i) {
            return new boolean[]{i != 0};
        }
        if (raw instanceof Float f) {
            return new boolean[]{f != 0f};
        }
        if (raw instanceof boolean[] a) {
            return a.clone();
        }
        if (raw instanceof int[] a) {
            boolean[] out = new boolean[a.length];
            for (int i = 0; i < a.length; i++) {
                out[i] = a[i] != 0;
            }
            return out;
        }
        if (raw instanceof float[] a) {
            boolean[] out = new boolean[a.length];
            for (int i = 0; i < a.length; i++) {
                out[i] = a[i] != 0f;
            }
            return out;
        }
        if (raw instanceof String s) {
            return new boolean[]{booleanValue()};
        }
        return new boolean[0];
    }

    public float componentFloat(int index) {
        float[] components = floatArray();
        return index >= 0 && index < components.length ? components[index] : 0f;
    }

    public int componentInt(int index) {
        int[] components = intArray();
        return index >= 0 && index < components.length ? components[index] : 0;
    }

    @Override
    public String toString() {
        if (raw instanceof Float f) {
            return "float(" + f + ")";
        }
        if (raw instanceof Integer i) {
            return type.name().toLowerCase(Locale.ROOT) + "(" + i + ")";
        }
        if (raw instanceof Boolean b) {
            return "bool(" + b + ")";
        }
        if (raw instanceof float[] a) {
            return type.name().toLowerCase(Locale.ROOT) + Arrays.toString(a);
        }
        if (raw instanceof int[] a) {
            return type.name().toLowerCase(Locale.ROOT) + Arrays.toString(a);
        }
        if (raw instanceof boolean[] a) {
            return type.name().toLowerCase(Locale.ROOT) + Arrays.toString(a);
        }
        return type.name().toLowerCase(Locale.ROOT) + "(" + raw + ")";
    }
}
