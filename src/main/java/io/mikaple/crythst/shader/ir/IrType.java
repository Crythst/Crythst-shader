package io.mikaple.crythst.shader.ir;

import java.util.Objects;

/**
 * Backend-neutral type in the common shader IR.
 *
 * <p>Scalars/vectors/matrices carry explicit columns/rows. Arrays wrap an
 * element type; samplers carry their dimensionality/shadow/component info;
 * structs reference an {@link IrStruct}.</p>
 */
public final class IrType {
    public enum Base { VOID, BOOL, INT, UINT, FLOAT, SAMPLER, STRUCT }

    public record SamplerInfo(int dim, boolean arrayed, boolean shadow, Base sampledType,
                              String keyword, int imageFormat) {
        public SamplerInfo(int dim, boolean arrayed, boolean shadow, Base sampledType,
                           String keyword) {
            this(dim, arrayed, shadow, sampledType, keyword, 0);
        }

        public SamplerInfo withImageFormat(int format) {
            return new SamplerInfo(dim, arrayed, shadow, sampledType, keyword, format);
        }

        public boolean isImage() {
            return keyword != null && keyword.contains("image");
        }

        public static SamplerInfo parse(String keyword) {
            boolean shadow = keyword.endsWith("Shadow");
            String core = shadow ? keyword.substring(0, keyword.length() - "Shadow".length()) : keyword;
            Base sampled = Base.FLOAT;
            if (core.startsWith("usampler") || core.startsWith("uimage")) {
                sampled = Base.UINT;
                core = core.substring(1);
            } else if (core.startsWith("isampler") || core.startsWith("iimage")) {
                sampled = Base.INT;
                core = core.substring(1);
            }
            boolean image;
            String prefix;
            if (core.startsWith("sampler")) {
                image = false;
                prefix = "sampler";
            } else if (core.startsWith("image")) {
                image = true;
                prefix = "image";
                shadow = false;
            } else {
                return null;
            }
            String rest = core.substring(prefix.length());
            int dim;
            boolean arrayed = false;
            switch (rest) {
                case "1D" -> dim = 1;
                case "2D" -> dim = 2;
                case "3D" -> dim = 3;
                case "Cube" -> dim = 3;
                case "2DRect" -> dim = 2;
                case "Buffer" -> dim = 2;
                case "2DArray" -> {
                    dim = 2;
                    arrayed = true;
                }
                case "1DArray" -> {
                    dim = 1;
                    arrayed = true;
                }
                case "CubeArray" -> {
                    dim = 3;
                    arrayed = true;
                }
                default -> {
                    return null;
                }
            }
            return new SamplerInfo(dim, arrayed, shadow, sampled, keyword);
        }
    }

    public static final Base[] BASES = Base.values();

    private final Base base;
    private final int columns;
    private final int rows;
    private final IrStruct struct;
    private final IrType element;
    private final int arrayLength;
    private final SamplerInfo sampler;

    private IrType(Base base, int columns, int rows, IrStruct struct,
                   IrType element, int arrayLength, SamplerInfo sampler) {
        this.base = base;
        this.columns = columns;
        this.rows = rows;
        this.struct = struct;
        this.element = element;
        this.arrayLength = arrayLength;
        this.sampler = sampler;
    }

    public static IrType scalar(Base base) {
        return new IrType(base, 1, 1, null, null, -1, null);
    }

    public static IrType vector(Base base, int size) {
        if (size == 1) {
            return scalar(base);
        }
        return new IrType(base, 1, size, null, null, -1, null);
    }

    public static IrType matrix(int columns, int rows) {
        return new IrType(Base.FLOAT, columns, rows, null, null, -1, null);
    }

    public static IrType array(IrType element, int length) {
        return element.withArray(length);
    }

    public static IrType ofStruct(IrStruct struct) {
        return new IrType(Base.STRUCT, 1, 1, struct, null, -1, null);
    }

    public static IrType sampler(SamplerInfo info) {
        int size = info.dim() == 1 ? 1 : info.dim() == 2 ? 2 : 3;
        return new IrType(Base.SAMPLER, 1, size, null, null, -1, info);
    }

