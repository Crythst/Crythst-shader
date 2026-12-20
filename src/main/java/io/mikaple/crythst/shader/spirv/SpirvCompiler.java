package io.mikaple.crythst.shader.spirv;

import io.mikaple.crythst.shader.ir.IrExpr;
import io.mikaple.crythst.shader.ir.IrFunction;
import io.mikaple.crythst.shader.ir.IrModule;
import io.mikaple.crythst.shader.ir.IrStmt;
import io.mikaple.crythst.shader.ir.IrStruct;
import io.mikaple.crythst.shader.ir.IrType;
import io.mikaple.crythst.shader.ir.IrUniformBlock;
import io.mikaple.crythst.shader.ir.IrVariable;
import io.mikaple.crythst.shader.ir.Std140Layout;
import io.mikaple.crythst.shader.lang.ShaderCompileException;
import io.mikaple.crythst.shader.pack.ProgramStage;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Lowers the common shader IR to Vulkan-targeted SPIR-V 1.0 binary.
 */
public final class SpirvCompiler {
    // ---- SPIR-V opcodes --------------------------------------------------
    private static final int OP_UNDEF = 1;
    private static final int OP_NAME = 5;
    private static final int OP_MEMBER_NAME = 6;
    private static final int OP_EXT_INST_IMPORT = 11;
    private static final int OP_EXT_INST = 12;
    private static final int OP_MEMORY_MODEL = 14;
    private static final int OP_ENTRY_POINT = 15;
    private static final int OP_EXECUTION_MODE = 16;
    private static final int OP_CAPABILITY = 17;
    private static final int OP_TYPE_VOID = 19;
    private static final int OP_TYPE_BOOL = 20;
    private static final int OP_TYPE_INT = 21;
    private static final int OP_TYPE_FLOAT = 22;
    private static final int OP_TYPE_VECTOR = 23;
    private static final int OP_TYPE_MATRIX = 24;
    private static final int OP_TYPE_IMAGE = 25;
    private static final int OP_TYPE_SAMPLED_IMAGE = 27;
    private static final int OP_TYPE_ARRAY = 28;
    private static final int OP_TYPE_STRUCT = 30;
    private static final int OP_TYPE_POINTER = 32;
    private static final int OP_TYPE_FUNCTION = 33;
    private static final int OP_CONSTANT_TRUE = 41;
    private static final int OP_CONSTANT_FALSE = 42;
    private static final int OP_CONSTANT = 43;
    private static final int OP_CONSTANT_COMPOSITE = 44;
    private static final int OP_CONSTANT_NULL = 46;
    private static final int OP_FUNCTION = 54;
    private static final int OP_FUNCTION_PARAMETER = 55;
    private static final int OP_FUNCTION_END = 56;
    private static final int OP_FUNCTION_CALL = 57;
    private static final int OP_VARIABLE = 59;
    private static final int OP_IMAGE_TEXEL_POINTER = 60;
    private static final int OP_LOAD = 61;
    private static final int OP_STORE = 62;
    private static final int OP_ACCESS_CHAIN = 65;
    private static final int OP_DECORATE = 71;
    private static final int OP_MEMBER_DECORATE = 72;
    private static final int OP_VECTOR_EXTRACT_DYNAMIC = 77;
    private static final int OP_VECTOR_INSERT_DYNAMIC = 78;
    private static final int OP_VECTOR_SHUFFLE = 79;
    private static final int OP_COMPOSITE_CONSTRUCT = 80;
    private static final int OP_COMPOSITE_EXTRACT = 81;
    private static final int OP_COMPOSITE_INSERT = 82;
    private static final int OP_TRANSPOSE = 84;
    private static final int OP_SAMPLED_IMAGE = 86;
    private static final int OP_IMAGE_SAMPLE_IMPLICIT_LOD = 87;
    private static final int OP_IMAGE_SAMPLE_EXPLICIT_LOD = 88;
    private static final int OP_IMAGE_SAMPLE_DREF_IMPLICIT_LOD = 89;
    private static final int OP_IMAGE_SAMPLE_DREF_EXPLICIT_LOD = 90;
    private static final int OP_IMAGE_FETCH = 95;
    private static final int OP_IMAGE_GATHER = 96;
    private static final int OP_IMAGE_DREF_GATHER = 97;
    private static final int OP_IMAGE_READ = 98;
    private static final int OP_IMAGE_WRITE = 99;
    private static final int OP_IMAGE = 100;
    private static final int OP_IMAGE_QUERY_SIZE_LOD = 103;
    private static final int OP_IMAGE_QUERY_SIZE = 104;
    private static final int OP_IMAGE_QUERY_LOD = 105;
    private static final int OP_IMAGE_QUERY_LEVELS = 106;
    private static final int OP_ATOMIC_S_MIN = 236;
    private static final int OP_ATOMIC_U_MIN = 237;
    private static final int OP_ATOMIC_S_MAX = 238;
    private static final int OP_ATOMIC_U_MAX = 239;
    private static final int OP_CONVERT_F_TO_U = 109;
    private static final int OP_CONVERT_F_TO_S = 110;
    private static final int OP_CONVERT_S_TO_F = 111;
    private static final int OP_CONVERT_U_TO_F = 112;
    private static final int OP_BITCAST = 124;
    private static final int OP_S_NEGATE = 126;
    private static final int OP_F_NEGATE = 127;
    private static final int OP_I_ADD = 128;
    private static final int OP_F_ADD = 129;
    private static final int OP_I_SUB = 130;
    private static final int OP_F_SUB = 131;
    private static final int OP_I_MUL = 132;
    private static final int OP_F_MUL = 133;
    private static final int OP_U_DIV = 134;
    private static final int OP_S_DIV = 135;
    private static final int OP_F_DIV = 136;
    private static final int OP_U_MOD = 137;
    private static final int OP_S_REM = 138;
    private static final int OP_F_REM = 140;
    private static final int OP_F_MOD = 141;
    private static final int OP_VECTOR_TIMES_SCALAR = 142;
    private static final int OP_MATRIX_TIMES_SCALAR = 143;
    private static final int OP_VECTOR_TIMES_MATRIX = 144;
    private static final int OP_MATRIX_TIMES_VECTOR = 145;
    private static final int OP_MATRIX_TIMES_MATRIX = 146;
    private static final int OP_OUTER_PRODUCT = 147;
    private static final int OP_DOT = 148;
    private static final int OP_ANY = 154;
    private static final int OP_ALL = 155;
    private static final int OP_IS_NAN = 156;
    private static final int OP_IS_INF = 157;
    private static final int OP_LOGICAL_EQUAL = 164;
    private static final int OP_LOGICAL_NOT_EQUAL = 165;
    private static final int OP_LOGICAL_OR = 166;
    private static final int OP_LOGICAL_AND = 167;
    private static final int OP_LOGICAL_NOT = 168;
    private static final int OP_SELECT = 169;
    private static final int OP_I_EQUAL = 170;
    private static final int OP_I_NOT_EQUAL = 171;
    private static final int OP_U_GREATER_THAN = 172;
    private static final int OP_S_GREATER_THAN = 173;
    private static final int OP_U_GREATER_THAN_EQUAL = 174;
    private static final int OP_S_GREATER_THAN_EQUAL = 175;
    private static final int OP_U_LESS_THAN = 176;
    private static final int OP_S_LESS_THAN = 177;
    private static final int OP_U_LESS_THAN_EQUAL = 178;
    private static final int OP_S_LESS_THAN_EQUAL = 179;
    private static final int OP_F_ORD_EQUAL = 180;
    private static final int OP_F_ORD_NOT_EQUAL = 182;
    private static final int OP_F_ORD_LESS_THAN = 184;
    private static final int OP_F_ORD_GREATER_THAN = 186;
    private static final int OP_F_ORD_LESS_THAN_EQUAL = 188;
    private static final int OP_F_ORD_GREATER_THAN_EQUAL = 190;
    private static final int OP_SHIFT_RIGHT_LOGICAL = 194;
    private static final int OP_SHIFT_RIGHT_ARITHMETIC = 195;
    private static final int OP_SHIFT_LEFT_LOGICAL = 196;
    private static final int OP_BITWISE_OR = 197;
    private static final int OP_BITWISE_XOR = 198;
    private static final int OP_BITWISE_AND = 199;
    private static final int OP_NOT = 200;
    private static final int OP_BIT_FIELD_INSERT = 201;
    private static final int OP_BIT_FIELD_S_EXTRACT = 202;
    private static final int OP_BIT_FIELD_U_EXTRACT = 203;
    private static final int OP_BIT_REVERSE = 204;
    private static final int OP_BIT_COUNT = 205;
    private static final int OP_DPDX = 207;
    private static final int OP_DPDY = 208;
    private static final int OP_FWIDTH = 209;
    private static final int OP_LOOP_MERGE = 246;
    private static final int OP_SELECTION_MERGE = 247;
    private static final int OP_LABEL = 248;
    private static final int OP_BRANCH = 249;
    private static final int OP_BRANCH_CONDITIONAL = 250;
    private static final int OP_SWITCH = 251;
    private static final int OP_KILL = 252;
    private static final int OP_RETURN = 253;
    private static final int OP_RETURN_VALUE = 254;

    // ---- Enumerants ------------------------------------------------------
    private static final int SC_UNIFORM_CONSTANT = 0;
    private static final int SC_IMAGE = 11;
    private static final int SC_INPUT = 1;
    private static final int SC_UNIFORM = 2;
    private static final int SC_OUTPUT = 3;
    private static final int SC_PRIVATE = 6;
    private static final int SC_FUNCTION = 7;

    private static final int DEC_BLOCK = 2;
    private static final int DEC_COL_MAJOR = 5;
    private static final int DEC_ARRAY_STRIDE = 6;
    private static final int DEC_MATRIX_STRIDE = 7;
    private static final int DEC_BUILTIN = 11;
    private static final int DEC_NO_PERSPECTIVE = 13;
    private static final int DEC_FLAT = 14;
    private static final int DEC_LOCATION = 30;
    private static final int DEC_BINDING = 33;
    private static final int DEC_DESCRIPTOR_SET = 34;
    private static final int DEC_OFFSET = 35;

    private static final int BUILTIN_POSITION = 0;
    private static final int BUILTIN_POINT_SIZE = 1;
    private static final int BUILTIN_FRAG_COORD = 15;
    private static final int BUILTIN_POINT_COORD = 16;
    private static final int BUILTIN_FRONT_FACING = 17;
    private static final int BUILTIN_FRAG_DEPTH = 22;
    private static final int BUILTIN_VERTEX_INDEX = 42;
    private static final int BUILTIN_INSTANCE_INDEX = 43;

    private static final int EXEC_MODEL_VERTEX = 0;
    private static final int EXEC_MODEL_FRAGMENT = 4;
    private static final int EXEC_MODE_ORIGIN_UPPER_LEFT = 7;

    private static final int IMG_OP_LOD = 0x2;
    private static final int IMG_OP_GRAD = 0x4;
    private static final int IMG_OP_CONST_OFFSET = 0x8;

    // GLSL.std.450 instruction numbers (verified against glslangValidator).
    private static final int GLSL_ROUND = 1;
    private static final int GLSL_ROUND_EVEN = 2;
    private static final int GLSL_TRUNC = 3;
    private static final int GLSL_F_ABS = 4;
    private static final int GLSL_S_ABS = 5;
    private static final int GLSL_F_SIGN = 6;
    private static final int GLSL_S_SIGN = 7;
    private static final int GLSL_FLOOR = 8;
    private static final int GLSL_CEIL = 9;
    private static final int GLSL_FRACT = 10;
    private static final int GLSL_RADIANS = 11;
    private static final int GLSL_DEGREES = 12;
    private static final int GLSL_SIN = 13;
    private static final int GLSL_COS = 14;
    private static final int GLSL_TAN = 15;
    private static final int GLSL_ASIN = 16;
    private static final int GLSL_ACOS = 17;
    private static final int GLSL_ATAN = 18;
    private static final int GLSL_SINH = 19;
    private static final int GLSL_COSH = 20;
    private static final int GLSL_TANH = 21;
    private static final int GLSL_ASINH = 22;
    private static final int GLSL_ACOSH = 23;
    private static final int GLSL_ATANH = 24;
    private static final int GLSL_ATAN2 = 25;
    private static final int GLSL_POW = 26;
    private static final int GLSL_EXP = 27;
    private static final int GLSL_LOG = 28;
    private static final int GLSL_EXP2 = 29;
    private static final int GLSL_LOG2 = 30;
    private static final int GLSL_SQRT = 31;
    private static final int GLSL_INVERSE_SQRT = 32;
    private static final int GLSL_DETERMINANT = 33;
    private static final int GLSL_MATRIX_INVERSE = 34;
    private static final int GLSL_F_MIN = 37;
    private static final int GLSL_U_MIN = 38;
    private static final int GLSL_S_MIN = 39;
    private static final int GLSL_F_MAX = 40;
    private static final int GLSL_U_MAX = 41;
    private static final int GLSL_S_MAX = 42;
    private static final int GLSL_F_CLAMP = 43;
    private static final int GLSL_U_CLAMP = 44;
    private static final int GLSL_S_CLAMP = 45;
    private static final int GLSL_F_MIX = 46;
    private static final int GLSL_STEP = 48;
    private static final int GLSL_SMOOTH_STEP = 49;
    private static final int GLSL_FMA = 50;
    private static final int GLSL_LDEXP = 53;
    private static final int GLSL_PACK_SNORM4X8 = 54;
    private static final int GLSL_PACK_UNORM4X8 = 55;
    private static final int GLSL_PACK_SNORM2X16 = 56;
    private static final int GLSL_PACK_UNORM2X16 = 57;
    private static final int GLSL_PACK_HALF2X16 = 58;
    private static final int GLSL_UNPACK_SNORM2X16 = 60;
    private static final int GLSL_UNPACK_UNORM2X16 = 61;
    private static final int GLSL_UNPACK_HALF2X16 = 62;
    private static final int GLSL_UNPACK_SNORM4X8 = 63;
    private static final int GLSL_UNPACK_UNORM4X8 = 64;
    private static final int GLSL_LENGTH = 66;
    private static final int GLSL_DISTANCE = 67;
    private static final int GLSL_CROSS = 68;
    private static final int GLSL_NORMALIZE = 69;
    private static final int GLSL_FACE_FORWARD = 70;
    private static final int GLSL_REFLECT = 71;
    private static final int GLSL_REFRACT = 72;
    private static final int GLSL_FIND_I_LSB = 73;
    private static final int GLSL_FIND_S_MSB = 74;
    private static final int GLSL_FIND_U_MSB = 75;

    private static final Map<String, Integer> FLOAT_UNARY_EXT = Map.ofEntries(
            Map.entry("sin", GLSL_SIN), Map.entry("cos", GLSL_COS), Map.entry("tan", GLSL_TAN),
            Map.entry("asin", GLSL_ASIN), Map.entry("acos", GLSL_ACOS), Map.entry("sinh", GLSL_SINH),
            Map.entry("cosh", GLSL_COSH), Map.entry("tanh", GLSL_TANH), Map.entry("asinh", GLSL_ASINH),
            Map.entry("acosh", GLSL_ACOSH), Map.entry("atanh", GLSL_ATANH),
            Map.entry("radians", GLSL_RADIANS), Map.entry("degrees", GLSL_DEGREES),
            Map.entry("exp", GLSL_EXP), Map.entry("log", GLSL_LOG), Map.entry("exp2", GLSL_EXP2),
            Map.entry("log2", GLSL_LOG2), Map.entry("sqrt", GLSL_SQRT),
            Map.entry("inversesqrt", GLSL_INVERSE_SQRT), Map.entry("floor", GLSL_FLOOR),
            Map.entry("trunc", GLSL_TRUNC), Map.entry("round", GLSL_ROUND),
            Map.entry("roundEven", GLSL_ROUND_EVEN), Map.entry("ceil", GLSL_CEIL),
            Map.entry("fract", GLSL_FRACT)
    );

    private final IrModule module;
    private int nextId = 1;

    private final List<int[]> typeConstInstrs = new ArrayList<>();
    private final List<int[]> globalInstrs = new ArrayList<>();
    private final List<int[]> nameInstrs = new ArrayList<>();
    private final List<int[]> decorationInstrs = new ArrayList<>();
    private final List<int[]> functionInstrs = new ArrayList<>();

    private final Map<String, Integer> scalarTypeIds = new HashMap<>();
    private final Map<String, Integer> vectorTypeIds = new HashMap<>();
    private final Map<String, Integer> matrixTypeIds = new HashMap<>();
    private final Map<String, Integer> arrayTypeIds = new HashMap<>();
    private final Map<String, Integer> structTypeIds = new HashMap<>();
    private final Map<String, int[]> samplerImageTypeIds = new HashMap<>();
    private final Map<Long, Integer> pointerTypeIds = new HashMap<>();
    private final Map<String, Integer> functionTypeIds = new HashMap<>();
    private final Map<Integer, Integer> intConstants = new HashMap<>();
    private final Map<Integer, Integer> uintConstants = new HashMap<>();
    private final Map<Integer, Integer> floatConstants = new HashMap<>();
    private final Map<Integer, Integer> nullConstants = new HashMap<>();
    private final Map<Integer, Integer> undefIds = new HashMap<>();
    private final Set<Integer> namedIds = new HashSet<>();

    private int glslStdId;
    private int mainId;
    private boolean usedImageQuery;
    private boolean usedImageGatherExtended;
    private boolean usesFragDepth;
    private final Set<Integer> extraCapabilities = new LinkedHashSet<>();
    private final Map<String, Integer> intVectorConstantCache = new HashMap<>();
    private int fallbackBinding;

    private final Map<String, GlobalInfo> globalsByName = new LinkedHashMap<>();
    private final List<GlobalInit> globalInits = new ArrayList<>();
    private final List<Integer> entryInterface = new ArrayList<>();
    private final Map<IrFunction, Integer> functionIds = new LinkedHashMap<>();

    private int packedUboVarId;
    private int packedUboStructId;

    private final Set<Integer> usedInputLocations = new HashSet<>();
    private final Set<Integer> usedOutputLocations = new HashSet<>();
    private final Set<IrUniformBlock> emittedBlocks = new HashSet<>();

    private FnCtx cur;

    private SpirvCompiler(IrModule module) {
        this.module = module;
    }

    public static byte[] compile(IrModule module) {
        if (module == null) {
            throw new ShaderCompileException("cannot compile null module");
        }
        return new SpirvCompiler(module).run();
    }

    private byte[] run() {
        if (module.stage != ProgramStage.VERTEX && module.stage != ProgramStage.FRAGMENT) {
            throw new ShaderCompileException("SPIR-V backend only supports vertex and fragment shaders");
        }
        IrFunction entry = module.entryPoint();
        if (entry == null) {
            throw new ShaderCompileException("shader has no main() function");
        }
        if (!entry.returnType.isVoid() || !entry.parameters.isEmpty()) {
            throw new ShaderCompileException("main() must be void with no parameters");
        }
        for (IrFunction fn : module.functions) {
            functionIds.put(fn, allocId());
        }
        mainId = functionIds.get(entry);

        setupGlobals();

        for (IrFunction fn : module.functions) {
            if (fn == entry) {
                continue;
            }
            emitFunction(fn, false);
        }
        emitFunction(entry, true);

        List<int[]> all = new ArrayList<>();
        addInstr(all, OP_CAPABILITY, 1); // Shader
        if (usedImageQuery) {
            addInstr(all, OP_CAPABILITY, 50); // ImageQuery
        }
        if (usedImageGatherExtended) {
            addInstr(all, OP_CAPABILITY, 25); // ImageGatherExtended
        }
        for (int cap : extraCapabilities) {
            addInstr(all, OP_CAPABILITY, cap);
        }
        if (glslStdId != 0) {
            addInstrWithLiteralString(all, OP_EXT_INST_IMPORT, new int[]{glslStdId}, "GLSL.std.450");
        }
        addInstr(all, OP_MEMORY_MODEL, 0, 1); // Logical, GLSL450
        addInstrWithLiteralString(all, OP_ENTRY_POINT,
                prepend(module.stage == ProgramStage.VERTEX ? EXEC_MODEL_VERTEX : EXEC_MODEL_FRAGMENT, mainId),
                "main");
        // Patch interface ids into the entry point instruction.
        patchEntryInterface(all, entryInterface);
        if (module.stage == ProgramStage.FRAGMENT) {
            addInstr(all, OP_EXECUTION_MODE, mainId, EXEC_MODE_ORIGIN_UPPER_LEFT);
            if (usesFragDepth) {
                addInstr(all, OP_EXECUTION_MODE, mainId, 12); // DepthReplacing
            }
        }
        all.addAll(nameInstrs);
        all.addAll(decorationInstrs);
        all.addAll(typeConstInstrs);
        all.addAll(globalInstrs);
        all.addAll(functionInstrs);

        int bound = nextId;
        int totalWords = 5;
        for (int[] ins : all) {
            totalWords += ins.length;
        }
        byte[] out = new byte[totalWords * 4];
        putWord(out, 0, 0x07230203);
        putWord(out, 4, 0x00010000);
        putWord(out, 8, 0);
        putWord(out, 12, bound);
        putWord(out, 16, 0);
        int offset = 20;
        for (int[] ins : all) {
            for (int word : ins) {
                putWord(out, offset, word);
                offset += 4;
            }
        }
        return out;
    }

    private static void putWord(byte[] out, int offset, int word) {
        out[offset] = (byte) (word & 0xff);
        out[offset + 1] = (byte) ((word >>> 8) & 0xff);
        out[offset + 2] = (byte) ((word >>> 16) & 0xff);
        out[offset + 3] = (byte) ((word >>> 24) & 0xff);
    }

    private static int[] prepend(int first, int second) {
        return new int[]{first, second};
    }

    private static void addInstrWithLiteralString(List<int[]> out, int opcode, int[] prefix, String string) {
        int[] str = literalString(string);
        // Replace the trailing placeholder that represents the entry point id with
        // the actual instruction: opcode, prefix operands..., string words...
        int[] ins = new int[1 + prefix.length + str.length];
        ins[0] = ((1 + prefix.length + str.length) << 16) | opcode;
        System.arraycopy(prefix, 0, ins, 1, prefix.length);
        System.arraycopy(str, 0, ins, 1 + prefix.length, str.length);
        out.add(ins);
    }

    private void addInstr(List<int[]> out, int opcode, int... operands) {
        int wc = 1 + operands.length;
        int[] ins = new int[wc];
        ins[0] = (wc << 16) | opcode;
        System.arraycopy(operands, 0, ins, 1, operands.length);
        out.add(ins);
    }

    private static int[] literalString(String s) {
        byte[] bytes = new byte[s.length() + 1];
        for (int i = 0; i < s.length(); i++) {
            bytes[i] = (byte) s.charAt(i);
        }
        int words = (bytes.length + 3) / 4;
        int[] result = new int[words];
        for (int i = 0; i < bytes.length; i++) {
            result[i / 4] |= (bytes[i] & 0xff) << ((i % 4) * 8);
        }
        return result;
    }

