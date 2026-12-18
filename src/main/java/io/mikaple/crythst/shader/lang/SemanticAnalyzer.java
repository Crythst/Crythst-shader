package io.mikaple.crythst.shader.lang;

import io.mikaple.crythst.shader.ir.IrExpr;
import io.mikaple.crythst.shader.ir.IrFunction;
import io.mikaple.crythst.shader.ir.IrModule;
import io.mikaple.crythst.shader.ir.IrStmt;
import io.mikaple.crythst.shader.ir.IrStruct;
import io.mikaple.crythst.shader.ir.IrType;
import io.mikaple.crythst.shader.ir.IrUniformBlock;
import io.mikaple.crythst.shader.ir.IrVariable;
import io.mikaple.crythst.shader.ir.Std140Layout;
import io.mikaple.crythst.shader.ir.StableShaderLayout;
import io.mikaple.crythst.shader.pack.ProgramStage;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Resolves names, annotates every expression with its IR type and checks the
 * shader against the core GLSL type rules. Also injects legacy compatibility
 * built-ins and assigns uniform/sampler bindings for the Vulkan backend.
 */
public final class SemanticAnalyzer {
    private static final Map<String, String> TEXTURE_ALIASES = Map.ofEntries(
            Map.entry("texture1D", "texture"),
            Map.entry("texture2D", "texture"),
            Map.entry("texture3D", "texture"),
            Map.entry("textureCube", "texture"),
            Map.entry("texture2DArray", "texture"),
            Map.entry("texture1DLod", "textureLod"),
            Map.entry("texture2DLod", "textureLod"),
            Map.entry("texture3DLod", "textureLod"),
            Map.entry("textureCubeLod", "textureLod"),
            Map.entry("texture2DArrayLod", "textureLod"),
            Map.entry("texture2DProj", "textureProj"),
            Map.entry("texture3DProj", "textureProj"),
            Map.entry("texture2DProjLod", "textureProjLod"),
            Map.entry("texture3DProjLod", "textureProjLod"),
            Map.entry("texture2DGrad", "textureGrad"),
            Map.entry("textureCubeGrad", "textureGrad"),
            Map.entry("texture2DGradARB", "textureGrad"),
            Map.entry("texture2DLodARB", "textureLod"),
            Map.entry("texture2DProjLodARB", "textureProjLod"),
            Map.entry("texture2DProjARB", "textureProj"),
            Map.entry("shadow2D", "texture"),
            Map.entry("shadow2DProj", "textureProj"),
            Map.entry("shadow1D", "texture"),
            Map.entry("shadow2DShadow", "texture"),
            Map.entry("texture2DShadow", "texture"),
            Map.entry("texture2DLodEXT", "textureLod")
    );

    private static final Set<String> TEXTURE_RESULT_BUILTINS = Set.of(
            "texture", "textureLod", "textureProj", "textureProjLod", "textureGrad",
            "textureOffset", "textureProjOffset", "textureLodOffset", "textureProjLodOffset",
            "textureGradOffset", "textureProjGradOffset", "texelFetch", "texelFetchOffset",
            "textureGather", "textureGatherOffset", "textureGatherOffsets"
    );

    private static final Set<String> SAME_AS_FIRST = Set.of(
            "sin", "cos", "tan", "asin", "acos", "sinh", "cosh", "tanh", "asinh", "acosh", "atanh",
            "radians", "degrees", "exp", "log", "exp2", "log2", "sqrt", "inversesqrt",
            "abs", "sign", "floor", "trunc", "round", "roundEven", "ceil", "fract",
            "normalize", "fma", "dFdx", "dFdy", "fwidth", "dFdxFine", "dFdyFine", "fwidthFine",
            "bitfieldExtract", "bitfieldInsert", "bitfieldReverse", "bitCount", "findLSB", "findMSB",
            "packSnorm2x16", "packUnorm2x16", "packHalf2x16", "unpackSnorm2x16", "unpackUnorm2x16",
            "unpackHalf2x16", "packUnorm4x8", "packSnorm4x8", "unpackUnorm4x8", "unpackSnorm4x8",
            "uintBitsToFloat", "intBitsToFloat", "floatBitsToInt", "floatBitsToUint",
            "transpose", "inverse", "matrixCompMult"
    );

    private final IrModule module;
    private final Map<String, IrVariable> globals = new LinkedHashMap<>();
    private final Map<String, List<IrFunction>> functions = new LinkedHashMap<>();
    private final Deque<Map<String, IrVariable>> scopes = new ArrayDeque<>();
    private final Map<String, Long> intConstants = new HashMap<>();
    private IrFunction currentFunction;

    private SemanticAnalyzer(IrModule module) {
        this.module = module;
    }

    public static void analyze(IrModule module) {
        SemanticAnalyzer analyzer = new SemanticAnalyzer(module);
        analyzer.run();
    }

    private void run() {
        for (IrStruct struct : module.structs) {
            // already registered in module
        }
        for (IrVariable global : module.globals) {
            globals.put(global.name, global);
        }
        // Materialize explicit uniform blocks as struct-typed uniform globals.
        for (IrUniformBlock block : module.uniformBlocks) {
            IrStruct struct = block.toStruct();
            int size = Std140Layout.layout(block.fields());
            for (int i = 0; i < struct.fields().size(); i++) {
                struct.fields().get(i).offset = block.fields().get(i).offset;
            }
            block.size(size);
            if (module.findStruct(struct.name()) == null) {
                module.addStruct(struct);
            } else {
                struct = module.findStruct(struct.name());
                for (int i = 0; i < struct.fields().size() && i < block.fields().size(); i++) {
                    struct.fields().get(i).offset = block.fields().get(i).offset;
                }
            }
            IrVariable variable = new IrVariable(block.instanceName(), IrType.ofStruct(struct),
                    IrVariable.Kind.UNIFORM);
            variable.uniformBlock = block;
            module.addGlobal(variable);
            globals.put(variable.name, variable);
        }
        for (IrFunction function : module.functions) {
            functions.computeIfAbsent(function.name, ignored -> new ArrayList<>()).add(function);
        }
        // Global initializers.
        for (IrVariable global : new ArrayList<>(module.globals)) {
            if (global.initializer != null) {
                analyzeInitializer(global.initializer, global.type);
                if (global.type.isArray() && global.initializer.type != null
                        && global.initializer.type.isArray()
                        && global.type.arrayLength() == 0) {
                    global.type = global.initializer.type;
                }
                Long constant = tryEvalInt(global.initializer);
                if (constant != null && global.has(IrVariable.Qualifier.CONST)) {
                    intConstants.put(global.name, constant);
                }
            }
        }
        // Analyze function bodies.
        for (IrFunction function : module.functions) {
            analyzeFunction(function);
        }
        assignLocations();
        assignBindings();
    }

    private static int locationSlots(IrType type) {
        if (type == null) {
            return 1;
        }
        if (type.isArray()) {
            return Math.max(1, type.arrayLength()) * locationSlots(type.withoutArray());
        }
        if (type.isMatrix()) {
            return Math.max(1, type.columns());
        }
        if (type.isStruct() && type.struct() != null) {
            int slots = 0;
            for (IrStruct.Field field : type.struct().fields()) {
                slots += locationSlots(field.type);
            }
            return Math.max(1, slots);
        }
        return 1;
    }

    private static void reserveLocations(java.util.Set<Integer> used, int start, int slots) {
        for (int i = 0; i < slots; i++) {
            used.add(start + i);
        }
    }

    private static int findFreeLocation(java.util.Set<Integer> used, int start) {
        int candidate = start;
        while (used.contains(candidate)) {
            candidate++;
        }
        return candidate;
    }

