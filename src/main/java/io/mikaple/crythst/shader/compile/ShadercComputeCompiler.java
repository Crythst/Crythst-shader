package io.mikaple.crythst.shader.compile;

import io.mikaple.crythst.shader.lang.ShaderCompileException;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.Shaderc;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Standalone GLSL compute shader compiler backed by the LWJGL Shaderc
 * bindings that ship with Minecraft.
 *
 * <p>The input is the output of {@link io.mikaple.crythst.shader.lang.Preprocessor}
 * (macros and includes already expanded, {@code #version}/{@code #extension}
 * stripped). The source is rewritten for Vulkan GLSL:</p>
 * <ul>
 *     <li>Loose uniforms are collected into an anonymous std140 uniform block
 *     ({@code CrythstUniforms}) at {@code set = 0, binding = 0}.</li>
 *     <li>Every opaque resource, uniform block and storage block receives an
 *     explicit {@code set = 0, binding = N}. If the loose uniform block is
 *     present it reserves binding 0 and resource bindings start at 1;
 *     otherwise resource bindings start at 0.</li>
 * </ul>
 */
public final class ShadercComputeCompiler {
    public enum ResourceKind {
        UNIFORM_BUFFER, STORAGE_BUFFER, COMBINED_SAMPLER, STORAGE_IMAGE
    }

    public record Resource(String name, ResourceKind kind, int binding, String glslType) {
    }

    public record Result(
            byte[] spirv,
            int localSizeX, int localSizeY, int localSizeZ,
            List<Resource> resources,
            int uniformBlockBinding, int uniformBlockSize,
            Map<String, Integer> uniformOffsets, Map<String, String> uniformTypes,
            Float workGroupsRelativeX, Float workGroupsRelativeY,
            Integer workGroupsX, Integer workGroupsY, Integer workGroupsZ,
            List<Integer> outputTargets,
            String rewrittenSource) {
    }

    private static final String UNIFORM_BLOCK_NAME = "CrythstUniforms";
    private static final int UNIFORM_BLOCK_BINDING = 0;

    private ShadercComputeCompiler() {
    }

    /**
     * Rewrites, compiles and reflects one preprocessed compute shader.
     *
     * @param programName        name used in shaderc diagnostics / OpSource
     * @param preprocessedSource preprocessed GLSL body without #version
     * @param extensionLines     {@code #extension ...} lines to prepend (with or
     *                           without the leading {@code #extension} keyword)
     */
    public static Result compile(String programName, String preprocessedSource,
                                 List<String> extensionLines) {
        String name = programName == null || programName.isBlank() ? "compute" : programName;
        String body = preprocessedSource == null ? "" : preprocessedSource;
        Rewrite rewrite = rewrite(body, extensionLines);
        LocalSize sourceLocalSize = parseLocalSize(rewrite.source);
        byte[] spirv = compileWithShaderc(name, rewrite.source);
        SpirvInfo info = parseSpirv(spirv, rewrite.declaredResources);

        int localX = 1;
        int localY = 1;
        int localZ = 1;
        if (info.localSize != null) {
            localX = info.localSize[0];
            localY = info.localSize[1];
            localZ = info.localSize[2];
            if (sourceLocalSize != null
                    && (sourceLocalSize.x != localX || sourceLocalSize.y != localY
                    || sourceLocalSize.z != localZ)) {
                throw new ShaderCompileException(name + ": local workgroup size mismatch between source ("
                        + sourceLocalSize.x + "x" + sourceLocalSize.y + "x" + sourceLocalSize.z
                        + ") and SPIR-V (" + localX + "x" + localY + "x" + localZ + ")");
            }
        } else if (sourceLocalSize != null) {
            localX = sourceLocalSize.x;
            localY = sourceLocalSize.y;
            localZ = sourceLocalSize.z;
        }

        List<Resource> resources = new ArrayList<>(info.resources);
        resources.sort((a, b) -> {
            int byBinding = Integer.compare(a.binding(), b.binding());
            if (byBinding != 0) {
                return byBinding;
            }
            int byName = a.name().compareTo(b.name());
            if (byName != 0) {
                return byName;
            }
            return Integer.compare(a.kind().ordinal(), b.kind().ordinal());
        });

        Float workGroupsRelativeX = null;
        Float workGroupsRelativeY = null;
        float[] workGroupsRender = parseWorkGroupsRender(rewrite.source);
        if (workGroupsRender != null) {
            workGroupsRelativeX = workGroupsRender[0];
            workGroupsRelativeY = workGroupsRender[1];
        }
        int[] workGroups = parseWorkGroups(rewrite.source);
        Integer workGroupsX = workGroups == null ? null : workGroups[0];
        Integer workGroupsY = workGroups == null ? null : workGroups[1];
        Integer workGroupsZ = workGroups == null ? null : workGroups[2];

        List<Integer> targets = parseOutputTargets(body);

        return new Result(
                spirv,
                localX, localY, localZ,
                Collections.unmodifiableList(resources),
                rewrite.uniformBlockBinding,
                rewrite.uniformBlockSize,
                Collections.unmodifiableMap(rewrite.uniformOffsets),
                Collections.unmodifiableMap(rewrite.uniformTypes),
                workGroupsRelativeX, workGroupsRelativeY,
                workGroupsX, workGroupsY, workGroupsZ,
                Collections.unmodifiableList(targets),
                rewrite.source);
    }

    // ------------------------------------------------------------------
    // GLSL rewriting
    // ------------------------------------------------------------------

    private static final class Rewrite {
        String source;
        int uniformBlockBinding = -1;
        int uniformBlockSize;
        Map<String, Integer> uniformOffsets = new LinkedHashMap<>();
        Map<String, String> uniformTypes = new LinkedHashMap<>();
        Map<Integer, Resource> declaredResources = new LinkedHashMap<>();
    }

    private record Token(String text, int start, int end) {
    }

    private record SourceEdit(int start, int end, String replacement) {
    }

    private record ParsedUniform(String name, String baseType, List<Integer> dims) {
        String typeName() {
            StringBuilder sb = new StringBuilder(baseType);
            for (int dim : dims) {
                sb.append('[').append(dim).append(']');
            }
            return sb.toString();
        }
    }

    private enum ItemKind {
        LOOSE_UNIFORM, OPAQUE_SAMPLER, OPAQUE_IMAGE, STORAGE_BLOCK, UNIFORM_BLOCK, OTHER
    }

    private static final class ParsedItem {
        final int startToken;
        final int endToken;
        ItemKind kind = ItemKind.OTHER;
        int keywordToken = -1;
        int typeToken = -1;
        String typeName;
        String declaredName;
        List<ParsedUniform> uniforms = new ArrayList<>();
        int layoutStart = -1;
        int layoutEnd = -1;
        int originalBinding = -1;
        List<String> layoutEntries = new ArrayList<>();
        boolean hasMemoryLayout;
        List<List<Token>> declarators = new ArrayList<>();

        ParsedItem(int startToken, int endToken) {
            this.startToken = startToken;
            this.endToken = endToken;
        }
    }

    private static final String SMOOTHSTEP_HELPERS = """
            float crythst_smoothstep(float e0, float e1, float x) {
                float t = clamp((x - e0) / (e1 - e0), 0.0, 1.0);
                return t * t * (3.0 - 2.0 * t);
            }
            vec2 crythst_smoothstep(vec2 e0, vec2 e1, vec2 x) {
                vec2 t = clamp((x - e0) / (e1 - e0), vec2(0.0), vec2(1.0));
                return t * t * (vec2(3.0) - vec2(2.0) * t);
            }
            vec3 crythst_smoothstep(vec3 e0, vec3 e1, vec3 x) {
                vec3 t = clamp((x - e0) / (e1 - e0), vec3(0.0), vec3(1.0));
                return t * t * (vec3(3.0) - vec3(2.0) * t);
            }
            vec4 crythst_smoothstep(vec4 e0, vec4 e1, vec4 x) {
                vec4 t = clamp((x - e0) / (e1 - e0), vec4(0.0), vec4(1.0));
                return t * t * (vec4(3.0) - vec4(2.0) * t);
            }
            vec2 crythst_smoothstep(float e0, float e1, vec2 x) {
                return crythst_smoothstep(vec2(e0), vec2(e1), x);
            }
            vec3 crythst_smoothstep(float e0, float e1, vec3 x) {
                return crythst_smoothstep(vec3(e0), vec3(e1), x);
            }
            vec4 crythst_smoothstep(float e0, float e1, vec4 x) {
                return crythst_smoothstep(vec4(e0), vec4(e1), x);
            }
            """;

    private static Rewrite rewrite(String rawBody, List<String> extensionLines) {
        String body = renameSmoothstep(renameShadowedBuiltinFunctions(rawBody));
        List<Token> tokens = tokenize(body);
        List<ParsedItem> items = scanTopLevelItems(tokens);
        Set<String> seenUniforms = new HashSet<>();
        List<ParsedUniform> orderedUniforms = new ArrayList<>();

        for (ParsedItem item : items) {
            classifyItem(tokens, item);
            if (item.kind == ItemKind.LOOSE_UNIFORM) {
                parseLooseUniform(tokens, item);
                for (ParsedUniform uniform : item.uniforms) {
                    if (seenUniforms.add(uniform.name)) {
                        orderedUniforms.add(uniform);
                    }
                }
            } else if (item.kind == ItemKind.OPAQUE_SAMPLER || item.kind == ItemKind.OPAQUE_IMAGE
                    || item.kind == ItemKind.STORAGE_BLOCK || item.kind == ItemKind.UNIFORM_BLOCK) {
                parseLayoutAndDeclarators(tokens, item);
            }
        }

        Rewrite result = new Rewrite();
        boolean hasUniformBlock = !orderedUniforms.isEmpty();
        Set<Integer> usedBindings = new HashSet<>();
        Map<ParsedItem, Integer> itemBindings = new java.util.IdentityHashMap<>();
        // Preserve explicit bindings on buffer/uniform blocks first so that
        // pack SSBO indices (bufferObject.N) stay aligned with bindings.
        for (ParsedItem item : items) {
            if ((item.kind == ItemKind.STORAGE_BLOCK || item.kind == ItemKind.UNIFORM_BLOCK)
                    && item.originalBinding >= 0 && usedBindings.add(item.originalBinding)) {
                itemBindings.put(item, item.originalBinding);
            }
        }
        if (hasUniformBlock) {
            int uniformBinding = 0;
            while (usedBindings.contains(uniformBinding)) {
                uniformBinding++;
            }
            usedBindings.add(uniformBinding);
            result.uniformBlockBinding = uniformBinding;
            result.declaredResources.put(uniformBinding,
                    new Resource(UNIFORM_BLOCK_NAME, ResourceKind.UNIFORM_BUFFER,
                            uniformBinding, "uniform"));
        }
        int[] nextBinding = new int[]{0};
        java.util.function.IntSupplier allocator = () -> {
            while (usedBindings.contains(nextBinding[0])) {
                nextBinding[0]++;
            }
            int value = nextBinding[0]++;
            usedBindings.add(value);
            return value;
        };

        List<SourceEdit> edits = new ArrayList<>();
        addNonConstantGlobalConstEdits(tokens, edits);
        for (ParsedItem item : items) {
            switch (item.kind) {
                case LOOSE_UNIFORM -> {
                    int start = tokens.get(item.startToken).start;
                    int end = tokens.get(item.endToken - 1).end;
                    edits.add(new SourceEdit(start, end, ""));
                }
                case OPAQUE_SAMPLER, OPAQUE_IMAGE -> {
                    int binding = allocator.getAsInt();
                    boolean isImage = item.kind == ItemKind.OPAQUE_IMAGE;
                    ResourceKind resourceKind = isImage
                            ? ResourceKind.STORAGE_IMAGE : ResourceKind.COMBINED_SAMPLER;
                    List<String> entries = preservedLayoutEntries(item);
                    String layout = buildLayout(entries, null, binding);
                    if (item.declarators.size() <= 1) {
                        result.declaredResources.put(binding,
                                new Resource(item.declaredName, resourceKind, binding, item.typeName));
                        addLayoutEdit(tokens, item, layout, edits);
                    } else {
                        // Multiple declarators need distinct bindings; rewrite each separately.
                        String prefix = joinTokensSkippingLayout(tokens, item.startToken,
                                item.typeToken + 1, item.layoutStart, item.layoutEnd);
                        StringBuilder rebuilt = new StringBuilder();
                        int declaratorBinding = binding;
                        for (int i = 0; i < item.declarators.size(); i++) {
                            List<Token> declarator = item.declarators.get(i);
                            if (i > 0) {
                                declaratorBinding = allocator.getAsInt();
                                rebuilt.append('\n');
                            }
                            String declaratorName = firstIdentifier(declarator);
                            result.declaredResources.put(declaratorBinding,
                                    new Resource(declaratorName, resourceKind, declaratorBinding, item.typeName));
                            String declLayout = buildLayout(entries, null, declaratorBinding);
                            rebuilt.append(declLayout).append(' ').append(prefix).append(' ')
                                    .append(joinTokenTexts(declarator)).append(" ;");
                        }
                        int start = tokens.get(item.startToken).start;
                        int end = tokens.get(item.endToken - 1).end;
                        edits.add(new SourceEdit(start, end, rebuilt.toString()));
                    }
                }
                case STORAGE_BLOCK, UNIFORM_BLOCK -> {
                    Integer existing = itemBindings.get(item);
                    int binding = existing != null ? existing : allocator.getAsInt();
                    String memory = item.kind == ItemKind.STORAGE_BLOCK ? "std430" : "std140";
                    ResourceKind resourceKind = item.kind == ItemKind.STORAGE_BLOCK
                            ? ResourceKind.STORAGE_BUFFER : ResourceKind.UNIFORM_BUFFER;
                    String glslType = item.kind == ItemKind.STORAGE_BLOCK ? "buffer" : "uniform";
                    result.declaredResources.put(binding,
                            new Resource(item.declaredName, resourceKind, binding, glslType));
                    List<String> entries = preservedLayoutEntries(item);
                    String layout = buildLayout(entries, memory, binding);
                    addLayoutEdit(tokens, item, layout, edits);
                }
                default -> {
                }
            }
        }

        edits.sort((a, b) -> Integer.compare(b.start, a.start));
        StringBuilder rewrittenBody = new StringBuilder(body);
        for (SourceEdit edit : edits) {
            rewrittenBody.replace(edit.start, edit.end, edit.replacement);
        }

        StringBuilder source = new StringBuilder(body.length() + 512);
        source.append("#version 460 core\n");
        appendExtensionLines(source, extensionLines);
        if (hasUniformBlock) {
            source.append(emitUniformBlock(orderedUniforms, result));
        }
        if (body.contains("crythst_smoothstep")) {
            source.append(SMOOTHSTEP_HELPERS);
        }
        source.append(rewrittenBody);
        result.source = source.toString();
        return result;
    }

    /**
     * glslang rejects user functions that redefine a built-in with the exact
     * same signature ("overloaded functions must have the same parameter
     * precision qualifiers"). Revelation's shared math library defines
     * {@code vec3 refract(vec3, vec3, float)}, which hits this check under the
     * Vulkan environment even though desktop GL accepts it. Rename that
     * user-defined function (and its call sites) out of the built-in name.
     */
    private static String renameShadowedBuiltinFunctions(String body) {
        if (!body.contains("refract")) {
            return body;
        }
        List<Token> tokens = tokenize(body);
        List<ParsedItem> items = scanTopLevelItems(tokens);
        boolean definesRefract = false;
        for (ParsedItem item : items) {
            int brace = -1;
            for (int i = item.startToken; i < item.endToken; i++) {
                if (tokens.get(i).text.equals("{")) {
                    brace = i;
                    break;
                }
            }
            if (brace < 0) {
                continue;
            }
            // Function definition: find the identifier immediately before '('.
            for (int i = item.startToken + 1; i < brace; i++) {
                if (tokens.get(i).text.equals("(")) {
                    String name = tokens.get(i - 1).text;
                    if (name.equals("refract")) {
                        definesRefract = true;
                    }
                    break;
                }
            }
            if (definesRefract) {
                break;
            }
        }
        if (!definesRefract) {
            return body;
        }
        StringBuilder out = new StringBuilder(body.length() + 32);
        int cursor = 0;
        for (Token token : tokens) {
            if (token.text.equals("refract")) {
                out.append(body, cursor, token.start).append("crythst_refract");
                cursor = token.end;
            }
        }
        if (cursor == 0) {
            return body;
        }
        out.append(body, cursor, body.length());
        return out.toString();
    }

    /**
     * Vulkan drivers disagree on smoothstep with edge0 > edge1 (SPIR-V declares
     * it undefined). Shader packs use reversed edges intentionally, so route
     * every call through an explicit clamp-based implementation.
     */
    /**
     * glslang rejects global const declarations initialized with transpose()
     * (or inverse()) as non-constant, although desktop GL drivers accept them
     * and several shader packs rely on them. Demote such declarations to
     * ordinary globals, which glslang initializes at the start of main().
     */
    private static void addNonConstantGlobalConstEdits(List<Token> tokens, List<SourceEdit> edits) {
        int braceDepth = 0;
        for (int i = 0; i < tokens.size(); i++) {
            String text = tokens.get(i).text;
            if (text.equals("{")) {
                braceDepth++;
                continue;
            }
            if (text.equals("}")) {
                braceDepth = Math.max(0, braceDepth - 1);
                continue;
            }
            if (braceDepth != 0 || !text.equals("const")) {
                continue;
            }
            int depth = 0;
            boolean nonConstant = false;
            int end = -1;
            for (int j = i + 1; j < tokens.size(); j++) {
                String t = tokens.get(j).text;
                if (t.equals("(")) {
                    depth++;
                } else if (t.equals(")")) {
                    depth = Math.max(0, depth - 1);
                } else if (t.equals(";") && depth == 0) {
                    end = j;
                    break;
                } else if ((t.equals("transpose") || t.equals("inverse"))
                        && j + 1 < tokens.size() && tokens.get(j + 1).text.equals("(")) {
                    nonConstant = true;
                }
            }
            if (end < 0) {
                break;
            }
            if (nonConstant) {
                Token constToken = tokens.get(i);
                edits.add(new SourceEdit(constToken.start, constToken.end, ""));
            }
            i = end;
        }
    }

    private static String renameSmoothstep(String body) {
        if (body == null || !body.contains("smoothstep")) {
            return body;
        }
        List<Token> tokens = tokenize(body);
        StringBuilder out = new StringBuilder(body.length() + 32);
        int cursor = 0;
        boolean changed = false;
        for (Token token : tokens) {
            if (token.text.equals("smoothstep")) {
                out.append(body, cursor, token.start).append("crythst_smoothstep");
                cursor = token.end;
                changed = true;
            }
        }
        if (!changed) {
            return body;
        }
        out.append(body, cursor, body.length());
        return out.toString();
    }

    private static void appendExtensionLines(StringBuilder out, List<String> extensionLines) {
        if (extensionLines == null) {
            return;
        }
        Set<String> seen = new HashSet<>();
        for (String raw : extensionLines) {
            if (raw == null) {
                continue;
            }
            String line = raw.strip();
            if (line.isEmpty()) {
                continue;
            }
            if (!line.startsWith("#")) {
                line = "#extension " + line;
            } else if (!line.startsWith("#extension")) {
                continue;
            }
            if (seen.add(line)) {
                out.append(line).append('\n');
            }
        }
    }

    private static String emitUniformBlock(List<ParsedUniform> uniforms, Rewrite result) {
        List<TypeLayout> layouts = new ArrayList<>();
        int offset = 0;
        int maxAlign = 16;
        for (ParsedUniform uniform : uniforms) {
            TypeLayout layout = layoutOf(uniform.baseType, uniform.dims);
            int align = layout.align;
            offset = roundUp(offset, align);
            maxAlign = Math.max(maxAlign, align);
            result.uniformOffsets.put(uniform.name, offset);
            result.uniformTypes.put(uniform.name, uniform.typeName());
            layouts.add(layout);
            offset += layout.size;
        }
        result.uniformBlockSize = roundUp(offset, maxAlign);

        StringBuilder out = new StringBuilder();
        out.append("layout(std140, set = 0, binding = ").append(result.uniformBlockBinding)
                .append(") uniform ").append(UNIFORM_BLOCK_NAME).append(" {\n");
        for (int i = 0; i < uniforms.size(); i++) {
            ParsedUniform uniform = uniforms.get(i);
            int memberOffset = result.uniformOffsets.get(uniform.name);
            out.append("    layout(offset = ").append(memberOffset).append(") ")
                    .append(uniform.baseType).append(' ').append(uniform.name);
            for (int dim : uniform.dims) {
                out.append('[').append(dim).append(']');
            }
            out.append(";\n");
        }
        out.append("};\n");
        return out.toString();
    }

    // ---- Layout calculation (std140) ----

    private record TypeLayout(int align, int size) {
    }

    private static TypeLayout layoutOf(String baseType, List<Integer> dims) {
        TypeLayout base = baseLayout(baseType);
        if (dims.isEmpty()) {
            return base;
        }
        // dims are ordered outermost-first; recursively compute inner array/type.
        int stride = roundUp(layoutOf(baseType, dims.subList(1, dims.size())).size,
                Math.max(16, layoutOf(baseType, dims.subList(1, dims.size())).align));
        int size = Math.max(0, dims.get(0)) * stride;
        return new TypeLayout(Math.max(16, layoutOf(baseType, dims.subList(1, dims.size())).align), size);
    }

    private static TypeLayout baseLayout(String baseType) {
        return switch (baseType) {
            case "float", "int", "uint", "bool", "atomic_uint" -> new TypeLayout(4, 4);
            case "double" -> new TypeLayout(8, 8);
            case "vec2", "ivec2", "uvec2", "bvec2" -> new TypeLayout(8, 8);
            case "vec3", "ivec3", "uvec3", "bvec3" -> new TypeLayout(16, 12);
            case "vec4", "ivec4", "uvec4", "bvec4" -> new TypeLayout(16, 16);
            case "dvec2" -> new TypeLayout(16, 16);
            case "dvec3" -> new TypeLayout(32, 24);
            case "dvec4" -> new TypeLayout(32, 32);
            case "mat2", "mat2x2" -> new TypeLayout(16, 32);
            case "mat3", "mat3x3" -> new TypeLayout(16, 48);
            case "mat4", "mat4x4" -> new TypeLayout(16, 64);
            case "mat2x3" -> new TypeLayout(16, 32);
            case "mat2x4" -> new TypeLayout(16, 32);
            case "mat3x2" -> new TypeLayout(16, 48);
            case "mat3x4" -> new TypeLayout(16, 48);
            case "mat4x2" -> new TypeLayout(16, 64);
            case "mat4x3" -> new TypeLayout(16, 64);
            case "dmat2", "dmat2x2" -> new TypeLayout(16, 32);
            case "dmat3", "dmat3x3" -> new TypeLayout(32, 96);
            case "dmat4", "dmat4x4" -> new TypeLayout(32, 128);
            case "dmat2x3" -> new TypeLayout(16, 32);
            case "dmat2x4" -> new TypeLayout(16, 32);
            case "dmat3x2" -> new TypeLayout(32, 96);
            case "dmat3x4" -> new TypeLayout(32, 96);
            case "dmat4x2" -> new TypeLayout(32, 128);
            case "dmat4x3" -> new TypeLayout(32, 128);
            default -> throw new ShaderCompileException("unsupported loose uniform type: " + baseType);
        };
    }

    private static int roundUp(int value, int alignment) {
        return (value + alignment - 1) / alignment * alignment;
    }

    // ---- Token scanning / classification ----

    private static List<Token> tokenize(String source) {
        List<Token> tokens = new ArrayList<>();
        int i = 0;
        int n = source.length();
        while (i < n) {
            char c = source.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
                continue;
            }
            if (c == '/' && i + 1 < n && source.charAt(i + 1) == '/') {
                i += 2;
                while (i < n && source.charAt(i) != '\n') {
                    i++;
                }
                continue;
            }
            if (c == '/' && i + 1 < n && source.charAt(i + 1) == '*') {
                i += 2;
                while (i + 1 < n && !(source.charAt(i) == '*' && source.charAt(i + 1) == '/')) {
                    i++;
                }
                i = Math.min(n, i + 2);
                continue;
            }
            int start = i;
            if (isIdentStart(c)) {
                i++;
                while (i < n && isIdentPart(source.charAt(i))) {
                    i++;
                }
                tokens.add(new Token(source.substring(start, i), start, i));
            } else if (Character.isDigit(c)
                    || (c == '.' && i + 1 < n && Character.isDigit(source.charAt(i + 1)))) {
                i++;
                while (i < n) {
                    char d = source.charAt(i);
                    if (Character.isLetterOrDigit(d) || d == '.' || d == '_') {
                        i++;
                        if ((d == 'e' || d == 'E' || d == 'p' || d == 'P')
                                && i < n && (source.charAt(i) == '+' || source.charAt(i) == '-')) {
                            i++;
                        }
                    } else {
                        break;
                    }
                }
                tokens.add(new Token(source.substring(start, i), start, i));
            } else {
                i++;
                tokens.add(new Token(String.valueOf(c), start, i));
            }
        }
        return tokens;
    }

    private static boolean isIdentStart(char c) {
        return Character.isLetter(c) || c == '_';
    }

    private static boolean isIdentPart(char c) {
        return Character.isLetterOrDigit(c) || c == '_';
    }

    private static boolean isIdentifier(String text) {
        if (text == null || text.isEmpty() || !isIdentStart(text.charAt(0))) {
            return false;
        }
        for (int i = 1; i < text.length(); i++) {
            if (!isIdentPart(text.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private static List<ParsedItem> scanTopLevelItems(List<Token> tokens) {
        List<ParsedItem> items = new ArrayList<>();
        int n = tokens.size();
        int i = 0;
        while (i < n) {
            while (i < n && tokens.get(i).text.equals(";")) {
                i++;
            }
            if (i >= n) {
                break;
            }
            int start = i;
            int paren = 0;
            int bracket = 0;
            boolean done = false;
            while (i < n) {
                String t = tokens.get(i).text;
                if (t.equals("(")) {
                    paren++;
                } else if (t.equals(")")) {
                    paren--;
                } else if (t.equals("[")) {
                    bracket++;
                } else if (t.equals("]")) {
                    bracket--;
                } else if (t.equals("{") && paren == 0 && bracket == 0) {
                    int close = matchBrace(tokens, i);
                    int after = close + 1;
                    boolean declarationTail = after < n && (tokens.get(after).text.equals(";")
                            || (isIdentifier(tokens.get(after).text) && after + 1 < n
                            && tokens.get(after + 1).text.equals(";")));
                    if (declarationTail) {
                        int j = after;
                        while (j < n && !tokens.get(j).text.equals(";")) {
                            j++;
                        }
                        if (j < n) {
                            j++;
                        }
                        i = j;
                        items.add(new ParsedItem(start, i));
                        done = true;
                        break;
                    }
                    i = after;
                    items.add(new ParsedItem(start, i));
                    done = true;
                    break;
                } else if (t.equals(";") && paren == 0 && bracket == 0) {
                    i++;
                    items.add(new ParsedItem(start, i));
                    done = true;
                    break;
                }
                i++;
            }
            if (!done) {
                items.add(new ParsedItem(start, n));
                break;
            }
        }
        return items;
    }

    private static int matchBrace(List<Token> tokens, int openIndex) {
        int depth = 0;
        for (int i = openIndex; i < tokens.size(); i++) {
            String t = tokens.get(i).text;
            if (t.equals("{")) {
                depth++;
            } else if (t.equals("}")) {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return tokens.size() - 1;
    }

    private static void classifyItem(List<Token> tokens, ParsedItem item) {
        int firstBrace = -1;
        int keywordToken = -1;
        String keyword = null;
        for (int i = item.startToken; i < item.endToken; i++) {
            String t = tokens.get(i).text;
            if (t.equals("{") && firstBrace < 0) {
                firstBrace = i;
            }
            if ((t.equals("uniform") || t.equals("buffer")) && keywordToken < 0
                    && (firstBrace < 0 || i < firstBrace)) {
                keywordToken = i;
                keyword = t;
            }
        }
        if (firstBrace >= 0) {
            if (keyword != null && keywordToken < firstBrace) {
                if (keyword.equals("buffer")) {
                    item.kind = ItemKind.STORAGE_BLOCK;
                } else {
                    item.kind = ItemKind.UNIFORM_BLOCK;
                }
                item.keywordToken = keywordToken;
            }
            return;
        }
        if (keyword == null || !keyword.equals("uniform")) {
            return;
        }
        item.keywordToken = keywordToken;
        int typeIndex = keywordToken + 1;
        while (typeIndex < item.endToken && isPrecisionQualifier(tokens.get(typeIndex).text)) {
            typeIndex++;
        }
        if (typeIndex >= item.endToken) {
            return;
        }
        String type = tokens.get(typeIndex).text;
        if (isOpaqueType(type)) {
            item.kind = isImageType(type) ? ItemKind.OPAQUE_IMAGE : ItemKind.OPAQUE_SAMPLER;
            item.typeToken = typeIndex;
            item.typeName = type;
        } else if (isIdentifier(type)) {
            item.kind = ItemKind.LOOSE_UNIFORM;
            item.typeToken = typeIndex;
            item.typeName = type;
        }
    }

    private static boolean isPrecisionQualifier(String text) {
        return text.equals("lowp") || text.equals("mediump") || text.equals("highp") || text.equals("precise");
    }

    private static boolean isOpaqueType(String type) {
        return isSamplerType(type) || isImageType(type);
    }

    private static boolean isSamplerType(String type) {
        String core = type;
        if (core.startsWith("i") || core.startsWith("u")) {
            if (core.startsWith("isampler") || core.startsWith("usampler")) {
                core = core.substring(1);
            }
        }
        return core.startsWith("sampler");
    }

    private static boolean isImageType(String type) {
        String core = type;
        if (core.startsWith("iimage") || core.startsWith("uimage")) {
            core = core.substring(1);
        }
        return core.startsWith("image");
    }

    private static void parseLooseUniform(List<Token> tokens, ParsedItem item) {
        int p = item.typeToken + 1;
        List<Integer> prefixDims = new ArrayList<>();
        while (p < item.endToken && tokens.get(p).text.equals("[")) {
            int close = findMatching(tokens, p, "[", "]");
            prefixDims.add(parseArraySize(tokens, p + 1, close));
            p = close + 1;
        }
        while (p < item.endToken) {
            String t = tokens.get(p).text;
            if (t.equals(";")) {
                break;
            }
            if (!isIdentifier(t)) {
                p++;
                continue;
            }
            String name = t;
            p++;
            List<Integer> dims = new ArrayList<>(prefixDims);
            while (p < item.endToken && tokens.get(p).text.equals("[")) {
                int close = findMatching(tokens, p, "[", "]");
                dims.add(parseArraySize(tokens, p + 1, close));
                p = close + 1;
            }
            item.uniforms.add(new ParsedUniform(name, item.typeName, dims));
            if (item.declaredName == null) {
                item.declaredName = name;
            }
            // Skip optional initializer until the next top-level comma or semicolon.
            int paren = 0;
            int bracket = 0;
            while (p < item.endToken) {
                String s = tokens.get(p).text;
                if (s.equals("(")) {
                    paren++;
                } else if (s.equals(")")) {
                    paren--;
                } else if (s.equals("[")) {
                    bracket++;
                } else if (s.equals("]")) {
                    bracket--;
                } else if (paren == 0 && bracket == 0 && (s.equals(",") || s.equals(";"))) {
                    break;
                }
                p++;
            }
            if (p < item.endToken && tokens.get(p).text.equals(",")) {
                p++;
                continue;
            }
            break;
        }
        if (item.uniforms.isEmpty()) {
            throw new ShaderCompileException("could not parse loose uniform declaration");
        }
    }

    private static int findMatching(List<Token> tokens, int openIndex, String open, String close) {
        int depth = 0;
        for (int i = openIndex; i < tokens.size(); i++) {
            String t = tokens.get(i).text;
            if (t.equals(open)) {
                depth++;
            } else if (t.equals(close)) {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        throw new ShaderCompileException("unclosed '" + open + "' in shader source");
    }

    private static int parseArraySize(List<Token> tokens, int start, int end) {
        StringBuilder sb = new StringBuilder();
        for (int i = start; i < end; i++) {
            sb.append(tokens.get(i).text);
        }
        String text = sb.toString();
        try {
            int value = Integer.parseInt(text);
            if (value < 0) {
                throw new NumberFormatException("negative");
            }
            return value;
        } catch (NumberFormatException error) {
            throw new ShaderCompileException("non-literal uniform array size: " + text);
        }
    }

    private static void parseLayoutAndDeclarators(List<Token> tokens, ParsedItem item) {
        // Locate and parse the optional layout(...) qualifier.
        for (int i = item.startToken; i < item.endToken; i++) {
            if (tokens.get(i).text.equals("layout") && i + 1 < item.endToken
                    && tokens.get(i + 1).text.equals("(")) {
                int close = findMatching(tokens, i + 1, "(", ")");
                item.layoutStart = i;
                item.layoutEnd = close;
                List<Token> inner = tokens.subList(i + 2, close);
                List<List<Token>> entries = splitTopLevel(inner, ",");
                for (List<Token> entry : entries) {
                    if (entry.isEmpty()) {
                        continue;
                    }
                    String head = entry.get(0).text;
                    if (head.equals("binding")) {
                        if (entry.size() >= 3 && entry.get(1).text.equals("=")) {
                            try {
                                item.originalBinding = Integer.parseInt(entry.get(2).text);
                            } catch (NumberFormatException ignored) {
                            }
                        }
                        continue;
                    }
                    if (head.equals("set")) {
                        continue;
                    }
                    // OpLocation is only valid on shader input/output interfaces, not on
                    // Vulkan UniformConstant resources; glslang/spirv-val rejects it on
                    // images and samplers. Keep format and other layout tokens.
                    if ((item.kind == ItemKind.OPAQUE_SAMPLER || item.kind == ItemKind.OPAQUE_IMAGE)
                            && (head.equals("location") || head.equals("component") || head.equals("index"))) {
                        continue;
                    }
                    if (head.equals("std140") || head.equals("std430") || head.equals("shared")
                            || head.equals("packed")) {
                        item.hasMemoryLayout = true;
                    }
                    item.layoutEntries.add(joinTokenTexts(entry));
                }
                break;
            }
        }

        if (item.kind == ItemKind.OPAQUE_SAMPLER || item.kind == ItemKind.OPAQUE_IMAGE) {
            int p = item.typeToken + 1;
            List<Integer> prefixDims = new ArrayList<>();
            while (p < item.endToken && tokens.get(p).text.equals("[")) {
                int close = findMatching(tokens, p, "[", "]");
                prefixDims.add(parseArraySize(tokens, p + 1, close));
                p = close + 1;
            }
            List<Token> current = new ArrayList<>();
            int paren = 0;
            int bracket = 0;
            for (int i = p; i < item.endToken; i++) {
                Token tok = tokens.get(i);
                String t = tok.text;
                if (t.equals(";") && paren == 0 && bracket == 0) {
                    break;
                }
                if (t.equals("(")) {
                    paren++;
                } else if (t.equals(")")) {
                    paren--;
                } else if (t.equals("[")) {
                    bracket++;
                } else if (t.equals("]")) {
                    bracket--;
                }
                if (t.equals(",") && paren == 0 && bracket == 0) {
                    if (!current.isEmpty()) {
                        item.declarators.add(current);
                    }
                    current = new ArrayList<>();
                } else {
                    current.add(tok);
                }
            }
            if (!current.isEmpty()) {
                item.declarators.add(current);
            }
            if (item.declarators.isEmpty()) {
                throw new ShaderCompileException("could not parse opaque resource declaration");
            }
            for (List<Token> declarator : item.declarators) {
                for (Token tok : declarator) {
                    if (isIdentifier(tok.text)) {
                        item.declaredName = tok.text;
                        break;
                    }
                }
                if (item.declaredName != null) {
                    break;
                }
            }
        } else {
            // Block declaration: find instance name between closing '}' and ';'.
            int brace = -1;
            for (int i = item.startToken; i < item.endToken; i++) {
                if (tokens.get(i).text.equals("{")) {
                    brace = i;
                    break;
                }
            }
            if (brace < 0) {
                throw new ShaderCompileException("malformed buffer/uniform block");
            }
            int close = matchBrace(tokens, brace);
            for (int i = close + 1; i < item.endToken; i++) {
                Token tok = tokens.get(i);
                if (tok.text.equals(";")) {
                    break;
                }
                if (isIdentifier(tok.text)) {
                    item.declaredName = tok.text;
                    break;
                }
            }
            if (item.declaredName == null) {
                // Anonymous block: use the block type name.
                int kw = item.keywordToken >= 0 ? item.keywordToken : item.startToken;
                for (int i = kw + 1; i < brace; i++) {
                    if (isIdentifier(tokens.get(i).text)) {
                        item.declaredName = tokens.get(i).text;
                        break;
                    }
                }
            }
            if (item.declaredName == null) {
                item.declaredName = "block";
            }
        }
    }

    private static List<List<Token>> splitTopLevel(List<Token> tokens, String separator) {
        List<List<Token>> parts = new ArrayList<>();
        List<Token> current = new ArrayList<>();
        int paren = 0;
        int bracket = 0;
        for (Token tok : tokens) {
            String t = tok.text;
            if (t.equals("(")) {
                paren++;
            } else if (t.equals(")")) {
                paren--;
            } else if (t.equals("[")) {
                bracket++;
            } else if (t.equals("]")) {
                bracket--;
            }
            if (t.equals(separator) && paren == 0 && bracket == 0) {
                parts.add(current);
                current = new ArrayList<>();
            } else {
                current.add(tok);
            }
        }
        if (!current.isEmpty()) {
            parts.add(current);
        }
        return parts;
    }

    private static List<String> preservedLayoutEntries(ParsedItem item) {
        return new ArrayList<>(item.layoutEntries);
    }

    private static String firstIdentifier(List<Token> tokens) {
        for (Token token : tokens) {
            if (isIdentifier(token.text)) {
                return token.text;
            }
        }
        return "resource";
    }

    private static String buildLayout(List<String> preservedEntries, String defaultMemoryLayout,
                                      int binding) {
        List<String> entries = new ArrayList<>(preservedEntries);
        boolean hasMemoryLayout = false;
        for (String entry : entries) {
            String head = entry.trim().split("\\s+")[0];
            if (head.equals("std140") || head.equals("std430") || head.equals("shared")
                    || head.equals("packed")) {
                hasMemoryLayout = true;
                break;
            }
        }
        if (!hasMemoryLayout && defaultMemoryLayout != null) {
            entries.add(0, defaultMemoryLayout);
        }
        entries.add("set = 0");
        entries.add("binding = " + binding);
        return "layout ( " + String.join(" , ", entries) + " )";
    }

    private static void addLayoutEdit(List<Token> tokens, ParsedItem item, String layout,
                                      List<SourceEdit> edits) {
        if (item.layoutStart >= 0 && item.layoutEnd >= 0) {
            int start = tokens.get(item.layoutStart).start;
            int end = tokens.get(item.layoutEnd).end;
            edits.add(new SourceEdit(start, end, layout));
        } else {
            int start = tokens.get(item.startToken).start;
            edits.add(new SourceEdit(start, start, layout + " "));
        }
    }

    private static String joinTokenTexts(List<Token> tokens) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < tokens.size(); i++) {
            if (i > 0) {
                sb.append(' ');
            }
            sb.append(tokens.get(i).text);
        }
        return sb.toString();
    }

    private static String joinTokensSkippingLayout(List<Token> tokens, int startToken, int endToken,
                                                   int layoutStart, int layoutEnd) {
        StringBuilder sb = new StringBuilder();
        for (int i = startToken; i < endToken; i++) {
            if (layoutStart >= 0 && i >= layoutStart && i <= layoutEnd) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(' ');
            }
            sb.append(tokens.get(i).text);
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------
    // Shaderc invocation
    // ------------------------------------------------------------------

    private static byte[] compileWithShaderc(String programName, String source) {
        long compiler = 0L;
        long options = 0L;
        long result = 0L;
        try {
            compiler = Shaderc.shaderc_compiler_initialize();
            if (compiler == 0L) {
                throw new ShaderCompileException("Shaderc compiler initialization failed");
            }
            options = Shaderc.shaderc_compile_options_initialize();
            if (options == 0L) {
                throw new ShaderCompileException("Shaderc options initialization failed");
            }
            Shaderc.shaderc_compile_options_set_target_env(options,
                    Shaderc.shaderc_target_env_vulkan,
                    Shaderc.shaderc_env_version_vulkan_1_2);
            Shaderc.shaderc_compile_options_set_target_spirv(options,
                    Shaderc.shaderc_spirv_version_1_5);
            Shaderc.shaderc_compile_options_set_optimization_level(options,
                    Shaderc.shaderc_optimization_level_performance);
            // Use off-heap NUL-terminated strings via MemoryUtil instead of the
            // CharSequence overload: LWJGL allocates those on its small
            // MemoryStack, which overflows on large preprocessed Revelation stages.
            ByteBuffer sourceBytes = MemoryUtil.memUTF8(source, false);
            ByteBuffer nameBytes = MemoryUtil.memUTF8(programName);
            ByteBuffer entryBytes = MemoryUtil.memUTF8("main");
            try {
                result = Shaderc.shaderc_compile_into_spv(compiler, sourceBytes,
                        Shaderc.shaderc_compute_shader, nameBytes, entryBytes, options);
            } finally {
                MemoryUtil.memFree(entryBytes);
                MemoryUtil.memFree(nameBytes);
                MemoryUtil.memFree(sourceBytes);
            }
            if (result == 0L) {
                throw new ShaderCompileException("Shaderc returned no result for " + programName);
            }
            int status = Shaderc.shaderc_result_get_compilation_status(result);
            if (status != Shaderc.shaderc_compilation_status_success) {
                String message = Shaderc.shaderc_result_get_error_message(result);
                throw new ShaderCompileException("Shaderc failed to compile " + programName + ": "
                        + (message == null ? "unknown compilation error" : message));
            }
            ByteBuffer bytes = Shaderc.shaderc_result_get_bytes(result);
            if (bytes == null) {
                throw new ShaderCompileException("Shaderc returned no SPIR-V bytes for " + programName);
            }
            ByteBuffer copy = bytes.duplicate();
            byte[] out = new byte[copy.remaining()];
            copy.get(out);
            return out;
        } finally {
            if (result != 0L) {
                Shaderc.shaderc_result_release(result);
            }
            if (options != 0L) {
                Shaderc.shaderc_compile_options_release(options);
            }
            if (compiler != 0L) {
                Shaderc.shaderc_compiler_release(compiler);
            }
        }
    }

    // ------------------------------------------------------------------
    // SPIR-V reflection
    // ------------------------------------------------------------------

    private static final int OP_NAME = 5;
    private static final int OP_EXECUTION_MODE = 16;
    private static final int OP_TYPE_BOOL = 20;
    private static final int OP_TYPE_INT = 21;
    private static final int OP_TYPE_FLOAT = 22;
    private static final int OP_TYPE_VECTOR = 23;
    private static final int OP_TYPE_MATRIX = 24;
    private static final int OP_TYPE_IMAGE = 25;
    private static final int OP_TYPE_SAMPLER = 26;
    private static final int OP_TYPE_SAMPLED_IMAGE = 27;
    private static final int OP_TYPE_ARRAY = 28;
    private static final int OP_TYPE_STRUCT = 30;
    private static final int OP_TYPE_POINTER = 32;
    private static final int OP_CONSTANT = 43;
    private static final int OP_SPEC_CONSTANT = 50;
    private static final int OP_VARIABLE = 59;
    private static final int OP_DECORATE = 71;
    private static final int OP_EXECUTION_MODE_ID = 331;

    private static final int DECORATION_BLOCK = 2;
    private static final int DECORATION_BUFFER_BLOCK = 3;
    private static final int DECORATION_BINDING = 33;
    private static final int DECORATION_DESCRIPTOR_SET = 34;

    private static final int EXECUTION_MODE_LOCAL_SIZE = 17;
    private static final int EXECUTION_MODE_LOCAL_SIZE_ID = 38;

    private static final int STORAGE_CLASS_UNIFORM_CONSTANT = 0;
    private static final int STORAGE_CLASS_UNIFORM = 2;
    private static final int STORAGE_CLASS_STORAGE_BUFFER = 12;

    private enum SpirvTypeKind {
        BOOL, INT, FLOAT, VECTOR, MATRIX, IMAGE, SAMPLER, SAMPLED_IMAGE, ARRAY, STRUCT, POINTER, OTHER
    }

    private static final class SpirvType {
        SpirvTypeKind kind = SpirvTypeKind.OTHER;
        String baseName;
        int width;
        boolean signed;
        int imageTypeId;
        int componentTypeId;
        int componentCount;
        int dim;
        int depth;
        boolean arrayed;
        boolean ms;
        int sampled;
        int elementTypeId;
        String name;
    }

    private static final class SpirvInfo {
        int[] localSize;
        List<Resource> resources = new ArrayList<>();
    }

    private static SpirvInfo parseSpirv(byte[] spirv, Map<Integer, Resource> declaredResources) {
        if (spirv.length < 20 || spirv.length % 4 != 0) {
            throw new ShaderCompileException("invalid SPIR-V output (" + spirv.length + " bytes)");
        }
        ByteBuffer buffer = ByteBuffer.wrap(spirv).order(ByteOrder.LITTLE_ENDIAN);
        int[] words = new int[spirv.length / 4];
        for (int i = 0; i < words.length; i++) {
            words[i] = buffer.getInt();
        }
        if (words[0] != 0x07230203) {
            throw new ShaderCompileException("invalid SPIR-V magic 0x"
                    + Integer.toHexString(words[0]));
        }

        Map<Integer, String> names = new HashMap<>();
        Map<Integer, Integer> binding = new HashMap<>();
        Map<Integer, Integer> descriptorSet = new HashMap<>();
        Set<Integer> blockTypes = new HashSet<>();
        Set<Integer> bufferBlockTypes = new HashSet<>();
        Map<Integer, SpirvType> types = new HashMap<>();
        Map<Integer, Integer> constants = new HashMap<>();
        Map<Integer, Integer> pointerPointee = new HashMap<>();
        Map<Integer, Integer> pointerStorageClass = new HashMap<>();
        record Variable(int id, int pointerType, int storageClass) {
        }
        List<Variable> variables = new ArrayList<>();
        int[] localSize = null;

        int p = 5;
        while (p < words.length) {
            int word = words[p];
            int wordCount = word >>> 16;
            int opcode = word & 0xffff;
            if (wordCount <= 0 || p + wordCount > words.length) {
                break;
            }
            int w1 = wordCount > 1 ? words[p + 1] : 0;
            int w2 = wordCount > 2 ? words[p + 2] : 0;
            int w3 = wordCount > 3 ? words[p + 3] : 0;
            switch (opcode) {
                case OP_NAME -> names.put(w1, decodeString(words, p + 2, p + wordCount));
                case OP_EXECUTION_MODE -> {
                    int mode = w2;
                    if (mode == EXECUTION_MODE_LOCAL_SIZE && wordCount >= 6) {
                        localSize = new int[]{words[p + 3], words[p + 4], words[p + 5]};
                    }
                }
                case OP_EXECUTION_MODE_ID -> {
                    int mode = w2;
                    if (mode == EXECUTION_MODE_LOCAL_SIZE_ID && wordCount >= 6) {
                        int x = constants.getOrDefault(words[p + 3], words[p + 3]);
                        int y = constants.getOrDefault(words[p + 4], words[p + 4]);
                        int z = constants.getOrDefault(words[p + 5], words[p + 5]);
                        localSize = new int[]{x, y, z};
                    }
                }
                case OP_TYPE_BOOL -> {
                    SpirvType type = new SpirvType();
                    type.kind = SpirvTypeKind.BOOL;
                    type.baseName = "bool";
                    types.put(w1, type);
                }
                case OP_TYPE_INT -> {
                    SpirvType type = new SpirvType();
                    type.kind = SpirvTypeKind.INT;
                    type.width = w2;
                    type.signed = w3 != 0;
                    type.baseName = type.signed ? "int" : "uint";
                    types.put(w1, type);
                }
                case OP_TYPE_FLOAT -> {
                    SpirvType type = new SpirvType();
                    type.kind = SpirvTypeKind.FLOAT;
                    type.width = w2;
                    type.baseName = type.width == 64 ? "double" : "float";
                    types.put(w1, type);
                }
                case OP_TYPE_VECTOR -> {
                    SpirvType type = new SpirvType();
                    type.kind = SpirvTypeKind.VECTOR;
                    type.componentTypeId = w2;
                    type.componentCount = w3;
                    types.put(w1, type);
                }
                case OP_TYPE_MATRIX -> {
                    SpirvType type = new SpirvType();
                    type.kind = SpirvTypeKind.MATRIX;
                    type.componentTypeId = w2;
                    type.componentCount = w3;
                    types.put(w1, type);
                }
                case OP_TYPE_IMAGE -> {
                    SpirvType type = new SpirvType();
                    type.kind = SpirvTypeKind.IMAGE;
                    type.componentTypeId = w2;
                    type.dim = w3;
                    type.depth = wordCount > 4 ? words[p + 4] : 0;
                    type.arrayed = wordCount > 5 && words[p + 5] != 0;
                    type.ms = wordCount > 6 && words[p + 6] != 0;
                    type.sampled = wordCount > 7 ? words[p + 7] : 0;
                    types.put(w1, type);
                }
                case OP_TYPE_SAMPLER -> {
                    SpirvType type = new SpirvType();
                    type.kind = SpirvTypeKind.SAMPLER;
                    type.baseName = "sampler";
                    types.put(w1, type);
                }
                case OP_TYPE_SAMPLED_IMAGE -> {
                    SpirvType type = new SpirvType();
                    type.kind = SpirvTypeKind.SAMPLED_IMAGE;
                    type.imageTypeId = w2;
                    types.put(w1, type);
                }
                case OP_TYPE_ARRAY -> {
                    SpirvType type = new SpirvType();
                    type.kind = SpirvTypeKind.ARRAY;
                    type.elementTypeId = w2;
                    types.put(w1, type);
                }
                case OP_TYPE_STRUCT -> {
                    SpirvType type = new SpirvType();
                    type.kind = SpirvTypeKind.STRUCT;
                    types.put(w1, type);
                }
                case OP_TYPE_POINTER -> {
                    pointerStorageClass.put(w1, w2);
                    pointerPointee.put(w1, w3);
                }
                case OP_CONSTANT, OP_SPEC_CONSTANT -> {
                    if (wordCount > 3) {
                        constants.put(w2, w3);
                    }
                }
                case OP_VARIABLE -> {
                    if (wordCount >= 4) {
                        variables.add(new Variable(w2, w1, w3));
                    }
                }
                case OP_DECORATE -> {
                    int target = w1;
                    int decoration = w2;
                    switch (decoration) {
                        case DECORATION_BINDING -> {
                            if (wordCount > 3) {
                                binding.put(target, w3);
                            }
                        }
                        case DECORATION_DESCRIPTOR_SET -> {
                            if (wordCount > 3) {
                                descriptorSet.put(target, w3);
                            }
                        }
                        case DECORATION_BLOCK -> blockTypes.add(target);
                        case DECORATION_BUFFER_BLOCK -> bufferBlockTypes.add(target);
                        default -> {
                        }
                    }
                }
                default -> {
                }
            }
            p += wordCount;
        }

        for (Map.Entry<Integer, SpirvType> entry : types.entrySet()) {
            SpirvType type = entry.getValue();
            if (type.kind == SpirvTypeKind.STRUCT) {
                type.name = names.get(entry.getKey());
            }
        }

        SpirvInfo info = new SpirvInfo();
        info.localSize = localSize;
        for (Variable variable : variables) {
            Integer pointeeObj = pointerPointee.get(variable.pointerType);
            if (pointeeObj == null) {
                continue;
            }
            int pointee = pointeeObj;
            int storage = variable.storageClass;
            ResourceKind kind = null;
            String glslType = null;
            String resourceName = names.get(variable.id);
            int blockStructId = -1;

            if (storage == STORAGE_CLASS_STORAGE_BUFFER) {
                kind = ResourceKind.STORAGE_BUFFER;
                glslType = "buffer";
                blockStructId = unwrapArrayType(types, pointee);
            } else if (storage == STORAGE_CLASS_UNIFORM) {
                int structId = unwrapArrayType(types, pointee);
                if (bufferBlockTypes.contains(structId)) {
                    kind = ResourceKind.STORAGE_BUFFER;
                    glslType = "buffer";
                } else {
                    kind = ResourceKind.UNIFORM_BUFFER;
                    glslType = "uniform";
                }
                blockStructId = structId;
            } else if (storage == STORAGE_CLASS_UNIFORM_CONSTANT) {
                int baseTypeId = unwrapArrayType(types, pointee);
                SpirvType type = types.get(baseTypeId);
                if (type != null) {
                    if (type.kind == SpirvTypeKind.SAMPLED_IMAGE) {
                        kind = ResourceKind.COMBINED_SAMPLER;
                        SpirvType image = types.get(type.imageTypeId);
                        glslType = image == null ? "sampler" : samplerKeyword(types, image);
                    } else if (type.kind == SpirvTypeKind.SAMPLER) {
                        kind = ResourceKind.COMBINED_SAMPLER;
                        glslType = "sampler";
                    } else if (type.kind == SpirvTypeKind.IMAGE) {
                        if (type.sampled == 2 || type.sampled == 0) {
                            kind = ResourceKind.STORAGE_IMAGE;
                            glslType = imageKeyword(types, type);
                        }
                    }
                }
            }
            if (kind == null) {
                continue;
            }
            int bind = binding.getOrDefault(variable.id, -1);
            if (resourceName == null || resourceName.isBlank()) {
                if (blockStructId >= 0) {
                    resourceName = names.get(blockStructId);
                }
                if ((resourceName == null || resourceName.isBlank()) && blockStructId >= 0) {
                    SpirvType struct = types.get(blockStructId);
                    if (struct != null && struct.name != null) {
                        resourceName = struct.name;
                    }
                }
            }
            // Shaderc's performance optimization strips OpName instructions from the
            // final SPIR-V. Recover the declared name by binding from our rewrite.
            if ((resourceName == null || resourceName.isBlank()) && declaredResources != null) {
                Resource declared = declaredResources.get(bind);
                if (declared != null) {
                    resourceName = declared.name();
                    if (glslType == null || glslType.equals("unknown")) {
                        glslType = declared.glslType();
                    }
                }
            }
            if (resourceName == null || resourceName.isBlank()) {
                resourceName = "resource" + variable.id;
            }
            info.resources.add(new Resource(resourceName, kind, bind,
                    glslType == null ? "unknown" : glslType));
        }
        return info;
    }

    private static int unwrapArrayType(Map<Integer, SpirvType> types, int typeId) {
        int current = typeId;
        for (int guard = 0; guard < 16; guard++) {
            SpirvType type = types.get(current);
            if (type != null && type.kind == SpirvTypeKind.ARRAY) {
                current = type.elementTypeId;
            } else {
                break;
            }
        }
        return current;
    }

    private static String samplerKeyword(Map<Integer, SpirvType> types, SpirvType image) {
        String prefix = switch (imagePrefixKind(types, image)) {
            case "uint" -> "usampler";
            case "int" -> "isampler";
            default -> "sampler";
        };
        String keyword = prefix + imageDimension(image);
        if (image.arrayed) {
            keyword += "Array";
        }
        if (image.ms) {
            keyword += "MS";
        }
        if (image.depth != 0 && !image.ms) {
            keyword += "Shadow";
        }
        return keyword;
    }

    private static String imageKeyword(Map<Integer, SpirvType> types, SpirvType image) {
        String prefix = switch (imagePrefixKind(types, image)) {
            case "uint" -> "uimage";
            case "int" -> "iimage";
            default -> "image";
        };
        String keyword = prefix + imageDimension(image);
        if (image.arrayed) {
            keyword += "Array";
        }
        if (image.ms) {
            keyword += "MS";
        }
        return keyword;
    }

    private static String imagePrefixKind(Map<Integer, SpirvType> types, SpirvType image) {
        SpirvType sampledType = types.get(image.componentTypeId);
        if (sampledType == null) {
            return "float";
        }
        if (sampledType.kind == SpirvTypeKind.INT && !sampledType.signed) {
            return "uint";
        }
        if (sampledType.kind == SpirvTypeKind.INT) {
            return "int";
        }
        return "float";
    }

    private static String imageDimension(SpirvType image) {
        return switch (image.dim) {
            case 0 -> "1D";
            case 1 -> "2D";
            case 2 -> "3D";
            case 3 -> "Cube";
            case 4 -> "2DRect";
            case 5 -> "Buffer";
            case 6 -> "SubpassInput";
            default -> "2D";
        };
    }

    private static String decodeString(int[] words, int startWord, int endWord) {
        int byteCount = Math.max(0, (endWord - startWord) * 4);
        byte[] bytes = new byte[byteCount];
        int pos = 0;
        for (int wi = startWord; wi < endWord; wi++) {
            int word = words[wi];
            for (int b = 0; b < 4 && pos < byteCount; b++) {
                bytes[pos++] = (byte) ((word >>> (8 * b)) & 0xff);
            }
        }
        int len = 0;
        while (len < bytes.length && bytes[len] != 0) {
            len++;
        }
        return new String(bytes, 0, len, StandardCharsets.UTF_8);
    }

    // ------------------------------------------------------------------
    // Source metadata extraction
    // ------------------------------------------------------------------

    private record LocalSize(int x, int y, int z) {
    }

    private static final Pattern LOCAL_SIZE_PATTERN = Pattern.compile(
            "\\blocal_size_([xyz])\\s*=\\s*(\\d+)");

    private static LocalSize parseLocalSize(String source) {
        int x = 1;
        int y = 1;
        int z = 1;
        boolean found = false;
        Matcher matcher = LOCAL_SIZE_PATTERN.matcher(source);
        while (matcher.find()) {
            int value;
            try {
                value = Integer.parseInt(matcher.group(2));
            } catch (NumberFormatException ignored) {
                continue;
            }
            found = true;
            switch (matcher.group(1)) {
                case "x" -> x = value;
                case "y" -> y = value;
                case "z" -> z = value;
                default -> {
                }
            }
        }
        return found ? new LocalSize(x, y, z) : null;
    }

    private static final Pattern WORK_GROUPS_RENDER_PATTERN = Pattern.compile(
            "(?:const\\s+)?vec2\\s+workGroupsRender\\s*=\\s*vec2\\s*\\(([^)]*)\\)",
            Pattern.DOTALL);
    private static final Pattern WORK_GROUPS_PATTERN = Pattern.compile(
            "(?:const\\s+)?ivec3\\s+workGroups\\s*=\\s*ivec3\\s*\\(([^)]*)\\)",
            Pattern.DOTALL);

    private static float[] parseWorkGroupsRender(String source) {
        Matcher matcher = WORK_GROUPS_RENDER_PATTERN.matcher(source);
        if (!matcher.find()) {
            return null;
        }
        String[] parts = matcher.group(1).split(",");
        try {
            float x;
            float y;
            if (parts.length == 1) {
                x = parseFloatLiteral(parts[0]);
                y = x;
            } else if (parts.length >= 2) {
                x = parseFloatLiteral(parts[0]);
                y = parseFloatLiteral(parts[1]);
            } else {
                return null;
            }
            return new float[]{x, y};
        } catch (NumberFormatException error) {
            return null;
        }
    }

    private static float parseFloatLiteral(String text) {
        String value = text.trim();
        if (value.endsWith("f") || value.endsWith("F")) {
            value = value.substring(0, value.length() - 1);
        }
        if (value.isEmpty()) {
            throw new NumberFormatException("empty float");
        }
        return Float.parseFloat(value);
    }

    private static int[] parseWorkGroups(String source) {
        Matcher matcher = WORK_GROUPS_PATTERN.matcher(source);
        if (!matcher.find()) {
            return null;
        }
        String[] parts = matcher.group(1).split(",");
        if (parts.length < 3) {
            return null;
        }
        try {
            int x = parseIntegerLiteral(parts[0]);
            int y = parseIntegerLiteral(parts[1]);
            int z = parseIntegerLiteral(parts[2]);
            return new int[]{x, y, z};
        } catch (NumberFormatException error) {
            return null;
        }
    }

    private static int parseIntegerLiteral(String text) {
        String value = text.trim();
        if (value.endsWith("u") || value.endsWith("U")) {
            value = value.substring(0, value.length() - 1);
        }
        if (value.isEmpty()) {
            throw new NumberFormatException("empty integer");
        }
        return Integer.decode(value);
    }

    private static final Pattern TARGET_DIRECTIVE = Pattern.compile(
            "(RENDERTARGETS|DRAWBUFFERS)\\s*:\\s*([0-9A-Fa-f,\\s]+)");
    private static final Pattern TARGET_MARKER_PATTERN = Pattern.compile(
            "(?m)^\\s*#crythst_rendertargets\\s+(.+)$");

    private static List<Integer> parseOutputTargets(String source) {
        if (source == null || source.isEmpty()) {
            return new ArrayList<>();
        }
        List<Integer> result = new ArrayList<>();
        Matcher matcher = TARGET_MARKER_PATTERN.matcher(source);
        if (matcher.find()) {
            String marker = matcher.group(1).trim();
            Matcher typed = Pattern.compile("(?i)(rendertargets|drawbuffers):(.*)").matcher(marker);
            if (typed.matches()) {
                applyTargetSpec(typed.group(2), typed.group(1), result);
            } else {
                applyTargetSpec(marker, "RENDERTARGETS", result);
            }
        } else {
            Matcher comment = Pattern.compile("/\\*(.*?)\\*/", Pattern.DOTALL).matcher(source);
            while (comment.find()) {
                Matcher target = TARGET_DIRECTIVE.matcher(comment.group(1));
                if (target.find()) {
                    applyTargetSpec(target.group(2), target.group(1), result);
                }
            }
        }
        return result;
    }

    private static void applyTargetSpec(String specText, String directive, List<Integer> out) {
        if (specText == null) {
            return;
        }
        String spec = specText.replaceAll("\\s+", "");
        List<Integer> parsed = new ArrayList<>();
        boolean any = false;
        boolean drawBuffers = directive != null && directive.equalsIgnoreCase("DRAWBUFFERS");
        if (drawBuffers && !spec.contains(",")) {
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
            parsed.add(Integer.parseInt(spec, 10));
            any = true;
        } else {
            for (String part : spec.split(",")) {
                if (part.isEmpty()) {
                    continue;
                }
                try {
                    parsed.add(Integer.parseInt(part, 10));
                    any = true;
                } catch (NumberFormatException ignored) {
                    try {
                        parsed.add(Integer.parseInt(part, 16));
                        any = true;
                    } catch (NumberFormatException ignoredToo) {
                    }
                }
            }
        }
        if (any) {
            out.clear();
            out.addAll(parsed);
        }
    }
}