    private int allocId() {
        int id = nextId++;
        if (id >= 0x3FFFFF) {
            throw new ShaderCompileException("SPIR-V id space exhausted");
        }
        return id;
    }

    // =====================================================================
    // Types, constants, names, decorations
    // =====================================================================

    private void name(int id, String text) {
        if (text == null || text.isEmpty()) {
            text = "t" + id;
        }
        if (namedIds.add(id)) {
            int[] str = literalString(text);
            int wc = 1 + 1 + str.length;
            int[] ins = new int[wc];
            ins[0] = (wc << 16) | OP_NAME;
            ins[1] = id;
            System.arraycopy(str, 0, ins, 2, str.length);
            nameInstrs.add(ins);
        }
    }

    private void memberName(int structId, int member, String text) {
        int[] str = literalString(text == null ? "" : text);
        int wc = 1 + 2 + str.length;
        int[] ins = new int[wc];
        ins[0] = (wc << 16) | OP_MEMBER_NAME;
        ins[1] = structId;
        ins[2] = member;
        System.arraycopy(str, 0, ins, 3, str.length);
        nameInstrs.add(ins);
    }

    private void decorate(int target, int decoration, int... literals) {
        int wc = 1 + 2 + literals.length;
        int[] ins = new int[wc];
        ins[0] = (wc << 16) | OP_DECORATE;
        ins[1] = target;
        ins[2] = decoration;
        System.arraycopy(literals, 0, ins, 3, literals.length);
        decorationInstrs.add(ins);
    }

    private void memberDecorate(int structId, int member, int decoration, int... literals) {
        int wc = 1 + 3 + literals.length;
        int[] ins = new int[wc];
        ins[0] = (wc << 16) | OP_MEMBER_DECORATE;
        ins[1] = structId;
        ins[2] = member;
        ins[3] = decoration;
        System.arraycopy(literals, 0, ins, 4, literals.length);
        decorationInstrs.add(ins);
    }

    private int scalarTypeId(IrType.Base base) {
        String key = base.name();
        Integer existing = scalarTypeIds.get(key);
        if (existing != null) {
            return existing;
        }
        int id = allocId();
        switch (base) {
            case VOID -> {
                addTypeInstr(OP_TYPE_VOID, id);
                name(id, "void");
            }
            case BOOL -> {
                addTypeInstr(OP_TYPE_BOOL, id);
                name(id, "bool");
            }
            case INT -> {
                addTypeResultInstr(OP_TYPE_INT, id, 32, 1);
                name(id, "int");
            }
            case UINT -> {
                addTypeResultInstr(OP_TYPE_INT, id, 32, 0);
                name(id, "uint");
            }
            case FLOAT -> {
                addTypeResultInstr(OP_TYPE_FLOAT, id, 32);
                name(id, "float");
            }
            default -> throw new ShaderCompileException("unsupported scalar base " + base);
        }
        scalarTypeIds.put(key, id);
        return id;
    }

    private void addTypeInstr(int opcode, int resultId) {
        int wc = 2;
        int[] ins = new int[]{((wc << 16) | opcode), resultId};
        typeConstInstrs.add(ins);
    }

    private void addTypeResultInstr(int opcode, int resultId, int... operands) {
        int wc = 2 + operands.length;
        int[] ins = new int[wc];
        ins[0] = (wc << 16) | opcode;
        ins[1] = resultId;
        System.arraycopy(operands, 0, ins, 2, operands.length);
        typeConstInstrs.add(ins);
    }

    private int vectorTypeId(IrType.Base base, int rows) {
        if (rows <= 1) {
            return scalarTypeId(base);
        }
        String key = base.name() + "x" + rows;
        Integer existing = vectorTypeIds.get(key);
        if (existing != null) {
            return existing;
        }
        int comp = scalarTypeId(base);
        int id = allocId();
        addTypeResultInstr(OP_TYPE_VECTOR, id, comp, rows);
        name(id, switch (base) {
            case BOOL -> "bvec" + rows;
            case INT -> "ivec" + rows;
            case UINT -> "uvec" + rows;
            case FLOAT -> "vec" + rows;
            default -> "vec" + rows;
        });
        vectorTypeIds.put(key, id);
        return id;
    }

    private int matrixTypeId(int columns, int rows) {
        String key = columns + "x" + rows;
        Integer existing = matrixTypeIds.get(key);
        if (existing != null) {
            return existing;
        }
        int colType = vectorTypeId(IrType.Base.FLOAT, rows);
        int id = allocId();
        addTypeResultInstr(OP_TYPE_MATRIX, id, colType, columns);
        name(id, columns == rows ? "mat" + columns : "mat" + columns + "x" + rows);
        matrixTypeIds.put(key, id);
        return id;
    }

    /**
     * RenderPearl/Vulkan 1.0 pipeline validation in this Minecraft version does
     * not accept 3D image dimensions or storage images. Legacy packs frequently
     * use them for auxiliary/cloud data, so lower 3D textures to 2D and storage
     * images to sampled textures (loads become texel fetches, writes are no-ops)
     * to keep the rest of the pack runnable.
     */
    private static int compatibilityDim(IrType.SamplerInfo info) {
        // Real 3D sampled images are supported by the Vulkan backend (custom
        // 3D LUT textures are bound as VK_IMAGE_VIEW_TYPE_3D).
        return info.dim();
    }

    private int[] samplerImageTypes(IrType.SamplerInfo info) {
        int sampledScalar = scalarTypeId(info.sampledType());
        boolean cube = info.keyword() != null && info.keyword().contains("Cube");
        boolean storage = info.isImage();
        int compatDim = compatibilityDim(info);
        int dim;
        if (compatDim == 1) {
            dim = 0;
            extraCapabilities.add(43); // Sampled1D
        } else if (compatDim == 2) {
            dim = 1;
        } else {
            dim = cube ? 3 : 2;
        }
        if (cube && info.arrayed()) {
            extraCapabilities.add(45); // SampledCubeArray
        }
        int arrayed = info.arrayed() ? 1 : 0;
        int depth = info.shadow() ? 1 : 0;
        int format = storage ? info.imageFormat() : 0;
        int sampled = storage ? 2 : 1;
        String key = sampledScalar + ":" + dim + ":" + depth + ":" + arrayed + ":"
                + sampled + ":" + format;
        int[] existing = samplerImageTypeIds.get(key);
        if (existing != null) {
            return existing;
        }
        if (storage) {
            if (format != 0) {
                extraCapabilities.add(49); // StorageImageExtendedFormats
            } else {
                // GLSL storage images declared without a layout format use
                // Unknown format and require the WithoutFormat capabilities.
                extraCapabilities.add(55); // StorageImageReadWithoutFormat
                extraCapabilities.add(56); // StorageImageWriteWithoutFormat
            }
        }
        int imageId = allocId();
        addTypeResultInstr(OP_TYPE_IMAGE, imageId, sampledScalar, dim, depth, arrayed, 0,
                sampled, format);
        name(imageId, "image:" + (info.keyword() == null ? key : info.keyword()));
        int sampledId;
        if (storage) {
            sampledId = imageId;
        } else {
            sampledId = allocId();
            addTypeResultInstr(OP_TYPE_SAMPLED_IMAGE, sampledId, imageId);
            name(sampledId, "sampledImage:" + (info.keyword() == null ? key : info.keyword()));
        }
        int[] res = new int[]{imageId, sampledId};
        samplerImageTypeIds.put(key, res);
        return res;
    }

    private int sampledImageTypeId(IrType.SamplerInfo info) {
        return samplerImageTypes(info)[1];
    }

    private int imageTypeId(IrType.SamplerInfo info) {
        return samplerImageTypes(info)[0];
    }

    private int typeId(IrType type) {
        if (type == null) {
            throw new ShaderCompileException("missing IR type");
        }
        if (type.isArray()) {
            int length = Math.max(1, type.arrayLength());
            IrType element = type.withoutArray();
            int elemId = typeId(element);
            int lenId = intConst(length);
            String key = elemId + "[" + length + "]";
            Integer existing = arrayTypeIds.get(key);
            if (existing != null) {
                return existing;
            }
            int id = allocId();
            addTypeResultInstr(OP_TYPE_ARRAY, id, elemId, lenId);
            name(id, "array");
            if (!element.isSampler()) {
                decorate(id, DEC_ARRAY_STRIDE, Std140Layout.arrayStride(type));
            }
            arrayTypeIds.put(key, id);
            return id;
        }
        if (type.isSampler()) {
            if (type.sampler() == null) {
                throw new ShaderCompileException("sampler type without sampler info");
            }
            // Storage images use a plain OpTypeImage; samplers use OpTypeSampledImage.
            if (type.sampler().isImage()) {
                return imageTypeId(type.sampler());
            }
            return sampledImageTypeId(type.sampler());
        }
        if (type.isStruct()) {
            return structTypeId(type.struct());
        }
        if (type.isVoid()) {
            return scalarTypeId(IrType.Base.VOID);
        }
        if (type.isMatrix()) {
            return matrixTypeId(type.columns(), type.rows());
        }
        if (type.isVector()) {
            return vectorTypeId(type.base(), type.rows());
        }
        return scalarTypeId(type.base());
    }

    private String typeSignature(IrType type) {
        if (type == null) {
            return "?";
        }
        if (type.isArray()) {
            return typeSignature(type.withoutArray()) + "[" + type.arrayLength() + "]";
        }
        if (type.isStruct()) {
            return "S:" + (type.struct() == null ? "?" : type.struct().name());
        }
        if (type.isSampler()) {
            return type.sampler() == null ? "sampler" : type.sampler().keyword();
        }
        return type.glslName();
    }

    private int structTypeId(IrStruct struct) {
        if (struct == null) {
            throw new ShaderCompileException("struct type without definition");
        }
        StringBuilder keyBuilder = new StringBuilder("S:").append(struct.name()).append('{');
        for (IrStruct.Field f : struct.fields()) {
            keyBuilder.append(f.name).append(':').append(typeSignature(f.type)).append(';');
        }
        String key = keyBuilder.toString();
        Integer existing = structTypeIds.get(key);
        if (existing != null) {
            return existing;
        }
        List<Integer> fieldIds = new ArrayList<>();
        for (IrStruct.Field f : struct.fields()) {
            fieldIds.add(typeId(f.type));
        }
        int id = allocId();
        int[] operands = new int[fieldIds.size()];
        for (int i = 0; i < fieldIds.size(); i++) {
            operands[i] = fieldIds.get(i);
        }
        addTypeResultInstr(OP_TYPE_STRUCT, id, operands);
        name(id, struct.name());
        List<IrStruct.Field> copy = new ArrayList<>();
        for (IrStruct.Field f : struct.fields()) {
            copy.add(new IrStruct.Field(f.name, f.type));
        }
        Std140Layout.layout(copy);
        for (int i = 0; i < struct.fields().size(); i++) {
            memberName(id, i, struct.fields().get(i).name);
            memberDecorateOffsetAndMatrix(id, i, copy.get(i).offset, struct.fields().get(i).type);
        }
        structTypeIds.put(key, id);
        return id;
    }

    private void memberDecorateOffsetAndMatrix(int structId, int member, int offset, IrType type) {
        memberDecorate(structId, member, DEC_OFFSET, offset);
        decorateMatrixMember(structId, member, type);
    }

    private void decorateMatrixMember(int structId, int member, IrType type) {
        IrType inner = type;
        while (inner.isArray()) {
            inner = inner.withoutArray();
        }
        if (inner.isMatrix()) {
            int stride = 16;
            memberDecorate(structId, member, DEC_MATRIX_STRIDE, stride);
            memberDecorate(structId, member, DEC_COL_MAJOR);
        }
    }

    private int pointerType(int storageClass, int pointeeTypeId) {
        long key = ((long) storageClass << 32) | (pointeeTypeId & 0xffffffffL);
        Integer existing = pointerTypeIds.get(key);
        if (existing != null) {
            return existing;
        }
        int id = allocId();
        addTypeResultInstr(OP_TYPE_POINTER, id, storageClass, pointeeTypeId);
        pointerTypeIds.put(key, id);
        return id;
    }

    private int functionTypeId(int returnTypeId, List<Integer> paramTypeIds) {
        StringBuilder key = new StringBuilder().append(returnTypeId).append(':');
        for (int p : paramTypeIds) {
            key.append(p).append(',');
        }
        String k = key.toString();
        Integer existing = functionTypeIds.get(k);
        if (existing != null) {
            return existing;
        }
        int id = allocId();
        int[] operands = new int[1 + paramTypeIds.size()];
        operands[0] = returnTypeId;
        for (int i = 0; i < paramTypeIds.size(); i++) {
            operands[i + 1] = paramTypeIds.get(i);
        }
        int wc = 2 + operands.length;
        int[] ins = new int[wc];
        ins[0] = (wc << 16) | OP_TYPE_FUNCTION;
        ins[1] = id;
        System.arraycopy(operands, 0, ins, 2, operands.length);
        typeConstInstrs.add(ins);
        functionTypeIds.put(k, id);
        return id;
    }

    private int intConst(int value) {
        Integer existing = intConstants.get(value);
        if (existing != null) {
            return existing;
        }
        int type = scalarTypeId(IrType.Base.INT);
        int id = allocId();
        int[] ins = new int[]{(4 << 16) | OP_CONSTANT, type, id, value};
        typeConstInstrs.add(ins);
        intConstants.put(value, id);
        return id;
    }

    private int uintConst(int bits) {
        Integer existing = uintConstants.get(bits);
        if (existing != null) {
            return existing;
        }
        int type = scalarTypeId(IrType.Base.UINT);
        int id = allocId();
        int[] ins = new int[]{(4 << 16) | OP_CONSTANT, type, id, bits};
        typeConstInstrs.add(ins);
        uintConstants.put(bits, id);
        return id;
    }

    private int floatConst(int bits) {
        Integer existing = floatConstants.get(bits);
        if (existing != null) {
            return existing;
        }
        int type = scalarTypeId(IrType.Base.FLOAT);
        int id = allocId();
        int[] ins = new int[]{(4 << 16) | OP_CONSTANT, type, id, bits};
        typeConstInstrs.add(ins);
        floatConstants.put(bits, id);
        return id;
    }

    private int floatConst(float value) {
        return floatConst(Float.floatToRawIntBits(value));
    }

    private int boolConst(boolean value) {
        int type = scalarTypeId(IrType.Base.BOOL);
        String key = "bool:" + value;
        // Reuse via scalarTypeIds-like cache by scanning constants is unnecessary;
        // allocate one per literal kind using dedicated fields.
        if (boolTrueId == 0 && value) {
            boolTrueId = allocId();
            typeConstInstrs.add(new int[]{(3 << 16) | OP_CONSTANT_TRUE, type, boolTrueId});
        }
        if (boolFalseId == 0 && !value) {
            boolFalseId = allocId();
            typeConstInstrs.add(new int[]{(3 << 16) | OP_CONSTANT_FALSE, type, boolFalseId});
        }
        return value ? boolTrueId : boolFalseId;
    }

    private int boolTrueId;
    private int boolFalseId;

    private int nullConst(int typeId) {
        Integer existing = nullConstants.get(typeId);
        if (existing != null) {
            return existing;
        }
        int id = allocId();
        typeConstInstrs.add(new int[]{(3 << 16) | OP_CONSTANT_NULL, typeId, id});
        nullConstants.put(typeId, id);
        return id;
    }

    private int undef(int typeId) {
        Integer existing = undefIds.get(typeId);
        if (existing != null) {
            return existing;
        }
        int id = allocId();
        typeConstInstrs.add(new int[]{(3 << 16) | OP_UNDEF, typeId, id});
        undefIds.put(typeId, id);
        return id;
    }

    // =====================================================================
    // Module globals and uniforms
    // =====================================================================

    private static final class GlobalInfo {
        final IrVariable variable;
        int varId;
        int ptrTypeId;
        int pointeeTypeId;
        int storage;
        IrType type;
        boolean isBlock;
        boolean isLooseUniform;
        int packedIndex = -1;

        GlobalInfo(IrVariable variable) {
            this.variable = variable;
            this.type = variable == null ? null : variable.type;
        }
    }

    private record GlobalInit(int varId, IrType type, IrExpr initializer) {
    }

    private void setupGlobals() {
        int maxBinding = -1;
        if (module.packedUniformBinding > maxBinding) {
            maxBinding = module.packedUniformBinding;
        }
        for (IrUniformBlock block : module.uniformBlocks) {
            if (block.spirvBinding() > maxBinding) {
                maxBinding = block.spirvBinding();
            }
            if (block.binding() > maxBinding) {
                maxBinding = block.binding();
            }
        }
        for (IrVariable v : module.globals) {
            if (v.kind == IrVariable.Kind.SAMPLER && v.spirvBinding > maxBinding) {
                maxBinding = v.spirvBinding;
            }
        }
        fallbackBinding = maxBinding + 1;

        for (IrVariable v : module.globals) {
            if (v.kind == IrVariable.Kind.INPUT && v.builtin == null && v.location >= 0) {
                usedInputLocations.add(v.location);
            }
            if (v.kind == IrVariable.Kind.OUTPUT && v.builtin == null && v.location >= 0) {
                usedOutputLocations.add(v.location);
            }
        }

        List<IrVariable> looseUniforms = new ArrayList<>();
        for (IrVariable v : module.globals) {
            switch (v.kind) {
                case INPUT, OUTPUT -> emitInterfaceVariable(v);
                case SAMPLER -> emitSamplerVariable(v);
                case UNIFORM -> {
                    if (v.uniformBlock == null) {
                        looseUniforms.add(v);
                    } else if (!module.uniformBlocks.contains(v.uniformBlock)) {
                        emitUniformBlock(v.uniformBlock);
                    }
                }
                case GLOBAL, CONSTANT -> emitPrivateVariable(v);
                default -> throw new ShaderCompileException("unexpected global variable kind: " + v);
            }
        }

        // Explicit uniform blocks (always emit a dedicated block struct).
        for (IrUniformBlock block : module.uniformBlocks) {
            emitUniformBlock(block);
        }

        // Packed loose uniforms.
        if (!looseUniforms.isEmpty()) {
            emitPackedUniforms(looseUniforms);
        }
    }

    private void emitInterfaceVariable(IrVariable v) {
        boolean input = v.kind == IrVariable.Kind.INPUT;
        int storage = input ? SC_INPUT : SC_OUTPUT;
        int pointee = typeId(v.type);
        int ptrType = pointerType(storage, pointee);
        int varId = allocId();
        addInstr(globalInstrs, OP_VARIABLE, ptrType, varId, storage);
        name(varId, v.name);
        int builtin = builtinValue(v.builtin);
        if (v.builtin != null) {
            if (builtin < 0) {
                throw new ShaderCompileException("unsupported builtin variable '" + v.builtin + "'");
            }
            decorate(varId, DEC_BUILTIN, builtin);
            if (builtin == BUILTIN_FRAG_DEPTH) {
                usesFragDepth = true;
            }
        } else {
            Set<Integer> used = input ? usedInputLocations : usedOutputLocations;
            int location = v.location;
            if (location < 0) {
                location = 0;
                while (used.contains(location)) {
                    location++;
                }
                used.add(location);
            }
            decorate(varId, DEC_LOCATION, location);
        }
        boolean intBase = v.type.base() == IrType.Base.INT || v.type.base() == IrType.Base.UINT;
        boolean needFlat = v.has(IrVariable.Qualifier.FLAT)
                || (module.stage == ProgramStage.FRAGMENT && input && intBase)
                || (module.stage == ProgramStage.VERTEX && !input && intBase);
        if (needFlat) {
            decorate(varId, DEC_FLAT);
        } else if (v.has(IrVariable.Qualifier.NOPERSPECTIVE)) {
            decorate(varId, DEC_NO_PERSPECTIVE);
        }
        entryInterface.add(varId);
        GlobalInfo gi = new GlobalInfo(v);
        gi.varId = varId;
        gi.ptrTypeId = ptrType;
        gi.pointeeTypeId = pointee;
        gi.storage = storage;
        globalsByName.put(v.name, gi);
    }

    private static int builtinValue(String builtin) {
        if (builtin == null) {
            return -1;
        }
        return switch (builtin) {
            case "Position" -> BUILTIN_POSITION;
            case "PointSize" -> BUILTIN_POINT_SIZE;
            case "FragCoord" -> BUILTIN_FRAG_COORD;
            case "PointCoord" -> BUILTIN_POINT_COORD;
            case "FrontFacing" -> BUILTIN_FRONT_FACING;
            case "FragDepth" -> BUILTIN_FRAG_DEPTH;
            case "VertexIndex" -> BUILTIN_VERTEX_INDEX;
            case "InstanceIndex" -> BUILTIN_INSTANCE_INDEX;
            default -> -1;
        };
    }

    private void emitSamplerVariable(IrVariable v) {
        int pointee = typeId(v.type);
        int ptrType = pointerType(SC_UNIFORM_CONSTANT, pointee);
        int varId = allocId();
        addInstr(globalInstrs, OP_VARIABLE, ptrType, varId, SC_UNIFORM_CONSTANT);
        name(varId, v.name);
        int binding = v.spirvBinding >= 0 ? v.spirvBinding : fallbackBinding++;
        decorate(varId, DEC_DESCRIPTOR_SET, 0);
        decorate(varId, DEC_BINDING, binding);
        GlobalInfo gi = new GlobalInfo(v);
        gi.varId = varId;
        gi.ptrTypeId = ptrType;
        gi.pointeeTypeId = pointee;
        gi.storage = SC_UNIFORM_CONSTANT;
        globalsByName.put(v.name, gi);
    }

    private void emitPrivateVariable(IrVariable v) {
        int pointee = typeId(v.type);
        int ptrType = pointerType(SC_PRIVATE, pointee);
        int varId = allocId();
        int initId = nullConst(pointee);
        addInstr(globalInstrs, OP_VARIABLE, ptrType, varId, SC_PRIVATE, initId);
        name(varId, v.name);
        if (v.initializer != null) {
            globalInits.add(new GlobalInit(varId, v.type, v.initializer));
        }
        GlobalInfo gi = new GlobalInfo(v);
        gi.varId = varId;
        gi.ptrTypeId = ptrType;
        gi.pointeeTypeId = pointee;
        gi.storage = SC_PRIVATE;
        globalsByName.put(v.name, gi);
    }

    private final Map<IrStruct, IrStruct> uniformStructCache = new HashMap<>();

    private IrType uniformStorageType(IrType type) {
        if (type == null) {
            return null;
        }
        if (type.isArray()) {
            return uniformStorageType(type.withoutArray()).withArray(type.arrayLength());
        }
        if (type.isStruct() && type.struct() != null) {
            IrStruct original = type.struct();
            IrStruct converted = uniformStructCache.get(original);
            if (converted == null) {
                boolean needs = false;
                for (IrStruct.Field field : original.fields()) {
                    if (!uniformStorageType(field.type).equals(field.type)) {
                        needs = true;
                        break;
                    }
                }
                if (!needs) {
                    uniformStructCache.put(original, original);
                    return type;
                }
                converted = new IrStruct("Uniform_" + original.name());
                for (IrStruct.Field field : original.fields()) {
                    IrStruct.Field added = new IrStruct.Field(field.name, uniformStorageType(field.type));
                    added.offset = field.offset;
                    converted.fields().add(added);
                }
                uniformStructCache.put(original, converted);
            }
            return IrType.ofStruct(converted);
        }
        if (type.base() == IrType.Base.BOOL && !type.isSampler()) {
            if (type.isVector()) {
                return IrType.vector(IrType.Base.INT, type.rows());
            }
            if (type.isScalar()) {
                return IrType.INT;
            }
        }
        return type;
    }

