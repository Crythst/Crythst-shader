package io.mikaple.crythst.shader.lang;

import io.mikaple.crythst.shader.ir.IrExpr;
import io.mikaple.crythst.shader.ir.IrFunction;
import io.mikaple.crythst.shader.ir.IrModule;
import io.mikaple.crythst.shader.ir.IrStmt;
import io.mikaple.crythst.shader.ir.IrStruct;
import io.mikaple.crythst.shader.ir.IrType;
import io.mikaple.crythst.shader.ir.IrUniformBlock;
import io.mikaple.crythst.shader.ir.IrVariable;
import io.mikaple.crythst.shader.pack.ProgramStage;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Recursive-descent parser for legacy GLSL (120 through 460), producing the
 * backend-neutral {@link IrModule}. Type annotations and semantic checks are
 * performed later by {@code IrSemanticAnalyzer}.
 */
public final class GlslParser {
    private static final Set<String> QUALIFIERS = Set.of(
            "const", "in", "out", "inout", "attribute", "varying", "uniform",
            "flat", "smooth", "noperspective", "centroid", "invariant",
            "coherent", "volatile", "restrict", "readonly", "writeonly", "buffer");
    private static final Set<String> PRECISION = Set.of("lowp", "mediump", "highp");
    private static final Set<String> IGNORED_QUALIFIERS = Set.of("precision", "invariant", "coherent",
            "volatile", "restrict", "readonly", "writeonly");

    private final List<GlslLexer.Token> tokens;
    private final String fileName;
    private final ProgramStage stage;
    private final IrModule module;
    private final Map<String, IrType> typedefs = new HashMap<>();
    private final Map<String, Long> constantInts = new HashMap<>();
    private int pos;

    private GlslParser(String fileName, ProgramStage stage, List<GlslLexer.Token> tokens) {
        this.fileName = fileName;
        this.stage = stage;
        this.tokens = tokens;
        this.module = new IrModule(fileName, stage);
    }

    public static IrModule parse(PreprocessedSource source, ProgramStage stage) {
        String text = source.source();
        int parsedVersion = source.version();
        if (text.contains("#version") || text.lines().anyMatch(line -> line.strip().startsWith("#"))) {
            StringBuilder cleaned = new StringBuilder(text.length());
            for (String line : text.split("\\R", -1)) {
                String stripped = line.strip();
                if (stripped.startsWith("#")) {
                    if (stripped.startsWith("#version")) {
                        String[] parts = stripped.split("\\s+");
                        if (parts.length > 1) {
                            try {
                                parsedVersion = Integer.parseInt(parts[1]);
                            } catch (NumberFormatException ignored) {
                            }
                        }
                    }
                    cleaned.append('\n');
                } else {
                    cleaned.append(line).append('\n');
                }
            }
            text = cleaned.toString();
        }
        List<GlslLexer.Token> tokens = GlslLexer.lex(text, source.entryFile());
        GlslParser parser = new GlslParser(source.entryFile(), stage, tokens);
        parser.module.glslVersion = parsedVersion;
        parser.parseTranslationUnit();
        return parser.module;
    }

    // ---- Token helpers ---------------------------------------------------

    private GlslLexer.Token peek() {
        return tokens.get(pos);
    }

    private GlslLexer.Token peek(int offset) {
        int index = Math.min(tokens.size() - 1, pos + offset);
        return tokens.get(index);
    }

    private GlslLexer.Token next() {
        return tokens.get(pos++);
    }

    private boolean check(String text) {
        return peek().text().equals(text);
    }

    private boolean match(String text) {
        if (check(text)) {
            pos++;
            return true;
        }
        return false;
    }

    private GlslLexer.Token expect(String text) {
        if (!check(text)) {
            throw error("expected '" + text + "' but found '" + peek().text() + "'");
        }
        return next();
    }

    private String expectIdent() {
        GlslLexer.Token token = peek();
        if (token.type() != GlslLexer.Type.IDENT) {
            throw error("expected identifier but found '" + token.text() + "'");
        }
        pos++;
        return token.text();
    }

    private ShaderCompileException error(String message) {
        return new ShaderCompileException(message, fileName, peek().line());
    }

    private ShaderCompileException error(String message, int line) {
        return new ShaderCompileException(message, fileName, line);
    }

    // ---- Declarations ----------------------------------------------------

    private void parseTranslationUnit() {
        while (peek().type() != GlslLexer.Type.EOF) {
            if (match(";")) {
                continue;
            }
            if (check("precision")) {
                while (!match(";")) {
                    if (peek().type() == GlslLexer.Type.EOF) {
                        throw error("unterminated precision statement");
                    }
                    next();
                }
                continue;
            }
            parseExternalDeclaration();
        }
        if (module.findFunction("main") == null) {
            throw error("shader has no main() function", peek().line());
        }
    }