    private void assignLocations() {
        java.util.Set<Integer> usedInputs = new java.util.HashSet<>();
        java.util.Set<Integer> usedOutputs = new java.util.HashSet<>();
        for (IrVariable variable : module.globals) {
            if (variable.builtin != null || variable.location < 0) {
                continue;
            }
            int slots = locationSlots(variable.type);
            if (variable.kind == IrVariable.Kind.INPUT) {
                reserveLocations(usedInputs, variable.location, slots);
            } else if (variable.kind == IrVariable.Kind.OUTPUT) {
                reserveLocations(usedOutputs, variable.location, slots);
            }
        }
        int nextInput = 0;
        int nextOutput = 0;
        for (IrVariable variable : module.globals) {
            if (variable.builtin != null || variable.location >= 0) {
                continue;
            }
            int slots = locationSlots(variable.type);
            if (variable.kind == IrVariable.Kind.INPUT) {
                int loc = findFreeLocation(usedInputs, nextInput);
                while (hasConflict(usedInputs, loc, slots)) {
                    loc = findFreeLocation(usedInputs, loc + 1);
                }
                variable.location = loc;
                reserveLocations(usedInputs, loc, slots);
                nextInput = loc;
            } else if (variable.kind == IrVariable.Kind.OUTPUT) {
                int loc = findFreeLocation(usedOutputs, nextOutput);
                while (hasConflict(usedOutputs, loc, slots)) {
                    loc = findFreeLocation(usedOutputs, loc + 1);
                }
                variable.location = loc;
                reserveLocations(usedOutputs, loc, slots);
                nextOutput = loc;
            }
        }
    }

    private static boolean hasConflict(java.util.Set<Integer> used, int start, int slots) {
        for (int i = 0; i < slots; i++) {
            if (used.contains(start + i)) {
                return true;
            }
        }
        return false;
    }

    private void assignBindings() {
        List<IrVariable> looseUniforms = new ArrayList<>();
        for (IrVariable variable : module.globals) {
            if (variable.kind == IrVariable.Kind.UNIFORM && variable.uniformBlock == null) {
                looseUniforms.add(variable);
            }
        }
        if (!looseUniforms.isEmpty()) {
            // Use stage-independent offsets so vertex and fragment stages of
            // one program can share a single packed uniform buffer in Vulkan.
            module.packedUniformSize = StableShaderLayout.layout(looseUniforms);
            module.packedUniformBinding = StableShaderLayout.PACKED_UNIFORM_BINDING;
        }
        for (IrUniformBlock block : module.uniformBlocks) {
            block.spirvBinding(StableShaderLayout.blockBinding(block.instanceName()));
        }
        for (IrVariable variable : module.globals) {
            if (variable.kind == IrVariable.Kind.SAMPLER) {
                variable.spirvBinding = StableShaderLayout.samplerBinding(variable.name);
            }
        }
    }

    private void analyzeFunction(IrFunction function) {
        currentFunction = function;
        scopes.clear();
        pushScope();
        for (IrVariable parameter : function.parameters) {
            registerLocal(parameter);
        }
        for (IrStmt statement : function.body) {
            analyzeStmt(statement);
        }
        popScope();
        currentFunction = null;
    }

    private void pushScope() {
        scopes.push(new HashMap<>());
    }

    private void popScope() {
        scopes.pop();
    }

    private void registerLocal(IrVariable variable) {
        if (!variable.name.isEmpty()) {
            scopes.peek().put(variable.name, variable);
        }
    }

    private IrVariable lookup(String name) {
        for (Map<String, IrVariable> scope : scopes) {
            IrVariable variable = scope.get(name);
            if (variable != null) {
                return variable;
            }
        }
        IrVariable global = globals.get(name);
        if (global != null) {
            return global;
        }
        return null;
    }

    private ShaderCompileException error(IrExpr expr, String message) {
        return new ShaderCompileException(message, module.name, expr.line);
    }

    private ShaderCompileException error(IrStmt stmt, String message) {
        return new ShaderCompileException(message, module.name, stmt.line);
    }

    // ---- Statements ------------------------------------------------------

    private void analyzeStmt(IrStmt statement) {
        switch (statement) {
            case IrStmt.Block block -> {
                if (block.scoped) {
                    pushScope();
                }
                for (IrStmt child : block.statements) {
                    analyzeStmt(child);
                }
                if (block.scoped) {
                    popScope();
                }
            }
            case IrStmt.Decl decl -> {
                IrVariable variable = decl.variable;
                if (variable.initializer != null) {
                    analyzeInitializer(variable.initializer, variable.type);
                    if (variable.type.isArray() && variable.type.arrayLength() == 0
                            && variable.initializer.type != null
                            && variable.initializer.type.isArray()
                            && variable.initializer.type.arrayLength() > 0) {
                        variable.type = variable.initializer.type;
                    }
                }
                Long constant = tryEvalInt(variable.initializer);
                if (constant != null && variable.has(IrVariable.Qualifier.CONST)) {
                    intConstants.put(variable.name, constant);
                }
                registerLocal(variable);
            }
            case IrStmt.ExprStmt exprStmt -> analyzeExpr(exprStmt.expression);
            case IrStmt.If ifStmt -> {
                IrType condition = analyzeExpr(ifStmt.condition);
                requireBooleanCondition(ifStmt.condition, condition);
                pushScope();
                analyzeStmt(ifStmt.whenTrue);
                popScope();
                if (ifStmt.whenFalse != null) {
                    pushScope();
                    analyzeStmt(ifStmt.whenFalse);
                    popScope();
                }
            }
            case IrStmt.For forStmt -> {
                pushScope();
                if (forStmt.init != null) {
                    analyzeStmt(forStmt.init);
                }
                if (forStmt.condition != null) {
                    requireBooleanCondition(forStmt.condition, analyzeExpr(forStmt.condition));
                }
                if (forStmt.update != null) {
                    analyzeExpr(forStmt.update);
                }
                analyzeStmt(forStmt.body);
                popScope();
            }
            case IrStmt.While whileStmt -> {
                requireBooleanCondition(whileStmt.condition, analyzeExpr(whileStmt.condition));
                pushScope();
                analyzeStmt(whileStmt.body);
                popScope();
            }
            case IrStmt.DoWhile doWhile -> {
                pushScope();
                analyzeStmt(doWhile.body);
                popScope();
                requireBooleanCondition(doWhile.condition, analyzeExpr(doWhile.condition));
            }
            case IrStmt.Switch switchStmt -> {
                IrType type = analyzeExpr(switchStmt.expression);
                if (!(type.isScalar() && (type.base() == IrType.Base.INT || type.base() == IrType.Base.UINT))) {
                    throw error(switchStmt, "switch expression must be an integer scalar");
                }
                pushScope();
                for (IrStmt.Case c : switchStmt.cases) {
                    for (IrExpr label : c.labels) {
                        analyzeExpr(label);
                    }
                    for (IrStmt child : c.statements) {
                        analyzeStmt(child);
                    }
                }
                popScope();
            }
            case IrStmt.Return returnStmt -> {
                IrType expected = currentFunction == null ? IrType.VOID : currentFunction.returnType;
                if (returnStmt.expression == null) {
                    if (!expected.isVoid()) {
                        throw error(returnStmt, "missing return value");
                    }
                } else {
                    IrType actual = analyzeExpr(returnStmt.expression);
                    if (expected.isVoid()) {
                        throw error(returnStmt, "void function must not return a value");
                    }
                    requireCompatible(returnStmt.line, expected, actual, "return value");
                }
            }
            case IrStmt.Break ignored -> {
            }
            case IrStmt.Continue ignored -> {
            }
            case IrStmt.Discard discard -> {
                if (module.stage != ProgramStage.FRAGMENT) {
                    throw error(discard, "discard is only valid in fragment shaders");
                }
            }
            case IrStmt.Empty ignored -> {
            }
            default -> throw error(statement, "unsupported statement "
                    + statement.getClass().getSimpleName());
        }
    }

