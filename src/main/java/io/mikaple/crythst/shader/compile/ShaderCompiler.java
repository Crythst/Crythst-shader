package io.mikaple.crythst.shader.compile;

import io.mikaple.crythst.shader.CrythstShader;
import io.mikaple.crythst.shader.cache.HashUtil;
import io.mikaple.crythst.shader.cache.ShaderDiskCache;
import io.mikaple.crythst.shader.config.ShaderConfig;
import io.mikaple.crythst.shader.ir.IrModule;
import io.mikaple.crythst.shader.ir.IrStruct;
import io.mikaple.crythst.shader.ir.IrUniformBlock;
import io.mikaple.crythst.shader.ir.IrVariable;
import io.mikaple.crythst.shader.lang.GlslParser;
import io.mikaple.crythst.shader.lang.PreprocessedSource;
import io.mikaple.crythst.shader.lang.Preprocessor;
import io.mikaple.crythst.shader.lang.SemanticAnalyzer;
import java.util.Set;
import java.util.HashSet;
import io.mikaple.crythst.shader.lang.ShaderCompileException;
import io.mikaple.crythst.shader.pack.PackSource;
import io.mikaple.crythst.shader.pack.ProgramStage;
import io.mikaple.crythst.shader.pack.ShaderPack;
import io.mikaple.crythst.shader.pack.ShaderProgram;
import io.mikaple.crythst.shader.pack.ShaderProperties;
import io.mikaple.crythst.shader.spirv.SpirvCompiler;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Synchronous GLSL -> IR -> SPIR-V compiler with a content-addressed disk
 * cache for binaries, metadata and IR dumps.
 */
public final class ShaderCompiler {
    private static final String BACKEND_TAG = "vulkan-spv1.0";

    private final ShaderConfig config;
    private final ShaderDiskCache cache;

    public ShaderCompiler(ShaderConfig config, ShaderDiskCache cache) {
        this.config = config == null ? new ShaderConfig() : config;
        this.cache = cache == null ? new ShaderDiskCache(this.config.cacheDirectory()) : cache;
    }

    public ShaderCompiler(ShaderConfig config) {
        this(config, null);
    }

    public ShaderDiskCache cache() {
        return cache;
    }

    public ShaderConfig config() {
        return config;
    }

    // ---- Defines ---------------------------------------------------------