    private void parseExternalDeclaration() {
        DeclSpec spec = parseDeclSpec();
        if (match(";")) {
            return;
        }
        if (spec.uniformBlock && spec.blockName != null) {
            parseUniformBlock(spec);
            return;
        }
        if (spec.type == null) {
            throw error("missing type in declaration");
        }
        if (peek().type() == GlslLexer.Type.IDENT && peek(1).text().equals("(")) {
            parseFunction(spec);
            return;
        }
        if (!check(";")) {
            parseVariableDeclarators(spec, true);
        }
        expect(";");
    }

    private void parseUniformBlock(DeclSpec spec) {
        IrUniformBlock block = new IrUniformBlock(spec.blockName,
                spec.declaratorName == null ? spec.blockName : spec.declaratorName);
        if (spec.layout.containsKey("binding")) {
            block.binding(spec.layout.get("binding"));
        }
        expect("{");
        while (!check("}")) {
            DeclSpec fieldSpec = parseDeclSpec();
            if (fieldSpec.type == null) {
                throw error("invalid field in uniform block " + spec.blockName);
            }
            while (true) {
                String name = expectIdent();
                IrType type = fieldSpec.type;
                if (match("[")) {
                    int length = parseArrayLength();
                    type = type.withArray(length);
                    expect("]");
                }
                block.addField(name, type);
                if (!match(",")) {
                    break;
                }
            }
            expect(";");
        }
        expect("}");
        String instance = spec.instanceName;
        boolean anonymous = false;
        if (peek().type() == GlslLexer.Type.IDENT) {
            instance = expectIdent();
        }
        if (instance == null || instance.isBlank()) {
            instance = spec.blockName;
            anonymous = true;
        }
        if (anonymous) {
            // Unnamed interface block: members are accessed as plain globals.
            for (IrStruct.Field field : block.fields()) {
                if (module.findGlobal(field.name) == null) {
                    module.addGlobal(new IrVariable(field.name, field.type,
                            IrVariable.Kind.UNIFORM));
                }
            }
        } else {
            IrUniformBlock finalBlock = new IrUniformBlock(spec.blockName, instance);
            for (IrStruct.Field field : block.fields()) {
                finalBlock.addField(field.name, field.type);
            }
            if (spec.layout.containsKey("binding")) {
                finalBlock.binding(spec.layout.get("binding"));
            }
            finalBlock.storageBuffer(spec.storageBlock);
            module.addUniformBlock(finalBlock);
        }
        expect(";");
    }

    private void parseFunction(DeclSpec spec) {
        int line = peek().line();
        String name = expectIdent();
        expect("(");
        IrFunction function = new IrFunction(name, spec.type);
        function.line = line;
        if (!check(")")) {
            if (check("void") && peek(1).text().equals(")")) {
                next();
            } else {
                while (true) {
                    DeclSpec paramSpec = parseDeclSpec();
                    if (paramSpec.type == null) {
                        throw error("invalid function parameter");
                    }
                    IrVariable.Qualifier qualifier = IrVariable.Qualifier.IN;
                    if (paramSpec.qualifiers.contains(IrVariable.Qualifier.OUT)
                            && paramSpec.qualifiers.contains(IrVariable.Qualifier.INOUT)) {
                        qualifier = IrVariable.Qualifier.INOUT;
                    } else if (paramSpec.qualifiers.contains(IrVariable.Qualifier.OUT)) {
                        qualifier = IrVariable.Qualifier.OUT;
                    }
                    String paramName = "";
                    if (peek().type() == GlslLexer.Type.IDENT) {
                        paramName = expectIdent();
                    }
                    IrType paramType = paramSpec.type;
                    while (match("[")) {
                        int length = parseArrayLength();
                        paramType = paramType.withArray(length);
                        expect("]");
                    }
                    function.addParameter(paramName, paramType, qualifier);
                    if (!match(",")) {
                        break;
                    }
                }
            }
        }
        expect(")");
        if (match(";")) {
            // Prototype: record known return type for constructor/function shape only.
            module.notes.add("prototype " + name);
            return;
        }
        expect("{");
        List<IrStmt> body = parseStatementList();
        expect("}");
        function.body.addAll(body);
        module.functions.add(function);
    }