    private void requireBooleanCondition(IrExpr expr, IrType type) {
        if (!(type.isBoolean() || (type.isVector() && type.base() == IrType.Base.BOOL))) {
            throw error(expr, "condition must be boolean, got " + type);
        }
    }

    private void analyzeInitializer(IrExpr expr, IrType target) {
        if (expr instanceof IrExpr.Aggregate aggregate) {
            if (target.isArray() && target.arrayLength() == 0 && !aggregate.elements.isEmpty()) {
                target = target.withoutArray().withArray(aggregate.elements.size());
            }
            aggregate.type = target;
            IrType elementTarget = target.isArray() ? target.withoutArray() : target;
            if (target.isStruct()) {
                for (int i = 0; i < aggregate.elements.size(); i++) {
                    IrType fieldType = i < target.struct().fields().size()
                            ? target.struct().fields().get(i).type : elementTarget;
                    analyzeInitializer(aggregate.elements.get(i), fieldType);
                }
            } else if (target.isArray() || target.componentCount() > 1) {
                int index = 0;
                for (IrExpr element : aggregate.elements) {
                    if (element instanceof IrExpr.Aggregate nested) {
                        analyzeInitializer(nested, target.isArray() ? elementTarget : target);
                    } else {
                        analyzeExpr(element);
                        if (target.isArray()) {
                            requireCompatible(element.line, elementTarget, element.type, "array initializer");
                        } else if (!compatibleScalar(target.componentType(), element.type)) {
                            // A nested vector constructor inside a matrix initializer is fine.
                            if (!target.isMatrix()) {
                                requireCompatible(element.line, target, element.type, "initializer");
                            }
                        }
                    }
                    index++;
                }
            } else {
                for (IrExpr element : aggregate.elements) {
                    analyzeExpr(element);
                }
            }
            return;
        }
        analyzeExpr(expr);
        if (expr.type != null && !target.isVoid()) {
            requireCompatible(expr.line, target, expr.type, "initializer");
        }
    }

    // ---- Expressions -----------------------------------------------------

    private IrType analyzeExpr(IrExpr expr) {
        IrType result = switch (expr) {
            case IrExpr.Literal literal -> literal.type;
            case IrExpr.VarRef ref -> analyzeVarRef(ref);
            case IrExpr.Unary unary -> analyzeUnary(unary);
            case IrExpr.Binary binary -> analyzeBinary(binary);
            case IrExpr.Ternary ternary -> analyzeTernary(ternary);
            case IrExpr.Assign assign -> analyzeAssign(assign);
            case IrExpr.Call call -> analyzeCall(call);
            case IrExpr.Index index -> analyzeIndex(index);
            case IrExpr.Member member -> analyzeMember(member);
            case IrExpr.Sequence sequence -> {
                IrType last = IrType.VOID;
                for (IrExpr child : sequence.expressions) {
                    last = analyzeExpr(child);
                }
                yield last;
            }
            case IrExpr.Aggregate aggregate -> {
                IrType first = aggregate.elements.isEmpty() ? IrType.FLOAT
                        : analyzeExpr(aggregate.elements.getFirst());
                for (int i = 1; i < aggregate.elements.size(); i++) {
                    analyzeExpr(aggregate.elements.get(i));
                }
                yield IrType.array(first, aggregate.elements.size());
            }
            default -> throw error(expr, "unsupported expression " + expr.getClass().getSimpleName());
        };
        expr.type = result;
        return result;
    }

    private IrType analyzeVarRef(IrExpr.VarRef ref) {
        IrVariable variable = lookup(ref.name);
        if (variable == null) {
            variable = resolveBuiltinGlobal(ref);
        }
        if (variable == null) {
            throw error(ref, "undeclared identifier '" + ref.name + "'");
        }
        return variable.type;
    }

    private IrVariable resolveBuiltinGlobal(IrExpr.VarRef ref) {
        String name = ref.name;
        if (name.equals("gl_FragData")) {
            // Only valid indexed; analyzer handles Index directly, so bare use is an error.
            return null;
        }
        if (name.startsWith("gl_FragData") && name.length() > "gl_FragData".length()) {
            // synthetic output created by analyzeIndex
            return globals.get(name);
        }
        IrVariable existing = globals.get(name);
        if (existing != null) {
            return existing;
        }
        // Iris / OptiFine implicit vertex attributes. Packs may use them
        // without an explicit declaration (gl_* compat or DH programs).
        if (module.stage == ProgramStage.VERTEX) {
            IrVariable implicitAttribute = implicitAttribute(name);
            if (implicitAttribute != null) {
                module.addGlobal(implicitAttribute);
                globals.put(name, implicitAttribute);
                return implicitAttribute;
            }
        }
        // Implicit OptiFine/Iris shadow and noise samplers (packs sometimes
        // reference them without a local declaration).
        IrVariable implicitSampler = implicitSampler(name);
        if (implicitSampler != null) {
            module.addGlobal(implicitSampler);
            globals.put(name, implicitSampler);
            return implicitSampler;
        }
        // Common implicit uniform names from the OptiFine / Iris contract.
        IrVariable implicitUniform = implicitUniform(name);
        if (implicitUniform != null) {
            module.addGlobal(implicitUniform);
            globals.put(name, implicitUniform);
            return implicitUniform;
        }
        IrType type = null;
        IrVariable.Kind kind = null;
        String builtin = null;
        int location = -1;
        switch (name) {
            case "gl_FragColor" -> {
                if (module.stage == ProgramStage.FRAGMENT) {
                    type = IrType.FLOAT4;
                    kind = IrVariable.Kind.OUTPUT;
                    location = 0;
                }
            }
            case "gl_Position" -> {
                if (module.stage == ProgramStage.VERTEX) {
                    type = IrType.FLOAT4;
                    kind = IrVariable.Kind.OUTPUT;
                    builtin = "Position";
                }
            }
            case "gl_PointSize" -> {
                if (module.stage == ProgramStage.VERTEX) {
                    type = IrType.FLOAT;
                    kind = IrVariable.Kind.OUTPUT;
                    builtin = "PointSize";
                }
            }
            case "gl_FragCoord" -> {
                if (module.stage == ProgramStage.FRAGMENT) {
                    type = IrType.FLOAT4;
                    kind = IrVariable.Kind.INPUT;
                    builtin = "FragCoord";
                }
            }
            case "gl_FrontFacing" -> {
                if (module.stage == ProgramStage.FRAGMENT) {
                    type = IrType.BOOL;
                    kind = IrVariable.Kind.INPUT;
                    builtin = "FrontFacing";
                }
            }
            case "gl_PointCoord" -> {
                if (module.stage == ProgramStage.FRAGMENT) {
                    type = IrType.FLOAT2;
                    kind = IrVariable.Kind.INPUT;
                    builtin = "PointCoord";
                }
            }
            case "gl_FragDepth" -> {
                if (module.stage == ProgramStage.FRAGMENT) {
                    type = IrType.FLOAT;
                    kind = IrVariable.Kind.OUTPUT;
                    builtin = "FragDepth";
                }
            }
            // Legacy fixed-function vertex inputs.
            case "gl_Vertex" -> {
                return legacy("gl_Vertex", IrType.FLOAT4, IrVariable.Kind.INPUT, null, -1);
            }
            case "gl_Normal" -> {
                return legacy("gl_Normal", IrType.FLOAT3, IrVariable.Kind.INPUT, null, -1);
            }
            case "gl_Color" -> {
                return legacy("gl_Color", IrType.FLOAT4, IrVariable.Kind.INPUT, null, -1);
            }
            case "gl_SecondaryColor" -> {
                return legacy("gl_SecondaryColor", IrType.FLOAT4, IrVariable.Kind.INPUT, null, -1);
            }
            case "gl_MultiTexCoord0" -> {
                return legacy("gl_MultiTexCoord0", IrType.FLOAT4, IrVariable.Kind.INPUT, null, -1);
            }
            case "gl_MultiTexCoord1" -> {
                return legacy("gl_MultiTexCoord1", IrType.FLOAT4, IrVariable.Kind.INPUT, null, -1);
            }
            case "gl_MultiTexCoord2" -> {
                return legacy("gl_MultiTexCoord2", IrType.FLOAT4, IrVariable.Kind.INPUT, null, -1);
            }
            case "gl_MultiTexCoord3" -> {
                return legacy("gl_MultiTexCoord3", IrType.FLOAT4, IrVariable.Kind.INPUT, null, -1);
            }
            case "gl_VertexID" -> {
                if (module.stage == ProgramStage.VERTEX) {
                    return legacy("gl_VertexID", IrType.INT, IrVariable.Kind.INPUT, "VertexIndex", -1);
                }
            }
            case "gl_InstanceID" -> {
                if (module.stage == ProgramStage.VERTEX) {
                    return legacy("gl_InstanceID", IrType.INT, IrVariable.Kind.INPUT, "InstanceIndex", -1);
                }
            }
            case "gl_ModelViewProjectionMatrix" -> {
                return legacy("gl_ModelViewProjectionMatrix", IrType.MAT4, IrVariable.Kind.UNIFORM, null, -1);
            }
            case "gl_ModelViewMatrix" -> {
                return legacy("gl_ModelViewMatrix", IrType.MAT4, IrVariable.Kind.UNIFORM, null, -1);
            }
            case "gl_ProjectionMatrix" -> {
                return legacy("gl_ProjectionMatrix", IrType.MAT4, IrVariable.Kind.UNIFORM, null, -1);
            }
            case "gl_NormalMatrix" -> {
                return legacy("gl_NormalMatrix", IrType.MAT3, IrVariable.Kind.UNIFORM, null, -1);
            }
            case "gl_TextureMatrix" -> {
                return legacy("gl_TextureMatrix", IrType.array(IrType.MAT4, 8), IrVariable.Kind.UNIFORM, null, -1);
            }
            case "gl_FogColor", "gl_Fog" -> {
                return legacy(name, name.equals("gl_Fog") ? IrType.FLOAT : IrType.FLOAT4, IrVariable.Kind.UNIFORM, null, -1);
            }
            default -> {
                return null;
            }
        }
        if (type == null) {
            return null;
        }
        IrVariable variable = new IrVariable(name, type, kind);
        variable.builtin = builtin;
        variable.location = location;
        module.addGlobal(variable);
        globals.put(name, variable);
        return variable;
    }