    public static final IrType VOID = new IrType(Base.VOID, 1, 1, null, null, -1, null);
    public static final IrType BOOL = scalar(Base.BOOL);
    public static final IrType INT = scalar(Base.INT);
    public static final IrType UINT = scalar(Base.UINT);
    public static final IrType FLOAT = scalar(Base.FLOAT);
    public static final IrType BOOL2 = vector(Base.BOOL, 2);
    public static final IrType BOOL3 = vector(Base.BOOL, 3);
    public static final IrType BOOL4 = vector(Base.BOOL, 4);
    public static final IrType INT2 = vector(Base.INT, 2);
    public static final IrType INT3 = vector(Base.INT, 3);
    public static final IrType INT4 = vector(Base.INT, 4);
    public static final IrType UINT2 = vector(Base.UINT, 2);
    public static final IrType UINT3 = vector(Base.UINT, 3);
    public static final IrType UINT4 = vector(Base.UINT, 4);
    public static final IrType FLOAT2 = vector(Base.FLOAT, 2);
    public static final IrType FLOAT3 = vector(Base.FLOAT, 3);
    public static final IrType FLOAT4 = vector(Base.FLOAT, 4);
    public static final IrType MAT2 = matrix(2, 2);
    public static final IrType MAT3 = matrix(3, 3);
    public static final IrType MAT4 = matrix(4, 4);
    public static final IrType MAT2x3 = matrix(2, 3);
    public static final IrType MAT2x4 = matrix(2, 4);
    public static final IrType MAT3x2 = matrix(3, 2);
    public static final IrType MAT3x4 = matrix(3, 4);
    public static final IrType MAT4x2 = matrix(4, 2);
    public static final IrType MAT4x3 = matrix(4, 3);

    public static final IrType SAMPLER2D = sampler(new SamplerInfo(2, false, false, Base.FLOAT, "sampler2D"));
    public static final IrType SAMPLER3D = sampler(new SamplerInfo(3, false, false, Base.FLOAT, "sampler3D"));
    public static final IrType SAMPLERCUBE = sampler(new SamplerInfo(3, false, false, Base.FLOAT, "samplerCube"));
    public static final IrType SAMPLER2DARRAY = sampler(new SamplerInfo(2, true, false, Base.FLOAT, "sampler2DArray"));
    public static final IrType SAMPLER2DSHADOW = sampler(new SamplerInfo(2, false, true, Base.FLOAT, "sampler2DShadow"));
    public static final IrType SAMPLERCUBESHADOW = sampler(new SamplerInfo(3, false, true, Base.FLOAT, "samplerCubeShadow"));

    /** Parses a built-in GLSL type name, or returns {@code null} for structs/typedefs. */
    public static IrType parseBuiltin(String name) {
        return switch (name) {
            case "void" -> VOID;
            case "bool" -> BOOL;
            case "int" -> INT;
            case "uint" -> UINT;
            case "float", "double" -> FLOAT;
            case "bool2", "bvec2" -> BOOL2;
            case "bool3", "bvec3" -> BOOL3;
            case "bool4", "bvec4" -> BOOL4;
            case "int2", "ivec2" -> INT2;
            case "int3", "ivec3" -> INT3;
            case "int4", "ivec4" -> INT4;
            case "uint2", "uvec2" -> UINT2;
            case "uint3", "uvec3" -> UINT3;
            case "uint4", "uvec4" -> UINT4;
            case "vec2" -> FLOAT2;
            case "vec3" -> FLOAT3;
            case "vec4" -> FLOAT4;
            case "dvec2" -> FLOAT2;
            case "dvec3" -> FLOAT3;
            case "dvec4" -> FLOAT4;
            case "mat2", "mat2x2" -> MAT2;
            case "mat3", "mat3x3" -> MAT3;
            case "mat4", "mat4x4" -> MAT4;
            case "mat2x3" -> MAT2x3;
            case "mat2x4" -> MAT2x4;
            case "mat3x2" -> MAT3x2;
            case "mat3x4" -> MAT3x4;
            case "mat4x2" -> MAT4x2;
            case "mat4x3" -> MAT4x3;
            case "dmat2" -> MAT2;
            case "dmat3" -> MAT3;
            case "dmat4" -> MAT4;
            case "sampler1D", "sampler2D", "sampler3D", "samplerCube",
                    "sampler2DArray", "sampler1DArray", "samplerCubeArray",
                    "sampler2DShadow", "samplerCubeShadow", "sampler1DArrayShadow",
                    "sampler2DArrayShadow", "sampler2DRect", "samplerBuffer",
                    "isampler1D", "isampler2D", "isampler3D", "isamplerCube",
                    "isampler2DArray", "usampler1D", "usampler2D", "usampler3D",
                    "usamplerCube", "usampler2DArray",
                    "image1D", "image2D", "image3D", "imageCube", "image2DArray",
                    "image1DArray", "imageCubeArray", "image2DRect", "imageBuffer",
                    "iimage1D", "iimage2D", "iimage3D", "iimageCube", "iimage2DArray",
                    "uimage1D", "uimage2D", "uimage3D", "uimageCube", "uimage2DArray" -> {
                SamplerInfo info = SamplerInfo.parse(name);
                yield info == null ? null : sampler(info);
            }
            default -> null;
        };
    }