    private void parseVariableDeclarators(DeclSpec spec, boolean global) {
        while (true) {
            int line = peek().line();
            String name = expectIdent();
            IrType type = spec.type;
            while (match("[")) {
                int length = parseArrayLength();
                type = type.withArray(length);
                expect("]");
            }
            IrVariable variable = new IrVariable(name, type, kindFor(spec, global));
            variable.qualifiers.addAll(spec.qualifiers);
            variable.line = line;
            if (spec.layout.containsKey("location")) {
                variable.location = spec.layout.get("location");
            }
            if (spec.layout.containsKey("binding")) {
                variable.binding = spec.layout.get("binding");
            }
            if (match("=")) {
                variable.initializer = parseInitializer();
            }
            if (global) {
                module.addGlobal(variable);
                Long constant = tryEvalConstantInt(variable.initializer);
                if (constant != null && variable.has(IrVariable.Qualifier.CONST)) {
                    constantInts.put(name, constant);
                }
            } else {
                // Local declarations are returned through a side channel.
                pendingLocals.add(new IrStmt.Decl(line, variable));
            }
            if (!match(",")) {
                break;
            }
        }
    }

    private final List<IrStmt> pendingLocals = new ArrayList<>();

    private IrVariable.Kind kindFor(DeclSpec spec, boolean global) {
        if (!global) {
            return IrVariable.Kind.LOCAL;
        }
        if (spec.isUniform) {
            return spec.type != null && spec.type.isSampler()
                    ? IrVariable.Kind.SAMPLER : IrVariable.Kind.UNIFORM;
        }
        if (spec.isOutput) {
            return IrVariable.Kind.OUTPUT;
        }
        if (spec.isInput) {
            return IrVariable.Kind.INPUT;
        }
        if (spec.qualifiers.contains(IrVariable.Qualifier.CONST)) {
            return IrVariable.Kind.CONSTANT;
        }
        return IrVariable.Kind.GLOBAL;
    }

    private IrExpr parseInitializer() {
        if (match("{")) {
            List<IrExpr> elements = new ArrayList<>();
            if (!check("}")) {
                while (true) {
                    elements.add(parseInitializer());
                    if (!match(",")) {
                        break;
                    }
                    if (check("}")) {
                        break;
                    }
                }
            }
            expect("}");
            return new IrExpr.Aggregate(peek().line(), elements);
        }
        return parseAssignment();
    }

    private static final class DeclSpec {
        IrType type;
        final EnumSet<IrVariable.Qualifier> qualifiers = EnumSet.noneOf(IrVariable.Qualifier.class);
        final Map<String, Integer> layout = new LinkedHashMap<>();
        boolean isUniform;
        boolean isInput;
        boolean isOutput;
        boolean uniformBlock;
        boolean storageBlock;
        String blockName;
        String instanceName;
        String declaratorName;
        boolean blockInstance;
    }

    private DeclSpec parseDeclSpec() {
        DeclSpec spec = new DeclSpec();
        while (true) {
            GlslLexer.Token token = peek();
            if (token.type() != GlslLexer.Type.IDENT) {
                break;
            }
            String text = token.text();
            if (text.equals("layout")) {
                next();
                parseLayout(spec.layout);
                continue;
            }
            if (PRECISION.contains(text)) {
                next();
                continue;
            }
            if (QUALIFIERS.contains(text)) {
                next();
                switch (text) {
                    case "const" -> spec.qualifiers.add(IrVariable.Qualifier.CONST);
                    case "in" -> {
                        spec.qualifiers.add(IrVariable.Qualifier.IN);
                        spec.isInput = true;
                    }
                    case "out" -> {
                        spec.qualifiers.add(IrVariable.Qualifier.OUT);
                        spec.isOutput = true;
                    }
                    case "inout" -> {
                        spec.qualifiers.add(IrVariable.Qualifier.IN);
                        spec.qualifiers.add(IrVariable.Qualifier.OUT);
                        spec.isInput = true;
                        spec.isOutput = true;
                    }
                    case "attribute" -> {
                        spec.qualifiers.add(IrVariable.Qualifier.IN);
                        spec.isInput = true;
                    }
                    case "varying" -> {
                        if (stage == ProgramStage.FRAGMENT) {
                            spec.qualifiers.add(IrVariable.Qualifier.IN);
                            spec.isInput = true;
                        } else {
                            spec.qualifiers.add(IrVariable.Qualifier.OUT);
                            spec.isOutput = true;
                        }
                    }
                    case "uniform" -> spec.isUniform = true;
                    case "buffer" -> spec.storageBlock = true;
                    case "flat" -> spec.qualifiers.add(IrVariable.Qualifier.FLAT);
                    case "smooth" -> spec.qualifiers.add(IrVariable.Qualifier.SMOOTH);
                    case "noperspective" -> spec.qualifiers.add(IrVariable.Qualifier.NOPERSPECTIVE);
                    case "centroid" -> spec.qualifiers.add(IrVariable.Qualifier.CENTROID);
                    case "invariant" -> spec.qualifiers.add(IrVariable.Qualifier.INVARIANT);
                    default -> {
                    }
                }
                continue;
            }
            if (text.equals("struct")) {
                next();
                spec.type = parseStructDefinition();
                continue;
            }
            // Uniform / shader-storage block: uniform|buffer BlockName { ... } [instance];
            if ((spec.isUniform || spec.storageBlock) && spec.type == null
                    && peek(1).text().equals("{")) {
                spec.blockName = text;
                spec.uniformBlock = true;
                next();
                next(); // consume '{' here; parseUniformBlock expects '{'
                pos--;
                return spec;
            }
            if (spec.type == null && isTypeName(text)) {
                next();
                spec.type = resolveTypeName(text);
                while (match("[")) {
                    int prefixLength = parseArrayLength();
                    expect("]");
                    spec.type = spec.type.withArray(prefixLength);
                }
                continue;
            }
            break;
        }
        applyLayoutImageFormat(spec);
        return spec;
    }