    private int createBlockStruct(String typeName, List<String> fieldNames,
                                  List<IrType> fieldTypes, List<Integer> offsets) {
        List<Integer> fieldIds = new ArrayList<>();
        for (IrType t : fieldTypes) {
            fieldIds.add(typeId(uniformStorageType(t)));
        }
        int structId = allocId();
        int[] operands = new int[fieldIds.size()];
        for (int i = 0; i < fieldIds.size(); i++) {
            operands[i] = fieldIds.get(i);
        }
        addTypeResultInstr(OP_TYPE_STRUCT, structId, operands);
        name(structId, typeName);
        decorate(structId, DEC_BLOCK);
        for (int i = 0; i < fieldNames.size(); i++) {
            memberName(structId, i, fieldNames.get(i));
            memberDecorate(structId, i, DEC_OFFSET, offsets.get(i));
            decorateMatrixMember(structId, i, uniformStorageType(fieldTypes.get(i)));
        }
        return structId;
    }

    private static List<Integer> computeOffsets(List<IrType> types) {
        List<IrStruct.Field> fields = new ArrayList<>();
        for (int i = 0; i < types.size(); i++) {
            fields.add(new IrStruct.Field("f" + i, types.get(i)));
        }
        Std140Layout.layout(fields);
        List<Integer> offsets = new ArrayList<>();
        for (IrStruct.Field f : fields) {
            offsets.add(f.offset);
        }
        return offsets;
    }

    private void emitUniformBlock(IrUniformBlock block) {
        if (!emittedBlocks.add(block)) {
            return;
        }
        if (block.fields().isEmpty()) {
            throw new ShaderCompileException("uniform block '" + block.blockName() + "' has no members");
        }
        List<String> names = new ArrayList<>();
        List<IrType> types = new ArrayList<>();
        List<IrStruct.Field> sourceFields = block.fields();
        boolean needLayout = false;
        for (IrStruct.Field f : sourceFields) {
            if (f.offset < 0) {
                needLayout = true;
            }
        }
        List<IrStruct.Field> copies = new ArrayList<>();
        for (IrStruct.Field f : sourceFields) {
            copies.add(new IrStruct.Field(f.name, f.type));
        }
        if (needLayout) {
            Std140Layout.layout(copies);
        }
        List<Integer> offsets = new ArrayList<>();
        for (int i = 0; i < sourceFields.size(); i++) {
            IrStruct.Field f = sourceFields.get(i);
            names.add(f.name);
            types.add(f.type);
            offsets.add(f.offset >= 0 ? f.offset : copies.get(i).offset);
        }
        int structId = createBlockStruct(block.blockName(), names, types, offsets);
        int ptrType = pointerType(SC_UNIFORM, structId);
        int varId = allocId();
        addInstr(globalInstrs, OP_VARIABLE, ptrType, varId, SC_UNIFORM);
        name(varId, block.instanceName());
        int binding = block.spirvBinding() >= 0 ? block.spirvBinding()
                : block.binding() >= 0 ? block.binding() : fallbackBinding++;
        decorate(varId, DEC_DESCRIPTOR_SET, 0);
        decorate(varId, DEC_BINDING, binding);

        IrStruct irStruct = block.toStruct();
        for (int i = 0; i < sourceFields.size(); i++) {
            IrStruct.Field added = irStruct.field(sourceFields.get(i).name);
            if (added != null) {
                added.offset = offsets.get(i);
            }
        }
        GlobalInfo gi = new GlobalInfo(module.findGlobal(block.instanceName()));
        gi.varId = varId;
        gi.ptrTypeId = ptrType;
        gi.pointeeTypeId = structId;
        gi.storage = SC_UNIFORM;
        gi.type = IrType.ofStruct(irStruct);
        gi.isBlock = true;
        globalsByName.put(block.instanceName(), gi);
    }

    private void emitPackedUniforms(List<IrVariable> looseUniforms) {
        List<String> names = new ArrayList<>();
        List<IrType> types = new ArrayList<>();
        List<Integer> offsets = new ArrayList<>();
        List<IrStruct.Field> computed = new ArrayList<>();
        for (IrVariable v : looseUniforms) {
            names.add(v.name);
            types.add(v.type);
            computed.add(new IrStruct.Field(v.name, v.type));
        }
        Std140Layout.layout(computed);
        for (int i = 0; i < looseUniforms.size(); i++) {
            IrVariable v = looseUniforms.get(i);
            offsets.add(v.uniformOffset >= 0 ? v.uniformOffset : computed.get(i).offset);
        }
        int structId = createBlockStruct("CrythstUniforms", names, types, offsets);
        int ptrType = pointerType(SC_UNIFORM, structId);
        int varId = allocId();
        addInstr(globalInstrs, OP_VARIABLE, ptrType, varId, SC_UNIFORM);
        name(varId, "CrythstUniforms");
        int binding = module.packedUniformBinding >= 0 ? module.packedUniformBinding : fallbackBinding++;
        decorate(varId, DEC_DESCRIPTOR_SET, 0);
        decorate(varId, DEC_BINDING, binding);
        packedUboVarId = varId;
        packedUboStructId = structId;
        for (int i = 0; i < looseUniforms.size(); i++) {
            IrVariable v = looseUniforms.get(i);
            GlobalInfo gi = new GlobalInfo(v);
            gi.isLooseUniform = true;
            gi.packedIndex = i;
            gi.storage = SC_UNIFORM;
            gi.type = v.type;
            globalsByName.put(v.name, gi);
        }
    }

    // =====================================================================
    // Functions and blocks
    // =====================================================================

    private static final class Block {
        final int labelId;
        final List<int[]> instrs = new ArrayList<>();

        Block(int labelId) {
            this.labelId = labelId;
        }
    }

    private static final class LocalBinding {
        final int ptrId;
        final int ptrTypeId;
        final IrType type;

        LocalBinding(int ptrId, int ptrTypeId, IrType type) {
            this.ptrId = ptrId;
            this.ptrTypeId = ptrTypeId;
            this.type = type;
        }
    }

    private record Control(int breakTarget, int continueTarget) {
    }

    private static final class OutArg {
        final IrExpr targetExpr;
        final int tempPtr;
        final IrType paramType;

        OutArg(IrExpr targetExpr, int tempPtr, IrType paramType) {
            this.targetExpr = targetExpr;
            this.tempPtr = tempPtr;
            this.paramType = paramType;
        }
    }

    private static final class LValue {
        final int ptrId;
        final int storage;
        final IrType type;
        final boolean block;

        LValue(int ptrId, int storage, IrType type, boolean block) {
            this.ptrId = ptrId;
            this.storage = storage;
            this.type = type;
            this.block = block;
        }
    }

    private static final class FnCtx {
        final IrFunction fn;
        final int functionId;
        final List<Block> blocks = new ArrayList<>();
        final List<int[]> entryVars = new ArrayList<>();
        final List<int[]> paramInstrs = new ArrayList<>();
        final List<int[]> paramInits = new ArrayList<>();
        final Deque<Map<String, LocalBinding>> scopes = new ArrayDeque<>();
        final Deque<Control> controls = new ArrayDeque<>();
        final Map<IrFunction, Integer> fnIds;
        Block current;
        boolean terminated;

        FnCtx(IrFunction fn, int functionId, Map<IrFunction, Integer> fnIds) {
            this.fn = fn;
            this.functionId = functionId;
            this.fnIds = fnIds;
        }
    }

    private void emitFunction(IrFunction fn, boolean isEntry) {
        FnCtx ctx = new FnCtx(fn, functionIds.get(fn), functionIds);
        FnCtx previous = cur;
        cur = ctx;
        name(cur.functionId, fn.name);
        cur.scopes.push(new HashMap<>());

        int returnTypeId = typeId(fn.returnType);
        List<Integer> paramTypeIds = new ArrayList<>();
        List<Integer> paramIds = new ArrayList<>();
        List<Boolean> pointerParams = new ArrayList<>();
        for (IrVariable p : fn.parameters) {
            boolean isPointer = p.has(IrVariable.Qualifier.OUT) || p.has(IrVariable.Qualifier.INOUT);
            int valueTypeId = typeId(p.type);
            int paramTypeId;
            if (!isPointer && p.type.isSampler()) {
                paramTypeId = pointerType(SC_UNIFORM_CONSTANT, valueTypeId);
            } else {
                paramTypeId = isPointer ? pointerType(SC_FUNCTION, valueTypeId) : valueTypeId;
            }
            paramTypeIds.add(paramTypeId);
            pointerParams.add(isPointer);
        }
        int fnTypeId = functionTypeId(returnTypeId, paramTypeIds);

        for (int i = 0; i < fn.parameters.size(); i++) {
            IrVariable p = fn.parameters.get(i);
            int paramId = allocId();
            paramIds.add(paramId);
            int paramTypeId = paramTypeIds.get(i);
            cur.paramInstrs.add(new int[]{(3 << 16) | OP_FUNCTION_PARAMETER, paramTypeId, paramId});
            name(paramId, p.name);
            boolean isPointer = pointerParams.get(i);
            if (isPointer || p.type.isSampler()) {
                LocalBinding binding = new LocalBinding(paramId, paramTypeId, p.type);
                if (!p.name.isEmpty()) {
                    cur.scopes.peek().put(p.name, binding);
                }
            } else {
                int valueTypeId = paramTypeId;
                int ptrType = pointerType(SC_FUNCTION, valueTypeId);
                int localVar = allocId();
                cur.entryVars.add(new int[]{(4 << 16) | OP_VARIABLE, ptrType, localVar, SC_FUNCTION});
                name(localVar, p.name.isEmpty() ? "param" : p.name);
                LocalBinding binding = new LocalBinding(localVar, ptrType, p.type);
                if (!p.name.isEmpty()) {
                    cur.scopes.peek().put(p.name, binding);
                }
                // Stored into entry block body right below.
                cur.paramInits.add(new int[]{paramId, localVar, valueTypeId});
            }
        }

        Block entry = newBlock();
        cur.current = entry;
        cur.terminated = false;

        // Copy IN parameters into their local variables.
        for (int[] init : cur.paramInits) {
            emit(OP_STORE, init[1], init[0]);
        }

        if (isEntry) {
            for (GlobalInit gi : globalInits) {
                int converted = lowerToType(gi.initializer, gi.type);
                emit(OP_STORE, gi.varId, converted);
            }
        }

        for (IrStmt stmt : fn.body) {
            if (cur.terminated) {
                break;
            }
            emitStmt(stmt);
        }
        if (!cur.terminated) {
            if (fn.returnType.isVoid()) {
                emit(OP_RETURN);
            } else {
                emit(OP_RETURN_VALUE, undef(returnTypeId));
            }
            cur.terminated = true;
        }

        // Assemble function. Order blocks via DFS from entry so that every
        // dominator physically precedes the blocks it dominates.
        addInstr(functionInstrs, OP_FUNCTION, returnTypeId, cur.functionId, 0, fnTypeId);
        functionInstrs.addAll(cur.paramInstrs);
        List<Block> orderedBlocks = orderBlocks(cur.blocks);
        boolean firstBlock = true;
        for (Block block : orderedBlocks) {
            functionInstrs.add(new int[]{(2 << 16) | OP_LABEL, block.labelId});
            if (firstBlock) {
                functionInstrs.addAll(cur.entryVars);
                firstBlock = false;
            }
            functionInstrs.addAll(block.instrs);
        }
        addInstr(functionInstrs, OP_FUNCTION_END);

        cur.scopes.pop();
        cur = previous;
    }

    // Extra list for parameter copy stores (declared in FnCtx below via helper field).
    // Java does not allow adding fields here, so parameter inits are kept in a
    // separate side map below.

    private List<Block> orderBlocks(List<Block> blocks) {
        Map<Integer, Block> byLabel = new HashMap<>();
        for (Block b : blocks) {
            byLabel.put(b.labelId, b);
        }
        List<Block> ordered = new ArrayList<>();
        Set<Integer> visited = new HashSet<>();
        if (!blocks.isEmpty()) {
            dfsBlocks(blocks.get(0), byLabel, visited, ordered);
        }
        for (Block b : blocks) {
            if (visited.add(b.labelId)) {
                ordered.add(b);
            }
        }
        return ordered;
    }

    private void dfsBlocks(Block block, Map<Integer, Block> byLabel, Set<Integer> visited, List<Block> ordered) {
        if (!visited.add(block.labelId)) {
            return;
        }
        ordered.add(block);
        for (int label : blockSuccessors(block)) {
            Block target = byLabel.get(label);
            if (target != null) {
                dfsBlocks(target, byLabel, visited, ordered);
            }
        }
    }

    private List<Integer> blockSuccessors(Block block) {
        List<Integer> out = new ArrayList<>();
        if (block.instrs.isEmpty()) {
            return out;
        }
        int[] ins = block.instrs.get(block.instrs.size() - 1);
        int opcode = ins[0] & 0xffff;
        switch (opcode) {
            case OP_BRANCH -> out.add(ins[1]);
            case OP_BRANCH_CONDITIONAL -> {
                out.add(ins[2]);
                out.add(ins[3]);
            }
            case OP_SWITCH -> {
                out.add(ins[2]);
                for (int i = 4; i < ins.length; i += 2) {
                    out.add(ins[i]);
                }
            }
            default -> {
            }
        }
        return out;
    }

    private Block newBlock() {
        Block b = new Block(allocId());
        cur.blocks.add(b);
        return b;
    }

    private void emit(int opcode, int... operands) {
        int wc = 1 + operands.length;
        int[] ins = new int[wc];
        ins[0] = (wc << 16) | opcode;
        System.arraycopy(operands, 0, ins, 1, operands.length);
        cur.current.instrs.add(ins);
    }

    private int emitResult(int opcode, int resultTypeId, int... operands) {
        int resultId = allocId();
        int wc = 3 + operands.length;
        int[] ins = new int[wc];
        ins[0] = (wc << 16) | opcode;
        ins[1] = resultTypeId;
        ins[2] = resultId;
        System.arraycopy(operands, 0, ins, 3, operands.length);
        cur.current.instrs.add(ins);
        return resultId;
    }

    private void setBlock(Block b) {
        cur.current = b;
        cur.terminated = false;
    }

    private void terminate(int opcode, int... operands) {
        emit(opcode, operands);
        cur.terminated = true;
    }

    private void pushScope() {
        cur.scopes.push(new HashMap<>());
    }

    private void popScope() {
        cur.scopes.pop();
    }

    private LocalBinding lookupLocal(String name) {
        for (Map<String, LocalBinding> scope : cur.scopes) {
            LocalBinding b = scope.get(name);
            if (b != null) {
                return b;
            }
        }
        return null;
    }

    private int allocateLocalVar(IrType type, String debugName) {
        int pointee = typeId(type);
        int ptrType = pointerType(SC_FUNCTION, pointee);
        int varId = allocId();
        cur.entryVars.add(new int[]{(4 << 16) | OP_VARIABLE, ptrType, varId, SC_FUNCTION});
        name(varId, debugName);
        return varId;
    }

    private int allocateTempVar(IrType type) {
        return allocateLocalVar(type, "_tmp");
    }

    // =====================================================================
    // Statements
    // =====================================================================

    private void emitStmt(IrStmt stmt) {
        if (cur.terminated) {
            return;
        }
        switch (stmt) {
            case IrStmt.Block block -> {
                if (block.scoped) {
                    pushScope();
                }
                for (IrStmt child : block.statements) {
                    if (cur.terminated) {
                        break;
                    }
                    emitStmt(child);
                }
                if (block.scoped) {
                    popScope();
                }
            }
            case IrStmt.Decl decl -> {
                IrVariable v = decl.variable;
                if (v.type.isSampler()) {
                    if (v.initializer == null) {
                        throw new ShaderCompileException("sampler local '" + v.name
                                + "' needs an initializer", module.name, decl.line);
                    }
                    LValue samplerLv = tryResolveLValue(v.initializer);
                    if (samplerLv == null) {
                        throw new ShaderCompileException("unsupported sampler local initializer",
                                module.name, decl.line);
                    }
                    LocalBinding binding = new LocalBinding(samplerLv.ptrId,
                            pointerType(SC_UNIFORM_CONSTANT, typeId(v.type)), v.type);
                    if (!v.name.isEmpty()) {
                        cur.scopes.peek().put(v.name, binding);
                    }
                    break;
                }
                int varId = allocateLocalVar(v.type, v.name);
                // Evaluate the initializer before introducing the local name so
                // `vec4 tex = texture(tex, uv);` still sees the outer sampler.
                int initValue = v.initializer == null ? 0
                        : lowerToType(v.initializer, v.type);
                LocalBinding binding = new LocalBinding(varId, pointerType(SC_FUNCTION, typeId(v.type)), v.type);
                if (!v.name.isEmpty()) {
                    cur.scopes.peek().put(v.name, binding);
                }
                if (v.initializer != null) {
                    emit(OP_STORE, varId, initValue);
                }
            }
            case IrStmt.ExprStmt exprStmt -> lowerExpr(exprStmt.expression);
            case IrStmt.If ifStmt -> emitIf(ifStmt);
            case IrStmt.For forStmt -> emitFor(forStmt);
            case IrStmt.While whileStmt -> emitWhile(whileStmt);
            case IrStmt.DoWhile doWhile -> emitDoWhile(doWhile);
            case IrStmt.Switch switchStmt -> emitSwitch(switchStmt);
            case IrStmt.Return ret -> {
                if (ret.expression == null) {
                    terminate(OP_RETURN);
                } else {
                    int value = lowerToType(ret.expression, cur.fn.returnType);
                    terminate(OP_RETURN_VALUE, value);
                }
            }
            case IrStmt.Break ignored -> {
                Control control = cur.controls.peek();
                if (control == null) {
                    throw new ShaderCompileException("break outside loop or switch", module.name, stmt.line);
                }
                terminate(OP_BRANCH, control.breakTarget);
            }
            case IrStmt.Continue ignored -> {
                Integer continueTarget = null;
                for (Control control : cur.controls) {
                    if (control.continueTarget != 0) {
                        continueTarget = control.continueTarget;
                        break;
                    }
                }
                if (continueTarget == null) {
                    throw new ShaderCompileException("continue outside loop", module.name, stmt.line);
                }
                terminate(OP_BRANCH, continueTarget);
            }
            case IrStmt.Discard ignored -> terminate(OP_KILL);
            case IrStmt.Empty ignored -> {
            }
            default -> throw new ShaderCompileException("unsupported statement " + stmt.getClass().getSimpleName());
        }
    }

    private int conditionScalar(IrExpr condition) {
        int value = lowerExpr(condition);
        IrType type = condition.type;
        if (type.isVector()) {
            // Tolerate vector conditions by reducing with Any.
            value = emitResult(OP_ANY, typeId(IrType.BOOL), value);
        } else if (!(type.isScalar() && type.base() == IrType.Base.BOOL)) {
            throw new ShaderCompileException("condition must be boolean", module.name, condition.line);
        }
        return value;
    }

    private void emitIf(IrStmt.If ifStmt) {
        int cond = conditionScalar(ifStmt.condition);
        Block thenBlock = newBlock();
        Block mergeBlock = newBlock();
        Block elseBlock = ifStmt.whenFalse != null ? newBlock() : null;
        int falseLabel = elseBlock != null ? elseBlock.labelId : mergeBlock.labelId;
        emit(OP_SELECTION_MERGE, mergeBlock.labelId, 0);
        terminate(OP_BRANCH_CONDITIONAL, cond, thenBlock.labelId, falseLabel);

        setBlock(thenBlock);
        pushScope();
        emitStmt(ifStmt.whenTrue);
        popScope();
        if (!cur.terminated) {
            terminate(OP_BRANCH, mergeBlock.labelId);
        }
        if (elseBlock != null) {
            setBlock(elseBlock);
            pushScope();
            emitStmt(ifStmt.whenFalse);
            popScope();
            if (!cur.terminated) {
                terminate(OP_BRANCH, mergeBlock.labelId);
            }
        }
        setBlock(mergeBlock);
    }

    private void emitWhile(IrStmt.While whileStmt) {
        Block header = newBlock();
        Block condBlock = newBlock();
        Block bodyBlock = newBlock();
        Block continueBlock = newBlock();
        Block mergeBlock = newBlock();
        terminate(OP_BRANCH, header.labelId);

        setBlock(header);
        emit(OP_LOOP_MERGE, mergeBlock.labelId, continueBlock.labelId, 0);
        terminate(OP_BRANCH, condBlock.labelId);

        setBlock(condBlock);
        int cond = conditionScalar(whileStmt.condition);
        terminate(OP_BRANCH_CONDITIONAL, cond, bodyBlock.labelId, mergeBlock.labelId);

        setBlock(bodyBlock);
        cur.controls.push(new Control(mergeBlock.labelId, continueBlock.labelId));
        pushScope();
        emitStmt(whileStmt.body);
        popScope();
        cur.controls.pop();
        if (!cur.terminated) {
            terminate(OP_BRANCH, continueBlock.labelId);
        }

        setBlock(continueBlock);
        terminate(OP_BRANCH, header.labelId);

        setBlock(mergeBlock);
    }

    private void emitFor(IrStmt.For forStmt) {
        pushScope();
        if (forStmt.init != null) {
            emitStmt(forStmt.init);
            if (cur.terminated) {
                popScope();
                return;
            }
        }
        Block header = newBlock();
        Block condBlock = newBlock();
        Block bodyBlock = newBlock();
        Block continueBlock = newBlock();
        Block mergeBlock = newBlock();
        terminate(OP_BRANCH, header.labelId);

        setBlock(header);
        emit(OP_LOOP_MERGE, mergeBlock.labelId, continueBlock.labelId, 0);
        terminate(OP_BRANCH, condBlock.labelId);

        setBlock(condBlock);
        if (forStmt.condition != null) {
            int cond = conditionScalar(forStmt.condition);
            terminate(OP_BRANCH_CONDITIONAL, cond, bodyBlock.labelId, mergeBlock.labelId);
        } else {
            terminate(OP_BRANCH, bodyBlock.labelId);
        }

        setBlock(bodyBlock);
        cur.controls.push(new Control(mergeBlock.labelId, continueBlock.labelId));
        emitStmt(forStmt.body);
        cur.controls.pop();
        if (!cur.terminated) {
            terminate(OP_BRANCH, continueBlock.labelId);
        }

        setBlock(continueBlock);
        if (forStmt.update != null) {
            lowerExpr(forStmt.update);
        }
        terminate(OP_BRANCH, header.labelId);

        setBlock(mergeBlock);
        cur.terminated = false;
        cur.blocks.get(cur.blocks.size() - 1); // no-op to keep structure clear
        popScope();
    }