    public Base base() {
        return base;
    }

    public int columns() {
        return columns;
    }

    public int rows() {
        return rows;
    }

    public IrStruct struct() {
        return struct;
    }

    public IrType element() {
        return element;
    }

    /** Array length, or -1 when this is not an array. */
    public int arrayLength() {
        return arrayLength;
    }

    public SamplerInfo sampler() {
        return sampler;
    }

    public boolean isVoid() {
        return base == Base.VOID;
    }

    public boolean isArray() {
        return element != null;
    }

    public boolean isSampler() {
        return base == Base.SAMPLER;
    }

    public boolean isStruct() {
        return base == Base.STRUCT;
    }

    public boolean isScalar() {
        return !isArray() && base != Base.SAMPLER && base != Base.STRUCT
                && base != Base.VOID && columns == 1 && rows == 1;
    }

    public boolean isVector() {
        return !isArray() && base != Base.SAMPLER && base != Base.STRUCT
                && base != Base.VOID && columns == 1 && rows > 1;
    }

    public boolean isMatrix() {
        return !isArray() && base == Base.FLOAT && columns > 1;
    }

    public boolean isNumeric() {
        return !isArray() && (base == Base.INT || base == Base.UINT || base == Base.FLOAT);
    }

    public boolean isBoolean() {
        return base == Base.BOOL && !isArray();
    }

    /** Number of scalar components of a scalar/vector/matrix (0 for others). */
    public int componentCount() {
        if (isArray() || base == Base.VOID || base == Base.SAMPLER || base == Base.STRUCT) {
            return 0;
        }
        return columns * rows;
    }

    /** Scalar type of numeric vectors/matrices, or this type for scalars. */
    public IrType componentType() {
        if (isArray()) {
            return element.componentType().withArray(arrayLength);
        }
        if (base == Base.VOID || base == Base.SAMPLER || base == Base.STRUCT) {
            return this;
        }
        return scalar(base);
    }

    /** Column vector type of a matrix. */
    public IrType columnType() {
        return vector(base, rows);
    }

    public IrType withArray(int length) {
        return new IrType(base, columns, rows, struct, this, length, sampler);
    }

    public IrType withoutArray() {
        return element == null ? this : element;
    }

    public boolean sameShape(IrType other) {
        return other != null && base == other.base && columns == other.columns
                && rows == other.rows && Objects.equals(struct, other.struct)
                && Objects.equals(sampler, other.sampler)
                && arrayLength == other.arrayLength
                && Objects.equals(element, other.element);
    }

    public String glslName() {
        if (element != null) {
            return element.glslName();
        }
        return switch (base) {
            case VOID -> "void";
            case STRUCT -> struct == null ? "struct" : struct.name();
            case SAMPLER -> sampler == null ? "sampler" : sampler.keyword();
            case BOOL -> switch (rows) { case 1 -> "bool"; case 2 -> "bool2"; case 3 -> "bool3"; default -> "bool4"; };
            case INT -> switch (rows) { case 1 -> "int"; case 2 -> "int2"; case 3 -> "int3"; default -> "int4"; };
            case UINT -> switch (rows) { case 1 -> "uint"; case 2 -> "uint2"; case 3 -> "uint3"; default -> "uint4"; };
            case FLOAT -> {
                if (columns > 1) {
                    if (columns == rows) {
                        yield "mat" + columns;
                    }
                    yield "mat" + columns + "x" + rows;
                }
                yield switch (rows) { case 1 -> "float"; case 2 -> "vec2"; case 3 -> "vec3"; default -> "vec4"; };
            }
        };
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) {
            return true;
        }
        if (!(obj instanceof IrType other)) {
            return false;
        }
        return base == other.base && columns == other.columns && rows == other.rows
                && arrayLength == other.arrayLength && Objects.equals(element, other.element)
                && struct == other.struct && Objects.equals(sampler, other.sampler);
    }

    @Override
    public int hashCode() {
        return Objects.hash(base, columns, rows, arrayLength, element,
                struct == null ? null : struct.name(), sampler);
    }

    @Override
    public String toString() {
        if (element != null) {
            return element.glslName() + "[" + (arrayLength < 0 ? "" : arrayLength) + "]";
        }
        return glslName();
    }
}
