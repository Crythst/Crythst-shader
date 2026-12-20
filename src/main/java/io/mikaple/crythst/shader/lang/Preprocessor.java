package io.mikaple.crythst.shader.lang;

import io.mikaple.crythst.shader.pack.PackSource;
import io.mikaple.crythst.shader.pack.ShaderPack;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.Collection;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.Matcher;

/**
 * C-style preprocessor tailored to Iris / OptiFine shader packs.
 *
 * <p>Handles {@code #define} (object-like, function-like and variadic),
 * {@code #undef}, {@code #if/#ifdef/#ifndef/#elif/#else/#endif}, token pasting
 * and stringification, {@code #include} relative to the including file or
 * {@code shaders/}, and Iris' {@code #moj_import}. Directives that only make
 * sense for a desktop GL compiler ({@code #version}, {@code #extension},
 * {@code #pragma}, {@code #line}) are recorded or dropped.</p>
 */
public final class Preprocessor {
    private static final int MAX_INCLUDE_DEPTH = 64;

    private final PackSource source;
    private final Map<String, Macro> macros = new LinkedHashMap<>();
    private final Set<String> lockedMacros = new HashSet<>();
    private final Map<String, String> constOverrides = new LinkedHashMap<>();
    private final Set<String> includedFiles = new LinkedHashSet<>();
    private final List<Integer> outputTargets = new ArrayList<>();
    private static final Pattern TARGET_DIRECTIVE = Pattern.compile(
            "(RENDERTARGETS|DRAWBUFFERS)\\s*:\\s*([0-9A-Fa-f,\\s]+)");
    private String entryFile;
    private int version = 120;
    private boolean es;
    private boolean versionSeen;

    public Preprocessor(PackSource source) {
        this.source = source;
        installCompatMacros();
    }

    private void installCompatMacros() {
        defineFunction("saturate", List.of("x"), "clamp(x, 0.0, 1.0)");
        defineFunction("ftransform", List.of(), "(gl_ModelViewProjectionMatrix * gl_Vertex)");
        defineFunction("texture2DBias", List.of("s", "c", "b"), "texture2D(s, c)");
        defineFunction("shadow2DLod", List.of("s", "c", "l"), "shadow2D(s, c)");
        defineFunction("clrwl_computeFragment",
                List.of("albedoTex", "albedo", "blockLight", "ao", "fragColor"), "");
        defineFunction("loadDepth0DH", List.of("texel"),
                "texelFetch(depthtex0, texel, 0).x");
        defineFunction("loadDepth1DH", List.of("texel"),
                "texelFetch(depthtex1, texel, 0).x");
        defineFunction("ConstructTBN", List.of("n"), "mat3(1.0)");
    }

    /** Registers a built-in function-like compatibility macro. */
    public Preprocessor defineFunction(String name, List<String> params, String body) {
        macros.put(name, new Macro(name, new ArrayList<>(params), false, tokenize(body)));
        return this;
    }

    public Preprocessor define(String name, String value) {
        macros.put(name, Macro.object(name, tokenize(value == null ? "" : value)));
        return this;
    }

    /** Ignores source #define/#undef for these option macro names. */
    public Preprocessor lockMacros(Collection<String> names) {
        if (names != null) {
            lockedMacros.addAll(names);
        }
        return this;
    }

    /** Rewrites active {@code const <type> NAME = value;} declarations. */
    public Preprocessor overrideConst(String name, String value) {
        if (name != null && value != null) {
            constOverrides.put(name, value.trim());
        }
        return this;
    }

    /** Evaluates an OptiFine/Iris property condition using preprocessor rules. */
    public static boolean evaluateStatic(String expression, Map<String, String> defines) {
        Preprocessor preprocessor = new Preprocessor(null);
        preprocessor.defineAll(defines);
        return preprocessor.evaluateCondition(expression, "<properties>", 0) != 0;
    }

    public Preprocessor defineAll(Map<String, String> defines) {
        if (defines != null) {
            for (Map.Entry<String, String> entry : defines.entrySet()) {
                if (entry.getKey() != null && !entry.getKey().isBlank()) {
                    define(entry.getKey(), entry.getValue() == null ? "" : entry.getValue());
                }
            }
        }
        return this;
    }

    public boolean isDefined(String name) {
        return macros.containsKey(name);
    }