    private void emitDoWhile(IrStmt.DoWhile doWhile) {
        Block header = newBlock();
        Block bodyBlock = newBlock();
        Block continueBlock = newBlock();
        Block mergeBlock = newBlock();
        terminate(OP_BRANCH, header.labelId);

        setBlock(header);
        emit(OP_LOOP_MERGE, mergeBlock.labelId, continueBlock.labelId, 0);
        terminate(OP_BRANCH, bodyBlock.labelId);

        setBlock(bodyBlock);
        cur.controls.push(new Control(mergeBlock.labelId, continueBlock.labelId));
        pushScope();
        emitStmt(doWhile.body);
        popScope();
        cur.controls.pop();
        if (!cur.terminated) {
            terminate(OP_BRANCH, continueBlock.labelId);
        }

        setBlock(continueBlock);
        int cond = conditionScalar(doWhile.condition);
        terminate(OP_BRANCH_CONDITIONAL, cond, header.labelId, mergeBlock.labelId);

        setBlock(mergeBlock);
    }

    private void emitSwitch(IrStmt.Switch switchStmt) {
        int selector = lowerExpr(switchStmt.expression);
        IrType selectorType = switchStmt.expression.type;
        selector = convert(selector, selectorType, selectorType.base() == IrType.Base.UINT ? IrType.UINT : IrType.INT);
        Block mergeBlock = newBlock();
        List<Block> caseBlocks = new ArrayList<>();
        for (int i = 0; i < switchStmt.cases.size(); i++) {
            caseBlocks.add(newBlock());
        }
        int defaultTarget = mergeBlock.labelId;
        List<Integer> literalValues = new ArrayList<>();
        List<Integer> literalTargets = new ArrayList<>();
        for (int ci = 0; ci < switchStmt.cases.size(); ci++) {
            IrStmt.Case c = switchStmt.cases.get(ci);
            Block target = caseBlocks.get(ci);
            if (c.isDefault) {
                if (defaultTarget == mergeBlock.labelId) {
                    defaultTarget = target.labelId;
                }
                continue;
            }
            for (IrExpr label : c.labels) {
                Integer value = evalConstInt(label);
                if (value == null) {
                    throw new ShaderCompileException("switch case label must be a constant integer",
                            module.name, label.line);
                }
                literalValues.add(value);
                literalTargets.add(target.labelId);
            }
        }
        emit(OP_SELECTION_MERGE, mergeBlock.labelId, 0);
        int[] switchOperands = new int[2 + literalValues.size() * 2];
        switchOperands[0] = selector;
        switchOperands[1] = defaultTarget;
        for (int i = 0; i < literalValues.size(); i++) {
            switchOperands[2 + i * 2] = literalValues.get(i);
            switchOperands[3 + i * 2] = literalTargets.get(i);
        }
        terminate(OP_SWITCH, switchOperands);

        pushScope();
        cur.controls.push(new Control(mergeBlock.labelId, 0));
        for (int ci = 0; ci < switchStmt.cases.size(); ci++) {
            Block caseBlock = caseBlocks.get(ci);
            setBlock(caseBlock);
            IrStmt.Case c = switchStmt.cases.get(ci);
            for (IrStmt child : c.statements) {
                if (cur.terminated) {
                    break;
                }
                emitStmt(child);
            }
            if (!cur.terminated) {
                int nextLabel = ci + 1 < caseBlocks.size()
                        ? caseBlocks.get(ci + 1).labelId : mergeBlock.labelId;
                terminate(OP_BRANCH, nextLabel);
            }
        }
        cur.controls.pop();
        popScope();
        setBlock(mergeBlock);
    }

    private Integer evalConstInt(IrExpr expr) {
        if (expr == null) {
            return null;
        }
        if (expr instanceof IrExpr.Literal lit) {
            if (lit.kind == IrExpr.Literal.Kind.INT || lit.kind == IrExpr.Literal.Kind.UINT) {
                return (int) lit.longValue();
            }
            if (lit.kind == IrExpr.Literal.Kind.BOOL) {
                return ((Boolean) lit.value) ? 1 : 0;
            }
            return null;
        }
        if (expr instanceof IrExpr.VarRef ref) {
            LocalBinding lb = lookupLocal(ref.name);
            if (lb != null) {
                return null;
            }
            GlobalInfo gi = globalsByName.get(ref.name);
            if (gi != null && gi.variable != null && gi.variable.initializer != null
                    && gi.variable.has(IrVariable.Qualifier.CONST)) {
                return evalConstInt(gi.variable.initializer);
            }
            return null;
        }
        if (expr instanceof IrExpr.Unary unary) {
            Integer v = evalConstInt(unary.operand);
            if (v == null) {
                return null;
            }
            return switch (unary.op) {
                case NEG -> -v;
                case POS -> v;
                case LOG_NOT -> v == 0 ? 1 : 0;
                case BIT_NOT -> ~v;
                default -> null;
            };
        }
        if (expr instanceof IrExpr.Binary binary) {
            Integer l = evalConstInt(binary.left);
            Integer r = evalConstInt(binary.right);
            if (l == null || r == null) {
                return null;
            }
            return switch (binary.op) {
                case ADD -> l + r;
                case SUB -> l - r;
                case MUL -> l * r;
                case DIV -> r == 0 ? null : l / r;
                case MOD -> r == 0 ? null : l % r;
                case SHL -> l << r;
                case SHR -> l >> r;
                case BIT_AND -> l & r;
                case BIT_OR -> l | r;
                case BIT_XOR -> l ^ r;
                default -> null;
            };
        }
        if (expr instanceof IrExpr.Call call && "constructor".equals(call.resolvedBuiltin)
                && call.arguments.size() == 1 && call.type != null && call.type.isScalar()) {
            Integer v = evalConstInt(call.arguments.get(0));
            if (v != null) {
                if (call.type.base() == IrType.Base.FLOAT) {
                    return (int) (float) v;
                }
                return v;
            }
        }
        return null;
    }

    private boolean collectConstInts(IrExpr expr, List<Integer> out) {
        if (expr == null || expr.type == null) {
            return false;
        }
        if (expr.type.isScalar()) {
            Integer v = evalConstInt(expr);
            if (v == null) {
                return false;
            }
            out.add(v);
            return true;
        }
        if (expr.type.isVector()) {
            if (expr instanceof IrExpr.Call call && "constructor".equals(call.resolvedBuiltin)) {
                int start = out.size();
                for (IrExpr arg : call.arguments) {
                    if (!collectConstInts(arg, out)) {
                        return false;
                    }
                }
                int collected = out.size() - start;
                if (collected == 1 && call.type.rows() > 1) {
                    int value = out.get(start);
                    out.remove(start);
                    for (int i = 0; i < call.type.rows(); i++) {
                        out.add(value);
                    }
                }
                return out.size() - start == call.type.rows();
            }
            if (expr instanceof IrExpr.Aggregate agg) {
                int start = out.size();
                for (IrExpr e : agg.elements) {
                    if (!collectConstInts(e, out)) {
                        return false;
                    }
                }
                return out.size() - start == expr.type.rows();
            }
            if (expr instanceof IrExpr.Member member && member.base.type != null
                    && member.base.type.isVector()) {
                List<Integer> base = new ArrayList<>();
                if (!collectConstInts(member.base, base)) {
                    return false;
                }
                int[] lanes = swizzleLanes(member, member.base.type.rows());
                for (int lane : lanes) {
                    out.add(base.get(lane));
                }
                return true;
            }
            if (expr instanceof IrExpr.VarRef ref) {
                if (lookupLocal(ref.name) != null) {
                    return false;
                }
                GlobalInfo gi = globalsByName.get(ref.name);
                if (gi != null && gi.variable != null && gi.variable.initializer != null
                        && gi.variable.has(IrVariable.Qualifier.CONST)) {
                    return collectConstInts(gi.variable.initializer, out);
                }
            }
        }
        return false;
    }

    private int intVectorConstant(int[] values) {
        if (values.length == 1) {
            return intConst(values[0]);
        }
        IrType type = IrType.vector(IrType.Base.INT, values.length);
        int typeId = typeId(type);
        StringBuilder key = new StringBuilder().append(typeId);
        for (int v : values) {
            key.append(':').append(v);
        }
        String k = key.toString();
        Integer existing = intVectorConstantCache.get(k);
        if (existing != null) {
            return existing;
        }
        int[] ids = new int[values.length];
        for (int i = 0; i < values.length; i++) {
            ids[i] = intConst(values[i]);
        }
        int id = allocId();
        int wc = 3 + ids.length;
        int[] ins = new int[wc];
        ins[0] = (wc << 16) | OP_CONSTANT_COMPOSITE;
        ins[1] = typeId;
        ins[2] = id;
        System.arraycopy(ids, 0, ins, 3, ids.length);
        typeConstInstrs.add(ins);
        intVectorConstantCache.put(k, id);
        return id;
    }

    // =====================================================================
    // Lvalues, loads/stores
    // =====================================================================

    private LValue tryResolveLValue(IrExpr expr) {
        if (expr instanceof IrExpr.VarRef ref) {
            LocalBinding lb = lookupLocal(ref.name);
            if (lb != null) {
                return new LValue(lb.ptrId, SC_FUNCTION, lb.type, false);
            }
            GlobalInfo gi = globalsByName.get(ref.name);
            if (gi == null) {
                return null;
            }
            if (gi.isLooseUniform) {
                if (packedUboVarId == 0) {
                    throw new ShaderCompileException("loose uniform without uniform block", module.name, expr.line);
                }
                int memberType = typeId(uniformStorageType(gi.type));
                int ptrType = pointerType(SC_UNIFORM, memberType);
                int ptr = emitResult(OP_ACCESS_CHAIN, ptrType, packedUboVarId, intConst(gi.packedIndex));
                return new LValue(ptr, SC_UNIFORM, uniformStorageType(gi.type), false);
            }
            if (gi.varId == 0) {
                return null;
            }
            return new LValue(gi.varId, gi.storage, gi.type, gi.isBlock);
        }
        if (expr instanceof IrExpr.Member member) {
            LValue base = tryResolveLValue(member.base);
            if (base == null) {
                return null;
            }
            if (base.type.isStruct()) {
                IrStruct struct = base.type.struct();
                if (struct == null) {
                    return null;
                }
                int index = struct.indexOf(member.name);
                if (index < 0) {
                    throw new ShaderCompileException("struct " + struct.name() + " has no field '"
                            + member.name + "'", module.name, member.line);
                }
                IrType fieldType = struct.fields().get(index).type;
                IrType storageFieldType = base.storage == SC_UNIFORM
                        ? uniformStorageType(fieldType) : fieldType;
                int ptrType = pointerType(base.storage, typeId(storageFieldType));
                int ptr = emitResult(OP_ACCESS_CHAIN, ptrType, base.ptrId, intConst(index));
                return new LValue(ptr, base.storage, storageFieldType, false);
            }
            if (base.type.isScalar() && member.name.length() == 1
                    && "xyzwrgba".indexOf(member.name.charAt(0)) >= 0) {
                return base;
            }
            if (base.type.isVector() && member.name.length() == 1) {
                int[] lanes = swizzleLanes(member, base.type.rows());
                IrType scalarType = IrType.scalar(base.type.base());
                int ptrType = pointerType(base.storage, typeId(scalarType));
                int ptr = emitResult(OP_ACCESS_CHAIN, ptrType, base.ptrId, intConst(lanes[0]));
                return new LValue(ptr, base.storage, scalarType, false);
            }
            return null;
        }
        if (expr instanceof IrExpr.Index index) {
            if (index.base instanceof IrExpr.VarRef ref && ref.name.equals("gl_FragData")) {
                Integer slot = evalConstInt(index.index);
                int found = slot == null ? 0 : slot;
                GlobalInfo gi = globalsByName.get("gl_FragData" + found);
                if (gi == null) {
                    throw new ShaderCompileException("unknown gl_FragData slot " + found,
                            module.name, index.line);
                }
                return new LValue(gi.varId, gi.storage, gi.type, false);
            }
            LValue base = tryResolveLValue(index.base);
            if (base == null) {
                return null;
            }
            IrType targetType;
            if (base.type.isArray()) {
                targetType = base.type.withoutArray();
            } else if (base.type.isVector()) {
                targetType = IrType.scalar(base.type.base());
            } else if (base.type.isMatrix()) {
                targetType = base.type.columnType();
            } else {
                return null;
            }
            int idxValue = lowerExpr(index.index);
            int idx = convert(idxValue, index.index.type, IrType.INT);
            int ptrType = pointerType(base.storage, typeId(targetType));
            int ptr = emitResult(OP_ACCESS_CHAIN, ptrType, base.ptrId, idx);
            return new LValue(ptr, base.storage, targetType, false);
        }
        return null;
    }

    private LValue requireLValue(IrExpr expr) {
        LValue lv = tryResolveLValue(expr);
        if (lv == null) {
            throw new ShaderCompileException("expression is not addressable", module.name, expr.line);
        }
        return lv;
    }

    private void checkWritable(LValue lv, int line) {
        if (lv.block || lv.storage == SC_UNIFORM_CONSTANT || lv.storage == SC_INPUT) {
            throw new ShaderCompileException("cannot assign to read-only location", module.name, line);
        }
    }

    private int loadPointer(LValue lv) {
        if (lv.block) {
            throw new ShaderCompileException("uniform block must be accessed through a member");
        }
        return emitResult(OP_LOAD, typeId(lv.type), lv.ptrId);
    }

    private int[] swizzleLanes(IrExpr.Member member, int baseRows) {
        String name = member.name;
        if (name.isEmpty() || name.length() > 4) {
            throw new ShaderCompileException("invalid swizzle '" + name + "'", module.name, member.line);
        }
        char first = name.charAt(0);
        String family;
        if ("xyzw".indexOf(first) >= 0) {
            family = "xyzw";
        } else if ("rgba".indexOf(first) >= 0) {
            family = "rgba";
        } else {
            family = "stpq";
        }
        int[] lanes = new int[name.length()];
        for (int i = 0; i < name.length(); i++) {
            int idx = family.indexOf(name.charAt(i));
            if (idx < 0 || idx >= baseRows) {
                throw new ShaderCompileException("invalid swizzle '" + name + "'", module.name, member.line);
            }
            lanes[i] = idx;
        }
        return lanes;
    }

    private int emitStoreToExpr(IrExpr target, int valueId, IrType valueType) {
        if (target instanceof IrExpr.Member member && member.base.type != null
                && member.base.type.isVector()) {
            LValue baseLv = requireLValue(member.base);
            checkWritable(baseLv, member.line);
            IrType vecType = baseLv.type;
            int vecTypeId = typeId(vecType);
            int curVec = emitResult(OP_LOAD, vecTypeId, baseLv.ptrId);
            int[] lanes = swizzleLanes(member, vecType.rows());
            IrType targetType = member.type;
            int converted = convert(valueId, valueType, targetType);
            IrType scalarType = IrType.scalar(vecType.base());
            int scalarTypeId = typeId(scalarType);
            if (lanes.length == 1) {
                int comp = converted;
                if (!targetType.equals(scalarType)) {
                    comp = convert(converted, targetType, scalarType);
                }
                curVec = emitResult(OP_COMPOSITE_INSERT, vecTypeId, comp, curVec, lanes[0]);
            } else {
                for (int i = 0; i < lanes.length; i++) {
                    int comp = emitResult(OP_COMPOSITE_EXTRACT, scalarTypeId, converted, i);
                    curVec = emitResult(OP_COMPOSITE_INSERT, vecTypeId, comp, curVec, lanes[i]);
                }
            }
            if (baseLv.storage != SC_UNIFORM) {
                emit(OP_STORE, baseLv.ptrId, curVec);
            }
            return converted;
        }
        if (target instanceof IrExpr.Member member && member.base.type != null
                && member.base.type.isScalar()) {
            LValue baseLv = requireLValue(member.base);
            checkWritable(baseLv, member.line);
            int converted = convert(valueId, valueType, baseLv.type);
            if (baseLv.storage != SC_UNIFORM) {
                emit(OP_STORE, baseLv.ptrId, converted);
            }
            return converted;
        }
        LValue lv = requireLValue(target);
        checkWritable(lv, target.line);
        int converted = convert(valueId, valueType, lv.type);
        if (lv.storage != SC_UNIFORM) {
            emit(OP_STORE, lv.ptrId, converted);
        }
        return converted;
    }

    private int zeroConstant(IrType type) {
        int unit = baseConstant(type.base(), 0);
        if (type.isScalar()) {
            return unit;
        }
        if (type.isVector()) {
            return splatVector(type, unit);
        }
        return nullConst(typeId(type));
    }

    private int baseConstant(IrType.Base base, int value) {
        return switch (base) {
            case FLOAT -> floatConst((float) value);
            case UINT -> uintConst(value);
            case BOOL -> boolConst(value != 0);
            default -> intConst(value);
        };
    }

    // =====================================================================
    // Expressions
    // =====================================================================

    private int lowerExpr(IrExpr expr) {
        if (expr == null) {
            throw new ShaderCompileException("null expression");
        }
        if (expr instanceof IrExpr.Literal lit) {
            return lowerLiteral(lit);
        }
        if (expr instanceof IrExpr.VarRef ref) {
            return lowerVarRef(ref);
        }
        if (expr instanceof IrExpr.Unary unary) {
            return lowerUnary(unary);
        }
        if (expr instanceof IrExpr.Binary binary) {
            return lowerBinary(binary);
        }
        if (expr instanceof IrExpr.Ternary ternary) {
            return lowerTernary(ternary);
        }
        if (expr instanceof IrExpr.Assign assign) {
            return lowerAssign(assign);
        }
        if (expr instanceof IrExpr.Call call) {
            return lowerCall(call);
        }
        if (expr instanceof IrExpr.Index index) {
            return lowerIndex(index);
        }
        if (expr instanceof IrExpr.Member member) {
            return lowerMember(member);
        }
        if (expr instanceof IrExpr.Sequence seq) {
            int last = 0;
            for (IrExpr child : seq.expressions) {
                last = lowerExpr(child);
            }
            return last;
        }
        if (expr instanceof IrExpr.Aggregate agg) {
            if (agg.type == null) {
                throw new ShaderCompileException("aggregate without resolved type", module.name, expr.line);
            }
            return buildAggregate(agg, agg.type);
        }
        throw new ShaderCompileException("unsupported expression " + expr.getClass().getSimpleName());
    }

    private int lowerLiteral(IrExpr.Literal lit) {
        return switch (lit.kind) {
            case INT -> intConst((int) lit.longValue());
            case UINT -> uintConst((int) lit.longValue());
            case FLOAT -> floatConst(Float.floatToRawIntBits((float) lit.doubleValue()));
            case BOOL -> boolConst((Boolean) lit.value);
        };
    }

    private int lowerVarRef(IrExpr.VarRef ref) {
        LocalBinding lb = lookupLocal(ref.name);
        if (lb != null) {
            return emitResult(OP_LOAD, typeId(lb.type), lb.ptrId);
        }
        GlobalInfo gi = globalsByName.get(ref.name);
        if (gi == null) {
            throw new ShaderCompileException("undeclared identifier '" + ref.name + "'", module.name, ref.line);
        }
        if (gi.isBlock) {
            throw new ShaderCompileException("uniform block '" + ref.name
                    + "' must be accessed through a member", module.name, ref.line);
        }
        if (gi.isLooseUniform) {
            LValue lv = requireLValue(ref);
            int loaded = emitResult(OP_LOAD, typeId(lv.type), lv.ptrId);
            return convert(loaded, lv.type, gi.type);
        }
        return emitResult(OP_LOAD, typeId(gi.type), gi.varId);
    }

    private int lowerMember(IrExpr.Member member) {
        IrType baseType = member.base.type;
        if (baseType == null) {
            throw new ShaderCompileException("untyped member access", module.name, member.line);
        }
        if (baseType.isStruct()) {
            LValue lv = requireLValue(member);
            if (lv.block) {
                throw new ShaderCompileException("uniform block must be accessed through a member",
                        module.name, member.line);
            }
            int loaded = emitResult(OP_LOAD, typeId(lv.type), lv.ptrId);
            return convert(loaded, lv.type, member.type);
        }
        if (baseType.isScalar()) {
            if (member.name.length() == 1) {
                int value = lowerExpr(member.base);
                return convert(value, baseType, member.type);
            }
            throw new ShaderCompileException("invalid component selection on scalar", module.name, member.line);
        }
        if (baseType.isVector()) {
            int baseValue = lowerExpr(member.base);
            int[] lanes = swizzleLanes(member, baseType.rows());
            int resultTypeId = typeId(member.type);
            if (lanes.length == 1) {
                return emitResult(OP_COMPOSITE_EXTRACT, resultTypeId, baseValue, lanes[0]);
            }
            int[] operands = new int[2 + lanes.length];
            operands[0] = baseValue;
            operands[1] = baseValue;
            for (int i = 0; i < lanes.length; i++) {
                operands[2 + i] = lanes[i];
            }
            return emitResult(OP_VECTOR_SHUFFLE, resultTypeId, operands);
        }
        throw new ShaderCompileException("cannot access member '" + member.name + "' on " + baseType,
                module.name, member.line);
    }

    private int lowerIndex(IrExpr.Index index) {
        LValue lv = tryResolveLValue(index);
        if (lv != null) {
            if (lv.block) {
                throw new ShaderCompileException("cannot index a uniform block", module.name, index.line);
            }
            return emitResult(OP_LOAD, typeId(lv.type), lv.ptrId);
        }
        int baseValue = lowerExpr(index.base);
        IrType baseType = index.base.type;
        int indexValue = lowerExpr(index.index);
        int indexId = convert(indexValue, index.index.type, IrType.INT);
        Integer constIndex = evalConstInt(index.index);
        if (constIndex != null) {
            return emitResult(OP_COMPOSITE_EXTRACT, typeId(index.type), baseValue, constIndex);
        }
        if (baseType.isVector()) {
            return emitResult(OP_VECTOR_EXTRACT_DYNAMIC, typeId(index.type), baseValue, indexId);
        }
        // Spill the value to a temporary Function variable so dynamic composite
        // indexing can use OpAccessChain.
        int tempPtr = allocateTempVar(baseType);
        emit(OP_STORE, tempPtr, baseValue);
        int elemType = typeId(index.type);
        int ptrType = pointerType(SC_FUNCTION, elemType);
        int elemPtr = emitResult(OP_ACCESS_CHAIN, ptrType, tempPtr, indexId);
        return emitResult(OP_LOAD, elemType, elemPtr);
    }