    /**
     * Builds the preprocessor defines visible to a program stage: Iris /
     * OptiFine compatibility constants, the stage marker and the pack's
     * configured screen options.
     */
    public static Map<String, String> buildDefines(ShaderPack pack, ShaderConfig config,
                                                   ProgramStage stage, String programName) {
        Map<String, String> defines = new LinkedHashMap<>();
        defines.put("IRIS", "1");
        defines.put("IS_IRIS", "1");
        defines.put("OPTIFINE", "1");
        defines.put("CRYTHST_SHADER", "1");
        defines.put("VULKAN", "1");
        defines.put("RENDERPEARL", "1");
        defines.put("MC_VERSION", "26004");
        defines.put("MC_GL_VERSION", "460");
        defines.put("MC_GLSL_VERSION", "460");
        // Vanilla RenderPearl provides no PBR normal/specular atlases; only
        // define these when a resource pack actually supplies them. Leaving
        // them undefined makes shader packs fall back to flat normals and
        // non-metallic specular instead of sampling white placeholder maps.
        // (PBR atlas support is tracked separately.)
        defines.put("MC_RENDER_QUALITY", "1");
        defines.put("MC_SHADOW_QUALITY", "1");
        defines.put("MC_HAND_DEPTH", "0.125");
        // Distant Horizons / Iris shader compatibility constants.
        defines.put("DH_BLOCK_UNKNOWN", "0");
        defines.put("DH_BLOCK_LEAVES", "1");
        defines.put("DH_BLOCK_STONE", "2");
        defines.put("DH_BLOCK_WOOD", "3");
        defines.put("DH_BLOCK_METAL", "4");
        defines.put("DH_BLOCK_DIRT", "5");
        defines.put("DH_BLOCK_LAVA", "6");
        defines.put("DH_BLOCK_DEEPSLATE", "7");
        defines.put("DH_BLOCK_SNOW", "8");
        defines.put("DH_BLOCK_SAND", "9");
        defines.put("DH_BLOCK_WOOL", "10");
        defines.put("DH_BLOCK_TERRACOTTA", "11");
        defines.put("DH_BLOCK_FLOWER", "12");
        defines.put("DH_BLOCK_WATER", "13");
        defines.put("DH_BLOCK_ILLUMINATED", "14");
        defines.put("DH_BLOCK_NETHER_STONE", "15");
        // Iris render stage constants (MC_RENDER_STAGE_*).
        defines.put("MC_RENDER_STAGE_NONE", "0");
        defines.put("MC_RENDER_STAGE_SKY", "1");
        defines.put("MC_RENDER_STAGE_SUNSET", "2");
        defines.put("MC_RENDER_STAGE_CUSTOM_SKY", "3");
        defines.put("MC_RENDER_STAGE_SUN", "4");
        defines.put("MC_RENDER_STAGE_MOON", "5");
        defines.put("MC_RENDER_STAGE_STARS", "6");
        defines.put("MC_RENDER_STAGE_VOID", "7");
        defines.put("MC_RENDER_STAGE_TERRAIN_SOLID", "8");
        defines.put("MC_RENDER_STAGE_TERRAIN_CUTOUT_MIPPED", "9");
        defines.put("MC_RENDER_STAGE_TERRAIN_CUTOUT", "10");
        defines.put("MC_RENDER_STAGE_ENTITIES", "11");
        defines.put("MC_RENDER_STAGE_BLOCK_ENTITIES", "12");
        defines.put("MC_RENDER_STAGE_DESTROY", "13");
        defines.put("MC_RENDER_STAGE_OUTLINE", "14");
        defines.put("MC_RENDER_STAGE_DEBUG", "15");
        defines.put("MC_RENDER_STAGE_HAND_SOLID", "16");
        defines.put("MC_RENDER_STAGE_TERRAIN_TRANSLUCENT", "17");
        defines.put("MC_RENDER_STAGE_TRIPWIRE", "18");
        defines.put("MC_RENDER_STAGE_PARTICLES", "19");
        defines.put("MC_RENDER_STAGE_CLOUDS", "20");
        defines.put("MC_RENDER_STAGE_RAIN_SNOW", "21");
        defines.put("MC_RENDER_STAGE_WORLD_BORDER", "22");
        defines.put("MC_RENDER_STAGE_HAND_TRANSLUCENT", "23");
        defines.put("MC_RENDER_STAGE_CRUMBLING", "24");
        defines.put("MC_RENDER_STAGE_VIGNETTE", "25");
        defines.put("MC_RENDER_STAGE_SPIDER_EYES", "26");
        defines.put("MC_RENDER_STAGE_HOTBAR", "27");
        switch (stage) {
            case VERTEX -> defines.put("VERTEX_SHADER", "1");
            case FRAGMENT -> defines.put("FRAGMENT_SHADER", "1");
            case GEOMETRY -> defines.put("GEOMETRY_SHADER", "1");
            case COMPUTE -> defines.put("COMPUTE_SHADER", "1");
            default -> {
            }
        }
        if (pack != null && pack.properties() != null) {
            String packId = pack.id();
            for (ShaderProperties.ShaderOption option : pack.properties().options()) {
                String name = option.name();
                if (!isValidIdentifier(name) || option.kind() == ShaderProperties.ShaderOption.Kind.PROFILE) {
                    continue;
                }
                String value = config == null
                        ? option.defaultValue()
                        : config.option(packId, name, option.defaultValue());
                if (value == null || value.isEmpty()) {
                    continue;
                }
                if (option.defineStyle()) {
                    boolean booleanKind = option.kind() == ShaderProperties.ShaderOption.Kind.BOOLEAN
                            || option.kind() == ShaderProperties.ShaderOption.Kind.BUTTON;
                    if (booleanKind) {
                        if (isFalseValue(value)) {
                            continue; // locked but left undefined for #ifdef checks
                        }
                        defines.put(name, "1");
                    } else {
                        defines.put(name, value);
                    }
                } else {
                    // const-style option: overridden directly in the source line;
                    // synthetic define participates in cache-key hashing only.
                    defines.put("__const_" + name, value);
                }
            }
        }
        return defines;
    }

    /** Defines Iris always provides; retried when a stage needs them to compile. */
    private static final Map<String, String> PBR_FALLBACK_DEFINES = Map.of(
            "MC_NORMAL_MAP", "1",
            "MC_SPECULAR_MAP", "1");

    /**
     * Whether a compile failure looks like a missing symbol that the vanilla
     * PBR defines would provide (for example a helper that a pack only
     * declares inside {@code #ifdef MC_NORMAL_MAP}).
     */
    private static boolean needsPbrDefines(CompileError error) {
        if (error == null) {
            return false;
        }
        String message = error.describe().toLowerCase(java.util.Locale.ROOT);
        return message.contains("unknown function")
                || message.contains("undeclared identifier")
                || message.contains("unknown identifier");
    }