    public PreprocessedSource process(String entryPath) {
        this.entryFile = PackSource.normalize(entryPath);
        this.includedFiles.clear();
        this.outputTargets.clear();
        String raw = readFile(this.entryFile);
        StringBuilder out = new StringBuilder(raw.length() + 256);
        processFile(this.entryFile, raw, out, new ArrayDeque<>(), 0);
        return new PreprocessedSource(entryFile, out.toString(), version, es,
                new LinkedHashSet<>(includedFiles), outputTargets);
    }

    private String readFile(String path) {
        try {
            String text = source.readString(path);
            if (text == null) {
                throw new ShaderCompileException("shader source not found: " + path, path, 0);
            }
            return text;
        } catch (IOException error) {
            throw new ShaderCompileException("could not read " + path + ": " + error.getMessage(), error);
        }
    }

    private void applyOutputTargetSpec(String specText, String directive) {
        if (specText == null) {
            return;
        }
        String spec = specText.replaceAll("\\s+", "");
        List<Integer> parsed = new ArrayList<>();
        boolean any = false;
        boolean drawBuffers = directive != null && directive.equalsIgnoreCase("DRAWBUFFERS");
        if (drawBuffers && !spec.contains(",")) {
            // Legacy OptiFine DRAWBUFFERS packs one hex digit per target
            // (e.g. "0123" -> 0, 1, 2, 3).
            for (int i = 0; i < spec.length(); i++) {
                char c = spec.charAt(i);
                if (Character.isDigit(c) || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F')) {
                    parsed.add(Character.digit(c, 16));
                    any = true;
                }
            }
        } else if (!spec.contains(",") && spec.length() > 1
                && spec.chars().allMatch(Character::isDigit)
                && Integer.parseInt(spec, 10) <= 15) {
            // RENDERTARGETS uses decimal indices; a bare "11" means colortex11.
            parsed.add(Integer.parseInt(spec, 10));
            any = true;
        } else {
            for (String part : spec.split(",")) {
                if (part.isEmpty()) continue;
                Integer target = parseTargetToken(part);
                if (target != null) {
                    parsed.add(target);
                    any = true;
                }
            }
        }
        if (any) {
            outputTargets.clear();
            outputTargets.addAll(parsed);
        }
    }

    private static Integer parseTargetToken(String part) {
        try {
            return Integer.parseInt(part, 10);
        } catch (NumberFormatException ignored) {
            try {
                return Integer.parseInt(part, 16);
            } catch (NumberFormatException ignoredToo) {
                return null;
            }
        }
    }

    private static final String TARGET_MARKER = "#crythst_rendertargets ";

    private void processFile(String file, String raw, StringBuilder out,
                             Deque<String> includeStack, int depth) {
        if (depth > MAX_INCLUDE_DEPTH) {
            throw new ShaderCompileException("include depth exceeded", file, 0);
        }
        if (includeStack.contains(file)) {
            throw new ShaderCompileException("recursive include of " + file, file, 0);
        }
        includedFiles.add(file);
        includeStack.push(file);
        try {
            String text = spliceAndStripComments(raw);
            String[] lines = text.split("\n", -1);
            Deque<Conditional> conditionals = new ArrayDeque<>();
            StringBuilder pending = new StringBuilder();
            for (int index = 0; index < lines.length; index++) {
                int lineNo = index + 1;
                String line = lines[index];
                String trimmed = line.strip();
                if (trimmed.startsWith("#crythst_rendertargets")) {
                    if (isActive(conditionals)) {
                        String marker = trimmed.substring("#crythst_rendertargets".length()).trim();
                        int colon = marker.indexOf(':');
                        if (colon > 0) {
                            applyOutputTargetSpec(marker.substring(colon + 1), marker.substring(0, colon));
                        } else {
                            applyOutputTargetSpec(marker, "RENDERTARGETS");
                        }
                    }
                    out.append('\n');
                    continue;
                }
                if (trimmed.startsWith("#")) {
                    flushPending(out, pending);
                    handleDirective(file, lineNo, trimmed.substring(1).strip(), out,
                            includeStack, depth, conditionals);
                    out.append('\n');
                    continue;
                }
                if (isActive(conditionals)) {
                    if (!trimmed.isEmpty()) {
                        String rewritten = applyConstOverrides(line);
                        pending.append(rewritten).append('\n');
                    }
                } else {
                    if (pending.length() == 0) {
                        out.append('\n');
                    }
                }
            }
            flushPending(out, pending);
            if (!conditionals.isEmpty()) {
                throw new ShaderCompileException("unterminated #if/#ifdef", file, lines.length);
            }
        } finally {
            includeStack.pop();
        }
    }