    private int lowerUnary(IrExpr.Unary unary) {
        IrType resultType = unary.type;
        switch (unary.op) {
            case POS -> {
                int v = lowerExpr(unary.operand);
                return convert(v, unary.operand.type, resultType);
            }
            case NEG -> {
                int v = convert(lowerExpr(unary.operand), unary.operand.type, resultType);
                if (resultType.isMatrix()) {
                    IrType colType = resultType.columnType();
                    int colTypeId = typeId(colType);
                    List<Integer> cols = new ArrayList<>();
                    for (int c = 0; c < resultType.columns(); c++) {
                        int col = emitResult(OP_COMPOSITE_EXTRACT, colTypeId, v, c);
                        cols.add(emitResult(OP_F_NEGATE, colTypeId, col));
                    }
                    return buildMatrixFromColumns(resultType, cols);
                }
                return switch (resultType.base()) {
                    case FLOAT -> emitResult(OP_F_NEGATE, typeId(resultType), v);
                    case INT -> emitResult(OP_S_NEGATE, typeId(resultType), v);
                    case UINT -> {
                        int zero = zeroConstant(resultType);
                        yield emitResult(OP_I_SUB, typeId(resultType), zero, v);
                    }
                    default -> throw new ShaderCompileException("invalid unary minus operand", module.name, unary.line);
                };
            }
            case LOG_NOT -> {
                int v = convert(lowerExpr(unary.operand), unary.operand.type, resultType);
                return emitResult(OP_LOGICAL_NOT, typeId(resultType), v);
            }
            case BIT_NOT -> {
                int v = convert(lowerExpr(unary.operand), unary.operand.type, resultType);
                return emitResult(OP_NOT, typeId(resultType), v);
            }
            case PRE_INC, PRE_DEC, POST_INC, POST_DEC -> {
                boolean inc = unary.op == IrExpr.UnaryOp.PRE_INC || unary.op == IrExpr.UnaryOp.POST_INC;
                boolean pre = unary.op == IrExpr.UnaryOp.PRE_INC || unary.op == IrExpr.UnaryOp.PRE_DEC;
                LValue lv = tryResolveLValue(unary.operand);
                if (lv != null) {
                    if (lv.block) {
                        throw new ShaderCompileException("cannot modify uniform block", module.name, unary.line);
                    }
                    checkWritable(lv, unary.line);
                    int oldValue = emitResult(OP_LOAD, typeId(lv.type), lv.ptrId);
                    int newValue = addDelta(oldValue, resultType, inc ? 1 : -1);
                    int converted = convert(newValue, resultType, lv.type);
                    if (lv.storage != SC_UNIFORM) {
                        emit(OP_STORE, lv.ptrId, converted);
                    }
                    return pre ? converted : oldValue;
                }
                int oldValue = lowerExpr(unary.operand);
                int oldConv = convert(oldValue, unary.operand.type, resultType);
                int newValue = addDelta(oldConv, resultType, inc ? 1 : -1);
                int stored = emitStoreToExpr(unary.operand, newValue, resultType);
                return pre ? stored : oldConv;
            }
            default -> throw new ShaderCompileException("unsupported unary operator");
        }
    }

    private int addDelta(int value, IrType type, int delta) {
        IrType scalarType = IrType.scalar(type.base());
        int magnitude = Math.abs(delta);
        int scalarConst = switch (type.base()) {
            case FLOAT -> floatConst((float) magnitude);
            case UINT -> uintConst(magnitude);
            default -> intConst(magnitude);
        };
        int deltaVal = type.isScalar() ? scalarConst
                : convert(scalarConst, scalarType, type);
        boolean add = delta >= 0;
        if (type.isMatrix()) {
            IrType colType = type.columnType();
            int colTypeId = typeId(colType);
            int deltaCol = convert(scalarConst, scalarType, colType);
            List<Integer> cols = new ArrayList<>();
            for (int c = 0; c < type.columns(); c++) {
                int col = emitResult(OP_COMPOSITE_EXTRACT, colTypeId, value, c);
                int opcode = add ? (type.base() == IrType.Base.FLOAT ? OP_F_ADD : OP_I_ADD)
                        : (type.base() == IrType.Base.FLOAT ? OP_F_SUB : OP_I_SUB);
                cols.add(emitResult(opcode, colTypeId, col, deltaCol));
            }
            return buildMatrixFromColumns(type, cols);
        }
        int opcode = switch (type.base()) {
            case FLOAT -> add ? OP_F_ADD : OP_F_SUB;
            default -> add ? OP_I_ADD : OP_I_SUB;
        };
        return emitResult(opcode, typeId(type), value, deltaVal);
    }

    private int lowerTernary(IrExpr.Ternary ternary) {
        IrType resultType = ternary.type;
        IrType condType = ternary.condition.type;
        if (condType.isVector()) {
            // Component-wise selection with OpSelect (evaluates both branches).
            int trueVal = lowerToType(ternary.whenTrue, resultType);
            int falseVal = lowerToType(ternary.whenFalse, resultType);
            int condVal = lowerExpr(ternary.condition);
            if (resultType.isScalar()) {
                throw new ShaderCompileException("vector condition with scalar ternary result is unsupported",
                        module.name, ternary.line);
            }
            IrType condTarget = IrType.vector(IrType.Base.BOOL, resultType.rows());
            condVal = convert(condVal, condType, condTarget);
            return emitResult(OP_SELECT, typeId(resultType), condVal, trueVal, falseVal);
        }
        int temp = allocateTempVar(resultType);
        int cond = conditionScalar(ternary.condition);
        Block trueBlock = newBlock();
        Block falseBlock = newBlock();
        Block mergeBlock = newBlock();
        emit(OP_SELECTION_MERGE, mergeBlock.labelId, 0);
        terminate(OP_BRANCH_CONDITIONAL, cond, trueBlock.labelId, falseBlock.labelId);

        setBlock(trueBlock);
        int trueVal = lowerToType(ternary.whenTrue, resultType);
        emit(OP_STORE, temp, trueVal);
        terminate(OP_BRANCH, mergeBlock.labelId);

        setBlock(falseBlock);
        int falseVal = lowerToType(ternary.whenFalse, resultType);
        emit(OP_STORE, temp, falseVal);
        terminate(OP_BRANCH, mergeBlock.labelId);

        setBlock(mergeBlock);
        return emitResult(OP_LOAD, typeId(resultType), temp);
    }

    private int lowerAssign(IrExpr.Assign assign) {
        IrType targetType = assign.target.type;
        if (assign.compound == null) {
            int value = lowerToType(assign.value, targetType);
            return emitStoreToExpr(assign.target, value, targetType);
        }
        int oldValue = lowerExpr(assign.target);
        int oldConv = convert(oldValue, assign.target.type, targetType);
        int rhs = lowerExpr(assign.value);
        int result = lowerBinaryValues(assign.compound, targetType,
                oldConv, targetType, rhs, assign.value.type);
        int converted = convert(result, targetType, targetType);
        return emitStoreToExpr(assign.target, converted, targetType);
    }

    private int lowerBinary(IrExpr.Binary binary) {
        IrType resultType = binary.type;
        if (binary.op == IrExpr.BinaryOp.LOG_AND || binary.op == IrExpr.BinaryOp.LOG_OR) {
            boolean isAnd = binary.op == IrExpr.BinaryOp.LOG_AND;
            boolean scalarBool = binary.left.type.isScalar() && binary.right.type.isScalar()
                    && resultType.isScalar() && resultType.base() == IrType.Base.BOOL;
            if (scalarBool) {
                int temp = allocateTempVar(IrType.BOOL);
                int boolTypeId = typeId(IrType.BOOL);
                int shortVal = boolConst(!isAnd);
                int left = conditionScalar(binary.left);
                Block rhsBlock = newBlock();
                Block mergeBlock = newBlock();
                emit(OP_STORE, temp, shortVal);
                emit(OP_SELECTION_MERGE, mergeBlock.labelId, 0);
                if (isAnd) {
                    terminate(OP_BRANCH_CONDITIONAL, left, rhsBlock.labelId, mergeBlock.labelId);
                } else {
                    terminate(OP_BRANCH_CONDITIONAL, left, mergeBlock.labelId, rhsBlock.labelId);
                }
                setBlock(rhsBlock);
                int right = conditionScalar(binary.right);
                emit(OP_STORE, temp, right);
                terminate(OP_BRANCH, mergeBlock.labelId);
                setBlock(mergeBlock);
                return emitResult(OP_LOAD, boolTypeId, temp);
            }
            int left = convert(lowerExpr(binary.left), binary.left.type, resultType);
            int right = convert(lowerExpr(binary.right), binary.right.type, resultType);
            int opcode = isAnd ? OP_LOGICAL_AND : OP_LOGICAL_OR;
            return emitResult(opcode, typeId(resultType), left, right);
        }
        if (binary.op == IrExpr.BinaryOp.LOG_XOR) {
            int left = convert(lowerExpr(binary.left), binary.left.type, resultType);
            int right = convert(lowerExpr(binary.right), binary.right.type, resultType);
            return emitResult(OP_LOGICAL_NOT_EQUAL, typeId(resultType), left, right);
        }
        int left = lowerExpr(binary.left);
        int right = lowerExpr(binary.right);
        return lowerBinaryValues(binary.op, resultType, left, binary.left.type, right, binary.right.type);
    }

    private int lowerBinaryValues(IrExpr.BinaryOp op, IrType resultType,
                                  int left, IrType leftType, int right, IrType rightType) {
        return switch (op) {
            case ADD, SUB, MUL, DIV, MOD -> lowerArithmetic(op, resultType, left, leftType, right, rightType);
            case SHL, SHR -> lowerShift(op, resultType, left, leftType, right, rightType);
            case LT, LE, GT, GE -> lowerRelational(op, resultType, left, leftType, right, rightType);
            case EQ, NE -> lowerEquality(op, resultType, left, leftType, right, rightType);
            case BIT_AND, BIT_OR, BIT_XOR -> {
                int lv = convert(left, leftType, resultType);
                int rv = convert(right, rightType, resultType);
                int opcode = switch (op) {
                    case BIT_AND -> OP_BITWISE_AND;
                    case BIT_OR -> OP_BITWISE_OR;
                    default -> OP_BITWISE_XOR;
                };
                yield emitResult(opcode, typeId(resultType), lv, rv);
            }
            default -> throw new ShaderCompileException("unsupported binary operator " + op);
        };
    }

    private int lowerArithmetic(IrExpr.BinaryOp op, IrType resultType,
                                int left, IrType leftType, int right, IrType rightType) {
        if (op == IrExpr.BinaryOp.MUL && (leftType.isMatrix() || rightType.isMatrix())) {
            return lowerMatrixMultiply(resultType, left, leftType, right, rightType);
        }
        if (leftType.isMatrix() || rightType.isMatrix()) {
            if (!resultType.isMatrix()) {
                throw new ShaderCompileException("invalid matrix arithmetic operand combination");
            }
            return matrixComponentBinary(op, resultType, left, leftType, right, rightType);
        }
        int lv = convert(left, leftType, resultType);
        int rv = convert(right, rightType, resultType);
        int opcode = switch (resultType.base()) {
            case FLOAT -> switch (op) {
                case ADD -> OP_F_ADD;
                case SUB -> OP_F_SUB;
                case MUL -> OP_F_MUL;
                case DIV -> OP_F_DIV;
                case MOD -> OP_F_MOD;
                default -> throw new ShaderCompileException("invalid float operator " + op);
            };
            case INT -> switch (op) {
                case ADD -> OP_I_ADD;
                case SUB -> OP_I_SUB;
                case MUL -> OP_I_MUL;
                case DIV -> OP_S_DIV;
                case MOD -> OP_S_REM;
                default -> throw new ShaderCompileException("invalid int operator " + op);
            };
            case UINT -> switch (op) {
                case ADD -> OP_I_ADD;
                case SUB -> OP_I_SUB;
                case MUL -> OP_I_MUL;
                case DIV -> OP_U_DIV;
                case MOD -> OP_U_MOD;
                default -> throw new ShaderCompileException("invalid uint operator " + op);
            };
            default -> throw new ShaderCompileException("arithmetic requires numeric operands, got "
                    + resultType);
        };
        return emitResult(opcode, typeId(resultType), lv, rv);
    }

    private int matrixComponentBinary(IrExpr.BinaryOp op, IrType resultType,
                                      int left, IrType leftType, int right, IrType rightType) {
        IrType colType = resultType.columnType();
        int colTypeId = typeId(colType);
        int opcode = switch (op) {
            case ADD -> OP_F_ADD;
            case SUB -> OP_F_SUB;
            case MUL -> OP_F_MUL;
            case DIV -> OP_F_DIV;
            case MOD -> OP_F_MOD;
            default -> throw new ShaderCompileException("invalid matrix operator " + op);
        };
        List<Integer> cols = new ArrayList<>();
        for (int c = 0; c < resultType.columns(); c++) {
            int lc;
            if (leftType.isMatrix()) {
                int raw = emitResult(OP_COMPOSITE_EXTRACT, typeId(leftType.columnType()), left, c);
                lc = convert(raw, leftType.columnType(), colType);
            } else {
                lc = convert(left, leftType, colType);
            }
            int rc;
            if (rightType.isMatrix()) {
                int raw = emitResult(OP_COMPOSITE_EXTRACT, typeId(rightType.columnType()), right, c);
                rc = convert(raw, rightType.columnType(), colType);
            } else {
                rc = convert(right, rightType, colType);
            }
            cols.add(emitResult(opcode, colTypeId, lc, rc));
        }
        return buildMatrixFromColumns(resultType, cols);
    }

    private int lowerMatrixMultiply(IrType resultType,
                                    int left, IrType leftType, int right, IrType rightType) {
        if (leftType.isMatrix() && rightType.isMatrix()) {
            int lv = convert(left, leftType, leftType);
            int rv = convert(right, rightType, rightType);
            IrType spvResult = IrType.matrix(rightType.columns(), leftType.rows());
            return emitResult(OP_MATRIX_TIMES_MATRIX, typeId(spvResult), lv, rv);
        }
        if (leftType.isMatrix() && rightType.isVector()) {
            IrType vecType = IrType.vector(IrType.Base.FLOAT, leftType.columns());
            int rv = convert(right, rightType, vecType);
            IrType spvResult = IrType.vector(IrType.Base.FLOAT, leftType.rows());
            int res = emitResult(OP_MATRIX_TIMES_VECTOR, typeId(spvResult), left, rv);
            return convert(res, spvResult, resultType);
        }
        if (leftType.isVector() && rightType.isMatrix()) {
            IrType vecType = IrType.vector(IrType.Base.FLOAT, rightType.rows());
            int lv = convert(left, leftType, vecType);
            IrType spvResult = IrType.vector(IrType.Base.FLOAT, rightType.columns());
            int res = emitResult(OP_VECTOR_TIMES_MATRIX, typeId(spvResult), lv, right);
            return convert(res, spvResult, resultType);
        }
        if (leftType.isMatrix() && rightType.isScalar()) {
            int scalar = convert(right, rightType, IrType.FLOAT);
            int mat = convert(left, leftType, resultType);
            return emitResult(OP_MATRIX_TIMES_SCALAR, typeId(resultType), mat, scalar);
        }
        if (leftType.isScalar() && rightType.isMatrix()) {
            int scalar = convert(left, leftType, IrType.FLOAT);
            int mat = convert(right, rightType, resultType);
            return emitResult(OP_MATRIX_TIMES_SCALAR, typeId(resultType), mat, scalar);
        }
        throw new ShaderCompileException("invalid matrix multiplication operands");
    }

    private int lowerShift(IrExpr.BinaryOp op, IrType resultType,
                           int left, IrType leftType, int right, IrType rightType) {
        int lv = convert(left, leftType, resultType);
        int rv;
        if (resultType.isScalar() && rightType.isVector()) {
            int raw = emitResult(OP_COMPOSITE_EXTRACT, typeId(IrType.scalar(rightType.base())), right, 0);
            rv = convert(raw, IrType.scalar(rightType.base()), resultType);
        } else {
            rv = convert(right, rightType, resultType);
        }
        int opcode;
        if (op == IrExpr.BinaryOp.SHL) {
            opcode = OP_SHIFT_LEFT_LOGICAL;
        } else {
            opcode = resultType.base() == IrType.Base.INT
                    ? OP_SHIFT_RIGHT_ARITHMETIC : OP_SHIFT_RIGHT_LOGICAL;
        }
        return emitResult(opcode, typeId(resultType), lv, rv);
    }

    private static IrType.Base promoteBase(IrType.Base a, IrType.Base b) {
        if (a == IrType.Base.FLOAT || b == IrType.Base.FLOAT) {
            return IrType.Base.FLOAT;
        }
        if (a == IrType.Base.UINT || b == IrType.Base.UINT) {
            return IrType.Base.UINT;
        }
        if (a == IrType.Base.INT || b == IrType.Base.INT) {
            return IrType.Base.INT;
        }
        return IrType.Base.FLOAT;
    }

    private int lowerRelational(IrExpr.BinaryOp op, IrType resultType,
                                int left, IrType leftType, int right, IrType rightType) {
        if (leftType.isMatrix() || rightType.isMatrix() || leftType.isStruct() || rightType.isStruct()
                || leftType.base() == IrType.Base.BOOL || rightType.base() == IrType.Base.BOOL) {
            throw new ShaderCompileException("unsupported comparison operands " + leftType + " and " + rightType);
        }
        int shape = resultType.isVector() ? resultType.rows() : 1;
        IrType.Base base = promoteBase(leftType.base(), rightType.base());
        IrType operandType = IrType.vector(base, shape);
        int lv = convert(left, leftType, operandType);
        int rv = convert(right, rightType, operandType);
        int opcode = switch (base) {
            case FLOAT -> switch (op) {
                case LT -> OP_F_ORD_LESS_THAN;
                case LE -> OP_F_ORD_LESS_THAN_EQUAL;
                case GT -> OP_F_ORD_GREATER_THAN;
                case GE -> OP_F_ORD_GREATER_THAN_EQUAL;
                default -> throw new ShaderCompileException("invalid float comparison");
            };
            case INT -> switch (op) {
                case LT -> OP_S_LESS_THAN;
                case LE -> OP_S_LESS_THAN_EQUAL;
                case GT -> OP_S_GREATER_THAN;
                case GE -> OP_S_GREATER_THAN_EQUAL;
                default -> throw new ShaderCompileException("invalid int comparison");
            };
            case UINT -> switch (op) {
                case LT -> OP_U_LESS_THAN;
                case LE -> OP_U_LESS_THAN_EQUAL;
                case GT -> OP_U_GREATER_THAN;
                case GE -> OP_U_GREATER_THAN_EQUAL;
                default -> throw new ShaderCompileException("invalid uint comparison");
            };
            default -> throw new ShaderCompileException("unsupported comparison base " + base);
        };
        return emitResult(opcode, typeId(resultType), lv, rv);
    }

    private int lowerEquality(IrExpr.BinaryOp op, IrType resultType,
                              int left, IrType leftType, int right, IrType rightType) {
        boolean eq = op == IrExpr.BinaryOp.EQ;
        if (leftType.isStruct() || rightType.isStruct() || leftType.isMatrix() || rightType.isMatrix()
                || leftType.isArray() || rightType.isArray()) {
            throw new ShaderCompileException("unsupported equality operands " + leftType + " and " + rightType);
        }
        int leftSize = leftType.isVector() ? leftType.rows() : 1;
        int rightSize = rightType.isVector() ? rightType.rows() : 1;
        int shape = Math.max(leftSize, rightSize);
        if (leftType.base() == IrType.Base.BOOL || rightType.base() == IrType.Base.BOOL) {
            IrType operandType = IrType.vector(IrType.Base.BOOL, shape);
            int lv = convert(left, leftType, operandType);
            int rv = convert(right, rightType, operandType);
            int cmp = emitResult(eq ? OP_LOGICAL_EQUAL : OP_LOGICAL_NOT_EQUAL,
                    typeId(operandType), lv, rv);
            return shape > 1 ? emitResult(OP_ALL, typeId(IrType.BOOL), cmp) : cmp;
        }
        IrType.Base base = promoteBase(leftType.base(), rightType.base());
        IrType operandType = IrType.vector(base, shape);
        int lv = convert(left, leftType, operandType);
        int rv = convert(right, rightType, operandType);
        int opcode = switch (base) {
            case FLOAT -> eq ? OP_F_ORD_EQUAL : OP_F_ORD_NOT_EQUAL;
            case INT, UINT -> eq ? OP_I_EQUAL : OP_I_NOT_EQUAL;
            default -> throw new ShaderCompileException("unsupported equality base " + base);
        };
        if (shape > 1) {
            IrType boolVec = IrType.vector(IrType.Base.BOOL, shape);
            int cmp = emitResult(opcode, typeId(boolVec), lv, rv);
            return emitResult(OP_ALL, typeId(IrType.BOOL), cmp);
        }
        return emitResult(opcode, typeId(IrType.BOOL), lv, rv);
    }

    // =====================================================================
    // Conversions and composite construction
    // =====================================================================

    private int convert(int id, IrType from, IrType to) {
        if (to == null) {
            throw new ShaderCompileException("missing conversion target type");
        }
        if (from == null) {
            throw new ShaderCompileException("missing conversion source type");
        }
        if (to.isVoid()) {
            return id;
        }
        if (to.equals(from)) {
            return id;
        }
        if (to.isArray()) {
            if (from.isArray() && to.withoutArray().equals(from.withoutArray())
                    && (to.arrayLength() <= 0 || from.arrayLength() == to.arrayLength())) {
                return id;
            }
            throw new ShaderCompileException("cannot convert " + from + " to " + to);
        }
        if (to.isStruct()) {
            if (from.isStruct() && from.struct() != null && to.struct() != null
                    && from.struct().name().equals(to.struct().name())) {
                return id;
            }
            throw new ShaderCompileException("cannot convert " + from + " to " + to);
        }
        if (from.isSampler() || to.isSampler() || from.isVoid() || to.isVoid()) {
            throw new ShaderCompileException("cannot convert " + from + " to " + to);
        }
        if (to.isMatrix()) {
            if (from.isMatrix() && from.columns() == to.columns() && from.rows() == to.rows()) {
                return id;
            }
            if (from.isScalar()) {
                int scalar = convert(id, from, IrType.FLOAT);
                return diagonalMatrix(to, scalar);
            }
            throw new ShaderCompileException("cannot convert " + from + " to " + to);
        }
        if (from.isMatrix()) {
            throw new ShaderCompileException("cannot convert " + from + " to " + to);
        }
        if (to.base() == IrType.Base.BOOL || from.base() == IrType.Base.BOOL) {
            int fromSize0 = from.isVector() ? from.rows() : 1;
            int toSize0 = to.isVector() ? to.rows() : 1;
            if (to.base() == IrType.Base.BOOL && from.base() == IrType.Base.BOOL) {
                if (fromSize0 == toSize0) {
                    return id;
                }
                if (fromSize0 == 1) {
                    return splatVector(to, id);
                }
                throw new ShaderCompileException("cannot convert " + from + " to " + to);
            }
            if (from.base() == IrType.Base.BOOL) {
                if (fromSize0 != toSize0 && fromSize0 != 1) {
                    throw new ShaderCompileException("cannot convert " + from + " to " + to);
                }
                IrType intShape = IrType.vector(IrType.Base.INT, fromSize0);
                int zero = splatVector(intShape, intConst(0));
                int one = splatVector(intShape, intConst(1));
                int intVal = emitResult(OP_SELECT, typeId(intShape), id, one, zero);
                if (fromSize0 != toSize0) {
                    int scalar = convertScalarBase(intVal, IrType.Base.INT, to.base(),
                            typeId(IrType.scalar(to.base())));
                    return splatVector(to, scalar);
                }
                return convertScalarBase(intVal, IrType.Base.INT, to.base(), typeId(to));
            }
            // numeric -> bool
            if (fromSize0 != toSize0 && fromSize0 != 1) {
                throw new ShaderCompileException("cannot convert " + from + " to " + to);
            }
            IrType fromShape = IrType.vector(from.base(), fromSize0);
            int zero = zeroConstant(fromShape);
            IrType boolShape = IrType.vector(IrType.Base.BOOL, fromSize0);
            int opcode = from.base() == IrType.Base.FLOAT ? OP_F_ORD_NOT_EQUAL : OP_I_NOT_EQUAL;
            int cond = emitResult(opcode, typeId(boolShape), id, zero);
            if (fromSize0 == toSize0) {
                return cond;
            }
            return splatVector(to, cond);
        }
        int fromSize = from.isVector() ? from.rows() : 1;
        int toSize = to.isVector() ? to.rows() : 1;
        if (fromSize != toSize) {
            if (fromSize == 1) {
                IrType scalarTarget = IrType.scalar(to.base());
                int scalar = convertScalarBase(id, from.base(), to.base(), typeId(scalarTarget));
                if (toSize == 1) {
                    return scalar;
                }
                return splatVector(to, scalar);
            }
            throw new ShaderCompileException("cannot convert " + from + " to " + to);
        }
        return convertScalarBase(id, from.base(), to.base(), typeId(to));
    }