    private static int imageFormatCode(String token) {
        return switch (token.toLowerCase(java.util.Locale.ROOT)) {
            case "rgba32f" -> 1;
            case "rgba16f" -> 2;
            case "r32f" -> 3;
            case "rgba8" -> 4;
            case "rgba8_snorm" -> 5;
            case "rg32f" -> 6;
            case "rg16f" -> 7;
            case "r11f_g11f_b10f" -> 8;
            case "r16f" -> 9;
            case "rgba16" -> 10;
            case "rgb10_a2" -> 11;
            case "rg16" -> 12;
            case "rg8" -> 13;
            case "r16" -> 14;
            case "r8" -> 15;
            case "rgba16_snorm" -> 16;
            case "rg16_snorm" -> 17;
            case "rg8_snorm" -> 18;
            case "r16_snorm" -> 19;
            case "r8_snorm" -> 20;
            case "rgba32i" -> 21;
            case "rgba16i" -> 22;
            case "rgba8i" -> 23;
            case "r32i" -> 24;
            case "rg32i" -> 25;
            case "rg16i" -> 26;
            case "rg8i" -> 27;
            case "r16i" -> 28;
            case "r8i" -> 29;
            case "rgba32ui" -> 30;
            case "rgba16ui" -> 31;
            case "rgba8ui" -> 32;
            case "r32ui" -> 33;
            case "rg32ui" -> 34;
            case "rg16ui" -> 35;
            case "rg8ui" -> 36;
            case "r16ui" -> 37;
            case "r8ui" -> 38;
            default -> 0;
        };
    }

    private static void applyLayoutImageFormat(DeclSpec spec) {
        if (spec == null || spec.type == null || spec.layout.isEmpty()
                || !spec.type.isSampler() || spec.type.sampler() == null
                || !spec.type.sampler().isImage()) {
            return;
        }
        int format = 0;
        for (String key : spec.layout.keySet()) {
            int code = imageFormatCode(key);
            if (code != 0) {
                format = code;
                break;
            }
        }
        if (format != 0) {
            spec.type = IrType.sampler(spec.type.sampler().withImageFormat(format));
        }
    }

    private void parseLayout(Map<String, Integer> layout) {
        expect("(");
        while (!check(")")) {
            String key = expectIdent();
            if (match("=")) {
                IrExpr value = parseAssignment();
                Long constant = tryEvalConstantInt(value);
                if (constant != null) {
                    layout.put(key, constant.intValue());
                }
            } else {
                layout.put(key, 0);
            }
            if (!match(",")) {
                break;
            }
        }
        expect(")");
    }

    private IrType parseStructDefinition() {
        String name = "";
        if (peek().type() == GlslLexer.Type.IDENT && !check("{")) {
            name = expectIdent();
        }
        expect("{");
        IrStruct struct = new IrStruct(name);
        while (!check("}")) {
            DeclSpec fieldSpec = parseDeclSpec();
            if (fieldSpec.type == null) {
                throw error("invalid struct member");
            }
            while (true) {
                String fieldName = expectIdent();
                IrType fieldType = fieldSpec.type;
                while (match("[")) {
                    int length = parseArrayLength();
                    fieldType = fieldType.withArray(length);
                    expect("]");
                }
                struct.addField(fieldName, fieldType);
                if (!match(",")) {
                    break;
                }
            }
            expect(";");
        }
        expect("}");
        if (name.isEmpty()) {
            name = "anonymous_struct_" + module.structs.size();
            struct = renameStruct(struct, name);
        }
        module.addStruct(struct);
        return IrType.ofStruct(struct);
    }