    private IrVariable implicitAttribute(String name) {
        IrType type;
        switch (name) {
            case "vaPosition", "vaNormal" -> type = IrType.FLOAT3;
            case "vaColor", "mc_midTexCoord", "at_tangent", "at_midBlock" -> type = IrType.FLOAT4;
            case "vaUV0", "__crythst_uv2f" -> type = IrType.FLOAT2;
            case "vaUV1", "vaUV2" -> type = IrType.INT2;
            case "dhMaterialId" -> type = IrType.INT;
            default -> { return null; }
        }
        return new IrVariable(name, type, IrVariable.Kind.INPUT);
    }

    private IrVariable implicitSampler(String name) {
        IrType type = switch (name) {
            case "shadowtex0", "shadowtex0HW", "shadowtex1", "shadowtex1HW" -> IrType.SAMPLER2D;
            case "shadowcolor0", "shadowcolor1", "noisetex", "dhDepthTex0", "dhDepthTex1",
                    "dhDepthTex2", "dhDepthTex", "dhWaterDepthTex", "gtexture", "normals",
                    "specular", "lightmap", "skybox" -> IrType.SAMPLER2D;
            default -> null;
        };
        if (type == null) {
            return null;
        }
        return new IrVariable(name, type, IrVariable.Kind.SAMPLER);
    }

    private IrVariable implicitUniform(String name) {
        IrType type = switch (name) {
            case "viewWidth", "viewHeight", "aspectRatio", "near", "far", "frameTime",
                    "frameTimeCounter", "sunAngle", "shadowAngle", "rainStrength", "wetness",
                    "eyeAltitude", "renderScale", "thunderStrength", "nightVision", "blindness",
                    "screenBrightness", "fogDensity", "fogStart", "fogEnd", "centerDepthSmooth",
                    "darknessFactor", "darknessLightFactor", "dhNearPlane", "dhFarPlane",
                    "alphaTestRef", "spreadAngle", "voxelOrigin", "rainyMieBeta" -> IrType.FLOAT;
            case "frameCounter", "worldTime", "worldDay", "moonPhase", "isEyeInWater",
                    "hideGUI", "heldItemId", "heldBlockLightValue", "heldItemId2",
                    "heldBlockLightValue2", "entityId", "blockEntityId", "fogMode",
                    "renderStage" -> IrType.INT;
            case "eyeBrightnessSmooth", "eyeBrightness" -> IrType.INT2;
            case "screenSize", "pixelSize", "viewSize", "atlasSize", "taaJitter", "taaOffset",
                    "texelSize", "jitterRaw", "ssbResolution", "lodProjectionInverse0",
                    "lodPreviousProjection0" -> IrType.FLOAT2;
            case "cameraPosition", "previousCameraPosition", "sunPosition", "moonPosition",
                    "upPosition", "shadowLightPosition", "fogColor", "skyColor", "sunColor",
                    "moonColor", "sunDirection", "shadowDirection", "cameraMovement",
                    "voxelOffset", "voxelMovement", "shadowModelViewProj0", "shadowModelViewProj1",
                    "shadowModelViewProj2", "shadowModelViewProj3", "lodProjectionInverse1",
                    "chunkOffset", "cameraPositionFract", "cameraPositionToPrevious",
                    "light_dir", "shadowLightDirection" -> IrType.FLOAT3;
            case "spriteBounds", "lodProjection0" -> IrType.FLOAT4;
            case "dhProjection", "dhProjectionInverse", "dhPreviousProjection",
                    "dhShadowProjection", "dhShadowModelView",
                    "dhShadowProjectionInverse" -> IrType.MAT4;
            case "dhRenderDistance" -> IrType.INT;
            default -> null;
        };
        if (type == null) {
            return null;
        }
        return new IrVariable(name, type, IrVariable.Kind.UNIFORM);
    }

    private IrVariable legacy(String name, IrType type, IrVariable.Kind kind,
                              String builtin, int location) {
        IrVariable variable = new IrVariable(name, type, kind);
        variable.builtin = builtin;
        variable.location = location;
        module.addGlobal(variable);
        globals.put(name, variable);
        return variable;
    }

    private IrType analyzeUnary(IrExpr.Unary unary) {
        IrType operand = analyzeExpr(unary.operand);
        return switch (unary.op) {
            case NEG, POS -> {
                if (!operand.isNumeric()) {
                    throw error(unary, "unary arithmetic requires numeric operand");
                }
                yield operand;
            }
            case LOG_NOT -> {
                if (!operand.isBoolean()) {
                    throw error(unary, "! requires a boolean operand");
                }
                yield operand;
            }
            case BIT_NOT -> {
                if (!((operand.isScalar() || operand.isVector())
                        && (operand.base() == IrType.Base.INT || operand.base() == IrType.Base.UINT))) {
                    throw error(unary, "~ requires an integer operand");
                }
                yield operand;
            }
            case PRE_INC, PRE_DEC, POST_INC, POST_DEC -> {
                if (!operand.isNumeric()) {
                    throw error(unary, "++/-- requires a numeric operand");
                }
                requireLvalue(unary.operand);
                yield operand;
            }
        };
    }