    private int convertScalarBase(int id, IrType.Base from, IrType.Base to, int resultTypeId) {
        if (from == to) {
            return id;
        }
        return switch (from) {
            case FLOAT -> switch (to) {
                case INT -> emitResult(OP_CONVERT_F_TO_S, resultTypeId, id);
                case UINT -> emitResult(OP_CONVERT_F_TO_U, resultTypeId, id);
                default -> throw new ShaderCompileException("cannot convert " + from + " to " + to);
            };
            case INT -> switch (to) {
                case FLOAT -> emitResult(OP_CONVERT_S_TO_F, resultTypeId, id);
                case UINT -> emitResult(OP_BITCAST, resultTypeId, id);
                default -> throw new ShaderCompileException("cannot convert " + from + " to " + to);
            };
            case UINT -> switch (to) {
                case FLOAT -> emitResult(OP_CONVERT_U_TO_F, resultTypeId, id);
                case INT -> emitResult(OP_BITCAST, resultTypeId, id);
                default -> throw new ShaderCompileException("cannot convert " + from + " to " + to);
            };
            default -> throw new ShaderCompileException("cannot convert " + from + " to " + to);
        };
    }

    private int splatVector(IrType vectorType, int scalarId) {
        if (vectorType.isScalar()) {
            return scalarId;
        }
        int rows = vectorType.rows();
        int[] operands = new int[rows];
        for (int i = 0; i < rows; i++) {
            operands[i] = scalarId;
        }
        return emitResult(OP_COMPOSITE_CONSTRUCT, typeId(vectorType), operands);
    }

    private int buildVectorFromComponents(IrType vectorType, List<Integer> components) {
        if (vectorType.isScalar()) {
            if (components.size() != 1) {
                throw new ShaderCompileException("component count mismatch for scalar");
            }
            return components.get(0);
        }
        if (components.size() == 1) {
            return splatVector(vectorType, components.get(0));
        }
        if (components.size() != vectorType.rows()) {
            throw new ShaderCompileException("expected " + vectorType.rows()
                    + " components for " + vectorType + ", got " + components.size());
        }
        int[] operands = new int[components.size()];
        for (int i = 0; i < operands.length; i++) {
            operands[i] = components.get(i);
        }
        return emitResult(OP_COMPOSITE_CONSTRUCT, typeId(vectorType), operands);
    }

    private int buildMatrixFromColumns(IrType matrixType, List<Integer> columns) {
        if (columns.size() != matrixType.columns()) {
            throw new ShaderCompileException("column count mismatch for " + matrixType);
        }
        int[] operands = new int[columns.size()];
        for (int i = 0; i < operands.length; i++) {
            operands[i] = columns.get(i);
        }
        return emitResult(OP_COMPOSITE_CONSTRUCT, typeId(matrixType), operands);
    }

    private int diagonalMatrix(IrType matrixType, int scalarId) {
        IrType colType = matrixType.columnType();
        int colTypeId = typeId(colType);
        int zero = floatConst(0.0f);
        List<Integer> cols = new ArrayList<>();
        for (int c = 0; c < matrixType.columns(); c++) {
            int[] comps = new int[matrixType.rows()];
            for (int r = 0; r < matrixType.rows(); r++) {
                comps[r] = (c == r) ? scalarId : zero;
            }
            cols.add(emitResult(OP_COMPOSITE_CONSTRUCT, colTypeId, comps));
        }
        return buildMatrixFromColumns(matrixType, cols);
    }

    private int lowerToType(IrExpr expr, IrType target) {
        if (expr instanceof IrExpr.Aggregate agg) {
            return buildAggregate(agg, target);
        }
        int value = lowerExpr(expr);
        return convert(value, expr.type, target);
    }

    private int buildAggregate(IrExpr.Aggregate agg, IrType target) {
        if (target.isScalar()) {
            if (agg.elements.size() != 1) {
                throw new ShaderCompileException("scalar initializer needs one element", module.name, agg.line);
            }
            return lowerToType(agg.elements.get(0), target);
        }
        if (target.isStruct()) {
            List<IrStruct.Field> fields = target.struct().fields();
            int structId = typeId(target);
            if (fields.isEmpty()) {
                return undef(structId);
            }
            int[] constituents = new int[fields.size()];
            for (int i = 0; i < fields.size(); i++) {
                IrStruct.Field f = fields.get(i);
                if (i < agg.elements.size()) {
                    constituents[i] = lowerToType(agg.elements.get(i), f.type);
                } else {
                    constituents[i] = undef(typeId(f.type));
                }
            }
            return emitResult(OP_COMPOSITE_CONSTRUCT, structId, constituents);
        }
        if (target.isArray()) {
            IrType elementType = target.withoutArray();
            int len = Math.max(1, target.arrayLength());
            int arrayTypeId = typeId(target);
            if (agg.elements.isEmpty()) {
                return undef(arrayTypeId);
            }
            int[] constituents = new int[len];
            for (int i = 0; i < len; i++) {
                if (i < agg.elements.size()) {
                    constituents[i] = lowerToType(agg.elements.get(i), elementType);
                } else {
                    constituents[i] = undef(typeId(elementType));
                }
            }
            if (len == 1) {
                return constituents[0];
            }
            return emitResult(OP_COMPOSITE_CONSTRUCT, arrayTypeId, constituents);
        }
        if (target.isVector()) {
            List<Integer> comps = new ArrayList<>();
            collectComponents(agg.elements, target.base(), comps);
            return buildVectorFromComponents(target, comps);
        }
        if (target.isMatrix()) {
            List<Integer> comps = new ArrayList<>();
            collectComponents(agg.elements, IrType.Base.FLOAT, comps);
            if (comps.size() == 1) {
                return diagonalMatrix(target, comps.get(0));
            }
            if (comps.size() == target.columns() * target.rows()) {
                int colTypeId = typeId(target.columnType());
                List<Integer> cols = new ArrayList<>();
                for (int c = 0; c < target.columns(); c++) {
                    int[] colComps = new int[target.rows()];
                    for (int r = 0; r < target.rows(); r++) {
                        colComps[r] = comps.get(c * target.rows() + r);
                    }
                    cols.add(emitResult(OP_COMPOSITE_CONSTRUCT, colTypeId, colComps));
                }
                return buildMatrixFromColumns(target, cols);
            }
            throw new ShaderCompileException("matrix initializer component mismatch", module.name, agg.line);
        }
        throw new ShaderCompileException("unsupported aggregate target type " + target);
    }

    private void collectComponents(List<IrExpr> exprs, IrType.Base compBase, List<Integer> out) {
        for (IrExpr e : exprs) {
            if (e instanceof IrExpr.Aggregate agg) {
                collectComponents(agg.elements, compBase, out);
                continue;
            }
            int value = lowerExpr(e);
            collectValueComponents(value, e.type, compBase, out);
        }
    }

    private void collectValueComponents(int value, IrType type, IrType.Base compBase, List<Integer> out) {
        IrType scalarBase = IrType.scalar(compBase);
        int scalarBaseId = typeId(scalarBase);
        if (type.isMatrix()) {
            int colTypeId = typeId(type.columnType());
            int colScalarId = scalarBaseId;
            if (compBase != IrType.Base.FLOAT) {
                colScalarId = typeId(IrType.scalar(IrType.Base.FLOAT));
            }
            for (int c = 0; c < type.columns(); c++) {
                int col = emitResult(OP_COMPOSITE_EXTRACT, colTypeId, value, c);
                for (int r = 0; r < type.rows(); r++) {
                    int comp = emitResult(OP_COMPOSITE_EXTRACT, colScalarId, col, r);
                    out.add(convert(comp, IrType.FLOAT, scalarBase));
                }
            }
            return;
        }
        if (type.isVector()) {
            int compSrc = typeId(IrType.scalar(type.base()));
            for (int r = 0; r < type.rows(); r++) {
                int comp = emitResult(OP_COMPOSITE_EXTRACT, compSrc, value, r);
                out.add(convert(comp, IrType.scalar(type.base()), scalarBase));
            }
            return;
        }
        if (type.isScalar() || type.isBoolean()) {
            out.add(convert(value, type, scalarBase));
            return;
        }
        throw new ShaderCompileException("cannot flatten value of type " + type);
    }

    // =====================================================================
    // Calls and builtins
    // =====================================================================

    private int lowerCall(IrExpr.Call call) {
        if ("array.length".equals(call.resolvedBuiltin)) {
            String varName = call.name.substring(0, call.name.length() - ".length".length());
            LocalBinding lb = lookupLocal(varName);
            if (lb != null) {
                return intConst(Math.max(1, lb.type.arrayLength()));
            }
            GlobalInfo gi = globalsByName.get(varName);
            if (gi != null) {
                return intConst(Math.max(1, gi.type.arrayLength()));
            }
            // Fallback: look up module global directly.
            IrVariable g = module.findGlobal(varName);
            if (g != null) {
                return intConst(Math.max(1, g.type.arrayLength()));
            }
            throw new ShaderCompileException("unknown array '" + varName + "'", module.name, call.line);
        }
        if (call.resolvedFunction != null) {
            return lowerUserCall(call, call.resolvedFunction);
        }
        if ("constructor".equals(call.resolvedBuiltin)) {
            return lowerConstructor(call);
        }
        if (call.resolvedBuiltin != null) {
            return lowerBuiltin(call, call.resolvedBuiltin);
        }
        throw new ShaderCompileException("unresolved call '" + call.name + "'", module.name, call.line);
    }

    private int lowerUserCall(IrExpr.Call call, IrFunction fn) {
        Integer fnId = functionIds.get(fn);
        if (fnId == null) {
            throw new ShaderCompileException("call to undefined function '" + fn.name + "'", module.name, call.line);
        }
        List<Integer> argIds = new ArrayList<>();
        List<OutArg> outArgs = new ArrayList<>();
        for (int i = 0; i < fn.parameters.size(); i++) {
            IrVariable param = fn.parameters.get(i);
            IrExpr argExpr = call.arguments.get(i);
            boolean isPointer = param.has(IrVariable.Qualifier.OUT) || param.has(IrVariable.Qualifier.INOUT);
            if (!isPointer && param.type.isSampler()) {
                LValue samplerLv = tryResolveLValue(argExpr);
                if (samplerLv == null) {
                    throw new ShaderCompileException("sampler argument must be a sampler variable",
                            module.name, call.line);
                }
                argIds.add(samplerLv.ptrId);
            } else if (!isPointer) {
                int value = lowerExpr(argExpr);
                int converted = convert(value, argExpr.type, param.type);
                argIds.add(converted);
            } else {
                int tempPtr = allocateTempVar(param.type);
                boolean inout = param.has(IrVariable.Qualifier.INOUT) || param.has(IrVariable.Qualifier.IN);
                if (inout) {
                    int current = lowerExpr(argExpr);
                    int converted = convert(current, argExpr.type, param.type);
                    emit(OP_STORE, tempPtr, converted);
                }
                argIds.add(tempPtr);
                outArgs.add(new OutArg(argExpr, tempPtr, param.type));
            }
        }
        int resultTypeId = typeId(fn.returnType);
        int[] operands = new int[1 + argIds.size()];
        operands[0] = fnId;
        for (int i = 0; i < argIds.size(); i++) {
            operands[i + 1] = argIds.get(i);
        }
        int result = emitResult(OP_FUNCTION_CALL, resultTypeId, operands);
        for (OutArg out : outArgs) {
            int loaded = emitResult(OP_LOAD, typeId(out.paramType), out.tempPtr);
            emitStoreToExpr(out.targetExpr, loaded, out.paramType);
        }
        return result;
    }

    private int lowerConstructor(IrExpr.Call call) {
        IrType target = call.type;
        List<IrExpr> args = call.arguments;
        if (target.isSampler()) {
            throw new ShaderCompileException("cannot construct sampler type", module.name, call.line);
        }
        if (args.isEmpty()) {
            return undef(typeId(target));
        }
        if (target.isScalar()) {
            IrType from = args.get(0).type;
            int value = lowerExpr(args.get(0));
            if (from.isVector()) {
                int scalarTypeId = scalarTypeId(from.base());
                int first = emitResult(OP_COMPOSITE_EXTRACT, scalarTypeId, value, 0);
                return convert(first, IrType.scalar(from.base()), target);
            }
            if (from.isMatrix()) {
                int colTypeId = typeId(from.columnType());
                int col = emitResult(OP_COMPOSITE_EXTRACT, colTypeId, value, 0);
                int first = emitResult(OP_COMPOSITE_EXTRACT, scalarTypeId(IrType.Base.FLOAT), col, 0);
                return convert(first, IrType.FLOAT, target);
            }
            return convert(value, from, target);
        }
        if (target.isStruct()) {
            int structId = typeId(target);
            List<IrStruct.Field> fields = target.struct().fields();
            if (fields.isEmpty()) {
                return undef(structId);
            }
            int[] constituents = new int[fields.size()];
            for (int i = 0; i < fields.size(); i++) {
                IrStruct.Field f = fields.get(i);
                if (i < args.size()) {
                    constituents[i] = lowerToType(args.get(i), f.type);
                } else {
                    constituents[i] = undef(typeId(f.type));
                }
            }
            return emitResult(OP_COMPOSITE_CONSTRUCT, structId, constituents);
        }
        if (target.isArray()) {
            IrType elemType = target.withoutArray();
            int len = Math.max(1, target.arrayLength());
            int arrayTypeId = typeId(target);
            int[] constituents = new int[len];
            for (int i = 0; i < len; i++) {
                if (i < args.size()) {
                    constituents[i] = lowerToType(args.get(i), elemType);
                } else {
                    constituents[i] = undef(typeId(elemType));
                }
            }
            if (len == 1) {
                return constituents[0];
            }
            return emitResult(OP_COMPOSITE_CONSTRUCT, arrayTypeId, constituents);
        }
        if (target.isVector()) {
            if (args.size() == 1) {
                IrExpr single = args.get(0);
                int value = lowerExpr(single);
                if (single.type.isScalar()) {
                    int base = convert(value, single.type, IrType.scalar(target.base()));
                    return splatVector(target, base);
                }
                List<Integer> comps = new ArrayList<>();
                collectValueComponents(value, single.type, target.base(), comps);
                if (comps.size() > target.rows()) {
                    comps = new ArrayList<>(comps.subList(0, target.rows()));
                }
                return buildVectorFromComponents(target, comps);
            }
            List<Integer> comps = new ArrayList<>();
            collectComponents(args, target.base(), comps);
            return buildVectorFromComponents(target, comps);
        }
        if (target.isMatrix()) {
            if (args.size() == 1 && args.get(0).type.isScalar()) {
                int value = lowerExpr(args.get(0));
                int scalar = convert(value, args.get(0).type, IrType.FLOAT);
                return diagonalMatrix(target, scalar);
            }
            if (args.size() == 1 && args.get(0).type.isMatrix()) {
                IrType fromType = args.get(0).type;
                int value = lowerExpr(args.get(0));
                if (fromType.columns() == target.columns() && fromType.rows() == target.rows()) {
                    return convert(value, fromType, target);
                }
                // GLSL matrix-from-matrix constructor: copy the overlapping
                // upper-left submatrix and fill the rest with identity values.
                int fromColTypeId = typeId(fromType.columnType());
                int fromScalarTypeId = scalarTypeId(IrType.Base.FLOAT);
                int colTypeId = typeId(target.columnType());
                int zero = floatConst(0.0f);
                int one = floatConst(1.0f);
                List<Integer> cols = new ArrayList<>();
                for (int c = 0; c < target.columns(); c++) {
                    int[] colComps = new int[target.rows()];
                    for (int r = 0; r < target.rows(); r++) {
                        if (c < fromType.columns() && r < fromType.rows()) {
                            int fromCol = emitResult(OP_COMPOSITE_EXTRACT, fromColTypeId, value, c);
                            colComps[r] = emitResult(OP_COMPOSITE_EXTRACT, fromScalarTypeId, fromCol, r);
                        } else {
                            colComps[r] = (c == r) ? one : zero;
                        }
                    }
                    cols.add(emitResult(OP_COMPOSITE_CONSTRUCT, colTypeId, colComps));
                }
                return buildMatrixFromColumns(target, cols);
            }
            List<Integer> comps = new ArrayList<>();
            collectComponents(args, IrType.Base.FLOAT, comps);
            if (comps.size() == 1) {
                return diagonalMatrix(target, comps.get(0));
            }
            if (comps.size() != target.columns() * target.rows()) {
                throw new ShaderCompileException("matrix constructor component mismatch", module.name, call.line);
            }
            int colTypeId = typeId(target.columnType());
            List<Integer> cols = new ArrayList<>();
            for (int c = 0; c < target.columns(); c++) {
                int[] colComps = new int[target.rows()];
                for (int r = 0; r < target.rows(); r++) {
                    colComps[r] = comps.get(c * target.rows() + r);
                }
                cols.add(emitResult(OP_COMPOSITE_CONSTRUCT, colTypeId, colComps));
            }
            return buildMatrixFromColumns(target, cols);
        }
        throw new ShaderCompileException("unsupported constructor target " + target, module.name, call.line);
    }

    private int extInst(int extOp, IrType resultType, int... operands) {
        if (glslStdId == 0) {
            glslStdId = allocId();
        }
        int[] ops = new int[2 + operands.length];
        ops[0] = glslStdId;
        ops[1] = extOp;
        System.arraycopy(operands, 0, ops, 2, operands.length);
        return emitResult(OP_EXT_INST, typeId(resultType), ops);
    }

    private int[] evalArgs(List<IrExpr> args) {
        int[] values = new int[args.size()];
        for (int i = 0; i < args.size(); i++) {
            values[i] = lowerExpr(args.get(i));
        }
        return values;
    }

    private int componentCount(IrType type) {
        if (type.isMatrix()) {
            return type.columns();
        }
        return type.isVector() ? type.rows() : 1;
    }