    private IrStruct renameStruct(IrStruct source, String name) {
        IrStruct renamed = new IrStruct(name);
        for (IrStruct.Field field : source.fields()) {
            renamed.addField(field.name, field.type);
        }
        return renamed;
    }

    private boolean isTypeName(String name) {
        return IrType.parseBuiltin(name) != null || typedefs.containsKey(name)
                || module.findStruct(name) != null;
    }

    private IrType resolveTypeName(String name) {
        IrType builtin = IrType.parseBuiltin(name);
        if (builtin != null) {
            return builtin;
        }
        IrType alias = typedefs.get(name);
        if (alias != null) {
            return alias;
        }
        IrStruct struct = module.findStruct(name);
        if (struct != null) {
            return IrType.ofStruct(struct);
        }
        throw error("unknown type '" + name + "'");
    }

    private int parseArrayLength() {
        if (check("]")) {
            return 0;
        }
        IrExpr expression = parseAssignment();
        Long value = tryEvalConstantInt(expression);
        if (value == null) {
            // Some packs use a macro or size() expression; keep unsized and let
            // the analyzer resolve it if possible.
            long evaluated = switch (expression) {
                case IrExpr.VarRef ref -> constantInts.getOrDefault(ref.name, 1L);
                default -> 1L;
            };
            return (int) Math.max(1, evaluated);
        }
        return (int) Math.max(1, value);
    }

    private Long tryEvalConstantInt(IrExpr expression) {
        if (expression == null) {
            return null;
        }
        if (expression instanceof IrExpr.Literal literal) {
            if (literal.kind == IrExpr.Literal.Kind.INT || literal.kind == IrExpr.Literal.Kind.UINT) {
                return literal.longValue();
            }
            if (literal.kind == IrExpr.Literal.Kind.BOOL) {
                return ((Boolean) literal.value) ? 1L : 0L;
            }
            return null;
        }
        if (expression instanceof IrExpr.VarRef ref) {
            return constantInts.get(ref.name);
        }
        if (expression instanceof IrExpr.Unary unary) {
            Long value = tryEvalConstantInt(unary.operand);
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
        if (expression instanceof IrExpr.Binary binary) {
            Long left = tryEvalConstantInt(binary.left);
            Long right = tryEvalConstantInt(binary.right);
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
                case LOG_AND -> (left != 0 && right != 0) ? 1L : 0L;
                case LOG_OR -> (left != 0 || right != 0) ? 1L : 0L;
                default -> null;
            };
        }
        return null;
    }

    // ---- Statements ------------------------------------------------------

    private List<IrStmt> parseStatementList() {
        List<IrStmt> statements = new ArrayList<>();
        while (!check("}") && peek().type() != GlslLexer.Type.EOF) {
            IrStmt stmt = parseStatement();
            if (stmt != null) {
                statements.add(stmt);
            }
        }
        return statements;
    }

    private IrStmt parseStatement() {
        GlslLexer.Token token = peek();
        int line = token.line();
        if (match(";")) {
            return new IrStmt.Empty(line);
        }
        if (check("{")) {
            next();
            List<IrStmt> list = parseStatementList();
            expect("}");
            return new IrStmt.Block(line, list);
        }
        if (token.type() == GlslLexer.Type.IDENT) {
            switch (token.text()) {
                case "typedef" -> {
                    parseTypedef();
                    return new IrStmt.Empty(line);
                }
                case "precision" -> {
                    next();
                    // precision highp float;
                    while (!match(";")) {
                        if (peek().type() == GlslLexer.Type.EOF) {
                            throw error("unterminated precision statement");
                        }
                        next();
                    }
                    return new IrStmt.Empty(line);
                }
                case "if" -> {
                    next();
                    expect("(");
                    IrExpr condition = parseExpression();
                    expect(")");
                    IrStmt thenStmt = parseStatement();
                    IrStmt elseStmt = match("else") ? parseStatement() : null;
                    return new IrStmt.If(line, condition, thenStmt, elseStmt);
                }
                case "for" -> {
                    next();
                    expect("(");
                    IrStmt init = null;
                    if (!check(";")) {
                        if (looksLikeLocalDeclaration()) {
                            init = parseLocalDeclaration();
                        } else {
                            init = new IrStmt.ExprStmt(line, parseExpression());
                            expect(";");
                        }
                    } else {
                        next();
                    }
                    IrExpr condition = check(";") ? null : parseExpression();
                    expect(";");
                    IrExpr update = check(")") ? null : parseExpression();
                    expect(")");
                    IrStmt body = parseStatement();
                    return new IrStmt.For(line, init, condition, update, body);
                }
                case "while" -> {
                    next();
                    expect("(");
                    IrExpr condition = parseExpression();
                    expect(")");
                    return new IrStmt.While(line, condition, parseStatement());
                }
                case "do" -> {
                    next();
                    IrStmt body = parseStatement();
                    expect("while");
                    expect("(");
                    IrExpr condition = parseExpression();
                    expect(")");
                    expect(";");
                    return new IrStmt.DoWhile(line, body, condition);
                }
                case "return" -> {
                    next();
                    IrExpr value = check(";") ? null : parseExpression();
                    expect(";");
                    return new IrStmt.Return(line, value);
                }
                case "break" -> {
                    next();
                    expect(";");
                    return new IrStmt.Break(line);
                }
                case "continue" -> {
                    next();
                    expect(";");
                    return new IrStmt.Continue(line);
                }
                case "discard" -> {
                    next();
                    expect(";");
                    return new IrStmt.Discard(line);
                }
                case "switch" -> {
                    next();
                    expect("(");
                    IrExpr expression = parseExpression();
                    expect(")");
                    expect("{");
                    List<IrStmt.Case> cases = new ArrayList<>();
                    IrStmt.Case current = null;
                    while (!check("}")) {
                        if (match("case")) {
                            current = new IrStmt.Case(false);
                            current.labels.add(parseExpression());
                            expect(":");
                            cases.add(current);
                        } else if (match("default")) {
                            current = new IrStmt.Case(true);
                            expect(":");
                            cases.add(current);
                        } else {
                            if (current == null) {
                                throw error("statement before case label in switch");
                            }
                            current.statements.add(parseStatement());
                        }
                    }
                    expect("}");
                    return new IrStmt.Switch(line, expression, cases);
                }
                default -> {
                }
            }
        }
        if (looksLikeLocalDeclaration()) {
            return parseLocalDeclaration();
        }
        IrExpr expression = parseExpression();
        expect(";");
        return new IrStmt.ExprStmt(line, expression);
    }