    private String applyConstOverrides(String line) {
        if (constOverrides.isEmpty() || !line.contains("const")) {
            return line;
        }
        String result = line;
        for (Map.Entry<String, String> entry : constOverrides.entrySet()) {
            Pattern pattern = Pattern.compile(
                    "(\\bconst\\s+(?:int|uint|float|bool|vec[234]|mat\\d)\\s+"
                            + Pattern.quote(entry.getKey()) + "\\s*=\\s*)([^;]+)(;)");
            Matcher matcher = pattern.matcher(result);
            if (matcher.find()) {
                result = matcher.replaceFirst(m -> Matcher.quoteReplacement(m.group(1))
                        + Matcher.quoteReplacement(entry.getValue()) + Matcher.quoteReplacement(m.group(3)));
            }
        }
        return result;
    }

    private void flushPending(StringBuilder out, StringBuilder pending) {
        if (pending.length() == 0) {
            return;
        }
        List<PpToken> expanded = expand(tokenize(pending.toString()), new HashSet<>());
        appendTokens(out, expanded);
        out.append('\n');
        pending.setLength(0);
    }

    private void handleDirective(String file, int lineNo, String directive, StringBuilder out,
                                 Deque<String> includeStack, int depth,
                                 Deque<Conditional> conditionals) {
        if (directive.isEmpty()) {
            return;
        }
        int space = indexOfWhitespace(directive);
        String command = (space < 0 ? directive : directive.substring(0, space)).toLowerCase(Locale.ROOT);
        String rest = space < 0 ? "" : directive.substring(space + 1).strip();
        boolean active = isActive(conditionals);
        switch (command) {
            case "ifdef", "ifndef", "if" -> {
                Conditional conditional = new Conditional();
                if (!active) {
                    conditional.parentActive = false;
                } else {
                    boolean condition = switch (command) {
                        case "ifdef" -> macros.containsKey(firstWord(rest));
                        case "ifndef" -> !macros.containsKey(firstWord(rest));
                        default -> evaluateCondition(rest, file, lineNo) != 0;
                    };
                    conditional.thisBranch = condition;
                    conditional.anyTaken = condition;
                    conditional.parentActive = true;
                }
                conditionals.push(conditional);
            }
            case "elif" -> {
                if (conditionals.isEmpty()) {
                    throw new ShaderCompileException("#elif without #if", file, lineNo);
                }
                Conditional conditional = conditionals.peek();
                if (conditional.parentActive && !conditional.anyTaken
                        && evaluateCondition(rest, file, lineNo) != 0) {
                    conditional.thisBranch = true;
                    conditional.anyTaken = true;
                } else {
                    conditional.thisBranch = false;
                }
            }
            case "else" -> {
                if (conditionals.isEmpty()) {
                    throw new ShaderCompileException("#else without #if", file, lineNo);
                }
                Conditional conditional = conditionals.peek();
                conditional.thisBranch = conditional.parentActive && !conditional.anyTaken;
                conditional.anyTaken = true;
            }
            case "endif" -> {
                if (conditionals.isEmpty()) {
                    throw new ShaderCompileException("#endif without #if", file, lineNo);
                }
                conditionals.pop();
            }
            default -> {
                if (!active) {
                    return;
                }
                switch (command) {
                    case "define" -> defineDirective(file, lineNo, rest);
                    case "undef" -> {
                        // Locked option macros ignore source #define (user
                        // configuration wins), but #undef inside settings.glsl
                        // is meaningful (for example PARALLAX is disabled when
                        // NORMAL_MAPPING is off).
                        String undefName = firstWord(rest);
                        macros.remove(undefName);
                    }
                    case "include", "moj_import" -> {
                        String requested = parseIncludePath(rest);
                        if (requested == null) {
                            throw new ShaderCompileException("malformed #" + command, file, lineNo);
                        }
                        String resolved = ShaderPack.resolveInclude(source, file, requested);
                        if (resolved == null) {
                            // Iris shader packs occasionally include optional helpers; fail loudly
                            // so the compiler status explains what happened.
                            throw new ShaderCompileException("include not found: " + requested, file, lineNo);
                        }
                        String raw = readFile(resolved);
                        processFile(resolved, raw, out, includeStack, depth + 1);
                    }
                    case "version" -> {
                        if (!versionSeen) {
                            parseVersion(rest);
                        }
                    }
                    case "extension", "pragma", "line", "nolog" -> {
                        // Accepted and ignored: the legacy feature is lowered by the IR layer.
                    }
                    case "error" -> throw new ShaderCompileException("#error " + rest, file, lineNo);
                    default -> {
                        // Unknown directives are ignored for forward compatibility.
                    }
                }
            }
        }
    }