    public static boolean isFalseValue(String value) {
        if (value == null) {
            return true;
        }
        String normalized = value.trim().toLowerCase(java.util.Locale.ROOT);
        return normalized.isEmpty() || normalized.equals("false") || normalized.equals("off")
                || normalized.equals("0") || normalized.equals("0.0");
    }

    public static Set<String> optionNames(ShaderPack pack) {
        Set<String> names = new HashSet<>();
        if (pack != null && pack.properties() != null) {
            for (ShaderProperties.ShaderOption option : pack.properties().options()) {
                if (isValidIdentifier(option.name())) {
                    names.add(option.name());
                }
            }
        }
        return names;
    }

    public static boolean isProgramEnabled(ShaderPack pack, ShaderConfig config, ShaderProgram program) {
        if (pack == null || pack.properties() == null || program == null) {
            return true;
        }
        ShaderProperties properties = pack.properties();
        String expression = null;
        if (!program.world().isEmpty()) {
            expression = properties.get("program." + program.world() + "/" + program.name() + ".enabled");
        }
        if (expression == null) {
            expression = properties.get("program." + program.name() + ".enabled");
        }
        if (expression == null || expression.isBlank()) {
            return true;
        }
        Map<String, String> defines = buildDefines(pack, config, ProgramStage.FRAGMENT, program.name());
        try {
            return Preprocessor.evaluateStatic(expression, defines);
        } catch (RuntimeException error) {
            CrythstShader.LOGGER.warn("Invalid program condition '{}' for {}: {}",
                    expression, program.name(), error.getMessage());
            return true;
        }
    }