    private void parseTypedef() {
        expect("typedef");
        DeclSpec spec = parseDeclSpec();
        if (spec.type == null) {
            throw error("invalid typedef");
        }
        String name = expectIdent();
        IrType type = spec.type;
        if (match("[")) {
            int length = parseArrayLength();
            type = type.withArray(length);
            expect("]");
        }
        typedefs.put(name, type);
        module.typedefs.put(name, type);
        expect(";");
    }

    private boolean looksLikeLocalDeclaration() {
        GlslLexer.Token token = peek();
        if (token.type() != GlslLexer.Type.IDENT) {
            return false;
        }
        String text = token.text();
        if (text.equals("const") || text.equals("struct") || QUALIFIERS.contains(text)
                || PRECISION.contains(text)) {
            return true;
        }
        if (!isTypeName(text)) {
            return false;
        }
        // `vec3(...)` is a constructor expression; `vec3 name` and
        // `vec4[4] name` / `vec4[4][4] name` are declarations.
        int look = pos + 1;
        while (look < tokens.size() && tokens.get(look).text().equals("[")) {
            int depth = 0;
            while (look < tokens.size()) {
                String t = tokens.get(look).text();
                if (t.equals("[")) {
                    depth++;
                } else if (t.equals("]")) {
                    depth--;
                    if (depth == 0) {
                        look++;
                        break;
                    }
                }
                look++;
            }
        }
        return look < tokens.size() && tokens.get(look).type() == GlslLexer.Type.IDENT;
    }

    private IrStmt parseLocalDeclaration() {
        int line = peek().line();
        DeclSpec spec = parseDeclSpec();
        if (spec.type == null) {
            throw error("invalid local declaration");
        }
        pendingLocals.clear();
        parseVariableDeclarators(spec, false);
        expect(";");
        List<IrStmt> locals = new ArrayList<>(pendingLocals);
        pendingLocals.clear();
        if (locals.size() == 1) {
            return locals.getFirst();
        }
        return new IrStmt.Block(line, locals, false);
    }

    // ---- Expressions -----------------------------------------------------

    private IrExpr parseExpression() {
        IrExpr expr = parseAssignment();
        if (check(",")) {
            List<IrExpr> list = new ArrayList<>();
            list.add(expr);
            while (match(",")) {
                list.add(parseAssignment());
            }
            IrExpr.Sequence sequence = new IrExpr.Sequence(expr.line, list);
            return sequence;
        }
        return expr;
    }