    private IrType analyzeBinary(IrExpr.Binary binary) {
        IrType left = analyzeExpr(binary.left);
        IrType right = analyzeExpr(binary.right);
        return switch (binary.op) {
            case ADD, SUB -> arithmeticType(binary, left, right, false);
            case MUL -> multiplyType(binary, left, right);
            case DIV -> arithmeticType(binary, left, right, false);
            case MOD -> {
                if (!(isIntVectorOrScalar(left) && isIntVectorOrScalar(right))) {
                    throw error(binary, "% requires integer operands");
                }
                yield binaryShape(binary, left, right, left.base());
            }
            case SHL, SHR -> {
                if (!(isIntVectorOrScalar(left) && isIntVectorOrScalar(right))) {
                    throw error(binary, "shift requires integer operands");
                }
                yield left;
            }
            case BIT_AND, BIT_OR, BIT_XOR -> {
                if (!(isIntVectorOrScalar(left) && isIntVectorOrScalar(right))) {
                    throw error(binary, "bitwise operators require integer operands");
                }
                yield binaryShape(binary, left, right, left.base());
            }
            case LT, LE, GT, GE -> {
                if (!left.isNumeric() || !right.isNumeric()
                        || componentSize(left) != 1 || componentSize(right) != 1
                        || left.isMatrix() || right.isMatrix()) {
                    throw error(binary, "relational comparison requires numeric scalars");
                }
                yield IrType.BOOL;
            }
            case EQ, NE -> {
                if (left.isArray() || right.isArray()) {
                    throw error(binary, "array equality is not supported");
                }
                // GLSL equality on vectors/matrices yields a scalar bool.
                yield IrType.BOOL;
            }
            case LOG_AND, LOG_OR, LOG_XOR -> {
                if (!left.isBoolean() || !right.isBoolean()) {
                    throw error(binary, "logical operator requires boolean operands");
                }
                int size = Math.max(componentSize(left), componentSize(right));
                yield boolShape(size);
            }
        };
    }

    private boolean isIntVectorOrScalar(IrType type) {
        return (type.isScalar() || type.isVector())
                && (type.base() == IrType.Base.INT || type.base() == IrType.Base.UINT);
    }

    private static int componentSize(IrType type) {
        if (type.isMatrix()) {
            return type.columns();
        }
        return type.isVector() ? type.rows() : 1;
    }

    private IrType boolShape(int size) {
        return switch (size) {
            case 1 -> IrType.BOOL;
            case 2 -> IrType.BOOL2;
            case 3 -> IrType.BOOL3;
            default -> IrType.BOOL4;
        };
    }

    private IrType arithmeticType(IrExpr expr, IrType left, IrType right, boolean matrixOnly) {
        if (!left.isNumeric() || !right.isNumeric()) {
            throw error(expr, "arithmetic requires numeric operands, got " + left + " and " + right);
        }
        if (left.isMatrix() && right.isMatrix()) {
            if (left.columns() != right.columns() || left.rows() != right.rows()) {
                throw error(expr, "matrix size mismatch: " + left + " and " + right);
            }
            return left;
        }
        if (left.isMatrix() && right.isScalar()) {
            return left;
        }
        if (left.isScalar() && right.isMatrix()) {
            return right;
        }
        if (left.isVector() && right.isVector() && left.rows() != right.rows()) {
            throw error(expr, "vector size mismatch: " + left + " and " + right);
        }
        if (left.isMatrix() || right.isMatrix()) {
            throw error(expr, "invalid matrix operand combination: " + left + " and " + right);
        }
        IrType.Base base = promote(left.base(), right.base());
        int size = Math.max(left.isVector() ? left.rows() : 1, right.isVector() ? right.rows() : 1);
        return IrType.vector(base, size);
    }

    private IrType multiplyType(IrExpr expr, IrType left, IrType right) {
        if (!left.isNumeric() || !right.isNumeric()) {
            throw error(expr, "multiplication requires numeric operands");
        }
        if (left.isMatrix() && right.isMatrix()) {
            if (left.columns() != right.rows()) {
                throw error(expr, "matrix multiplication size mismatch: " + left + " * " + right);
            }
            return IrType.matrix(right.columns(), left.rows());
        }
        if (left.isMatrix() && right.isVector()) {
            if (left.columns() != right.rows()) {
                throw error(expr, "matrix*vector size mismatch: " + left + " * " + right);
            }
            return IrType.vector(right.base(), left.rows());
        }
        if (left.isVector() && right.isMatrix()) {
            if (left.rows() != right.rows()) {
                throw error(expr, "vector*matrix size mismatch: " + left + " * " + right);
            }
            return IrType.vector(left.base(), right.columns());
        }
        if (left.isMatrix() && right.isScalar()) {
            return left;
        }
        if (left.isScalar() && right.isMatrix()) {
            return right;
        }
        if (left.isVector() && right.isVector() && left.rows() != right.rows()) {
            throw error(expr, "vector size mismatch: " + left + " * " + right);
        }
        IrType.Base base = promote(left.base(), right.base());
        int size = Math.max(left.isVector() ? left.rows() : 1, right.isVector() ? right.rows() : 1);
        return IrType.vector(base, size);
    }

    private IrType binaryShape(IrExpr expr, IrType left, IrType right, IrType.Base base) {
        int leftSize = componentSize(left);
        int rightSize = componentSize(right);
        if (left.isMatrix() || right.isMatrix()) {
            throw error(expr, "matrix operands are not valid for this operator");
        }
        if (leftSize != 1 && rightSize != 1 && leftSize != rightSize) {
            throw error(expr, "operand size mismatch: " + left + " and " + right);
        }
        return IrType.vector(promote(left.base(), base), Math.max(leftSize, rightSize));
    }