    static boolean isValidIdentifier(String name) {
        if (name == null || name.isEmpty()) {
            return false;
        }
        char first = name.charAt(0);
        if (!(Character.isLetter(first) || first == '_') || first > 0x7f) {
            return false;
        }
        for (int i = 1; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c > 0x7f || !(Character.isLetterOrDigit(c) || c == '_')) {
                return false;
            }
        }
        return true;
    }

    // ---- Cache key -------------------------------------------------------

    /** Computes the content-addressed key for one preprocessed stage. */
    public static String cacheKey(ShaderPack pack, String programName, ProgramStage stage,
                                  Map<String, String> defines, PreprocessedSource preprocessed) {
        TreeMap<String, String> sorted = new TreeMap<>();
        if (defines != null) {
            sorted.putAll(defines);
        }
        StringBuilder defineText = new StringBuilder();
        for (Map.Entry<String, String> entry : sorted.entrySet()) {
            defineText.append(entry.getKey()).append('=')
                    .append(entry.getValue() == null ? "" : entry.getValue()).append('\n');
        }
        String format = pack == null || pack.format() == null
                ? "" : pack.format().name();
        return HashUtil.sha256Hex(
                utf8(ShaderCompilerVersion.VERSION),
                utf8(BACKEND_TAG),
                utf8("stage-metadata-v" + StageMetadata.SCHEMA_VERSION),
                utf8(format),
                utf8(programName == null ? "" : programName),
                utf8(stage == null ? "" : stage.name()),
                utf8(defineText.toString()),
                utf8(preprocessed == null ? "" : preprocessed.entryFile()),
                utf8(preprocessed == null ? "" : preprocessed.outputTargets().toString()),
                utf8(preprocessed == null ? "" : preprocessed.source()));
    }

    private static byte[] utf8(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    /**
     * Lowers legacy fixed-function vertex inputs to the modern Iris vertex
     * attribute set. Packs that use {@code gl_Vertex}/{@code gl_Color}/
     * {@code gl_MultiTexCoord*} then consume the same interleaved geometry
     * buffers as packs that declare {@code vaPosition}/{@code vaColor}/etc.
     */
    public static String rewriteVertexCompatibility(String source) {
        if (source == null || source.isEmpty()) {
            return source == null ? "" : source;
        }
        String result = source;
        result = replaceToken(result, "gl_Vertex", "vec4(vaPosition + chunkOffset, 1.0)");
        result = replaceToken(result, "gl_Normal", "vaNormal");
        result = replaceToken(result, "gl_Color", "vaColor");
        result = replaceToken(result, "gl_SecondaryColor", "vec4(0.0)");
        result = replaceToken(result, "gl_MultiTexCoord0", "vec4(vaUV0, 0.0, 1.0)");
        result = replaceToken(result, "gl_MultiTexCoord1", "vec4(__crythst_uv2f, 0.0, 1.0)");
        result = replaceToken(result, "gl_MultiTexCoord2", "vec4(0.0)");
        result = replaceToken(result, "gl_MultiTexCoord3", "vec4(0.0)");
        return result;
    }

    private static String replaceToken(String source, String token, String replacement) {
        if (!source.contains(token)) {
            return source;
        }
        StringBuilder out = new StringBuilder(source.length() + 64);
        int i = 0;
        int length = source.length();
        int tokenLength = token.length();
        while (i < length) {
            int found = source.indexOf(token, i);
            if (found < 0) {
                out.append(source, i, length);
                break;
            }
            boolean startOk = found == 0 || !isIdentifierPart(source.charAt(found - 1));
            int end = found + tokenLength;
            boolean endOk = end >= length || !isIdentifierPart(source.charAt(end));
            if (startOk && endOk) {
                out.append(source, i, found).append(replacement);
                i = end;
            } else {
                out.append(source, i, found + tokenLength);
                i = end;
            }
        }
        return out.toString();
    }

    private static boolean isIdentifierPart(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '$';
    }

    private static boolean containsIdentifier(String text, String name) {
        if (text == null || text.isEmpty() || name == null || name.isEmpty()) {
            return false;
        }
        int from = 0;
        int length = text.length();
        int nameLength = name.length();
        while (true) {
            int at = text.indexOf(name, from);
            if (at < 0) {
                return false;
            }
            boolean startOk = at == 0 || !isIdentifierPart(text.charAt(at - 1));
            int end = at + nameLength;
            boolean endOk = end >= length || !isIdentifierPart(text.charAt(end));
            if (startOk && endOk) {
                return true;
            }
            from = at + 1;
        }
    }

    // ---- Metadata --------------------------------------------------------

    /** Extracts the render-bridge metadata from an analysed/emitted module. */
    public static StageMetadata buildMetadata(IrModule module) {
        if (module == null) {
            return StageMetadata.empty();
        }
        Map<String, Integer> uniformOffsets = new LinkedHashMap<>();
        Map<String, String> uniformTypes = new LinkedHashMap<>();
        List<StageMetadata.SamplerInfo> samplers = new ArrayList<>();
        for (IrVariable variable : module.globals) {
            if (variable.kind == IrVariable.Kind.UNIFORM && variable.uniformBlock == null) {
                uniformOffsets.put(variable.name, variable.uniformOffset);
                uniformTypes.put(variable.name, variable.type.glslName());
            } else if (variable.kind == IrVariable.Kind.SAMPLER) {
                boolean storageImage = variable.type != null && variable.type.isSampler()
                        && variable.type.sampler() != null && variable.type.sampler().isImage();
                int imageFormat = storageImage ? variable.type.sampler().imageFormat() : 0;
                String samplerType = variable.type.sampler() == null ? null
                        : variable.type.sampler().keyword();
                samplers.add(new StageMetadata.SamplerInfo(variable.name, variable.spirvBinding,
                        storageImage, imageFormat, samplerType));
            }
        }
        List<StageMetadata.BlockInfo> blocks = new ArrayList<>();
        for (IrUniformBlock block : module.uniformBlocks) {
            Map<String, Integer> fieldOffsets = new LinkedHashMap<>();
            Map<String, String> fieldTypes = new LinkedHashMap<>();
            List<String> fieldOrder = new ArrayList<>();
            for (IrStruct.Field field : block.fields()) {
                fieldOrder.add(field.name);
                fieldOffsets.put(field.name, field.offset);
                fieldTypes.put(field.name, field.type.glslName());
            }
            blocks.add(new StageMetadata.BlockInfo(block.instanceName(), block.blockName(),
                    block.spirvBinding(), block.size(), fieldOffsets, fieldTypes, fieldOrder));
        }
        List<StageMetadata.InterfaceInfo> inputs = new ArrayList<>();
        for (IrVariable variable : module.inputs()) {
            inputs.add(new StageMetadata.InterfaceInfo(variable.name, variable.type.glslName(),
                    variable.location, variable.builtin,
                    variable.has(IrVariable.Qualifier.FLAT)));
        }
        String uniformBlockName = module.packedUniformBinding >= 0
                ? StageMetadata.PACKED_UNIFORM_BLOCK_NAME : null;
        return new StageMetadata(StageMetadata.SCHEMA_VERSION, uniformBlockName,
                module.packedUniformBinding, module.packedUniformSize,
                uniformOffsets, uniformTypes, blocks, samplers, inputs);
    }

    // ---- Single stage ----------------------------------------------------

    private static List<String> collectExtensions(PackSource source, PreprocessedSource preprocessed) {
        java.util.LinkedHashSet<String> extensions = new java.util.LinkedHashSet<>();
        if (source == null || preprocessed == null) {
            return new ArrayList<>();
        }
        for (String include : preprocessed.includedFiles()) {
            String text;
            try {
                text = source.readString(include);
            } catch (IOException ignored) {
                continue;
            }
            if (text == null) {
                continue;
            }
            for (String line : text.split("\\R")) {
                String trimmed = line.trim();
                if (trimmed.startsWith("#extension")) {
                    extensions.add(trimmed);
                }
            }
        }
        return new ArrayList<>(extensions);
    }

    /**
     * Compiles one stage, consulting and populating the disk cache.
     *
     * @throws RuntimeException ({@link ShaderCompileException} for shader errors)
     *                          when preprocessing, parsing, analysis or SPIR-V
     *                          emission fails
     */
    public CompiledStage compileStage(ShaderPack pack, PackSource source, String programName,
                                      ProgramStage stage, String sourceFile, ShaderConfig config) {
        return compileStage(pack, source, programName, stage, sourceFile, config, null);
    }

    private CompiledStage compileStage(ShaderPack pack, PackSource source, String programName,
                                       ProgramStage stage, String sourceFile, ShaderConfig config,
                                       java.util.function.UnaryOperator<String> sourceAugmenter) {
        return compileStage(pack, source, programName, stage, sourceFile, config, sourceAugmenter,
                Map.of());
    }

    private CompiledStage compileStage(ShaderPack pack, PackSource source, String programName,
                                       ProgramStage stage, String sourceFile, ShaderConfig config,
                                       java.util.function.UnaryOperator<String> sourceAugmenter,
                                       Map<String, String> extraDefines) {
        Map<String, String> defines = buildDefines(pack, config, stage, programName);
        defines.putAll(extraDefines);
        Preprocessor preprocessor = new Preprocessor(source).defineAll(defines)
                .lockMacros(optionNames(pack));
        if (pack != null && pack.properties() != null) {
            for (ShaderProperties.ShaderOption option : pack.properties().options()) {
                if (option.kind() == ShaderProperties.ShaderOption.Kind.PROFILE || option.defineStyle()) {
                    continue;
                }
                String value = config == null ? option.defaultValue()
                        : config.option(pack.id(), option.name(), option.defaultValue());
                if (value != null && !value.isEmpty()) {
                    preprocessor.overrideConst(option.name(), value);
                }
            }
        }
        PreprocessedSource preprocessed = preprocessor.process(sourceFile);
        if (stage == ProgramStage.VERTEX && sourceAugmenter != null) {
            String augmented = sourceAugmenter.apply(preprocessed.source());
            if (augmented != null && !augmented.equals(preprocessed.source())) {
                preprocessed = new PreprocessedSource(preprocessed.entryFile(), augmented,
                        preprocessed.version(), preprocessed.es(), preprocessed.includedFiles(),
                        preprocessed.outputTargets());
            }
        }
        String key = cacheKey(pack, programName, stage, defines, preprocessed);

        var cachedSpirv = cache.getSpirv(key);
        if (cachedSpirv.isPresent()) {
            var cachedMetadata = cache.getMetadata(key);
            if (cachedMetadata.isPresent()) {
                String ir = cache.getIr(key).orElse("");
                return new CompiledStage(programName, stage, key, cachedSpirv.get(),
                        true, 0L, ir, cachedMetadata.get());
            }
            // Metadata missing/corrupt: fall through and recompile so the
            // render bridge always receives complete binding information.
        }

        long startNanos = System.nanoTime();
        if (stage == ProgramStage.COMPUTE) {
            List<String> extensions = collectExtensions(source, preprocessed);
            ShadercComputeCompiler.Result result = ShadercComputeCompiler.compile(
                    programName, preprocessed.source(), extensions);
            byte[] spirv = result.spirv();
            if (!ShaderDiskCache.isValidSpirv(spirv)) {
                throw new ShaderCompileException("compute compiler produced invalid SPIR-V ("
                        + (spirv == null ? 0 : spirv.length) + " bytes)", sourceFile, 0);
            }
            List<StageMetadata.ComputeResource> resources = new ArrayList<>();
            List<StageMetadata.SamplerInfo> samplers = new ArrayList<>();
            for (ShadercComputeCompiler.Resource resource : result.resources()) {
                String kind = resource.kind() == null ? "" : resource.kind().name();
                resources.add(new StageMetadata.ComputeResource(resource.name(), kind,
                        resource.binding(), resource.glslType()));
                if ("COMBINED_SAMPLER".equals(kind)) {
                    samplers.add(new StageMetadata.SamplerInfo(resource.name(), resource.binding()));
                }
            }
            boolean hasUniformBlock = result.uniformBlockSize() > 0;
            String blockName = hasUniformBlock ? StageMetadata.PACKED_UNIFORM_BLOCK_NAME : null;
            StageMetadata metadata = new StageMetadata(StageMetadata.SCHEMA_VERSION,
                    blockName,
                    hasUniformBlock ? result.uniformBlockBinding() : -1,
                    result.uniformBlockSize(),
                    result.uniformOffsets(),
                    result.uniformTypes(),
                    List.of(),
                    samplers,
                    List.of(),
                    preprocessed.outputTargets(),
                    resources,
                    result.localSizeX(), result.localSizeY(), result.localSizeZ(),
                    result.workGroupsRelativeX() == null ? 0f : result.workGroupsRelativeX(),
                    result.workGroupsRelativeY() == null ? 0f : result.workGroupsRelativeY(),
                    result.workGroupsX() == null ? 0 : result.workGroupsX(),
                    result.workGroupsY() == null ? 0 : result.workGroupsY(),
                    result.workGroupsZ() == null ? 0 : result.workGroupsZ());
            long millis = (System.nanoTime() - startNanos) / 1_000_000L;
            String irText = result.rewrittenSource() == null ? "" : result.rewrittenSource();
            cache.putSpirv(key, spirv);
            cache.putMetadata(key, metadata);
            cache.putIr(key, irText);
            return new CompiledStage(programName, stage, key, spirv, false, millis, irText, metadata);
        }
        PreprocessedSource parseSource = preprocessed;
        if (stage == ProgramStage.VERTEX) {
            String rewritten = rewriteVertexCompatibility(preprocessed.source());
            if (!rewritten.equals(preprocessed.source())) {
                parseSource = new PreprocessedSource(preprocessed.entryFile(), rewritten,
                        preprocessed.version(), preprocessed.es(), preprocessed.includedFiles(),
                        preprocessed.outputTargets());
            }
        }
        IrModule module = GlslParser.parse(parseSource, stage);
        SemanticAnalyzer.analyze(module);
        byte[] spirv = SpirvCompiler.compile(module);
        if (!ShaderDiskCache.isValidSpirv(spirv)) {
            throw new ShaderCompileException("SPIR-V emitter produced invalid output ("
                    + (spirv == null ? 0 : spirv.length) + " bytes)", sourceFile, 0);
        }
        StageMetadata metadata = buildMetadata(module);
        if (!preprocessed.outputTargets().isEmpty()) {
            metadata = metadata.withOutputTargets(preprocessed.outputTargets());
        }
        long millis = (System.nanoTime() - startNanos) / 1_000_000L;
        String irText = IrTextWriter.write(module);

        cache.putSpirv(key, spirv);
        cache.putMetadata(key, metadata);
        cache.putIr(key, irText);
        return new CompiledStage(programName, stage, key, spirv, false, millis, irText, metadata);
    }

    private static int indexOfMain(String source) {
        if (source == null) {
            return -1;
        }
        java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile("\\bvoid\\s+main\\s*\\(").matcher(source);
        return matcher.find() ? matcher.start() : -1;
    }

    private static String defaultGeometryInterfaceValue(String name, String typeName) {
        String lower = name == null ? "" : name.toLowerCase(java.util.Locale.ROOT);
        if (lower.contains("textureresolution")) {
            return "16.0";
        }
        String type = typeName == null ? "float" : typeName.trim();
        return switch (type) {
            case "float" -> "0.0";
            case "int" -> "0";
            case "uint" -> "0u";
            case "vec2" -> "vec2(0.0)";
            case "vec3" -> "vec3(0.0)";
            case "vec4" -> "vec4(0.0)";
            case "ivec2" -> "ivec2(0)";
            case "ivec3" -> "ivec3(0)";
            case "ivec4" -> "ivec4(0)";
            case "uvec2" -> "uvec2(0u)";
            case "uvec3" -> "uvec3(0u)";
            case "uvec4" -> "uvec4(0u)";
            case "mat3" -> "mat3(1.0)";
            case "mat4" -> "mat4(1.0)";
            default -> "0.0";
        };
    }

    // ---- Whole pack ------------------------------------------------------

    public CompiledShaderPack compilePack(ShaderPack pack) {
        return compilePack(pack, () -> false, null);
    }

    public CompiledShaderPack compilePack(ShaderPack pack, BooleanSupplier cancelled) {
        return compilePack(pack, cancelled, null);
    }

    /**
     * Compiles every supported stage of {@code pack}. Individual stage
     * failures are collected in {@link CompiledShaderPack#errors()} and never
     * abort compilation of other programs. When {@code cancelled} becomes
     * {@code true}, compilation stops after the current stage.
     */
    public CompiledShaderPack compilePack(ShaderPack pack, BooleanSupplier cancelled,
                                          Consumer<StageProgress> progress) {
        long startNanos = System.nanoTime();
        String packId = pack == null ? "" : pack.id();
        List<CompiledProgram> programs = new ArrayList<>();
        List<CompileError> errors = new ArrayList<>();
        int cachedStages = 0;
        int compiledStages = 0;
        int failedStages = 0;
        boolean wasCancelled = false;

        if (pack == null) {
            return new CompiledShaderPack("", null, programs, errors, 0, 0, 0, 0,
                    (System.nanoTime() - startNanos) / 1_000_000L, false);
        }
        List<ShaderProgram> enabledPrograms = new ArrayList<>();
        int totalStages = 0;
        for (ShaderProgram program : pack.supportedPrograms()) {
            if (!isProgramEnabled(pack, config, program)) {
                continue;
            }
            enabledPrograms.add(program);
            for (ProgramStage stage : program.sourceFiles().keySet()) {
                if (stage.supportedByVulkanBackend()) {
                    totalStages++;
                }
            }
        }

        CrythstShader.LOGGER.info("Compiling shader pack {} ({})", pack.id(), pack.format().displayName());
        try (PackSource source = pack.openSource()) {
            outer:
            for (ShaderProgram program : enabledPrograms) {
                if (isCancelled(cancelled)) {
                    wasCancelled = true;
                    break;
                }
                EnumMap<ProgramStage, CompiledStage> stageMap = new EnumMap<>(ProgramStage.class);
                for (Map.Entry<ProgramStage, String> entry : program.sourceFiles().entrySet()) {
                    ProgramStage stage = entry.getKey();
                    String sourceFile = entry.getValue();
                    if (!stage.supportedByVulkanBackend()) {
                        continue;
                    }
                    if (isCancelled(cancelled)) {
                        wasCancelled = true;
                        break outer;
                    }
                    try {
                        CompiledStage compiled = compileStage(pack, source, program.name(), stage,
                                sourceFile, config);
                        stageMap.put(stage, compiled);
                        if (compiled.fromCache()) {
                            cachedStages++;
                        } else {
                            compiledStages++;
                        }
                        if (progress != null) {
                            int completed = cachedStages + compiledStages + failedStages;
                            progress.accept(new StageProgress(program.name(), stage.name(),
                                    totalStages, completed, cachedStages, compiledStages,
                                    failedStages, program.name(), stage.name(), null));
                        }
                    } catch (Throwable failure) {
                        CompileError error = toError(program.name(), stage, sourceFile, failure);
                        // Iris always defines MC_NORMAL_MAP/MC_SPECULAR_MAP. Some packs
                        // only compile with those defines present, while others render
                        // better without them (they fall back to flat normals instead of
                        // sampling placeholder atlases). Retry once with the PBR
                        // defines enabled before giving up on the stage.
                        if (needsPbrDefines(error)) {
                            try {
                                CompiledStage retried = compileStage(pack, source, program.name(),
                                        stage, sourceFile, config, null, PBR_FALLBACK_DEFINES);
                                stageMap.put(stage, retried);
                                if (retried.fromCache()) {
                                    cachedStages++;
                                } else {
                                    compiledStages++;
                                }
                                CrythstShader.LOGGER.info(
                                        "Retried {} [{}] with PBR defines after: {}",
                                        program.name(), stage.name(), error.describe());
                                continue;
                            } catch (Throwable retryFailure) {
                                failure = retryFailure;
                                error = toError(program.name(), stage, sourceFile, failure);
                            }
                        }
                        failedStages++;
                        errors.add(error);
                        CrythstShader.LOGGER.warn("Shader compile failed: {}", error.describe());
                        if (progress != null) {
                            int completed = cachedStages + compiledStages + failedStages;
                            progress.accept(new StageProgress(program.name(), stage.name(),
                                    totalStages, completed, cachedStages, compiledStages,
                                    failedStages, program.name(), stage.name(), error.describe()));
                        }
                    }
                }
                if (stageMap.containsKey(ProgramStage.VERTEX)
                        && stageMap.containsKey(ProgramStage.FRAGMENT)
                        && program.sourceFiles().containsKey(ProgramStage.GEOMETRY)) {
                    List<StageMetadata.InterfaceInfo> missingInputs =
                            SpirvLinker.missingFragmentInputs(stageMap.get(ProgramStage.VERTEX),
                                    stageMap.get(ProgramStage.FRAGMENT));
                    if (!missingInputs.isEmpty()) {
                        StringBuilder decls = new StringBuilder();
                        StringBuilder assigns = new StringBuilder();
                        for (StageMetadata.InterfaceInfo info : missingInputs) {
                            decls.append("layout(location = ").append(Math.max(0, info.location()))
                                    .append(") ").append(info.flat() ? "flat " : "")
                                    .append("out ").append(info.typeName()).append(' ')
                                    .append(info.name()).append(";\n");
                            assigns.append(info.name()).append(" = ")
                                    .append(defaultGeometryInterfaceValue(info.name(), info.typeName()))
                                    .append(";\n");
                        }
                        java.util.function.UnaryOperator<String> augment = src -> {
                            int mainIdx = indexOfMain(src);
                            if (mainIdx < 0) {
                                return src;
                            }
                            int brace = src.indexOf('{', mainIdx);
                            if (brace < 0) {
                                return src;
                            }
                            return src.substring(0, mainIdx) + decls + src.substring(mainIdx, brace + 1)
                                    + "\n" + assigns + src.substring(brace + 1);
                        };
                        stageMap.put(ProgramStage.VERTEX, compileStage(pack, source, program.name(),
                                ProgramStage.VERTEX, program.sourceFiles().get(ProgramStage.VERTEX),
                                config, augment));
                        CrythstShader.LOGGER.info("Synthesized {} geometry-shader interface output(s) for {}: {}",
                                missingInputs.size(), program.name(), missingInputs);
                    }
                }
                if (stageMap.containsKey(ProgramStage.VERTEX)
                        && stageMap.containsKey(ProgramStage.FRAGMENT)) {
                    try {
                        SpirvLinker.Result linked = SpirvLinker.link(
                                stageMap.get(ProgramStage.VERTEX),
                                stageMap.get(ProgramStage.FRAGMENT));
                        stageMap.put(ProgramStage.VERTEX, linked.vertex());
                        stageMap.put(ProgramStage.FRAGMENT, linked.fragment());
                    } catch (Throwable failure) {
                        CrythstShader.LOGGER.warn("Could not link shader stages for {}: {}",
                                program.name(), failure.toString());
                    }
                }
                if (!stageMap.isEmpty()) {
                    programs.add(new CompiledProgram(program.name(), program.kind(), stageMap));
                }
            }
        } catch (Throwable failure) {
            failedStages++;
            CompileError error = toError("", null, "", failure);
            errors.add(error);
            CrythstShader.LOGGER.warn("Shader compile failed: {}", error.describe());
        }

        long totalMillis = (System.nanoTime() - startNanos) / 1_000_000L;
        CompiledShaderPack result = new CompiledShaderPack(packId, pack, programs, errors,
                totalStages, cachedStages, compiledStages, failedStages, totalMillis, wasCancelled);
        CrythstShader.LOGGER.info("Shader pack {} finished in {} ms: {} stages ({} cached, {} compiled, {} failed){}",
                packId, totalMillis, totalStages, cachedStages, compiledStages, failedStages,
                wasCancelled ? " [cancelled]" : "");
        return result;
    }

    private static boolean isCancelled(BooleanSupplier cancelled) {
        return cancelled != null && cancelled.getAsBoolean();
    }

    private static CompileError toError(String programName, ProgramStage stage,
                                        String sourceFile, Throwable failure) {
        String file = sourceFile;
        int line = -1;
        String message;
        if (failure instanceof ShaderCompileException compileFailure) {
            if (compileFailure.file() != null && !compileFailure.file().isEmpty()) {
                file = compileFailure.file();
            }
            if (compileFailure.line() > 0) {
                line = compileFailure.line();
            }
            message = compileFailure.getMessage();
        } else {
            message = failure.getClass().getSimpleName()
                    + (failure.getMessage() == null ? "" : ": " + failure.getMessage());
        }
        Throwable cause = failure.getCause();
        if (cause != null) {
            message += " (caused by " + cause.getClass().getSimpleName()
                    + (cause.getMessage() == null ? "" : ": " + cause.getMessage()) + ")";
        }
        return new CompileError(programName == null ? "" : programName, stage,
                file == null ? "" : file, line, message);
    }
}