    private int lowerBuiltin(IrExpr.Call call, String name) {
        List<IrExpr> args = call.arguments;
        IrType resultType = call.type;
        if (name.equals("imageLoad") || name.equals("imageStore") || name.equals("imageSize")
                || name.startsWith("imageAtomic")) {
            return lowerImageBuiltin(call, args, resultType, name);
        }
        if (name.startsWith("texelFetch")) {
            return builtinTexelFetch(call, args, resultType, name);
        }
        if (name.startsWith("texture")) {
            if (name.startsWith("textureSize")) {
                return builtinTextureSize(call, args, resultType);
            }
            if (name.equals("textureQueryLod")) {
                return builtinTextureQueryLod(call, args, resultType);
            }
            if (name.equals("textureQueryLevels")) {
                return builtinTextureQueryLevels(call, args, resultType);
            }
            if (name.startsWith("textureGather")) {
                return builtinTextureGather(call, args, resultType, name);
            }
            return lowerTextureSample(call, args, resultType, name);
        }
        if (FLOAT_UNARY_EXT.containsKey(name)) {
            int[] v = evalArgs(args);
            int shape = componentCount(args.get(0).type);
            if (args.get(0).type.isScalar() || args.get(0).type.isVector()) {
                IrType floatType = IrType.vector(IrType.Base.FLOAT, shape);
                int arg = convert(v[0], args.get(0).type, floatType);
                int res = extInst(FLOAT_UNARY_EXT.get(name), floatType, arg);
                return convert(res, floatType, resultType);
            }
            throw new ShaderCompileException("invalid argument for " + name, module.name, call.line);
        }
        switch (name) {
            case "is_distant_horizons_terrain": {
                boolean dh = module.name != null && (module.name.contains("/dh_")
                        || module.name.startsWith("dh_"));
                return boolConst(dh);
            }
            case "modf": {
                int x = lowerExpr(args.get(0));
                IrType xType = args.get(0).type;
                int shape = componentCount(xType);
                IrType ft = IrType.vector(IrType.Base.FLOAT, shape);
                int xf = convert(x, xType, ft);
                int whole = extInst(GLSL_TRUNC, ft, xf);
                int frac = emitResult(OP_F_SUB, typeId(ft), xf, whole);
                emitStoreToExpr(args.get(1), whole, ft);
                return convert(frac, ft, resultType);
            }
            case "abs": {
                int[] v = evalArgs(args);
                IrType argType = args.get(0).type;
                int shape = componentCount(argType);
                if (argType.base() == IrType.Base.FLOAT) {
                    IrType t = IrType.vector(IrType.Base.FLOAT, shape);
                    int val = convert(v[0], argType, t);
                    int res = extInst(GLSL_F_ABS, t, val);
                    return convert(res, t, resultType);
                }
                if (argType.base() == IrType.Base.INT) {
                    IrType t = IrType.vector(IrType.Base.INT, shape);
                    int val = convert(v[0], argType, t);
                    int res = extInst(GLSL_S_ABS, t, val);
                    return convert(res, t, resultType);
                }
                return convert(v[0], argType, resultType);
            }
            case "sign": {
                int[] v = evalArgs(args);
                IrType argType = args.get(0).type;
                int shape = componentCount(argType);
                if (argType.base() == IrType.Base.FLOAT) {
                    IrType t = IrType.vector(IrType.Base.FLOAT, shape);
                    int val = convert(v[0], argType, t);
                    int res = extInst(GLSL_F_SIGN, t, val);
                    return convert(res, t, resultType);
                }
                if (argType.base() == IrType.Base.INT) {
                    IrType t = IrType.vector(IrType.Base.INT, shape);
                    int val = convert(v[0], argType, t);
                    int res = extInst(GLSL_S_SIGN, t, val);
                    return convert(res, t, resultType);
                }
                // Unsigned sign: select(1, 0, x == 0 ...) => x != 0 ? 1 : 0.
                IrType t = IrType.vector(IrType.Base.UINT, shape);
                int val = convert(v[0], argType, t);
                int zero = splatVector(t, uintConst(0));
                int one = splatVector(t, uintConst(1));
                int neq = emitResult(OP_I_NOT_EQUAL, typeId(IrType.vector(IrType.Base.BOOL, shape)), val, zero);
                int res = emitResult(OP_SELECT, typeId(t), neq, one, zero);
                return convert(res, t, resultType);
            }
            case "min", "max": {
                int[] v = evalArgs(args);
                IrType baseType = resultType;
                int a = convert(v[0], args.get(0).type, baseType);
                int b = convert(v[1], args.get(1).type, baseType);
                int ext = switch (baseType.base()) {
                    case FLOAT -> name.equals("min") ? GLSL_F_MIN : GLSL_F_MAX;
                    case INT -> name.equals("min") ? GLSL_S_MIN : GLSL_S_MAX;
                    case UINT -> name.equals("min") ? GLSL_U_MIN : GLSL_U_MAX;
                    default -> throw new ShaderCompileException("invalid min/max type " + baseType);
                };
                return extInst(ext, baseType, a, b);
            }
            case "clamp": {
                int[] v = evalArgs(args);
                int a = convert(v[0], args.get(0).type, resultType);
                int b = convert(v[1], args.get(1).type, resultType);
                int c = convert(v[2], args.get(2).type, resultType);
                int ext = switch (resultType.base()) {
                    case FLOAT -> GLSL_F_CLAMP;
                    case INT -> GLSL_S_CLAMP;
                    case UINT -> GLSL_U_CLAMP;
                    default -> throw new ShaderCompileException("invalid clamp type " + resultType);
                };
                return extInst(ext, resultType, a, b, c);
            }
            case "mix": {
                int[] v = evalArgs(args);
                if (args.get(2).type.base() == IrType.Base.BOOL) {
                    int x = convert(v[0], args.get(0).type, resultType);
                    int y = convert(v[1], args.get(1).type, resultType);
                    IrType condType = IrType.vector(IrType.Base.BOOL, componentCount(resultType));
                    int cond = convert(v[2], args.get(2).type, condType);
                    // GLSL mix(x, y, b) selects y when b is true.
                    return emitResult(OP_SELECT, typeId(resultType), cond, y, x);
                }
                if (resultType.base() != IrType.Base.FLOAT) {
                    throw new ShaderCompileException("non-float mix is unsupported", module.name, call.line);
                }
                int x = convert(v[0], args.get(0).type, resultType);
                int y = convert(v[1], args.get(1).type, resultType);
                int a = convert(v[2], args.get(2).type, resultType);
                return extInst(GLSL_F_MIX, resultType, x, y, a);
            }
            case "step": {
                int[] v = evalArgs(args);
                int edge = convert(v[0], args.get(0).type, resultType);
                int x = convert(v[1], args.get(1).type, resultType);
                if (resultType.base() != IrType.Base.FLOAT) {
                    int count = componentCount(resultType);
                    IrType boolType = IrType.vector(IrType.Base.BOOL, count);
                    int cmp = emitResult(resultType.base() == IrType.Base.UINT
                            ? OP_U_GREATER_THAN_EQUAL : OP_S_GREATER_THAN_EQUAL,
                            typeId(boolType), x, edge);
                    int one = splatVector(resultType, baseConstant(resultType.base(), 1));
                    int zero = zeroConstant(resultType);
                    return emitResult(OP_SELECT, typeId(resultType), cmp, one, zero);
                }
                return extInst(GLSL_STEP, resultType, edge, x);
            }
            case "smoothstep": {
                int[] v = evalArgs(args);
                int e0 = convert(v[0], args.get(0).type, resultType);
                int e1 = convert(v[1], args.get(1).type, resultType);
                int x = convert(v[2], args.get(2).type, resultType);
                // Lower inline instead of GLSL.std.450 SmoothStep. SPIR-V leaves
                // the result undefined when edge0 >= edge1, and some Vulkan
                // drivers return 0 there. Shader packs such as Revelation rely on
                // smoothstep(12.0, 2.0, x) yielding 1 for x == 0.
                int type = typeId(resultType);
                int denom = emitResult(OP_F_SUB, type, e1, e0);
                int num = emitResult(OP_F_SUB, type, x, e0);
                int div = emitResult(OP_F_DIV, type, num, denom);
                int zero = zeroConstant(resultType);
                int one = splatVector(resultType, baseConstant(IrType.Base.FLOAT, 1));
                int t = extInst(GLSL_F_CLAMP, resultType, div, zero, one);
                int t2 = emitResult(OP_F_MUL, type, t, t);
                int three = splatVector(resultType, baseConstant(IrType.Base.FLOAT, 3));
                int two = splatVector(resultType, baseConstant(IrType.Base.FLOAT, 2));
                int twoT = emitResult(OP_F_MUL, type, two, t);
                int curve = emitResult(OP_F_SUB, type, three, twoT);
                return emitResult(OP_F_MUL, type, t2, curve);
            }
            case "pow": {
                int[] v = evalArgs(args);
                IrType t = IrType.vector(IrType.Base.FLOAT, componentCount(resultType));
                int x = convert(v[0], args.get(0).type, t);
                int y = convert(v[1], args.get(1).type, t);
                int res = extInst(GLSL_POW, t, x, y);
                return convert(res, t, resultType);
            }
            case "atan": {
                int[] v = evalArgs(args);
                IrType t = IrType.vector(IrType.Base.FLOAT, componentCount(resultType));
                if (args.size() == 1) {
                    int x = convert(v[0], args.get(0).type, t);
                    int res = extInst(GLSL_ATAN, t, x);
                    return convert(res, t, resultType);
                }
                int y = convert(v[0], args.get(0).type, t);
                int x = convert(v[1], args.get(1).type, t);
                int res = extInst(GLSL_ATAN2, t, y, x);
                return convert(res, t, resultType);
            }
            case "mod": {
                int[] v = evalArgs(args);
                int x = convert(v[0], args.get(0).type, resultType);
                int y = convert(v[1], args.get(1).type, resultType);
                int opcode = switch (resultType.base()) {
                    case FLOAT -> OP_F_MOD;
                    case INT -> OP_S_REM;
                    case UINT -> OP_U_MOD;
                    default -> throw new ShaderCompileException("invalid mod type");
                };
                return emitResult(opcode, typeId(resultType), x, y);
            }
            case "fma": {
                int[] v = evalArgs(args);
                IrType t = IrType.vector(IrType.Base.FLOAT, componentCount(resultType));
                int a = convert(v[0], args.get(0).type, t);
                int b = convert(v[1], args.get(1).type, t);
                int c = convert(v[2], args.get(2).type, t);
                int res = extInst(GLSL_FMA, t, a, b, c);
                return convert(res, t, resultType);
            }
            case "ldexp": {
                int[] v = evalArgs(args);
                int shape = componentCount(resultType);
                int x = convert(v[0], args.get(0).type, resultType);
                IrType intShape = IrType.vector(IrType.Base.INT, shape);
                int e = convert(v[1], args.get(1).type, intShape);
                return extInst(GLSL_LDEXP, resultType, x, e);
            }
            case "length": {
                int[] v = evalArgs(args);
                IrType argType = args.get(0).type;
                int shape = componentCount(argType);
                if (argType.isScalar()) {
                    int x = convert(v[0], argType, IrType.FLOAT);
                    int res = extInst(GLSL_F_ABS, IrType.FLOAT, x);
                    return convert(res, IrType.FLOAT, resultType);
                }
                IrType t = IrType.vector(IrType.Base.FLOAT, shape);
                int x = convert(v[0], argType, t);
                int res = extInst(GLSL_LENGTH, IrType.FLOAT, x);
                return convert(res, IrType.FLOAT, resultType);
            }
            case "distance": {
                int[] v = evalArgs(args);
                int shape = componentCount(args.get(0).type);
                IrType t = IrType.vector(IrType.Base.FLOAT, shape);
                int a = convert(v[0], args.get(0).type, t);
                int b = convert(v[1], args.get(1).type, t);
                int res = extInst(GLSL_DISTANCE, IrType.FLOAT, a, b);
                return convert(res, IrType.FLOAT, resultType);
            }
            case "dot": {
                int[] v = evalArgs(args);
                int shape = componentCount(args.get(0).type);
                IrType t = IrType.vector(IrType.Base.FLOAT, shape);
                int a = convert(v[0], args.get(0).type, t);
                int b = convert(v[1], args.get(1).type, t);
                int res = emitResult(OP_DOT, typeId(IrType.FLOAT), a, b);
                return convert(res, IrType.FLOAT, resultType);
            }
            case "cross": {
                int[] v = evalArgs(args);
                IrType t = IrType.FLOAT3;
                int a = convert(v[0], args.get(0).type, t);
                int b = convert(v[1], args.get(1).type, t);
                return extInst(GLSL_CROSS, resultType, a, b);
            }
            case "normalize": {
                int[] v = evalArgs(args);
                int shape = componentCount(resultType);
                IrType t = IrType.vector(IrType.Base.FLOAT, shape);
                int x = convert(v[0], args.get(0).type, t);
                int res = extInst(GLSL_NORMALIZE, t, x);
                return convert(res, t, resultType);
            }
            case "faceforward": {
                int[] v = evalArgs(args);
                int a = convert(v[0], args.get(0).type, resultType);
                int b = convert(v[1], args.get(1).type, resultType);
                int c = convert(v[2], args.get(2).type, resultType);
                return extInst(GLSL_FACE_FORWARD, resultType, a, b, c);
            }
            case "reflect": {
                int[] v = evalArgs(args);
                int a = convert(v[0], args.get(0).type, resultType);
                int b = convert(v[1], args.get(1).type, resultType);
                return extInst(GLSL_REFLECT, resultType, a, b);
            }
            case "refract": {
                int[] v = evalArgs(args);
                int a = convert(v[0], args.get(0).type, resultType);
                int b = convert(v[1], args.get(1).type, resultType);
                int eta = convert(v[2], args.get(2).type, IrType.FLOAT);
                return extInst(GLSL_REFRACT, resultType, a, b, eta);
            }
            case "determinant": {
                int[] v = evalArgs(args);
                int m = convert(v[0], args.get(0).type, args.get(0).type);
                int res = extInst(GLSL_DETERMINANT, IrType.FLOAT, m);
                return convert(res, IrType.FLOAT, resultType);
            }
            case "inverse": {
                int[] v = evalArgs(args);
                int m = v[0];
                return extInst(GLSL_MATRIX_INVERSE, resultType, m);
            }
            case "transpose": {
                int[] v = evalArgs(args);
                int m = v[0];
                return emitResult(OP_TRANSPOSE, typeId(resultType), m);
            }
            case "matrixCompMult": {
                int[] v = evalArgs(args);
                IrType matType = resultType;
                IrType leftType = args.get(0).type;
                int a = convert(v[0], leftType, matType);
                int b = convert(v[1], args.get(1).type, matType);
                IrType colType = matType.columnType();
                int colTypeId = typeId(colType);
                List<Integer> cols = new ArrayList<>();
                for (int c = 0; c < matType.columns(); c++) {
                    int ac = emitResult(OP_COMPOSITE_EXTRACT, colTypeId, a, c);
                    int bc = emitResult(OP_COMPOSITE_EXTRACT, colTypeId, b, c);
                    cols.add(emitResult(OP_F_MUL, colTypeId, ac, bc));
                }
                return buildMatrixFromColumns(matType, cols);
            }
            case "outerProduct": {
                int[] v = evalArgs(args);
                IrType cType = args.get(0).type;
                IrType rType = args.get(1).type;
                int cols = componentCount(rType);
                int rows = componentCount(cType);
                IrType cVec = IrType.vector(IrType.Base.FLOAT, rows);
                IrType rVec = IrType.vector(IrType.Base.FLOAT, cols);
                int c = convert(v[0], cType, cVec);
                int r = convert(v[1], rType, rVec);
                IrType spvResult = IrType.matrix(cols, rows);
                int res = emitResult(OP_OUTER_PRODUCT, typeId(spvResult), c, r);
                if (resultType.isMatrix() && resultType.columns() == spvResult.columns()
                        && resultType.rows() == spvResult.rows()) {
                    return res;
                }
                return emitResult(OP_TRANSPOSE, typeId(resultType), res);
            }
            case "lessThan", "lessThanEqual", "greaterThan", "greaterThanEqual",
                 "equal", "notEqual": {
                return builtinRelational(call, name, args, resultType);
            }
            case "any": {
                int[] v = evalArgs(args);
                return emitResult(OP_ANY, typeId(IrType.BOOL), v[0]);
            }
            case "all": {
                int[] v = evalArgs(args);
                return emitResult(OP_ALL, typeId(IrType.BOOL), v[0]);
            }
            case "not": {
                int[] v = evalArgs(args);
                int x = convert(v[0], args.get(0).type, resultType);
                return emitResult(OP_LOGICAL_NOT, typeId(resultType), x);
            }
            case "isnan", "isinf": {
                int[] v = evalArgs(args);
                int shape = componentCount(resultType);
                IrType floatType = IrType.vector(IrType.Base.FLOAT, shape);
                int x = convert(v[0], args.get(0).type, floatType);
                return emitResult(name.equals("isnan") ? OP_IS_NAN : OP_IS_INF,
                        typeId(resultType), x);
            }
            case "bitfieldExtract": {
                int[] v = evalArgs(args);
                int value = convert(v[0], args.get(0).type, resultType);
                int offset = convert(v[1], args.get(1).type, IrType.INT);
                int count = convert(v[2], args.get(2).type, IrType.INT);
                int opcode = resultType.base() == IrType.Base.INT
                        ? OP_BIT_FIELD_S_EXTRACT : OP_BIT_FIELD_U_EXTRACT;
                return emitResult(opcode, typeId(resultType), value, offset, count);
            }
            case "bitfieldInsert": {
                int[] v = evalArgs(args);
                int base = convert(v[0], args.get(0).type, resultType);
                int insert = convert(v[1], args.get(1).type, resultType);
                int offset = convert(v[2], args.get(2).type, IrType.INT);
                int count = convert(v[3], args.get(3).type, IrType.INT);
                return emitResult(OP_BIT_FIELD_INSERT, typeId(resultType), base, insert, offset, count);
            }
            case "bitfieldReverse": {
                int[] v = evalArgs(args);
                int x = convert(v[0], args.get(0).type, resultType);
                return emitResult(OP_BIT_REVERSE, typeId(resultType), x);
            }
            case "bitCount": {
                int[] v = evalArgs(args);
                int x = convert(v[0], args.get(0).type, resultType);
                return emitResult(OP_BIT_COUNT, typeId(resultType), x);
            }
            case "findLSB", "findMSB": {
                int[] v = evalArgs(args);
                IrType argType = args.get(0).type;
                int shape = componentCount(argType);
                IrType intResult = IrType.vector(IrType.Base.INT, shape);
                int x = convert(v[0], argType, argType);
                int ext;
                if (name.equals("findLSB")) {
                    ext = GLSL_FIND_I_LSB;
                } else {
                    ext = argType.base() == IrType.Base.INT ? GLSL_FIND_S_MSB : GLSL_FIND_U_MSB;
                }
                int res = extInst(ext, intResult, x);
                return convert(res, intResult, resultType);
            }
            case "packSnorm2x16", "packUnorm2x16", "packHalf2x16" : {
                int[] v = evalArgs(args);
                int x = convert(v[0], args.get(0).type, IrType.FLOAT2);
                int ext = switch (name) {
                    case "packSnorm2x16" -> GLSL_PACK_SNORM2X16;
                    case "packUnorm2x16" -> GLSL_PACK_UNORM2X16;
                    default -> GLSL_PACK_HALF2X16;
                };
                return extInst(ext, resultType, x);
            }
            case "packSnorm4x8", "packUnorm4x8" : {
                int[] v = evalArgs(args);
                int x = convert(v[0], args.get(0).type, IrType.FLOAT4);
                int ext = name.equals("packSnorm4x8") ? GLSL_PACK_SNORM4X8 : GLSL_PACK_UNORM4X8;
                return extInst(ext, resultType, x);
            }
            case "unpackSnorm2x16", "unpackUnorm2x16", "unpackHalf2x16" : {
                int[] v = evalArgs(args);
                int x = convert(v[0], args.get(0).type, IrType.UINT);
                int ext = switch (name) {
                    case "unpackSnorm2x16" -> GLSL_UNPACK_SNORM2X16;
                    case "unpackUnorm2x16" -> GLSL_UNPACK_UNORM2X16;
                    default -> GLSL_UNPACK_HALF2X16;
                };
                return extInst(ext, resultType, x);
            }
            case "unpackSnorm4x8", "unpackUnorm4x8" : {
                int[] v = evalArgs(args);
                int x = convert(v[0], args.get(0).type, IrType.UINT);
                int ext = name.equals("unpackSnorm4x8") ? GLSL_UNPACK_SNORM4X8 : GLSL_UNPACK_UNORM4X8;
                return extInst(ext, resultType, x);
            }
            case "floatBitsToInt", "floatBitsToUint", "intBitsToFloat", "uintBitsToFloat" : {
                int[] v = evalArgs(args);
                int shape = componentCount(resultType);
                IrType sourceBase = switch (name) {
                    case "floatBitsToInt", "floatBitsToUint" -> IrType.vector(IrType.Base.FLOAT, shape);
                    case "intBitsToFloat" -> IrType.vector(IrType.Base.INT, shape);
                    default -> IrType.vector(IrType.Base.UINT, shape);
                };
                int x = convert(v[0], args.get(0).type, sourceBase);
                return emitResult(OP_BITCAST, typeId(resultType), x);
            }
            case "dFdx", "dFdxFine", "dFdxCoarse" : {
                requireFragmentDerivative(call);
                int[] v = evalArgs(args);
                int x = convert(v[0], args.get(0).type, resultType);
                return emitResult(OP_DPDX, typeId(resultType), x);
            }
            case "dFdy", "dFdyFine", "dFdyCoarse" : {
                requireFragmentDerivative(call);
                int[] v = evalArgs(args);
                int x = convert(v[0], args.get(0).type, resultType);
                return emitResult(OP_DPDY, typeId(resultType), x);
            }
            case "fwidth", "fwidthFine", "fwidthCoarse" : {
                requireFragmentDerivative(call);
                int[] v = evalArgs(args);
                int x = convert(v[0], args.get(0).type, resultType);
                return emitResult(OP_FWIDTH, typeId(resultType), x);
            }
            default:
                throw new ShaderCompileException("unsupported builtin '" + name + "'", module.name, call.line);
        }
    }

    private void requireFragmentDerivative(IrExpr.Call call) {
        if (module.stage != ProgramStage.FRAGMENT) {
            throw new ShaderCompileException("derivative functions are only supported in fragment shaders",
                    module.name, call.line);
        }
    }

    private int builtinRelational(IrExpr.Call call, String name, List<IrExpr> args, IrType resultType) {
        int[] v = evalArgs(args);
        IrType aType = args.get(0).type;
        IrType bType = args.get(1).type;
        int shape = resultType.isVector() ? resultType.rows() : 1;
        if (name.equals("equal") || name.equals("notEqual")) {
            if (aType.base() == IrType.Base.BOOL || bType.base() == IrType.Base.BOOL) {
                IrType boolVec = IrType.vector(IrType.Base.BOOL, shape);
                int a = convert(v[0], aType, boolVec);
                int b = convert(v[1], bType, boolVec);
                return emitResult(name.equals("equal") ? OP_LOGICAL_EQUAL : OP_LOGICAL_NOT_EQUAL,
                        typeId(resultType), a, b);
            }
        }
        IrType.Base base = promoteBase(aType.base(), bType.base());
        IrType operandType = IrType.vector(base, shape);
        int a = convert(v[0], aType, operandType);
        int b = convert(v[1], bType, operandType);
        int opcode;
        if (name.equals("equal")) {
            opcode = switch (base) {
                case FLOAT -> OP_F_ORD_EQUAL;
                default -> OP_I_EQUAL;
            };
        } else if (name.equals("notEqual")) {
            opcode = switch (base) {
                case FLOAT -> OP_F_ORD_NOT_EQUAL;
                default -> OP_I_NOT_EQUAL;
            };
        } else if (name.equals("lessThan")) {
            opcode = switch (base) {
                case FLOAT -> OP_F_ORD_LESS_THAN;
                case INT -> OP_S_LESS_THAN;
                default -> OP_U_LESS_THAN;
            };
        } else if (name.equals("lessThanEqual")) {
            opcode = switch (base) {
                case FLOAT -> OP_F_ORD_LESS_THAN_EQUAL;
                case INT -> OP_S_LESS_THAN_EQUAL;
                default -> OP_U_LESS_THAN_EQUAL;
            };
        } else if (name.equals("greaterThan")) {
            opcode = switch (base) {
                case FLOAT -> OP_F_ORD_GREATER_THAN;
                case INT -> OP_S_GREATER_THAN;
                default -> OP_U_GREATER_THAN;
            };
        } else {
            opcode = switch (base) {
                case FLOAT -> OP_F_ORD_GREATER_THAN_EQUAL;
                case INT -> OP_S_GREATER_THAN_EQUAL;
                default -> OP_U_GREATER_THAN_EQUAL;
            };
        }
        return emitResult(opcode, typeId(resultType), a, b);
    }

    // =====================================================================
    // Texture builtins
    // =====================================================================

    private int coerceVector(int value, IrType from, IrType.Base targetBase, int targetRows) {
        IrType target = IrType.vector(targetBase, targetRows);
        if (from.isScalar()) {
            int scalar = convertScalarBase(value, from.base(),
                    targetBase, typeId(IrType.scalar(targetBase)));
            return targetRows == 1 ? scalar : splatVector(target, scalar);
        }
        if (!from.isVector()) {
            throw new ShaderCompileException("expected scalar/vector coordinate, got " + from);
        }
        int rows = from.rows();
        if (rows == targetRows) {
            return convert(value, from, target);
        }
        if (rows < targetRows) {
            throw new ShaderCompileException("coordinate has too few components: " + from + " -> " + target);
        }
        // Truncate high components.
        IrType baseConverted = IrType.vector(targetBase, rows);
        int converted = convert(value, from, baseConverted);
        if (targetRows == 1) {
            return emitResult(OP_COMPOSITE_EXTRACT, typeId(IrType.scalar(targetBase)), converted, 0);
        }
        int[] operands = new int[2 + targetRows];
        operands[0] = converted;
        operands[1] = converted;
        for (int i = 0; i < targetRows; i++) {
            operands[2 + i] = i;
        }
        return emitResult(OP_VECTOR_SHUFFLE, typeId(target), operands);
    }

    private int textureComponentFloat(int value, IrType type, int index) {
        if (type.isScalar()) {
            return convert(value, type, IrType.FLOAT);
        }
        int compType = typeId(IrType.scalar(type.base()));
        int raw = emitResult(OP_COMPOSITE_EXTRACT, compType, value, index);
        return convert(raw, IrType.scalar(type.base()), IrType.FLOAT);
    }