    private void parseVersion(String rest) {
        versionSeen = true;
        String cleaned = rest.replaceAll("/\\*.*?\\*/", " ").strip();
        String[] parts = cleaned.split("\\s+");
        if (parts.length > 0) {
            try {
                version = Integer.parseInt(parts[0]);
            } catch (NumberFormatException ignored) {
                version = 120;
            }
        }
        for (int i = 1; i < parts.length; i++) {
            if (parts[i].equalsIgnoreCase("es")) {
                es = true;
            }
        }
    }

    private void defineDirective(String file, int lineNo, String rest) {
        if (rest.isEmpty()) {
            return;
        }
        int i = 0;
        while (i < rest.length() && isIdentPart(rest.charAt(i))) {
            i++;
        }
        if (i == 0) {
            throw new ShaderCompileException("missing macro name after #define", file, lineNo);
        }
        String name = rest.substring(0, i);
        if (lockedMacros.contains(name)) {
            return;
        }
        String remainder = rest.substring(i);
        List<String> params = null;
        boolean variadic = false;
        if (remainder.startsWith("(")) {
            int close = remainder.indexOf(')');
            if (close < 0) {
                throw new ShaderCompileException("unterminated macro parameter list for " + name, file, lineNo);
            }
            String paramText = remainder.substring(1, close).strip();
            params = new ArrayList<>();
            if (!paramText.isEmpty()) {
                for (String part : paramText.split(",")) {
                    String param = part.strip();
                    if (param.equals("...")) {
                        variadic = true;
                        params.add("__VA_ARGS__");
                    } else if (param.endsWith("...")) {
                        variadic = true;
                        params.add(param.substring(0, param.length() - 3).strip());
                    } else {
                        params.add(param);
                    }
                }
            }
            remainder = remainder.substring(close + 1);
        }
        List<PpToken> body = tokenize(remainder.strip());
        macros.put(name, new Macro(name, params, variadic, body));
    }

    private static String parseIncludePath(String rest) {
        String text = rest.strip();
        if (text.startsWith("\"")) {
            int end = text.indexOf('"', 1);
            return end > 0 ? text.substring(1, end) : null;
        }
        if (text.startsWith("<")) {
            int end = text.indexOf('>', 1);
            return end > 0 ? text.substring(1, end) : null;
        }
        // Plain path form used by some Iris packs.
        int space = indexOfWhitespace(text);
        return space < 0 ? (text.isEmpty() ? null : text) : text.substring(0, space);
    }

    private static String firstWord(String text) {
        String stripped = text.strip();
        int i = 0;
        while (i < stripped.length() && isIdentPart(stripped.charAt(i))) {
            i++;
        }
        return stripped.substring(0, i);
    }

    private static boolean isActive(Deque<Conditional> conditionals) {
        return conditionals.isEmpty() || conditionals.peek().isActive();
    }

    private static int indexOfWhitespace(String text) {
        for (int i = 0; i < text.length(); i++) {
            if (Character.isWhitespace(text.charAt(i))) {
                return i;
            }
        }
        return -1;
    }