    private static IrType.Base promote(IrType.Base a, IrType.Base b) {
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

    private IrType analyzeTernary(IrExpr.Ternary ternary) {
        IrType condition = analyzeExpr(ternary.condition);
        requireBooleanCondition(ternary.condition, condition);
        IrType a = analyzeExpr(ternary.whenTrue);
        IrType b = analyzeExpr(ternary.whenFalse);
        if (a.equals(b)) {
            return a;
        }
        if (a.isNumeric() && b.isNumeric()) {
            int sizeA = componentSize(a);
            int sizeB = componentSize(b);
            if ((sizeA == 1 || sizeB == 1 || sizeA == sizeB) && !a.isMatrix() && !b.isMatrix()) {
                return IrType.vector(promote(a.base(), b.base()), Math.max(sizeA, sizeB));
            }
        }
        throw error(ternary, "ternary branch type mismatch: " + a + " vs " + b);
    }

    private IrType analyzeAssign(IrExpr.Assign assign) {
        IrType target = analyzeExpr(assign.target);
        requireLvalue(assign.target);
        if (!isAssignable(assign.target)) {
            throw error(assign, "cannot assign to read-only expression");
        }
        IrType value = analyzeExpr(assign.value);
        if (assign.compound != null) {
            IrExpr.BinaryOp op = assign.compound;
            if (op == IrExpr.BinaryOp.MOD || op == IrExpr.BinaryOp.SHL || op == IrExpr.BinaryOp.SHR
                    || op == IrExpr.BinaryOp.BIT_AND || op == IrExpr.BinaryOp.BIT_OR
                    || op == IrExpr.BinaryOp.BIT_XOR) {
                if (!(isIntVectorOrScalar(target) && isIntVectorOrScalar(value))) {
                    throw error(assign, "compound integer operator requires integer operands");
                }
            } else {
                if (!target.isNumeric() || !value.isNumeric()) {
                    throw error(assign, "compound arithmetic requires numeric operands");
                }
                if ((op == IrExpr.BinaryOp.MUL) && target.isMatrix() && value.isVector()) {
                    throw error(assign, "matrix *= vector is not valid");
                }
            }
        } else {
            requireCompatible(assign.line, target, value, "assignment");
        }
        return target;
    }

    private boolean isAssignable(IrExpr expr) {
        if (expr instanceof IrExpr.VarRef ref) {
            if (ref.name.equals("gl_FragData")) {
                return true;
            }
            IrVariable variable = lookup(ref.name);
            if (variable == null) {
                variable = globals.get(ref.name);
            }
            if (variable == null) {
                return false;
            }
            if (variable.kind == IrVariable.Kind.UNIFORM && variable.uniformBlock != null
                    && variable.uniformBlock.storageBuffer()) {
                return true;
            }
            if (variable.kind == IrVariable.Kind.UNIFORM || variable.kind == IrVariable.Kind.SAMPLER
                    || variable.kind == IrVariable.Kind.INPUT || variable.kind == IrVariable.Kind.CONSTANT) {
                if (variable.kind == IrVariable.Kind.INPUT && variable.builtin == null && false) {
                    return false;
                }
                return variable.kind == IrVariable.Kind.INPUT
                        && module.stage == ProgramStage.VERTEX && variable.builtin == null;
            }
            return true;
        }
        if (expr instanceof IrExpr.Index index) {
            return isAssignable(index.base);
        }
        if (expr instanceof IrExpr.Member member) {
            return isAssignable(member.base);
        }
        return false;
    }

    private void requireLvalue(IrExpr expr) {
        if (!(expr instanceof IrExpr.VarRef || expr instanceof IrExpr.Index
                || expr instanceof IrExpr.Member)) {
            throw error(expr, "expression is not assignable");
        }
        if (expr instanceof IrExpr.Index index) {
            requireLvalue(index.base);
        } else if (expr instanceof IrExpr.Member member) {
            requireLvalue(member.base);
        }
    }

    private IrType analyzeIndex(IrExpr.Index index) {
        if (index.base instanceof IrExpr.VarRef ref && ref.name.equals("gl_FragData")) {
            IrType indexType = analyzeExpr(index.index);
            if (!indexType.isScalar() || !(indexType.base() == IrType.Base.INT || indexType.base() == IrType.Base.UINT)) {
                throw error(index, "gl_FragData index must be an integer");
            }
            Long constant = tryEvalInt(index.index);
            int slot = constant == null ? 0 : (int) constant.longValue();
            String name = "gl_FragData" + slot;
            IrVariable existing = globals.get(name);
            if (existing == null) {
                existing = new IrVariable(name, IrType.FLOAT4, IrVariable.Kind.OUTPUT);
                existing.location = slot;
                module.addGlobal(existing);
                globals.put(name, existing);
            }
            index.base.type = IrType.FLOAT4;
            index.index.type = indexType;
            index.type = IrType.FLOAT4;
            return IrType.FLOAT4;
        }
        IrType base = analyzeExpr(index.base);
        IrType indexType = analyzeExpr(index.index);
        if (!(indexType.isScalar() && (indexType.base() == IrType.Base.INT || indexType.base() == IrType.Base.UINT))) {
            throw error(index, "index must be an integer scalar");
        }
        if (base.isArray()) {
            return base.withoutArray();
        }
        if (base.isVector()) {
            return IrType.scalar(base.base());
        }
        if (base.isMatrix()) {
            return base.columnType();
        }
        if (base.isSampler()) {
            return base;
        }
        throw error(index, "cannot index type " + base);
    }

    private IrType analyzeMember(IrExpr.Member member) {
        IrType base = analyzeExpr(member.base);
        if (base.isStruct()) {
            IrStruct.Field field = base.struct().field(member.name);
            if (field == null) {
                throw error(member, "struct " + base.struct().name() + " has no field '" + member.name + "'");
            }
            return field.type;
        }
        if (base.isVector()) {
            return swizzleType(member, base, member.name);
        }
        if (base.isScalar() && member.name.length() == 1 && "xyzwrgba".indexOf(member.name.charAt(0)) >= 0) {
            return base;
        }
        throw error(member, "cannot access member '" + member.name + "' on " + base);
    }

    private IrType swizzleType(IrExpr expr, IrType base, String swizzle) {
        if (swizzle.isEmpty() || swizzle.length() > 4) {
            throw error(expr, "invalid swizzle '" + swizzle + "'");
        }
        String sets = "xyzwrgba";
        char first = swizzle.charAt(0);
        int family;
        if ("xyzw".indexOf(first) >= 0) {
            family = 0;
        } else if ("rgba".indexOf(first) >= 0) {
            family = 1;
        } else if ("stpq".indexOf(first) >= 0) {
            family = 2;
        } else {
            throw error(expr, "invalid swizzle '" + swizzle + "'");
        }
        int[] map = new int[swizzle.length()];
        for (int i = 0; i < swizzle.length(); i++) {
            char c = swizzle.charAt(i);
            int index = switch (family) {
                case 0 -> "xyzw".indexOf(c);
                case 1 -> "rgba".indexOf(c);
                default -> "stpq".indexOf(c);
            };
            if (index < 0) {
                throw error(expr, "mixed swizzle families in '" + swizzle + "'");
            }
            if (index >= base.rows()) {
                throw error(expr, "swizzle component out of range in '" + swizzle + "'");
            }
            map[i] = index;
        }
        return IrType.vector(base.base(), swizzle.length());
    }

    private IrType analyzeCall(IrExpr.Call call) {
        String name = call.name;
        // Method syntax arr.length()
        if (name.endsWith(".length") && call.arguments.isEmpty()) {
            String variableName = name.substring(0, name.length() - ".length".length());
            IrVariable variable = lookup(variableName);
            if (variable == null) {
                throw error(call, "undeclared identifier '" + variableName + "'");
            }
            if (!variable.type.isArray()) {
                throw error(call, ".length() requires an array");
            }
            call.resolvedBuiltin = "array.length";
            return IrType.INT;
        }
        for (IrExpr argument : call.arguments) {
            analyzeExpr(argument);
        }
        // Array constructor call encoded by the parser as TYPE[N](...).
        String baseConstructorName = name;
        int constructorArrayLength = -1;
        int bracket = name.lastIndexOf('[');
        if (bracket > 0 && name.endsWith("]")) {
            try {
                constructorArrayLength = Integer.parseInt(name.substring(bracket + 1, name.length() - 1));
                baseConstructorName = name.substring(0, bracket);
            } catch (NumberFormatException ignored) {
            }
        }
        // Constructors: built-in types, typedefs, structs.
        IrType constructor = IrType.parseBuiltin(baseConstructorName);
        if (constructor == null) {
            constructor = module.typedefs.get(baseConstructorName);
        }
        if (constructor == null) {
            IrStruct struct = module.findStruct(baseConstructorName);
            if (struct != null) {
                constructor = IrType.ofStruct(struct);
            }
        }
        if (constructor != null && constructorArrayLength >= 0) {
            constructor = constructor.withArray(constructorArrayLength);
            if (constructorArrayLength == 0) {
                constructor = constructor.withArray(call.arguments.size());
            }
        }
        if (constructor != null) {
            call.resolvedBuiltin = "constructor";
            validateConstructor(call, constructor);
            return constructor;
        }
        // User-defined functions: prefer exact parameter type matches, then
        // numeric scalar-preserving conversions (GLSL has no implicit vec<->scalar).
        List<IrFunction> overloads = functions.get(name);
        if (overloads != null) {
            IrFunction best = null;
            int bestScore = Integer.MIN_VALUE;
            for (IrFunction function : overloads) {
                if (function.parameters.size() != call.arguments.size()) {
                    continue;
                }
                int score = 0;
                boolean compatible = true;
                for (int i = 0; i < function.parameters.size(); i++) {
                    IrType paramType = function.parameters.get(i).type;
                    IrType argType = call.arguments.get(i).type;
                    if (paramType.equals(argType)) {
                        score += 10;
                    } else if (paramType.isNumeric() && argType.isNumeric()
                            && !paramType.isMatrix() && !argType.isMatrix()
                            && componentSize(paramType) == componentSize(argType)) {
                        score += 1;
                    } else {
                        compatible = false;
                        break;
                    }
                }
                if (compatible && score > bestScore) {
                    best = function;
                    bestScore = score;
                }
            }
            if (best == null) {
                for (IrFunction function : overloads) {
                    if (function.parameters.size() == call.arguments.size()) {
                        best = function;
                        break;
                    }
                }
            }
            if (best == null) {
                best = overloads.getFirst();
            }
            if (best.parameters.size() != call.arguments.size()) {
                throw error(call, "function '" + name + "' expects " + best.parameters.size()
                        + " arguments, got " + call.arguments.size());
            }
            call.resolvedFunction = best;
            return best.returnType;
        }
        String canonical = TEXTURE_ALIASES.getOrDefault(name, name);
        if (!isBuiltin(canonical)) {
            throw error(call, "unknown function '" + name + "'");
        }
        call.resolvedBuiltin = canonical;
        return builtinReturnType(call, canonical);
    }

    private void validateConstructor(IrExpr.Call call, IrType target) {
        if (target.isSampler()) {
            throw error(call, "sampler types cannot be constructed");
        }
        List<IrExpr> args = call.arguments;
        if (args.isEmpty()) {
            return;
        }
        if (target.isArray()) {
            for (IrExpr arg : args) {
                if (!arg.type.equals(target.withoutArray()) && !compatibleScalar(target.withoutArray(), arg.type)) {
                    throw error(call, "array constructor element type mismatch");
                }
            }
            return;
        }
        if (target.isStruct()) {
            if (args.size() > target.struct().fields().size()) {
                throw error(call, "too many arguments for struct constructor " + target.struct().name());
            }
            for (int i = 0; i < args.size(); i++) {
                requireCompatible(call.line, target.struct().fields().get(i).type, args.get(i).type,
                        "struct constructor argument");
            }
            return;
        }
        if (target.isScalar()) {
            if (args.size() != 1) {
                throw error(call, "scalar constructor expects 1 argument");
            }
            for (IrExpr arg : args) {
                if (arg.type.isArray() || arg.type.isSampler()) {
                    throw error(call, "invalid scalar constructor argument");
                }
            }
            return;
        }
        if (args.size() == 1) {
            IrType only = args.get(0).type;
            if (target.isVector() && only.isVector() && only.rows() >= target.rows()) {
                return;
            }
            if (target.isMatrix() && only.isMatrix()) {
                return;
            }
            if (target.isMatrix() && only.isScalar()) {
                return;
            }
        }
        int components = target.componentCount();
        int provided = 0;
        for (IrExpr arg : args) {
            if (!arg.type.isNumeric() && !arg.type.isScalar() && !arg.type.isBoolean()) {
                throw error(call, "invalid vector constructor argument " + arg.type);
            }
            if (arg.type.isMatrix()) {
                provided += arg.type.componentCount();
            } else {
                provided += componentSize(arg.type);
            }
        }
        if (target.isVector() && args.size() == 1 && provided == 1) {
            return;
        }
        if (args.size() == 1 && target.isMatrix() && provided == 1) {
            return;
        }
        if (provided != components) {
            throw error(call, "constructor " + target + " expects " + components
                    + " components, got " + provided);
        }
    }

    private static boolean isBuiltin(String name) {
        return TEXTURE_RESULT_BUILTINS.contains(name) || SAME_AS_FIRST.contains(name)
                || Set.of("atan", "pow", "mod", "min", "max", "clamp", "mix", "step", "smoothstep",
                "length", "distance", "dot", "cross", "reflect", "refract", "faceforward",
                "determinant", "outerProduct", "lessThan", "lessThanEqual", "greaterThan",
                "greaterThanEqual", "equal", "notEqual", "any", "all", "not",
                "isnan", "isinf", "ldexp", "textureSize", "textureQueryLod",
                "textureQueryLevels", "packDouble2x32", "unpackDouble2x32",
                "modf", "frexp", "uaddCarry", "usubBorrow", "umulExtended", "imulExtended",
                "bitCount", "findLSB", "findMSB", "doubleBitsToInt64", "int64BitsToDouble",
                "packInt2x32", "unpackInt2x32", "packUint2x32", "unpackUint2x32",
                "packInt4x8", "unpackInt4x8", "packUint4x8", "unpackUint4x8",
                "is_distant_horizons_terrain", "imageLoad", "imageStore", "imageSize",
                "imageAtomicAdd", "imageAtomicMin", "imageAtomicMax", "imageAtomicAnd",
                "imageAtomicOr", "imageAtomicXor", "imageAtomicExchange").contains(name);
    }

    private IrType builtinReturnType(IrExpr.Call call, String name) {
        List<IrExpr> args = call.arguments;
        if (TEXTURE_RESULT_BUILTINS.contains(name)) {
            IrType samplerType = firstArgType(call, args);
            if (!samplerType.isSampler()) {
                throw error(call, name + " first argument must be a sampler");
            }
            IrType.SamplerInfo info = samplerType.sampler();
            if (name.startsWith("textureGather")) {
                return IrType.vector(info.sampledType(), 4);
            }
            if (info.shadow()) {
                return IrType.FLOAT;
            }
            return IrType.vector(info.sampledType(), 4);
        }
        switch (name) {
            case "imageLoad" -> {
                IrType imageType = firstArgType(call, args);
                if (!imageType.isSampler()) {
                    throw error(call, "imageLoad first argument must be an image");
                }
                return IrType.vector(imageType.sampler().sampledType(), 4);
            }
            case "imageStore" -> {
                return IrType.VOID;
            }
            case "imageSize" -> {
                IrType imageType = firstArgType(call, args);
                if (!imageType.isSampler()) {
                    throw error(call, "imageSize first argument must be an image");
                }
                IrType.SamplerInfo info = imageType.sampler();
                if (info.dim() == 1) {
                    return info.arrayed() ? IrType.INT2 : IrType.INT;
                }
                if (info.dim() == 2) {
                    return info.arrayed() ? IrType.INT3 : IrType.INT2;
                }
                return IrType.INT3;
            }
            case "imageAtomicAdd", "imageAtomicMin", "imageAtomicMax", "imageAtomicAnd",
                    "imageAtomicOr", "imageAtomicXor", "imageAtomicExchange" -> {
                IrType imageType = firstArgType(call, args);
                if (!imageType.isSampler()) {
                    throw error(call, name + " first argument must be an image");
                }
                return IrType.scalar(imageType.sampler().sampledType());
            }
            default -> {
            }
        }
        switch (name) {
            case "textureSize" -> {
                IrType samplerType = firstArgType(call, args);
                if (!samplerType.isSampler()) {
                    throw error(call, "textureSize first argument must be a sampler");
                }
                IrType.SamplerInfo info = samplerType.sampler();
                int lodArgs = info.shadow() || info.dim() == 2 || info.dim() == 3 ? 1 : 0;
                boolean cube = info.keyword() != null && info.keyword().contains("Cube");
                if (info.dim() == 1) {
                    return IrType.INT;
                }
                if (info.dim() == 3 && !cube) {
                    return IrType.INT3;
                }
                return IrType.INT2;
            }
            case "textureQueryLod" -> {
                return IrType.FLOAT2;
            }
            case "textureQueryLevels" -> {
                return IrType.INT;
            }
            case "length", "distance", "dot", "determinant" -> {
                IrType first = firstArgType(call, args);
                return IrType.scalar(first.base() == IrType.Base.FLOAT || first.base() == IrType.Base.INT
                        || first.base() == IrType.Base.UINT ? IrType.Base.FLOAT : first.base());
            }
            case "cross" -> {
                return IrType.vector(firstArgType(call, args).base(), 3);
            }
            case "reflect", "refract", "faceforward", "normalize" -> {
                return firstArgType(call, args);
            }
            case "atan", "pow", "mod" -> {
                return promoteArgs(args);
            }
            case "min", "max", "clamp", "mix" -> {
                return promoteArgs(args);
            }
            case "step", "smoothstep" -> {
                IrType last = args.isEmpty() ? IrType.FLOAT : args.getLast().type;
                return last;
            }
            case "any", "all", "is_distant_horizons_terrain" -> {
                return IrType.BOOL;
            }
            case "lessThan", "lessThanEqual", "greaterThan", "greaterThanEqual", "equal", "notEqual" -> {
                int size = componentSize(firstArgType(call, args));
                return boolShape(size);
            }
            case "not" -> {
                return firstArgType(call, args);
            }
            case "isnan", "isinf" -> {
                return boolShape(componentSize(firstArgType(call, args)));
            }
            case "outerProduct" -> {
                IrType c = args.size() > 0 ? args.get(0).type : IrType.FLOAT3;
                IrType r = args.size() > 1 ? args.get(1).type : IrType.FLOAT3;
                return IrType.matrix(componentSize(c), componentSize(r));
            }
            case "transpose" -> {
                IrType first = firstArgType(call, args);
                return first.isMatrix() ? IrType.matrix(first.rows(), first.columns()) : first;
            }
            case "floatBitsToInt" -> {
                return toBase(firstArgType(call, args), IrType.Base.INT);
            }
            case "floatBitsToUint" -> {
                return toBase(firstArgType(call, args), IrType.Base.UINT);
            }
            case "intBitsToFloat", "uintBitsToFloat" -> {
                return toBase(firstArgType(call, args), IrType.Base.FLOAT);
            }
            case "unpackSnorm2x16", "unpackUnorm2x16", "unpackHalf2x16" -> {
                return IrType.FLOAT2;
            }
            case "unpackUnorm4x8", "unpackSnorm4x8" -> {
                return IrType.FLOAT4;
            }
            case "packSnorm2x16", "packUnorm2x16", "packHalf2x16",
                    "packUnorm4x8", "packSnorm4x8" -> {
                return IrType.UINT;
            }
            case "packDouble2x32", "packInt2x32", "packUint2x32" -> {
                return IrType.INT2;
            }
            case "unpackDouble2x32", "unpackInt2x32", "unpackUint2x32" -> {
                return IrType.UINT2;
            }
            case "ldexp", "modf", "frexp", "fma", "matrixCompMult", "inverse" -> {
                return firstArgType(call, args);
            }
            default -> {
                if (SAME_AS_FIRST.contains(name)) {
                    return firstArgType(call, args);
                }
                throw error(call, "cannot infer return type of builtin '" + name + "'");
            }
        }
    }

    private IrType toBase(IrType type, IrType.Base base) {
        int size = componentSize(type);
        return IrType.vector(base, size);
    }

    private IrType firstArgType(IrExpr.Call call, List<IrExpr> args) {
        if (args.isEmpty()) {
            throw error(call, call.name + " requires arguments");
        }
        return args.getFirst().type;
    }

    private IrType promoteArgs(List<IrExpr> args) {
        if (args.isEmpty()) {
            return IrType.FLOAT;
        }
        IrType result = args.getFirst().type;
        for (int i = 1; i < args.size(); i++) {
            IrType other = args.get(i).type;
            if (!other.isNumeric() || !result.isNumeric()) {
                continue;
            }
            IrType.Base base = promote(result.base(), other.base());
            int size = Math.max(componentSize(result), componentSize(other));
            int rows = result.isMatrix() ? result.rows() : (other.isMatrix() ? other.rows() : size);
            int cols = result.isMatrix() ? result.columns() : (other.isMatrix() ? other.columns() : 1);
            result = cols > 1 ? IrType.matrix(cols, rows) : IrType.vector(base, rows);
        }
        return result;
    }

    // ---- Compatibility helpers ------------------------------------------

    private void requireCompatible(int line, IrType target, IrType value, String what) {
        if (target.equals(value)) {
            return;
        }
        if (target.isNumeric() && value.isNumeric()) {
            if (target.isMatrix() && value.isMatrix()
                    && target.columns() == value.columns() && target.rows() == value.rows()) {
                return;
            }
            if (!target.isMatrix() && !value.isMatrix()) {
                int targetSize = componentSize(target);
                int valueSize = componentSize(value);
                if (targetSize == valueSize || valueSize == 1) {
                    return;
                }
            }
            if (target.isMatrix() && value.isScalar()) {
                return;
            }
        }
        if (target.isStruct() && value.isStruct()
                && target.struct() != null && value.struct() != null
                && target.struct().name().equals(value.struct().name())) {
            return;
        }
        if (target.isArray() && value.isArray()
                && (target.arrayLength() == 0 || target.arrayLength() == value.arrayLength())
                && target.withoutArray().equals(value.withoutArray())) {
            return;
        }
        if (target.isSampler() && value.isSampler()) {
            return;
        }
        if (target.base() == IrType.Base.BOOL && value.base() == IrType.Base.BOOL) {
            return;
        }
        throw new ShaderCompileException(what + " type mismatch: expected " + target + ", got " + value,
                module.name, line);
    }

    private boolean compatibleScalar(IrType a, IrType b) {
        if (a.equals(b)) {
            return true;
        }
        if (!a.isNumeric() || !b.isNumeric()) {
            return a.base() == b.base() && componentSize(a) == componentSize(b);
        }
        if (a.isMatrix() || b.isMatrix()) {
            return a.isMatrix() && b.isMatrix() && a.columns() == b.columns() && a.rows() == b.rows();
        }
        return componentSize(a) == componentSize(b) || componentSize(a) == 1 || componentSize(b) == 1;
    }

    private Long tryEvalInt(IrExpr expr) {
        if (expr == null) {
            return null;
        }
        if (expr instanceof IrExpr.Literal literal) {
            if (literal.kind == IrExpr.Literal.Kind.INT || literal.kind == IrExpr.Literal.Kind.UINT) {
                return literal.longValue();
            }
            if (literal.kind == IrExpr.Literal.Kind.BOOL) {
                return ((Boolean) literal.value) ? 1L : 0L;
            }
            return null;
        }
        if (expr instanceof IrExpr.VarRef ref) {
            return intConstants.get(ref.name);
        }
        if (expr instanceof IrExpr.Unary unary) {
            Long value = tryEvalInt(unary.operand);
            if (value == null) {
                return null;
            }
            return switch (unary.op) {
                case NEG -> -value;
                case POS -> value;
                case LOG_NOT -> value == 0 ? 1L : 0L;
                case BIT_NOT -> ~value;
                default -> null;
            };
        }
        if (expr instanceof IrExpr.Binary binary) {
            Long left = tryEvalInt(binary.left);
            Long right = tryEvalInt(binary.right);
            if (left == null || right == null) {
                return null;
            }
            return switch (binary.op) {
                case ADD -> left + right;
                case SUB -> left - right;
                case MUL -> left * right;
                case DIV -> right == 0 ? null : left / right;
                case MOD -> right == 0 ? null : left % right;
                case SHL -> left << right;
                case SHR -> left >> right;
                case LT -> left < right ? 1L : 0L;
                case LE -> left <= right ? 1L : 0L;
                case GT -> left > right ? 1L : 0L;
                case GE -> left >= right ? 1L : 0L;
                case EQ -> left.equals(right) ? 1L : 0L;
                case NE -> !left.equals(right) ? 1L : 0L;
                case BIT_AND -> left & right;
                case BIT_OR -> left | right;
                case BIT_XOR -> left ^ right;
                default -> null;
            };
        }
        return null;
    }
}