    private IrExpr parseAssignment() {
        IrExpr left = parseTernary();
        int line = peek().line();
        IrExpr.BinaryOp compound = switch (peek().text()) {
            case "+=" -> IrExpr.BinaryOp.ADD;
            case "-=" -> IrExpr.BinaryOp.SUB;
            case "*=" -> IrExpr.BinaryOp.MUL;
            case "/=" -> IrExpr.BinaryOp.DIV;
            case "%=" -> IrExpr.BinaryOp.MOD;
            case "<<=" -> IrExpr.BinaryOp.SHL;
            case ">>=" -> IrExpr.BinaryOp.SHR;
            case "&=" -> IrExpr.BinaryOp.BIT_AND;
            case "|=" -> IrExpr.BinaryOp.BIT_OR;
            case "^=" -> IrExpr.BinaryOp.BIT_XOR;
            default -> null;
        };
        if (check("=") || compound != null) {
            next();
            IrExpr right = parseAssignment();
            return new IrExpr.Assign(line, compound, left, right);
        }
        return left;
    }

    private IrExpr parseTernary() {
        IrExpr condition = parseBinary(1);
        if (match("?")) {
            int line = peek().line();
            IrExpr whenTrue = parseExpression();
            expect(":");
            IrExpr whenFalse = parseTernary();
            return new IrExpr.Ternary(line, condition, whenTrue, whenFalse);
        }
        return condition;
    }

    private IrExpr parseBinary(int minPrecedence) {
        IrExpr left = parseUnary();
        while (true) {
            String op = peek().text();
            int precedence = precedence(op);
            if (precedence < minPrecedence) {
                break;
            }
            int line = peek().line();
            next();
            IrExpr right = parseBinary(precedence + 1);
            left = new IrExpr.Binary(line, binaryOp(op), left, right);
        }
        return left;
    }

    private static int precedence(String op) {
        return switch (op) {
            case "||" -> 1;
            case "&&" -> 2;
            case "|" -> 3;
            case "^", "^^" -> 4;
            case "&" -> 5;
            case "==", "!=" -> 6;
            case "<", "<=", ">", ">=" -> 7;
            case "<<", ">>" -> 8;
            case "+", "-" -> 9;
            case "*", "/", "%" -> 10;
            default -> -1;
        };
    }

    private static IrExpr.BinaryOp binaryOp(String op) {
        return switch (op) {
            case "||" -> IrExpr.BinaryOp.LOG_OR;
            case "&&" -> IrExpr.BinaryOp.LOG_AND;
            case "|" -> IrExpr.BinaryOp.BIT_OR;
            case "^" -> IrExpr.BinaryOp.BIT_XOR;
            case "^^" -> IrExpr.BinaryOp.LOG_XOR;
            case "&" -> IrExpr.BinaryOp.BIT_AND;
            case "==" -> IrExpr.BinaryOp.EQ;
            case "!=" -> IrExpr.BinaryOp.NE;
            case "<" -> IrExpr.BinaryOp.LT;
            case "<=" -> IrExpr.BinaryOp.LE;
            case ">" -> IrExpr.BinaryOp.GT;
            case ">=" -> IrExpr.BinaryOp.GE;
            case "<<" -> IrExpr.BinaryOp.SHL;
            case ">>" -> IrExpr.BinaryOp.SHR;
            case "+" -> IrExpr.BinaryOp.ADD;
            case "-" -> IrExpr.BinaryOp.SUB;
            case "*" -> IrExpr.BinaryOp.MUL;
            case "/" -> IrExpr.BinaryOp.DIV;
            case "%" -> IrExpr.BinaryOp.MOD;
            default -> throw new IllegalArgumentException("unknown operator " + op);
        };
    }

    private IrExpr parseUnary() {
        int line = peek().line();
        String text = peek().text();
        switch (text) {
            case "+" -> {
                next();
                return new IrExpr.Unary(line, IrExpr.UnaryOp.POS, parseUnary());
            }
            case "-" -> {
                next();
                return new IrExpr.Unary(line, IrExpr.UnaryOp.NEG, parseUnary());
            }
            case "!" -> {
                next();
                return new IrExpr.Unary(line, IrExpr.UnaryOp.LOG_NOT, parseUnary());
            }
            case "~" -> {
                next();
                return new IrExpr.Unary(line, IrExpr.UnaryOp.BIT_NOT, parseUnary());
            }
            case "++" -> {
                next();
                return new IrExpr.Unary(line, IrExpr.UnaryOp.PRE_INC, parseUnary());
            }
            case "--" -> {
                next();
                return new IrExpr.Unary(line, IrExpr.UnaryOp.PRE_DEC, parseUnary());
            }
            default -> {
            }
        }
        return parsePostfix();
    }