    private int lowerTextureSample(IrExpr.Call call, List<IrExpr> args, IrType resultType, String name) {
        if (!Set.of("texture", "textureLod", "textureProj", "textureProjLod", "textureGrad",
                "textureOffset", "textureProjOffset", "textureLodOffset", "textureProjLodOffset",
                "textureGradOffset", "textureProjGradOffset").contains(name)) {
            throw new ShaderCompileException("unsupported builtin '" + name + "'", module.name, call.line);
        }
        int[] vals = evalArgs(args);
        IrExpr samplerExpr = args.get(0);
        if (samplerExpr.type.isArray() || !samplerExpr.type.isSampler()) {
            throw new ShaderCompileException(name + " first argument must be a sampler", module.name, call.line);
        }
        IrType.SamplerInfo info = samplerExpr.type.sampler();
        int sampledImageValue = vals[0];
        boolean shadow = info.shadow();
        boolean cube = info.keyword() != null && info.keyword().contains("Cube");
        int compatDim = compatibilityDim(info);
        int baseCoordRows = compatDim == 1 ? 1 : compatDim == 2 ? 2 : 3;
        int imgCoordRows = baseCoordRows + (info.arrayed() ? 1 : 0);

        boolean proj = name.contains("Proj");
        boolean gradient = name.contains("Grad");
        boolean offset = name.contains("Offset");
        boolean lodExplicit = name.startsWith("textureLod") || name.contains("ProjLod");

        IrExpr rawCoordExpr = args.get(1);
        IrType rawCoordType = rawCoordExpr.type;
        int rawCoordValue = vals[1];
        int coord;
        int dref = 0;
        boolean hasDref = false;

        if (proj) {
            int totalRows = rawCoordType.isVector() ? rawCoordType.rows() : 1;
            if (shadow) {
                if (totalRows <= imgCoordRows) {
                    throw new ShaderCompileException(name + ": shadow projection coordinate too small",
                            module.name, call.line);
                }
                int divisor = textureComponentFloat(rawCoordValue, rawCoordType, totalRows - 1);
                List<Integer> comps = new ArrayList<>();
                for (int i = 0; i < imgCoordRows; i++) {
                    int comp = textureComponentFloat(rawCoordValue, rawCoordType, i);
                    comps.add(emitResult(OP_F_DIV, typeId(IrType.FLOAT), comp, divisor));
                }
                for (int i = imgCoordRows; i < totalRows - 1; i++) {
                    int comp = textureComponentFloat(rawCoordValue, rawCoordType, i);
                    dref = emitResult(OP_F_DIV, typeId(IrType.FLOAT), comp, divisor);
                }
                if (totalRows - 1 <= imgCoordRows) {
                    dref = floatConst(0.0f);
                }
                hasDref = true;
                IrType targetType = IrType.vector(IrType.Base.FLOAT, imgCoordRows);
                coord = buildVectorFromComponents(targetType, comps);
            } else {
                if (totalRows == imgCoordRows) {
                    coord = coerceVector(rawCoordValue, rawCoordType, IrType.Base.FLOAT, imgCoordRows);
                } else if (totalRows > imgCoordRows) {
                    int divisor = textureComponentFloat(rawCoordValue, rawCoordType, totalRows - 1);
                    List<Integer> comps = new ArrayList<>();
                    for (int i = 0; i < imgCoordRows; i++) {
                        int comp = textureComponentFloat(rawCoordValue, rawCoordType, i);
                        comps.add(emitResult(OP_F_DIV, typeId(IrType.FLOAT), comp, divisor));
                    }
                    IrType targetType = IrType.vector(IrType.Base.FLOAT, imgCoordRows);
                    coord = buildVectorFromComponents(targetType, comps);
                } else {
                    throw new ShaderCompileException(name + ": projected coordinate too small",
                            module.name, call.line);
                }
            }
        } else {
            if (shadow) {
                int totalRows = rawCoordType.isVector() ? rawCoordType.rows() : 1;
                if (totalRows <= imgCoordRows) {
                    throw new ShaderCompileException(name + ": shadow sampler coordinate needs a Dref component",
                            module.name, call.line);
                }
                dref = textureComponentFloat(rawCoordValue, rawCoordType, totalRows - 1);
                hasDref = true;
            }
            coord = coerceVector(rawCoordValue, rawCoordType, IrType.Base.FLOAT, imgCoordRows);
        }
        assert hasDref || !shadow;

        boolean fragmentImplicit = module.stage == ProgramStage.FRAGMENT && !lodExplicit && !gradient;
        boolean explicitLod = lodExplicit || (module.stage == ProgramStage.VERTEX && !gradient);

        int lodValue = floatConst(0.0f);
        if (lodExplicit) {
            int lodIndex = 2;
            lodValue = convert(vals[lodIndex], args.get(lodIndex).type, IrType.FLOAT);
        }
        int dx = 0;
        int dy = 0;
        if (gradient) {
            int gradIndex = 2;
            dx = coerceVector(vals[gradIndex], args.get(gradIndex).type,
                    IrType.Base.FLOAT, baseCoordRows);
            dy = coerceVector(vals[gradIndex + 1], args.get(gradIndex + 1).type,
                    IrType.Base.FLOAT, baseCoordRows);
        }
        int offsetValue = 0;
        boolean offsetIsConstant = false;
        if (offset) {
            int offsetIndex = switch (name) {
                case "textureOffset", "textureProjOffset" -> 2;
                case "textureLodOffset", "textureProjLodOffset" -> 3;
                case "textureGradOffset", "textureProjGradOffset" -> 4;
                default -> throw new ShaderCompileException("invalid texture offset form");
            };
            List<Integer> constComps = new ArrayList<>();
            if ((args.get(offsetIndex).type.isScalar() || args.get(offsetIndex).type.isVector())
                    && collectConstInts(args.get(offsetIndex), constComps)) {
                int[] arr;
                int offsetRows = baseCoordRows;
                if (constComps.size() == 1) {
                    arr = new int[offsetRows];
                    for (int i = 0; i < offsetRows; i++) {
                        arr[i] = constComps.get(0);
                    }
                } else if (constComps.size() >= offsetRows) {
                    arr = new int[offsetRows];
                    for (int i = 0; i < offsetRows; i++) {
                        arr[i] = constComps.get(i);
                    }
                } else {
                    arr = null;
                }
                if (arr != null) {
                    offsetValue = intVectorConstant(arr);
                    offsetIsConstant = true;
                }
            }
            if (!offsetIsConstant) {
                offsetValue = coerceVector(vals[offsetIndex], args.get(offsetIndex).type,
                        IrType.Base.INT, baseCoordRows);
                usedImageGatherExtended = true;
            }
        }

        int resultTypeId = typeId(resultType);
        int opcode;
        if (shadow) {
            opcode = fragmentImplicit ? OP_IMAGE_SAMPLE_DREF_IMPLICIT_LOD : OP_IMAGE_SAMPLE_DREF_EXPLICIT_LOD;
        } else {
            opcode = fragmentImplicit ? OP_IMAGE_SAMPLE_IMPLICIT_LOD : OP_IMAGE_SAMPLE_EXPLICIT_LOD;
        }
        List<Integer> operands = new ArrayList<>();
        operands.add(sampledImageValue);
        operands.add(coord);
        if (shadow) {
            operands.add(dref);
        }
        int mask = 0;
        List<Integer> extra = new ArrayList<>();
        if (!fragmentImplicit) {
            if (gradient) {
                mask |= IMG_OP_GRAD;
                extra.add(dx);
                extra.add(dy);
            } else {
                mask |= IMG_OP_LOD;
                extra.add(explicitLod ? lodValue : floatConst(0.0f));
            }
        }
        if (offset) {
            mask |= offsetIsConstant ? IMG_OP_CONST_OFFSET : 0x10;
            extra.add(offsetValue);
        }
        if (mask != 0) {
            operands.add(mask);
            operands.addAll(extra);
        }
        int[] ops = new int[operands.size()];
        for (int i = 0; i < ops.length; i++) {
            ops[i] = operands.get(i);
        }
        return emitResult(opcode, resultTypeId, ops);
    }

    private int lowerImageBuiltin(IrExpr.Call call, List<IrExpr> args, IrType resultType, String name) {
        int[] vals = evalArgs(args);
        IrType imageType = args.get(0).type;
        if (!imageType.isSampler() || imageType.sampler() == null || !imageType.sampler().isImage()) {
            throw new ShaderCompileException(name + " first argument must be an image", module.name, call.line);
        }
        IrType.SamplerInfo info = imageType.sampler();
        int imageValue = vals[0];
        int compatDim = compatibilityDim(info);
        int baseRows = compatDim == 1 ? 1 : (compatDim == 2 ? 2 : 3);
        int coordRows = baseRows + (info.arrayed() ? 1 : 0);
        if (name.startsWith("imageAtomic")) {
            return lowerImageAtomic(call, args, vals, resultType, name, info, coordRows);
        }
        if (name.equals("imageStore")) {
            if (args.size() < 3) {
                throw new ShaderCompileException("imageStore requires image, coord and value",
                        module.name, call.line);
            }
            int coord = coerceVector(vals[1], args.get(1).type, IrType.Base.INT, coordRows);
            IrType texelType = IrType.vector(info.sampledType(), 4);
            int texel = convert(vals[2], args.get(2).type, texelType);
            emit(OP_IMAGE_WRITE, imageValue, coord, texel);
            return 0;
        }
        if (name.equals("imageSize")) {
            IrType queryType = IrType.vector(IrType.Base.INT, coordRows);
            usedImageQuery = true;
            int queried = emitResult(OP_IMAGE_QUERY_SIZE, typeId(queryType), imageValue);
            return reshapeIntValue(queried, queryType, resultType);
        }
        int coord = coerceVector(vals[1], args.get(1).type, IrType.Base.INT, coordRows);
        // Storage image loads use OpImageRead. (All imageN variables are
        // storage images now; keep the sampled fallback for robustness.)
        return emitResult(OP_IMAGE_READ, typeId(resultType), imageValue, coord);
    }

    private int lowerImageAtomic(IrExpr.Call call, List<IrExpr> args, int[] vals,
                                 IrType resultType, String name,
                                 IrType.SamplerInfo info, int coordRows) {
        if (args.size() < 3) {
            throw new ShaderCompileException(name + " requires image, coord and value",
                    module.name, call.line);
        }
        int coord = coerceVector(vals[1], args.get(1).type, IrType.Base.INT, coordRows);
        int scalarType = typeId(IrType.scalar(info.sampledType()));
        int ptrType = pointerType(SC_IMAGE, scalarType);
        LValue imageLv = tryResolveLValue(args.get(0));
        if (imageLv == null) {
            throw new ShaderCompileException(name + " image operand must be addressable",
                    module.name, call.line);
        }
        int texelPtr = emitResult(OP_IMAGE_TEXEL_POINTER, ptrType, imageLv.ptrId, coord, uintConst(0));
        IrType scalarIr = IrType.scalar(info.sampledType());
        int value = convert(vals[2], args.get(2).type, scalarIr);
        int opcode;
        switch (name) {
            case "imageAtomicMin" -> opcode = info.sampledType() == IrType.Base.UINT
                    ? OP_ATOMIC_U_MIN : OP_ATOMIC_S_MIN;
            case "imageAtomicMax" -> opcode = info.sampledType() == IrType.Base.UINT
                    ? OP_ATOMIC_U_MAX : OP_ATOMIC_S_MAX;
            case "imageAtomicAdd" -> opcode = 234;
            case "imageAtomicExchange" -> opcode = 229;
            default -> {
                return zeroConstant(resultType);
            }
        }
        int result = emitResult(opcode, scalarType, texelPtr, uintConst(1), uintConst(0), value);
        return convert(result, scalarIr, resultType);
    }

    private int builtinTextureGather(IrExpr.Call call, List<IrExpr> args, IrType resultType, String name) {
        int[] vals = evalArgs(args);
        IrExpr samplerExpr = args.get(0);
        if (samplerExpr.type.isArray() || !samplerExpr.type.isSampler()) {
            throw new ShaderCompileException(name + " first argument must be a sampler", module.name, call.line);
        }
        IrType.SamplerInfo info = samplerExpr.type.sampler();
        boolean shadow = info.shadow();
        int compatDim = compatibilityDim(info);
        int baseRows = compatDim == 1 ? 1 : (compatDim == 2 ? 2 : 3);
        boolean cube = info.keyword() != null && info.keyword().contains("Cube");
        if (cube) {
            baseRows = 3;
        }
        int coordRows = baseRows + (info.arrayed() ? 1 : 0);
        IrExpr rawCoordExpr = args.get(1);
        int rawCoordValue = vals[1];
        int rawRows = rawCoordExpr.type.isVector() ? rawCoordExpr.type.rows() : 1;
        int coord;
        int dref = 0;
        if (shadow && rawRows > coordRows) {
            dref = textureComponentFloat(rawCoordValue, rawCoordExpr.type, rawRows - 1);
            List<Integer> comps = new ArrayList<>();
            for (int i = 0; i < coordRows; i++) {
                comps.add(textureComponentFloat(rawCoordValue, rawCoordExpr.type, i));
            }
            coord = buildVectorFromComponents(IrType.vector(IrType.Base.FLOAT, coordRows), comps);
        } else {
            coord = coerceVector(rawCoordValue, rawCoordExpr.type, IrType.Base.FLOAT, coordRows);
            if (shadow) {
                dref = floatConst(0.0f);
            }
        }
        int component = intConst(0);
        int offsetIndex = -1;
        if (name.equals("textureGatherOffset") || name.equals("textureGatherOffsets")) {
            offsetIndex = args.size() - 1;
            if (!shadow && args.size() > 3) {
                component = convert(lowerExpr(args.get(2)), args.get(2).type, IrType.INT);
            }
        } else if (!shadow && args.size() > 2) {
            component = convert(lowerExpr(args.get(2)), args.get(2).type, IrType.INT);
        }
        int opcode = shadow ? OP_IMAGE_DREF_GATHER : OP_IMAGE_GATHER;
        List<Integer> operands = new ArrayList<>();
        operands.add(vals[0]);
        operands.add(coord);
        if (shadow) {
            operands.add(dref);
        } else {
            operands.add(component);
        }
        if (offsetIndex >= 0 && offsetIndex < vals.length) {
            int offsetRows = info.dim() == 2 ? 2 : 3;
            int offsetValue = coerceVector(vals[offsetIndex], args.get(offsetIndex).type,
                    IrType.Base.INT, offsetRows);
            List<Integer> constComps = new ArrayList<>();
            boolean isConst = (args.get(offsetIndex).type.isScalar() || args.get(offsetIndex).type.isVector())
                    && collectConstInts(args.get(offsetIndex), constComps);
            if (isConst) {
                int[] arr = new int[offsetRows];
                for (int i = 0; i < offsetRows; i++) {
                    arr[i] = constComps.isEmpty() ? 0 : constComps.get(Math.min(i, constComps.size() - 1));
                }
                offsetValue = intVectorConstant(arr);
                operands.add(IMG_OP_CONST_OFFSET);
            } else {
                usedImageGatherExtended = true;
                operands.add(0x10);
            }
            operands.add(offsetValue);
        }
        int[] ops = new int[operands.size()];
        for (int i = 0; i < ops.length; i++) {
            ops[i] = operands.get(i);
        }
        return emitResult(opcode, typeId(resultType), ops);
    }

    private int builtinTexelFetch(IrExpr.Call call, List<IrExpr> args, IrType resultType, String name) {
        int[] vals = evalArgs(args);
        IrExpr samplerExpr = args.get(0);
        if (samplerExpr.type.isArray() || !samplerExpr.type.isSampler()) {
            throw new ShaderCompileException("texelFetch first argument must be a sampler", module.name, call.line);
        }
        IrType.SamplerInfo info = samplerExpr.type.sampler();
        boolean cube = info.keyword() != null && info.keyword().contains("Cube");
        int compatDim = compatibilityDim(info);
        int coordRows = compatDim == 1 ? 1 : compatDim == 2 ? 2 : 3;
        int imgCoordRows = coordRows + (info.arrayed() ? 1 : 0);
        int coord = coerceVector(vals[1], args.get(1).type, IrType.Base.INT, imgCoordRows);
        int lod = args.size() > 2 ? convert(vals[2], args.get(2).type, IrType.INT) : intConst(0);
        int imageId = emitResult(OP_IMAGE, imageTypeId(info), vals[0]);
        int fetchType;
        if (info.shadow()) {
            fetchType = typeId(IrType.FLOAT4);
        } else {
            fetchType = typeId(resultType);
        }
        int fetched;
        if (name.equals("texelFetchOffset") && args.size() > 3) {
            int offsetRows = compatDim == 1 ? 1 : compatDim == 2 ? 2 : 3;
            int offsetValue = coerceVector(vals[3], args.get(3).type, IrType.Base.INT, offsetRows);
            List<Integer> constComps = new ArrayList<>();
            boolean isConst = (args.get(3).type.isScalar() || args.get(3).type.isVector())
                    && collectConstInts(args.get(3), constComps);
            int mask = IMG_OP_LOD;
            if (isConst) {
                int[] comps = new int[offsetRows];
                for (int i = 0; i < offsetRows; i++) {
                    comps[i] = constComps.isEmpty() ? 0
                            : constComps.get(Math.min(i, constComps.size() - 1));
                }
                offsetValue = intVectorConstant(comps);
                mask |= IMG_OP_CONST_OFFSET;
            } else {
                usedImageGatherExtended = true;
                mask |= 0x10;
            }
            fetched = emitResult(OP_IMAGE_FETCH, fetchType, imageId, coord, mask, lod, offsetValue);
        } else {
            fetched = emitResult(OP_IMAGE_FETCH, fetchType, imageId, coord, IMG_OP_LOD, lod);
        }
        if (info.shadow()) {
            // Analyzer types shadow fetch as float; take the first component.
            return emitResult(OP_COMPOSITE_EXTRACT, typeId(resultType), fetched, 0);
        }
        return fetched;
    }

    private int builtinTextureSize(IrExpr.Call call, List<IrExpr> args, IrType resultType) {
        int[] vals = evalArgs(args);
        IrExpr samplerExpr = args.get(0);
        if (samplerExpr.type.isArray() || !samplerExpr.type.isSampler()) {
            throw new ShaderCompileException("textureSize first argument must be a sampler",
                    module.name, call.line);
        }
        IrType.SamplerInfo info = samplerExpr.type.sampler();
        boolean cube = info.keyword() != null && info.keyword().contains("Cube");
        int compatDim = compatibilityDim(info);
        int comps;
        if (compatDim == 1) {
            comps = info.arrayed() ? 2 : 1;
        } else if (compatDim == 2) {
            comps = info.arrayed() ? 3 : 2;
        } else if (cube) {
            comps = info.arrayed() ? 3 : 2;
        } else {
            comps = 3;
        }
        int lod = args.size() > 1 ? convert(vals[1], args.get(1).type, IrType.INT) : intConst(0);
        int imageId = emitResult(OP_IMAGE, imageTypeId(info), vals[0]);
        IrType queryType = IrType.vector(IrType.Base.INT, comps);
        usedImageQuery = true;
        int queried = emitResult(OP_IMAGE_QUERY_SIZE_LOD, typeId(queryType), imageId, lod);
        return reshapeIntValue(queried, queryType, resultType);
    }

    private int reshapeIntValue(int value, IrType from, IrType to) {
        if (from.equals(to)) {
            return value;
        }
        int fromRows = from.isVector() ? from.rows() : 1;
        int toRows = to.isVector() ? to.rows() : 1;
        if (fromRows == toRows) {
            return value;
        }
        int scalarType = typeId(IrType.INT);
        if (toRows == 1) {
            return emitResult(OP_COMPOSITE_EXTRACT, scalarType, value, 0);
        }
        if (toRows < fromRows) {
            int[] comps = new int[toRows];
            for (int i = 0; i < toRows; i++) {
                comps[i] = emitResult(OP_COMPOSITE_EXTRACT, scalarType, value, i);
            }
            return emitResult(OP_COMPOSITE_CONSTRUCT, typeId(to), comps);
        }
        if (toRows > fromRows) {
            int[] comps = new int[toRows];
            for (int i = 0; i < fromRows; i++) {
                comps[i] = emitResult(OP_COMPOSITE_EXTRACT, scalarType, value, i);
            }
            for (int i = fromRows; i < toRows; i++) {
                comps[i] = intConst(1);
            }
            return emitResult(OP_COMPOSITE_CONSTRUCT, typeId(to), comps);
        }
        throw new ShaderCompileException("cannot widen texture size result " + from + " to " + to);
    }

    private int builtinTextureQueryLod(IrExpr.Call call, List<IrExpr> args, IrType resultType) {
        if (module.stage != ProgramStage.FRAGMENT) {
            throw new ShaderCompileException("textureQueryLod is only supported in fragment shaders",
                    module.name, call.line);
        }
        int[] vals = evalArgs(args);
        IrExpr samplerExpr = args.get(0);
        if (samplerExpr.type.isArray() || !samplerExpr.type.isSampler()) {
            throw new ShaderCompileException("textureQueryLod first argument must be a sampler",
                    module.name, call.line);
        }
        IrType.SamplerInfo info = samplerExpr.type.sampler();
        boolean cube = info.keyword() != null && info.keyword().contains("Cube");
        int compatDim = compatibilityDim(info);
        int rows = compatDim == 1 ? 1 : compatDim == 2 ? 2 : 3;
        int imgRows = rows + (info.arrayed() ? 1 : 0);
        int coord = coerceVector(vals[1], args.get(1).type, IrType.Base.FLOAT, imgRows);
        usedImageQuery = true;
        return emitResult(OP_IMAGE_QUERY_LOD, typeId(resultType), vals[0], coord);
    }

    private int builtinTextureQueryLevels(IrExpr.Call call, List<IrExpr> args, IrType resultType) {
        int[] vals = evalArgs(args);
        IrExpr samplerExpr = args.get(0);
        if (samplerExpr.type.isArray() || !samplerExpr.type.isSampler()) {
            throw new ShaderCompileException("textureQueryLevels first argument must be a sampler",
                    module.name, call.line);
        }
        IrType.SamplerInfo info = samplerExpr.type.sampler();
        int imageId = emitResult(OP_IMAGE, imageTypeId(info), vals[0]);
        usedImageQuery = true;
        int res = emitResult(OP_IMAGE_QUERY_LEVELS, typeId(IrType.INT), imageId);
        return reshapeIntValue(res, IrType.INT, resultType);
    }

    // Small helper to patch interface ids into the EntryPoint instruction is
    // handled by building the entry point directly in run().
    private void patchEntryInterface(List<int[]> out, List<Integer> interfaceIds) {
        // The OpEntryPoint was appended as the last instruction before this call.
        int index = out.size() - 1;
        while (index >= 0) {
            int opcode = out.get(index)[0] & 0xffff;
            if (opcode == OP_ENTRY_POINT) {
                break;
            }
            index--;
        }
        if (index < 0) {
            return;
        }
        int[] old = out.get(index);
        int[] combined = new int[old.length + interfaceIds.size()];
        System.arraycopy(old, 0, combined, 0, old.length);
        for (int i = 0; i < interfaceIds.size(); i++) {
            combined[old.length + i] = interfaceIds.get(i);
        }
        combined[0] = ((combined.length << 16) | OP_ENTRY_POINT);
        out.set(index, combined);
    }
}