    private static String spliceAndStripComments(String raw) {
        String text = raw.replace("\r\n", "\n").replace('\r', '\n');
        text = text.replaceAll("\\\\\n", "");
        StringBuilder out = new StringBuilder(text.length());
        int i = 0;
        int length = text.length();
        while (i < length) {
            char c = text.charAt(i);
            if (c == '"' || c == '\'') {
                char quote = c;
                out.append(c);
                i++;
                while (i < length) {
                    char d = text.charAt(i);
                    out.append(d);
                    i++;
                    if (d == '\\' && i < length) {
                        out.append(text.charAt(i));
                        i++;
                    } else if (d == quote) {
                        break;
                    }
                }
            } else if (c == '/' && i + 1 < length && text.charAt(i + 1) == '/') {
                i += 2;
                while (i < length && text.charAt(i) != '\n') {
                    i++;
                }
            } else if (c == '/' && i + 1 < length && text.charAt(i + 1) == '*') {
                i += 2;
                int commentStart = i;
                while (i < length) {
                    if (text.charAt(i) == '*' && i + 1 < length && text.charAt(i + 1) == '/') {
                        break;
                    }
                    i++;
                }
                String comment = text.substring(commentStart, Math.min(i, length));
                int commentNewlines = 0;
                for (int k = 0; k < comment.length(); k++) {
                    if (comment.charAt(k) == '\n') {
                        commentNewlines++;
                    }
                }
                Matcher matcher = TARGET_DIRECTIVE.matcher(comment);
                out.append(' ');
                if (matcher.find()) {
                    out.append('\n').append(TARGET_MARKER)
                            .append(matcher.group(1).toLowerCase(Locale.ROOT)).append(':')
                            .append(matcher.group(2).replaceAll("\\s+", "")).append('\n');
                } else {
                    for (int k = 0; k < commentNewlines; k++) {
                        out.append('\n');
                    }
                }
                if (i + 1 < length && text.charAt(i) == '*' && text.charAt(i + 1) == '/') {
                    i += 2;
                }
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }

    // ---- Macro expansion -------------------------------------------------

    private List<PpToken> expand(List<PpToken> tokens, Set<String> hidden) {
        List<PpToken> out = new ArrayList<>(tokens.size());
        int i = 0;
        while (i < tokens.size()) {
            PpToken token = tokens.get(i);
            Macro macro = token.type == PpType.IDENT ? macros.get(token.text) : null;
            if (macro == null || hidden.contains(macro.name)) {
                out.add(token);
                i++;
                continue;
            }
            if (macro.params == null) {
                Set<String> nextHidden = new HashSet<>(hidden);
                nextHidden.add(macro.name);
                List<PpToken> replacement = substitute(macro, List.of(), nextHidden);
                out.addAll(expand(replacement, nextHidden));
                i++;
                continue;
            }
            int open = i + 1;
            while (open < tokens.size() && tokens.get(open).type == PpType.SPACE) {
                open++;
            }
            if (open >= tokens.size() || !tokens.get(open).text.equals("(")) {
                out.add(token);
                i++;
                continue;
            }
            int depth = 0;
            List<List<PpToken>> args = new ArrayList<>();
            List<PpToken> currentArg = new ArrayList<>();
            int cursor = open + 1;
            boolean closed = false;
            while (cursor < tokens.size()) {
                PpToken t = tokens.get(cursor);
                if (t.type == PpType.SPACE) {
                    cursor++;
                    continue;
                }
                if (t.text.equals("(")) {
                    depth++;
                    currentArg.add(t);
                } else if (t.text.equals(")")) {
                    if (depth == 0) {
                        if (!currentArg.isEmpty() || !args.isEmpty()) {
                            args.add(currentArg);
                        }
                        closed = true;
                        cursor++;
                        break;
                    }
                    depth--;
                    currentArg.add(t);
                } else if (t.text.equals(",") && depth == 0) {
                    args.add(currentArg);
                    currentArg = new ArrayList<>();
                } else {
                    currentArg.add(t);
                }
                cursor++;
            }
            if (!closed) {
                out.add(token);
                i++;
                continue;
            }
            if (macro.params.isEmpty()) {
                args.clear();
            }
            // Variadic: fold extra arguments into the last parameter.
            if (macro.variadic && args.size() >= macro.params.size()) {
                List<PpToken> joined = new ArrayList<>();
                for (int a = macro.params.size() - 1; a < args.size(); a++) {
                    if (a > macro.params.size() - 1) {
                        PpToken comma = new PpToken(PpType.PUNCT, ",", false);
                        joined.add(comma);
                    }
                    joined.addAll(args.get(a));
                }
                while (args.size() >= macro.params.size()) {
                    args.removeLast();
                }
                args.add(joined);
            }
            List<PpToken> resolvedArgs = new ArrayList<>();
            Map<String, List<PpToken>> rawArgs = new HashMap<>();
            Map<String, List<PpToken>> expandedArgs = new HashMap<>();
            for (int p = 0; p < macro.params.size(); p++) {
                List<PpToken> arg = p < args.size() ? args.get(p) : List.of();
                rawArgs.put(macro.params.get(p), arg);
                expandedArgs.put(macro.params.get(p), expand(arg, hidden));
            }
            Set<String> nextHidden = new HashSet<>(hidden);
            nextHidden.add(macro.name);
            List<PpToken> replacement = substitute(macro, expandedArgs, rawArgs, nextHidden);
            out.addAll(expand(replacement, nextHidden));
            i = cursor;
        }
        return out;
    }

    private List<PpToken> substitute(Macro macro, List<List<PpToken>> unused,
                                     Set<String> hidden) {
        return substitute(macro, Map.of(), new HashMap<>(), hidden);
    }

    private List<PpToken> substitute(Macro macro, Map<String, List<PpToken>> expandedArgs,
                                     Map<String, List<PpToken>> rawArgs, Set<String> hidden) {
        List<PpToken> body = macro.body;
        List<PpToken> replaced = new ArrayList<>();
        for (int i = 0; i < body.size(); i++) {
            PpToken token = body.get(i);
            if (token.type == PpType.PUNCT && token.text.equals("#")
                    && i + 1 < body.size() && body.get(i + 1).type == PpType.IDENT
                    && rawArgs.containsKey(body.get(i + 1).text)) {
                StringBuilder literal = new StringBuilder("\"");
                List<PpToken> raw = rawArgs.get(body.get(i + 1).text);
                for (int r = 0; r < raw.size(); r++) {
                    if (r > 0) {
                        literal.append(' ');
                    }
                    String text = raw.get(r).text;
                    if (text.equals("\\") || text.equals("\"")) {
                        literal.append('\\');
                    }
                    literal.append(text);
                }
                literal.append('"');
                replaced.add(new PpToken(PpType.STRING, literal.toString(), token.spaceBefore));
                i++;
                continue;
            }
            if (token.type == PpType.IDENT && rawArgs.containsKey(token.text)) {
                boolean pasted = (i > 0 && body.get(i - 1).text.equals("##"))
                        || (i + 1 < body.size() && body.get(i + 1).text.equals("##"));
                List<PpToken> arg = pasted ? rawArgs.get(token.text)
                        : expandedArgs.getOrDefault(token.text, List.of());
                for (int a = 0; a < arg.size(); a++) {
                    PpToken copy = arg.get(a);
                    if (token.spaceBefore && a == 0) {
                        copy = new PpToken(copy.type, copy.text, true);
                    }
                    replaced.add(copy);
                }
                continue;
            }
            replaced.add(token);
        }
        // Token pasting.
        List<PpToken> pasted = new ArrayList<>();
        for (int i = 0; i < replaced.size(); i++) {
            PpToken token = replaced.get(i);
            if (token.type == PpType.PUNCT && token.text.equals("##")) {
                if (!pasted.isEmpty() && i + 1 < replaced.size()) {
                    PpToken left = pasted.removeLast();
                    PpToken right = replaced.get(i + 1);
                    List<PpToken> combined = tokenize(left.text + right.text);
                    for (PpToken c : combined) {
                        pasted.add(new PpToken(c.type, c.text, left.spaceBefore));
                    }
                    i++;
                }
                continue;
            }
            pasted.add(token);
        }
        return pasted;
    }

    // ---- Conditional expression evaluator -------------------------------

    private long evaluateCondition(String expression, String file, int line) {
        // Handle defined(NAME) / defined NAME before macro expansion.
        List<PpToken> tokens = tokenize(expression);
        List<PpToken> prepared = new ArrayList<>();
        for (int i = 0; i < tokens.size(); i++) {
            PpToken token = tokens.get(i);
            if (token.type == PpType.IDENT && token.text.equals("defined")) {
                int j = i + 1;
                while (j < tokens.size() && tokens.get(j).type == PpType.SPACE) {
                    j++;
                }
                boolean paren = j < tokens.size() && tokens.get(j).text.equals("(");
                if (paren) {
                    j++;
                }
                while (j < tokens.size() && tokens.get(j).type == PpType.SPACE) {
                    j++;
                }
                String name = j < tokens.size() ? tokens.get(j).text : "";
                if (paren) {
                    j++;
                    while (j < tokens.size() && tokens.get(j).type == PpType.SPACE) {
                        j++;
                    }
                    if (j < tokens.size() && tokens.get(j).text.equals(")")) {
                        j++;
                    }
                }
                prepared.add(new PpToken(PpType.NUMBER, macros.containsKey(name) ? "1" : "0", true));
                i = paren ? j - 1 : j;
            } else {
                prepared.add(token);
            }
        }
        List<PpToken> expanded = expand(prepared, new HashSet<>());
        // Remaining identifiers evaluate to 1 for true, 0 for false/unknown.
        List<PpToken> eval = new ArrayList<>();
        for (PpToken token : expanded) {
            if (token.type == PpType.SPACE) {
                continue;
            }
            if (token.type == PpType.IDENT) {
                String lower = token.text.toLowerCase(Locale.ROOT);
                String value = lower.equals("true") ? "1" : "0";
                eval.add(new PpToken(PpType.NUMBER, value, token.spaceBefore));
            } else {
                eval.add(token);
            }
        }
        ConditionParser parser = new ConditionParser(eval, file, line);
        double result = parser.parseTernary();
        if (!parser.atEnd()) {
            throw new ShaderCompileException("unexpected token in #if expression: "
                    + parser.peek().text, file, line);
        }
        return result != 0.0 ? 1L : 0L;
    }

    private static final class ConditionParser {
        private final List<PpToken> tokens;
        private final String file;
        private final int line;
        private int index;

        ConditionParser(List<PpToken> tokens, String file, int line) {
            this.tokens = tokens;
            this.file = file;
            this.line = line;
        }

        boolean atEnd() {
            return index >= tokens.size();
        }

        PpToken peek() {
            return tokens.get(index);
        }

        boolean match(String text) {
            if (!atEnd() && tokens.get(index).text.equals(text)) {
                index++;
                return true;
            }
            return false;
        }

        double parseTernary() {
            double condition = parseBinary(0);
            if (match("?")) {
                double a = parseTernary();
                expect(":");
                double b = parseTernary();
                return condition != 0.0 ? a : b;
            }
            return condition;
        }

        void expect(String text) {
            if (!match(text)) {
                throw new ShaderCompileException("expected '" + text + "' in #if expression", file, line);
            }
        }

        double parseBinary(int minPrecedence) {
            double left = parseUnary();
            while (!atEnd()) {
                String op = peek().text;
                int precedence = precedence(op);
                if (precedence < minPrecedence) {
                    break;
                }
                index++;
                double right = parseBinary(precedence + 1);
                left = apply(op, left, right);
            }
            return left;
        }

        double parseUnary() {
            if (match("!")) {
                return parseUnary() == 0.0 ? 1.0 : 0.0;
            }
            if (match("~")) {
                return ~(long) parseUnary();
            }
            if (match("-")) {
                return -parseUnary();
            }
            if (match("+")) {
                return parseUnary();
            }
            if (match("(")) {
                double value = parseTernary();
                expect(")");
                return value;
            }
            if (atEnd()) {
                throw new ShaderCompileException("unexpected end of #if expression", file, line);
            }
            String text = tokens.get(index++).text;
            try {
                String cleaned = text.replaceAll("[uUlLfF]+$", "");
                if (cleaned.startsWith("0x") || cleaned.startsWith("0X")) {
                    return Long.parseLong(cleaned.substring(2), 16);
                }
                if (cleaned.startsWith("0b") || cleaned.startsWith("0B")) {
                    return Long.parseLong(cleaned.substring(2), 2);
                }
                if (cleaned.contains(".") || cleaned.contains("e") || cleaned.contains("E")) {
                    return Double.parseDouble(cleaned);
                }
                return Long.parseLong(cleaned);
            } catch (NumberFormatException error) {
                throw new ShaderCompileException("invalid number '" + text + "' in #if expression", file, line);
            }
        }

        static int precedence(String op) {
            return switch (op) {
                case "||" -> 1;
                case "&&" -> 2;
                case "|" -> 3;
                case "^" -> 4;
                case "&" -> 5;
                case "==", "!=" -> 6;
                case "<", "<=", ">", ">=" -> 7;
                case "<<", ">>" -> 8;
                case "+", "-" -> 9;
                case "*", "/", "%" -> 10;
                default -> -1;
            };
        }

        static double apply(String op, double a, double b) {
            long la = (long) a;
            long lb = (long) b;
            return switch (op) {
                case "||" -> (a != 0.0 || b != 0.0) ? 1.0 : 0.0;
                case "&&" -> (a != 0.0 && b != 0.0) ? 1.0 : 0.0;
                case "|" -> la | lb;
                case "^" -> la ^ lb;
                case "&" -> la & lb;
                case "==" -> a == b ? 1.0 : 0.0;
                case "!=" -> a != b ? 1.0 : 0.0;
                case "<" -> a < b ? 1.0 : 0.0;
                case "<=" -> a <= b ? 1.0 : 0.0;
                case ">" -> a > b ? 1.0 : 0.0;
                case ">=" -> a >= b ? 1.0 : 0.0;
                case "<<" -> la << lb;
                case ">>" -> la >> lb;
                case "+" -> a + b;
                case "-" -> a - b;
                case "*" -> a * b;
                case "/" -> b == 0.0 ? 0.0 : a / b;
                case "%" -> b == 0.0 ? 0.0 : a % b;
                default -> 0.0;
            };
        }
    }

    // ---- Tokens ----------------------------------------------------------

    private enum PpType { IDENT, NUMBER, STRING, PUNCT, SPACE }

    private record PpToken(PpType type, String text, boolean spaceBefore) {
    }

    private static boolean isIdentStart(char c) {
        return Character.isLetter(c) || c == '_';
    }

    private static boolean isIdentPart(char c) {
        return Character.isLetterOrDigit(c) || c == '_';
    }

    private static List<PpToken> tokenize(String text) {
        List<PpToken> tokens = new ArrayList<>();
        int i = 0;
        int length = text.length();
        boolean space = false;
        while (i < length) {
            char c = text.charAt(i);
            if (Character.isWhitespace(c)) {
                space = true;
                i++;
                continue;
            }
            int start = i;
            PpType type;
            if (isIdentStart(c)) {
                i++;
                while (i < length && isIdentPart(text.charAt(i))) {
                    i++;
                }
                type = PpType.IDENT;
            } else if (Character.isDigit(c) || (c == '.' && i + 1 < length && Character.isDigit(text.charAt(i + 1)))) {
                i++;
                while (i < length) {
                    char d = text.charAt(i);
                    if (Character.isLetterOrDigit(d) || d == '.' || d == '_') {
                        i++;
                    } else if ((d == '+' || d == '-') && i > start
                            && (text.charAt(i - 1) == 'e' || text.charAt(i - 1) == 'E'
                            || text.charAt(i - 1) == 'p' || text.charAt(i - 1) == 'P')) {
                        i++;
                    } else {
                        break;
                    }
                }
                type = PpType.NUMBER;
            } else if (c == '"') {
                i++;
                while (i < length) {
                    char d = text.charAt(i++);
                    if (d == '\\' && i < length) {
                        i++;
                    } else if (d == '"') {
                        break;
                    }
                }
                type = PpType.STRING;
            } else {
                // Multi-character punctuators used by GLSL / macros.
                String two = i + 1 < length ? text.substring(i, i + 2) : "";
                String three = i + 2 < length ? text.substring(i, i + 3) : "";
                if (three.equals("<<=") || three.equals(">>=")) {
                    i += 3;
                } else if (Set.of("++", "--", "<<", ">>", "<=", ">=", "==", "!=",
                        "&&", "||", "^^", "+=", "-=", "*=", "/=", "%=", "&=", "|=", "^=",
                        "##").contains(two)) {
                    i += 2;
                } else {
                    i++;
                }
                type = PpType.PUNCT;
            }
            tokens.add(new PpToken(type, text.substring(start, i), space));
            space = false;
        }
        return tokens;
    }

    private static void appendTokens(StringBuilder out, List<PpToken> tokens) {
        boolean first = true;
        for (PpToken token : tokens) {
            if (token.type == PpType.SPACE) {
                continue;
            }
            if (!first) {
                out.append(' ');
            }
            out.append(token.text);
            first = false;
        }
    }

    private static final class Macro {
        final String name;
        final List<String> params;
        final boolean variadic;
        final List<PpToken> body;

        Macro(String name, List<String> params, boolean variadic, List<PpToken> body) {
            this.name = name;
            this.params = params;
            this.variadic = variadic;
            this.body = body;
        }

        static Macro object(String name, List<PpToken> body) {
            return new Macro(name, null, false, body);
        }
    }

    private static final class Conditional {
        boolean parentActive = true;
        boolean thisBranch = false;
        boolean anyTaken = false;

        boolean isActive() {
            return parentActive && thisBranch;
        }
    }
}