    private IrExpr parsePostfix() {
        IrExpr expr = parsePrimary();
        while (true) {
            int line = peek().line();
            if (match("[")) {
                IrExpr index = parseExpression();
                expect("]");
                expr = new IrExpr.Index(line, expr, index);
            } else if (match(".")) {
                String field = expectIdent();
                if (match("(")) {
                    List<IrExpr> args = new ArrayList<>();
                    if (!check(")")) {
                        while (true) {
                            args.add(parseAssignment());
                            if (!match(",")) {
                                break;
                            }
                        }
                    }
                    expect(")");
                    expr = new IrExpr.Call(line, methodName(expr, field), args);
                    // Methods like arr.length() and texture(...) arguments keep the receiver
                    // in a synthetic call name; analyzer resolves them.
                } else {
                    expr = new IrExpr.Member(line, expr, field);
                }
            } else if (match("++")) {
                expr = new IrExpr.Unary(line, IrExpr.UnaryOp.POST_INC, expr);
            } else if (match("--")) {
                expr = new IrExpr.Unary(line, IrExpr.UnaryOp.POST_DEC, expr);
            } else {
                break;
            }
        }
        return expr;
    }

    private static String methodName(IrExpr receiver, String field) {
        if (receiver instanceof IrExpr.VarRef ref) {
            return ref.name + "." + field;
        }
        return ".__method__." + field;
    }

    private IrExpr parsePrimary() {
        GlslLexer.Token token = peek();
        int line = token.line();
        if (token.type() == GlslLexer.Type.NUMBER) {
            next();
            return parseNumber(token.text(), line);
        }
        if (token.type() == GlslLexer.Type.IDENT) {
            // Array constructor syntax: TYPE[N](...) or TYPE[](...)
            if (peek(1).text().equals("[")) {
                int depth = 0;
                int look = pos + 1;
                while (look < tokens.size()) {
                    String t = tokens.get(look).text();
                    if (t.equals("[")) {
                        depth++;
                    } else if (t.equals("]")) {
                        depth--;
                        if (depth == 0) {
                            look++;
                            break;
                        }
                    }
                    look++;
                }
                if (look < tokens.size() && tokens.get(look).text().equals("(")) {
                    String typeName = expectIdent();
                    expect("[");
                    int length = parseArrayLength();
                    expect("]");
                    expect("(");
                    List<IrExpr> args = new ArrayList<>();
                    if (!check(")")) {
                        while (true) {
                            args.add(parseAssignment());
                            if (!match(",")) {
                                break;
                            }
                        }
                    }
                    expect(")");
                    if (length == 0) {
                        length = args.size();
                    }
                    return new IrExpr.Call(line, typeName + "[" + length + "]", args);
                }
            }
            next();
            String text = token.text();
            if (text.equals("true") || text.equals("false")) {
                return new IrExpr.Literal(line, IrExpr.Literal.Kind.BOOL, text.equals("true"));
            }
            if (match("(")) {
                List<IrExpr> args = new ArrayList<>();
                if (!check(")")) {
                    while (true) {
                        args.add(parseAssignment());
                        if (!match(",")) {
                            break;
                        }
                    }
                }
                expect(")");
                return new IrExpr.Call(line, text, args);
            }
            return new IrExpr.VarRef(line, text);
        }
        if (match("(")) {
            IrExpr inner = parseExpression();
            expect(")");
            return inner;
        }
        throw error("unexpected token '" + token.text() + "' in expression");
    }

    private IrExpr parseNumber(String text, int line) {
        String lower = text.toLowerCase(java.util.Locale.ROOT);
        boolean hex = lower.startsWith("0x");
        boolean isFloat = hex
                ? (lower.contains(".") || lower.contains("p"))
                : (lower.contains(".") || lower.contains("e") || lower.endsWith("f"));
        if (isFloat) {
            String cleaned = lower.endsWith("f") ? lower.substring(0, lower.length() - 1) : lower;
            try {
                return new IrExpr.Literal(line, IrExpr.Literal.Kind.FLOAT, Double.parseDouble(cleaned));
            } catch (NumberFormatException error) {
                throw error("invalid float literal '" + text + "'", line);
            }
        }
        boolean unsigned = lower.endsWith("u") || lower.endsWith("ul") || lower.endsWith("lu");
        String cleaned = lower.replaceAll("[ul]+$", "");
        try {
            long value;
            if (cleaned.startsWith("0x")) {
                value = Long.parseUnsignedLong(cleaned.substring(2), 16);
            } else if (cleaned.startsWith("0") && cleaned.length() > 1) {
                value = Long.parseLong(cleaned.substring(1), 8);
            } else {
                value = Long.parseLong(cleaned);
            }
            return new IrExpr.Literal(line, unsigned ? IrExpr.Literal.Kind.UINT : IrExpr.Literal.Kind.INT, value);
        } catch (NumberFormatException error) {
            throw error("invalid integer literal '" + text + "'", line);
        }
    }
}
