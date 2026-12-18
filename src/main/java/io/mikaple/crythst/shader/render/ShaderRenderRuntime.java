package io.mikaple.crythst.shader.render;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.PolygonMode;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import com.mojang.renderpearl.api.pipeline.ShaderType;
import com.mojang.renderpearl.api.pipeline.SpvModule;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import io.mikaple.crythst.shader.CrythstShader;
import io.mikaple.crythst.shader.compile.AsyncShaderCompiler;
import io.mikaple.crythst.shader.compile.CompiledProgram;
import io.mikaple.crythst.shader.compile.CompiledShaderPack;
import io.mikaple.crythst.shader.compile.CompiledStage;
import io.mikaple.crythst.shader.compile.StageMetadata;
import io.mikaple.crythst.shader.config.ShaderConfig;
import io.mikaple.crythst.shader.ir.IrModule;
import io.mikaple.crythst.shader.lang.GlslParser;
import io.mikaple.crythst.shader.lang.PreprocessedSource;
import io.mikaple.crythst.shader.lang.SemanticAnalyzer;
import io.mikaple.crythst.shader.pack.PackSource;
import io.mikaple.crythst.shader.pack.ProgramKind;
import io.mikaple.crythst.shader.pack.ProgramStage;
import io.mikaple.crythst.shader.pack.RenderTargetConfig;
import io.mikaple.crythst.shader.spirv.SpirvCompiler;
import net.minecraft.client.Camera;
import net.minecraft.client.renderer.state.GameRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.world.level.material.FogType;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import java.io.IOException;
import java.io.InputStream;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.texture.TextureAtlas;
import org.joml.Vector4f;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * RenderPearl/Vulkan runtime for compiled shader packs.
 *
 * <p>Captures vanilla terrain section geometry and feature RenderType draws
 * each frame, replays them with the pack's {@code shadow*} and
 * {@code gbuffers_*} vertex+fragment programs into real shadow/G-buffer
 * targets ({@link GeometryRenderer}), and then executes the pack's deferred,
 * composite and final fullscreen programs as post-processing passes.</p>
 */
public final class ShaderRenderRuntime {
    private static final int MAX_COLOR_ATTACHMENTS = 4;

    private CompiledShaderPack activeResult;
    private ActivePack active;
    private boolean loggedError;
    private float frameTimeSeconds;
    private long frameCounter;
    private float partialTick;
    private static volatile boolean wireframeEnabled;
    Matrix4f lastModelView = new Matrix4f();
    Matrix4f lastProjection = new Matrix4f();
    Matrix4f lastShadowModelView = new Matrix4f();
    Matrix4f lastShadowProjection = new Matrix4f();
    double[] lastCameraPos = new double[]{0, 0, 0};
    float lastWetness;
    private volatile float shadowDistance = 128.0f;

    public float shadowDistance() {
        return shadowDistance;
    }

    public void setShadowDistance(float distance) {
        if (distance > 8.0f && distance < 2048.0f) {
            shadowDistance = distance;
        }
    }

    public boolean isWireframeEnabled() {
        return wireframeEnabled;
    }

    public void setWireframeEnabled(boolean enabled) {
        wireframeEnabled = enabled;
    }

    public synchronized void onFrameEnd(long gameTime, float partialTick) {
        this.frameTimeSeconds = (System.nanoTime() / 1_000_000_000.0f) % 3600.0f;
        this.frameCounter++;
        this.partialTick = partialTick;
    }

    public synchronized boolean hasActiveStages() {
        refreshActive();
        return active != null && active.hasRunnableStages();
    }

    public synchronized void releaseActive() {
        if (active != null) {
            active.close();
            active = null;
            activeResult = null;
        }
    }

    private void refreshActive() {
        AsyncShaderCompiler compiler = AsyncShaderCompiler.get();
        CompiledShaderPack latest = compiler.latestResult();
        ShaderConfig config = ShaderConfig.get();
        if (latest == null || latest.pack() == null || !latest.pack().id().equals(config.selectedPack)) {
            if (active != null) {
                active.close();
                active = null;
                activeResult = null;
            }
            return;
        }
        if (latest == activeResult) {
            return;
        }
        if (active != null) {
            active.close();
        }
        active = new ActivePack(latest);
        activeResult = latest;
        loggedError = false;
        CrythstShader.LOGGER.info("Activated shader pack {} on the Vulkan runtime ({} runnable stage(s))",
                latest.pack().id(), active.stages.size());
    }

    public synchronized void renderMainTarget(float partialTick) {
        this.partialTick = partialTick;
        refreshActive();
        if (active == null) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.gameRenderer == null) {
            return;
        }
        RenderTarget main = minecraft.gameRenderer.mainRenderTarget();
        if (main == null || main.getColorTexture() == null || main.getColorTextureView() == null
                || main.width <= 0 || main.height <= 0) {
            return;
        }
        try {
            this.shadowDistance = active.shadowDistance;
            active.render(minecraft, main, this);
        } catch (Throwable error) {
            if (!loggedError) {
                loggedError = true;
                CrythstShader.LOGGER.error("Crythst Shader post-processing pass failed", error);
            }
        }
    }

    // ---- GPU format/layout helpers --------------------------------------

    private static GpuFormat gpuFormat(String name) {
        if (name == null) {
            return GpuFormat.RGBA16_FLOAT;
        }
        return switch (name.trim().toUpperCase(Locale.ROOT)) {
            case "RGBA8", "RGBA8_UNORM", "RGBA" -> GpuFormat.RGBA8_UNORM;
            case "RGBA16", "RGBA16_UNORM" -> GpuFormat.RGBA16_UNORM;
            case "RGBA32F", "RGBA32_FLOAT" -> GpuFormat.RGBA32_FLOAT;
            case "RGBA8UI", "RGBA8_UINT" -> GpuFormat.RGBA8_UINT;
            case "RGBA16UI", "RGBA16_UINT" -> GpuFormat.RGBA16_UINT;
            case "RGBA32UI", "RGBA32_UINT" -> GpuFormat.RGBA32_UINT;
            case "RGBA8I", "RGBA8_SINT" -> GpuFormat.RGBA8_SINT;
            case "RGBA16I", "RGBA16_SINT" -> GpuFormat.RGBA16_SINT;
            case "RGBA32I", "RGBA32_SINT" -> GpuFormat.RGBA32_SINT;
            case "RGB10_A2", "RGB10A2_UNORM" -> GpuFormat.RGB10A2_UNORM;
            case "R11F_G11F_B10F", "RG11B10_FLOAT" -> GpuFormat.RG11B10_FLOAT;
            case "R8", "R8_UNORM" -> GpuFormat.R8_UNORM;
            case "RG8", "RG8_UNORM" -> GpuFormat.RG8_UNORM;
            case "RGB8", "RGB8_UNORM" -> GpuFormat.RGB8_UNORM;
            default -> GpuFormat.RGBA16_FLOAT;
        };
    }

    private static final Map<String, RenderPassLayout> LAYOUT_CACHE = new LinkedHashMap<>();

    private static synchronized RenderPassLayout layoutForFormats(List<GpuFormat> formats) {
        StringBuilder key = new StringBuilder();
        for (GpuFormat format : formats) {
            key.append(format.name()).append(',');
        }
        String k = key.toString();
        RenderPassLayout existing = LAYOUT_CACHE.get(k);
        if (existing != null) {
            return existing;
        }
        GpuFormat first = formats.getFirst();
        GpuFormat[] rest = new GpuFormat[Math.max(0, formats.size() - 1)];
        for (int i = 1; i < formats.size(); i++) {
            rest[i - 1] = formats.get(i);
        }
        RenderPassLayout layout = RenderPassLayout.simple("crythst_shader_" + k, first, rest);
        LAYOUT_CACHE.put(k, layout);
        return layout;
    }

    private static ByteBuffer copyOffHeap(byte[] bytes) {
        ByteBuffer buffer = MemoryUtil.memCalloc(bytes.length);
        buffer.put(bytes).flip();
        return buffer;
    }

    private static List<CompiledRenderPipeline.CreateInfo.Uniform> uniformsFor(StageMetadata metadata) {
        List<CompiledRenderPipeline.CreateInfo.Uniform> uniforms = new ArrayList<>();
        if (metadata.uniformBlockName() != null && !metadata.uniformBlockName().isBlank()) {
            uniforms.add(new CompiledRenderPipeline.CreateInfo.Uniform(
                    metadata.uniformBlockName(), 0, metadata.uniformBlockBinding(),
                    UniformType.UNIFORM_BUFFER, null));
        }
        for (StageMetadata.BlockInfo block : metadata.blocks()) {
            uniforms.add(new CompiledRenderPipeline.CreateInfo.Uniform(
                    block.name(), 0, block.binding(), UniformType.UNIFORM_BUFFER, null));
        }
        for (StageMetadata.SamplerInfo sampler : metadata.samplers()) {
            uniforms.add(new CompiledRenderPipeline.CreateInfo.Uniform(
                    sampler.name(), 0, sampler.binding(),
                    UniformType.COMBINED_IMAGE_SAMPLER, null));
        }
        return uniforms;
    }

    private static CompiledRenderPipeline createPipeline(GpuDevice device, String name,
                                                         byte[] fragmentSpirv, StageMetadata metadata,
                                                         List<GpuFormat> formats) {
        try {
            byte[] vertexSpirv = buildFullscreenVertex(metadata);
            List<SpvModule> modules = new ArrayList<>();
            ByteBuffer vertexBuffer = copyOffHeap(vertexSpirv);
            SpvModule vertexModule = device.createSpvModule(
                    "crythst_shader_fullscreen.vsh", vertexBuffer, ShaderType.VERTEX, "main");
            modules.add(vertexModule);
            ByteBuffer fragmentBuffer = copyOffHeap(fragmentSpirv);
            SpvModule fragmentModule = device.createSpvModule(name + ".fsh", fragmentBuffer,
                    ShaderType.FRAGMENT, "main");
            modules.add(fragmentModule);
            List<ColorTargetState> colorTargets = new ArrayList<>();
            for (int i = 0; i < formats.size(); i++) {
                colorTargets.add(ColorTargetState.DEFAULT);
            }
            RenderPassLayout layout = layoutForFormats(formats);
            CompiledRenderPipeline.CreateInfo info = new CompiledRenderPipeline.CreateInfo(
                    "crythst_shader/" + name,
                    List.copyOf(modules),
                    List.of(),
                    List.of(),
                    uniformsFor(metadata),
                    0,
                    null,
                    wireframeEnabled ? PolygonMode.WIREFRAME : PolygonMode.FILL,
                    false,
                    List.copyOf(colorTargets),
                    PrimitiveTopology.TRIANGLES,
                    layout.subpass(0));
            CompiledRenderPipeline.Pending pending = device.compilePipeline(info);
            for (SpvModule module : modules) {
                module.close();
            }
            return pending.finishCompile();
        } catch (Throwable error) {
            CrythstShader.LOGGER.error("Failed to create Vulkan pipeline for {}", name, error);
            return null;
        }
    }

    // ---- Blit shader -----------------------------------------------------

    private static byte[] blitShaderSpirv;
    private static StageMetadata blitMetadata;

    private static synchronized byte[] blitSpirv() {
        if (blitShaderSpirv == null) {
            String source = """
                    #version 330
                    uniform sampler2D source;
                    in vec2 uv;
                    out vec4 fragColor;
                    void main() {
                        fragColor = texture(source, uv);
                    }
                    """;
            IrModule module = GlslParser.parse(new PreprocessedSource("crythst_blit.fsh",
                    source, 330, false, Set.of()), ProgramStage.FRAGMENT);
            SemanticAnalyzer.analyze(module);
            blitShaderSpirv = SpirvCompiler.compile(module);
            var sourceVar = module.findGlobal("source");
            int sourceBinding = sourceVar == null ? 0 : sourceVar.spirvBinding;
            blitMetadata = new StageMetadata(StageMetadata.SCHEMA_VERSION, null, -1, 0,
                    Map.of(), Map.of(), List.of(),
                    List.of(new StageMetadata.SamplerInfo("source", sourceBinding)),
                    List.of(new StageMetadata.InterfaceInfo("uv", "vec2", 0, null)),
                    List.of(0));
        }
        return blitShaderSpirv;
    }

    private static StageMetadata blitMetadataInfo() {
        blitSpirv();
        return blitMetadata;
    }

    // ---- Active pack state ----------------------------------------------

    static final class TargetSlot {
        int width;
        int height;
        GpuFormat format;
        GpuTexture texture;
        GpuTextureView view;

        void ensure(GpuDevice device, int width, int height, GpuFormat format, float[] clearColor) {
            if (texture != null && this.width == width && this.height == height
                    && this.format == format) {
                return;
            }
            close();
            this.width = width;
            this.height = height;
            this.format = format;
            texture = device.createTexture("Crythst Shader colortex target",
                    GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_COPY_SRC
                            | GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_RENDER_ATTACHMENT,
                    format, width, height, 1, 1);
            view = device.createTextureView(texture);
            if (clearColor != null) {
                device.createCommandEncoder().clearColorTexture(texture,
                        new Vector4f(clearColor[0], clearColor[1], clearColor[2], clearColor[3]));
            }
        }

        void close() {
            if (view != null) {
                view.close();
                view = null;
            }
            if (texture != null) {
                texture.close();
                texture = null;
            }
            width = 0;
            height = 0;
        }
    }

    record LoadedTexture(GpuTextureView view, GpuSampler sampler, GpuTexture ownedTexture) {
    }

    static final class ActivePack {
        final CompiledShaderPack result;
        final RenderTargetConfig targetConfig;
        final List<StageRuntime> stages = new ArrayList<>();
        final Set<Integer> neededTargets = new LinkedHashSet<>();
        final Map<Integer, TargetSlot> colorTargets = new LinkedHashMap<>();
        final Map<GpuFormat, TextureTarget> scratchByFormat = new LinkedHashMap<>();
        final Map<GpuFormat, CompiledRenderPipeline> blitPipelines = new LinkedHashMap<>();
        final Map<String, LoadedTexture> loadedTextures = new LinkedHashMap<>();
        final Map<Integer, TargetSlot> gauxTargets = new LinkedHashMap<>();
        TextureTarget depthCopy1;
        TextureTarget depthCopy2;
        TextureTarget shadowDepth;
        TextureTarget shadowColor0;
        TextureTarget shadowColor1;
        TextureTarget gbufferDepth;
        int shadowResolution = 2048;
        float shadowDistance = 128.0f;
        GeometryRenderer geometryRenderer;
        final Set<Integer> geometryWrittenTargets = new LinkedHashSet<>();
        final boolean hasFinal;
        GpuTexture whiteTexture;
        GpuTextureView whiteView;
        GpuTexture blackTexture;
        GpuTextureView blackView;
        boolean texturesReady;

        ActivePack(CompiledShaderPack result) {
            this.result = result;
            this.targetConfig = result.pack() == null || result.pack().renderTargets() == null
                    ? RenderTargetConfig.empty() : result.pack().renderTargets();
            this.geometryRenderer = new GeometryRenderer(result, this);
            List<StageRuntime> collected = new ArrayList<>();
            for (CompiledProgram program : result.programs()) {
                ProgramKind kind = program.kind();
                if (kind != ProgramKind.DEFERRED && kind != ProgramKind.COMPOSITE
                        && kind != ProgramKind.FINAL) {
                    continue;
                }
                CompiledStage stage = program.stage(ProgramStage.FRAGMENT);
                if (stage == null || stage.metadata() == null || stage.spirv() == null
                        || stage.spirv().length < 20) {
                    continue;
                }
                collected.add(new StageRuntime(program, stage));
            }
            collected.sort(Comparator
                    .comparingInt((StageRuntime s) -> s.program.kind().pipelineOrder())
                    .thenComparing(s -> s.program.name(), ActivePack::compareProgramNames));
            stages.addAll(collected);
            boolean finalFound = false;
            for (StageRuntime stage : stages) {
                if (stage.program.kind() == ProgramKind.FINAL) {
                    finalFound = true;
                }
                if (stage.program.kind() != ProgramKind.FINAL
                        && stage.program.kind() != ProgramKind.SHADOW) {
                    for (int target : stage.logicalTargets()) {
                        if (target >= 0 && target <= 15) {
                            neededTargets.add(target);
                        }
                    }
                }
                for (StageMetadata.SamplerInfo sampler : stage.metadata.samplers()) {
                    int target = colortexIndex(sampler.name());
                    if (target >= 0) {
                        neededTargets.add(target);
                    }
                }
            }
            neededTargets.add(0);
            if (geometryRenderer != null) {
                for (int target : geometryRenderer.writtenTargets()) {
                    if (target >= 0 && target <= 15) {
                        neededTargets.add(target);
                    }
                }
            }
            try {
                var option = result.pack() == null || result.pack().properties() == null ? null
                        : result.pack().properties().option("shadowDistance");
                if (option != null && option.defaultValue() != null) {
                    String value = option.defaultValue().trim().replaceAll("[fFdD]$", "");
                    float parsed = Float.parseFloat(value);
                    if (parsed > 8f && parsed < 2048f) {
                        this.shadowDistance = parsed;
                    }
                }
            } catch (RuntimeException ignored) {
            }
            this.hasFinal = finalFound;
        }

        private static int compareProgramNames(String a, String b) {
            int ia = trailingNumber(a);
            int ib = trailingNumber(b);
            String pa = ia >= 0 ? a.substring(0, a.length() - Integer.toString(ia).length()) : a;
            String pb = ib >= 0 ? b.substring(0, b.length() - Integer.toString(ib).length()) : b;
            int cmp = pa.compareTo(pb);
            if (cmp != 0) {
                return cmp;
            }
            return Integer.compare(ia < 0 ? 0 : ia, ib < 0 ? 0 : ib);
        }

        private static int trailingNumber(String name) {
            int i = name.length();
            while (i > 0 && Character.isDigit(name.charAt(i - 1))) {
                i--;
            }
            if (i == name.length()) {
                return -1;
            }
            try {
                return Integer.parseInt(name.substring(i));
            } catch (NumberFormatException ignored) {
                return -1;
            }
        }

        private static int colortexIndex(String samplerName) {
            if (samplerName == null) {
                return -1;
            }
            String prefix;
            if (samplerName.startsWith("colortex")) {
                prefix = "colortex";
            } else if (samplerName.startsWith("colorimg")) {
                prefix = "colorimg";
            } else {
                return -1;
            }
            String suffix = samplerName.substring(prefix.length());
            if (suffix.isEmpty() || !Character.isDigit(suffix.charAt(0))) {
                return -1;
            }
            int i = 0;
            while (i < suffix.length() && Character.isDigit(suffix.charAt(i))) {
                i++;
            }
            try {
                return Integer.parseInt(suffix.substring(0, i));
            } catch (NumberFormatException ignored) {
                return -1;
            }
        }

        boolean hasRunnableStages() {
            return !stages.isEmpty();
        }

        void ensureTextures(GpuDevice device) {
            if (!texturesReady) {
                whiteTexture = device.createTexture("Crythst Shader white fallback",
                        GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_COPY_DST,
                        GpuFormat.RGBA8_UNORM, 1, 1, 1, 1);
                whiteView = device.createTextureView(whiteTexture);
                ByteBuffer pixel = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder());
                pixel.put((byte) 255).put((byte) 255).put((byte) 255).put((byte) 255).flip();
                device.createCommandEncoder().writeToTexture(whiteTexture, pixel, 0, 0, 0, 0, 1, 1);
                blackTexture = device.createTexture("Crythst Shader black fallback",
                        GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_COPY_DST,
                        GpuFormat.RGBA8_UNORM, 1, 1, 1, 1);
                blackView = device.createTextureView(blackTexture);
                ByteBuffer zero = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder());
                zero.put((byte) 0).put((byte) 0).put((byte) 0).put((byte) 255).flip();
                device.createCommandEncoder().writeToTexture(blackTexture, zero, 0, 0, 0, 0, 1, 1);
                texturesReady = true;
            }
        }

        void ensureTargets(GpuDevice device, int width, int height) {
            for (int index : neededTargets) {
                TargetSlot slot = colorTargets.computeIfAbsent(index, ignored -> new TargetSlot());
                RenderTargetConfig.Target spec = targetConfig.target(index);
                slot.ensure(device, width, height, gpuFormat(spec.format()), spec.clearColor());
            }
        }

        TextureTarget scratchFor(GpuDevice device, GpuFormat format, int width, int height) {
            TextureTarget scratch = scratchByFormat.get(format);
            if (scratch == null) {
                scratch = new TextureTarget("crythst_shader_snapshot", width, height, format, null);
                scratchByFormat.put(format, scratch);
            } else if (scratch.width != width || scratch.height != height) {
                scratch.resize(width, height);
            }
            return scratch;
        }

        void blit(CommandEncoder encoder, GpuTextureView destination, GpuFormat format,
                  GpuTextureView source, int width, int height, GpuSampler sampler) {
            GpuDevice device = RenderSystem.getDevice();
            CompiledRenderPipeline pipeline = blitPipelines.computeIfAbsent(format,
                    fmt -> createPipeline(device, "crythst_blit_" + fmt.name(),
                            blitSpirv(), blitMetadataInfo(), List.of(fmt)));
            if (pipeline == null) {
                return;
            }
            RenderPassDescriptor.Builder descriptor = RenderPassDescriptor.builder(
                    () -> "Crythst Shader blit", layoutForFormats(List.of(format)));
            descriptor.withAttachment(destination);
            try (RenderPass pass = encoder.createRenderPass(descriptor.build())) {
                pass.setPipeline(pipeline);
                pass.setUniform("source", source, sampler);
                pass.draw(3, 1, 0, 0);
            }
        }

        void render(Minecraft minecraft, RenderTarget main, ShaderRenderRuntime runtime) {
            GpuDevice device = RenderSystem.getDevice();
            ensureTextures(device);
            ensureTargets(device, main.width, main.height);
            CommandEncoder encoder = device.createCommandEncoder();
            ensureAuxTargets(device, encoder, minecraft, main);
            preloadDeclaredTextures(device, encoder, minecraft);
            FrameUniforms frameUniforms = new FrameUniforms(minecraft, runtime,
                    main.width, main.height, runtime.partialTick);
            GpuSampler linear = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
            GpuSampler nearest = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);

            // Clear declared render targets per frame.
            for (Map.Entry<Integer, TargetSlot> entry : colorTargets.entrySet()) {
                RenderTargetConfig.Target spec = targetConfig.target(entry.getKey());
                if (spec.clear() && entry.getValue().texture != null) {
                    encoder.clearColorTexture(entry.getValue().texture,
                            new Vector4f(spec.clearColor()[0], spec.clearColor()[1],
                                    spec.clearColor()[2], spec.clearColor()[3]));
                }
            }
            for (Map.Entry<Integer, TargetSlot> entry : gauxTargets.entrySet()) {
                if (entry.getValue().texture != null) {
                    encoder.clearColorTexture(entry.getValue().texture,
                            new Vector4f(0f, 0f, 0f, 0f));
                }
            }
            if (shadowDepth != null && shadowDepth.getDepthTexture() != null) {
                encoder.clearDepthTexture(shadowDepth.getDepthTexture(), 1.0);
            }
            if (shadowColor0 != null && shadowColor0.getColorTexture() != null) {
                encoder.clearColorTexture(shadowColor0.getColorTexture(),
                        new Vector4f(1f, 1f, 1f, 1f));
            }
            if (shadowColor1 != null && shadowColor1.getColorTexture() != null) {
                encoder.clearColorTexture(shadowColor1.getColorTexture(),
                        new Vector4f(0f, 0f, 0f, 0f));
            }
            if (gbufferDepth != null && gbufferDepth.getDepthTexture() != null) {
                encoder.clearDepthTexture(gbufferDepth.getDepthTexture(), 0.0);
            }
            geometryWrittenTargets.clear();
            if (geometryRenderer != null && geometryRenderer.hasPrograms()) {
                try {
                    geometryWrittenTargets.addAll(geometryRenderer.render(minecraft, device, encoder,
                            frameUniforms, main, this));
                } catch (Throwable error) {
                    CrythstShader.LOGGER.error("Crythst Shader geometry pass failed", error);
                }
                GeometryCapture.endFrame();
            }
            // Seed colortex0 with the vanilla main colour only when geometry
            // programs did not produce a real G-buffer colortex0.
            TargetSlot colortex0 = colorTargets.get(0);
            boolean seededColortex0 = false;
            if (!geometryWrittenTargets.contains(0) && colortex0 != null && colortex0.view != null
                    && main.getColorTextureView() != null) {
                blit(encoder, colortex0.view, colortex0.format,
                        main.getColorTextureView(), main.width, main.height, linear);
                seededColortex0 = true;
            }

            if (main.getDepthTexture() != null) {
                if (depthCopy1 != null && depthCopy1.getDepthTexture() != null) {
                    encoder.copyTextureToTexture(main.getDepthTexture(), depthCopy1.getDepthTexture(),
                            0, 0, 0, 0, 0, main.width, main.height);
                }
                if (depthCopy2 != null && depthCopy2.getDepthTexture() != null) {
                    encoder.copyTextureToTexture(main.getDepthTexture(), depthCopy2.getDepthTexture(),
                            0, 0, 0, 0, 0, main.width, main.height);
                }
            }
            GpuFormat mainFormat = main.getColorTexture().getFormat();
            Set<Integer> snapshotted = new LinkedHashSet<>();
            // colortex0 contains the vanilla main render. A target only becomes
            // valid after a successfully executed fullscreen stage writes it.
            Set<Integer> validTargets = new LinkedHashSet<>();
            validTargets.addAll(geometryWrittenTargets);
            if (seededColortex0) {
                validTargets.add(0);
            }
            boolean finalExecuted = false;
            boolean colortex0Dirty = false;
            for (int stageIndex = 0; stageIndex < stages.size(); stageIndex++) {
                StageRuntime stage = stages.get(stageIndex);
                if (stage.failed) {
                    continue;
                }
                boolean isFinal = stage.program.kind() == ProgramKind.FINAL;
                boolean isShadow = false;
                List<Integer> logicalTargets = isFinal ? List.of() : stage.logicalTargets();
                boolean outputMain = isFinal;
                // Skip fullscreen stages whose G-buffer/input targets were never
                // produced (for example because the pack needs geometry or
                // compute passes that RenderPearl cannot run through our bridge).
                Set<Integer> missingTargets = new LinkedHashSet<>();
                for (int required : stage.requiredColorTargets()) {
                    if (!validTargets.contains(required)) {
                        missingTargets.add(required);
                    }
                }
                if (!isFinal && !missingTargets.isEmpty()) {
                    continue;
                }
                if (isFinal && !validTargets.contains(0)) {
                    continue;
                }
                if (!isFinal && !hasFinal && stageIndex == stages.size() - 1
                        && logicalTargets.size() == 1 && logicalTargets.getFirst() == 0) {
                    // No final program: let the last colortex0 composite present.
                    outputMain = true;
                }
                List<GpuTextureView> attachments = new ArrayList<>();
                List<GpuFormat> outputFormats = new ArrayList<>();
                if (outputMain) {
                    attachments.add(main.getColorTextureView());
                    outputFormats.add(mainFormat);
                } else if (isShadow) {
                    if (shadowColor0 != null && shadowColor0.getColorTextureView() != null) {
                        attachments.add(shadowColor0.getColorTextureView());
                        outputFormats.add(GpuFormat.RGBA8_UNORM);
                    }
                    if (shadowColor1 != null && shadowColor1.getColorTextureView() != null) {
                        attachments.add(shadowColor1.getColorTextureView());
                        outputFormats.add(GpuFormat.RGBA8_UNORM);
                    }
                } else {
                    for (int target : logicalTargets) {
                        if (target < 0 || target > 15 || attachments.size() >= MAX_COLOR_ATTACHMENTS) {
                            continue;
                        }
                        TargetSlot slot = colorTargets.computeIfAbsent(target, ignored -> new TargetSlot());
                        RenderTargetConfig.Target spec = targetConfig.target(target);
                        slot.ensure(device, main.width, main.height, gpuFormat(spec.format()),
                                spec.clearColor());
                        attachments.add(slot.view);
                        outputFormats.add(slot.format);
                    }
                }
                if (attachments.isEmpty()) {
                    continue;
                }
                CompiledRenderPipeline pipeline = stage.ensurePipeline(device, outputFormats);
                if (pipeline == null) {
                    continue;
                }
                stage.ensureBuffers(device);

                // Snapshot any target that is both read and written by this pass.
                snapshotted.clear();
                Set<Integer> writtenLogical = new LinkedHashSet<>();
                if (outputMain && !isFinal) {
                    writtenLogical.add(0);
                } else if (!outputMain && !isShadow) {
                    writtenLogical.addAll(logicalTargets);
                }
                for (StageMetadata.SamplerInfo sampler : stage.metadata.samplers()) {
                    int target = colortexIndex(sampler.name());
                    if (target < 0 || !writtenLogical.contains(target)) {
                        continue;
                    }
                    if (!snapshotted.add(target)) {
                        continue;
                    }
                    TargetSlot slot = colorTargets.get(target);
                    if (slot == null || slot.texture == null) {
                        continue;
                    }
                    TextureTarget scratch = scratchFor(device, slot.format, main.width, main.height);
                    encoder.copyTextureToTexture(slot.texture, scratch.getColorTexture(),
                            0, 0, 0, 0, 0, main.width, main.height);
                }

                stage.uploadUniforms(encoder, frameUniforms);
                RenderPassDescriptor.Builder descriptor = RenderPassDescriptor.builder(
                        () -> "Crythst Shader " + stage.program.name(),
                        layoutForFormats(outputFormats));
                for (GpuTextureView attachment : attachments) {
                    descriptor.withAttachment(attachment);
                }
                try (RenderPass pass = encoder.createRenderPass(descriptor.build())) {
                    pass.setPipeline(pipeline);
                    stage.bindPackedUniform(pass);
                    stage.bindExplicitBlocks(pass);
                    for (StageMetadata.SamplerInfo sampler : stage.metadata.samplers()) {
                        String name = sampler.name();
                        GpuTextureView view;
                        GpuSampler chosen = nearest;
                        LoadedTexture override = resolveDeclaredTexture(device, encoder, minecraft,
                                stage.program.name(), name);
                        int target = colortexIndex(name);
                        if (override != null && override.view != null) {
                            view = override.view;
                            chosen = override.sampler == null ? nearest : override.sampler;
                        } else if (target >= 0) {
                            int resolvedTarget = target;
                            // Presentation fallback: if a final program expects
                            // an LDR/history target that was never produced, feed
                            // it the current colortex0 scene instead of black.
                            if (!validTargets.contains(target)) {
                                resolvedTarget = 0;
                            }
                            if (resolvedTarget == 0) {
                                TargetSlot slot = colorTargets.get(0);
                                view = slot == null || slot.view == null ? blackView : slot.view;
                                chosen = linear;
                            } else if (writtenLogical.contains(resolvedTarget)
                                    && snapshotted.contains(resolvedTarget)) {
                                TargetSlot slot = colorTargets.get(resolvedTarget);
                                TextureTarget scratch = slot == null ? null
                                        : scratchByFormat.get(slot.format);
                                view = scratch == null ? blackView : scratch.getColorTextureView();
                                chosen = linear;
                            } else {
                                TargetSlot slot = colorTargets.get(resolvedTarget);
                                view = slot == null || slot.view == null ? blackView : slot.view;
                                chosen = linear;
                            }
                        } else if (name.startsWith("depthtex")) {
                            int depthIndex = trailingNumber(name);
                            if (depthIndex == 1 && depthCopy1 != null
                                    && depthCopy1.getDepthTextureView() != null) {
                                view = depthCopy1.getDepthTextureView();
                            } else if (depthIndex == 2 && depthCopy2 != null
                                    && depthCopy2.getDepthTextureView() != null) {
                                view = depthCopy2.getDepthTextureView();
                            } else {
                                view = main.getDepthTextureView();
                            }
                            chosen = nearest;
                        } else if (name.startsWith("shadowtex") || name.equals("shadow")) {
                            if (shadowDepth != null && shadowDepth.getDepthTextureView() != null) {
                                view = shadowDepth.getDepthTextureView();
                            } else {
                                view = whiteView;
                            }
                            chosen = nearest;
                        } else if (name.equals("shadowcolor0") && shadowColor0 != null
                                && shadowColor0.getColorTextureView() != null) {
                            view = shadowColor0.getColorTextureView();
                        } else if (name.equals("shadowcolor1") && shadowColor1 != null
                                && shadowColor1.getColorTextureView() != null) {
                            view = shadowColor1.getColorTextureView();
                        } else if (name.startsWith("gaux")) {
                            int gauxIndex = trailingNumber(name);
                            TargetSlot slot = gauxTargets.get(gauxIndex);
                            view = slot == null || slot.view == null ? blackView : slot.view;
                            chosen = linear;
                        } else if (name.equals("gtexture") || name.equals("normals")
                                || name.equals("specular") || name.equals("lightmap")) {
                            view = whiteView;
                        } else {
                            view = blackView;
                        }
                        pass.setUniform(name, view, chosen);
                    }
                    pass.draw(3, 1, 0, 0);
                }
                if (outputMain) {
                    finalExecuted = true;
                } else {
                    for (int target : logicalTargets) {
                        if (target < 0 || target > 15) {
                            continue;
                        }
                        validTargets.add(target);
                        if (target == 0) {
                            colortex0Dirty = true;
                        }
                    }
                }
            }
            if (!finalExecuted && colortex0Dirty) {
                TargetSlot scene = colorTargets.get(0);
                if (scene != null && scene.view != null
                        && main.getColorTextureView() != null) {
                    blit(encoder, main.getColorTextureView(), mainFormat,
                            scene.view, main.width, main.height, linear);
                }
            }
            runtime.lastModelView.set(frameUniforms.modelView);
            runtime.lastProjection.set(frameUniforms.projection);
            runtime.lastCameraPos[0] = frameUniforms.camX;
            runtime.lastCameraPos[1] = frameUniforms.camY;
            runtime.lastCameraPos[2] = frameUniforms.camZ;
        }

        void ensureAuxTargets(GpuDevice device, CommandEncoder encoder, Minecraft minecraft,
                              RenderTarget main) {
            int width = main.width;
            int height = main.height;
            if (depthCopy1 == null) {
                depthCopy1 = new TextureTarget("crythst_depthtex1", width, height, null,
                        GpuFormat.D32_FLOAT);
            } else if (depthCopy1.width != width || depthCopy1.height != height) {
                depthCopy1.resize(width, height);
            }
            if (depthCopy2 == null) {
                depthCopy2 = new TextureTarget("crythst_depthtex2", width, height, null,
                        GpuFormat.D32_FLOAT);
            } else if (depthCopy2.width != width || depthCopy2.height != height) {
                depthCopy2.resize(width, height);
            }
            if (gbufferDepth == null) {
                gbufferDepth = new TextureTarget("crythst_gbuffer_depth", width, height, null,
                        GpuFormat.D32_FLOAT);
            } else if (gbufferDepth.width != width || gbufferDepth.height != height) {
                gbufferDepth.resize(width, height);
            }
            if (shadowResolution <= 0) {
                int parsed = 2048;
                try {
                    String value = result.pack().properties().option("shadowMapResolution") == null
                            ? null : result.pack().properties().option("shadowMapResolution").defaultValue();
                    if (value != null) {
                        parsed = (int) Double.parseDouble(value.trim().replaceAll("[fF]$", ""));
                    }
                } catch (RuntimeException ignored) {
                }
                shadowResolution = Math.max(256, Math.min(4096, parsed));
            }
            if (shadowDepth == null || shadowDepth.width != shadowResolution) {
                if (shadowDepth != null) {
                    shadowDepth.destroyBuffers();
                    shadowColor0.destroyBuffers();
                    shadowColor1.destroyBuffers();
                }
                shadowDepth = new TextureTarget("crythst_shadowtex", shadowResolution,
                        shadowResolution, null, GpuFormat.D32_FLOAT);
                shadowColor0 = new TextureTarget("crythst_shadowcolor0", shadowResolution,
                        shadowResolution, GpuFormat.RGBA8_UNORM, null);
                shadowColor1 = new TextureTarget("crythst_shadowcolor1", shadowResolution,
                        shadowResolution, GpuFormat.RGBA8_UNORM, null);
            }
            for (int i = 1; i <= 4; i++) {
                TargetSlot slot = gauxTargets.computeIfAbsent(i, ignored -> new TargetSlot());
                slot.ensure(device, width, height, GpuFormat.RGBA16_FLOAT,
                        new float[]{0f, 0f, 0f, 0f});
            }
        }

        void preloadDeclaredTextures(GpuDevice device, CommandEncoder encoder,
                                     Minecraft minecraft) {
            var declarations = targetConfig.textures();
            if (declarations.isEmpty()) {
                return;
            }
            // Texture uploads issue encoder commands and therefore must happen
            // before any render pass is opened.
            for (Map.Entry<String, RenderTargetConfig.PackTexture> entry : declarations.entrySet()) {
                if (!loadedTextures.containsKey(entry.getKey())) {
                    loadedTextures.put(entry.getKey(),
                            loadDeclaredTexture(device, encoder, minecraft, entry.getValue()));
                }
            }
        }

        LoadedTexture resolveDeclaredTexture(GpuDevice device, CommandEncoder encoder,
                                             Minecraft minecraft, String stageName,
                                             String samplerName) {
            var textures = targetConfig.textures();
            if (textures.isEmpty()) {
                return null;
            }
            String[] candidates = new String[]{stageName + "." + samplerName, samplerName,
                    samplerName.equals("noisetex") ? "noise" : samplerName};
            for (String key : candidates) {
                var declaration = textures.get(key);
                if (declaration == null) {
                    continue;
                }
                LoadedTexture loaded = loadedTextures.get(key);
                if (loaded != null) {
                    return loaded;
                }
                loaded = loadDeclaredTexture(device, encoder, minecraft, declaration);
                loadedTextures.put(key, loaded);
                return loaded;
            }
            return null;
        }

        LoadedTexture loadDeclaredTexture(GpuDevice device, CommandEncoder encoder,
                                          Minecraft minecraft,
                                          RenderTargetConfig.PackTexture declaration) {
            GpuSampler sampler = RenderSystem.getSamplerCache().getClampToEdge(
                    declaration.nearest() ? FilterMode.NEAREST : FilterMode.LINEAR,
                    declaration.mipmap());
            String path = declaration.path();
            try {
                if (path.startsWith("minecraft:")) {
                    if (path.contains("atlas/blocks")) {
                        var atlas = minecraft.getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS);
                        if (atlas != null && atlas.textureView() != null) {
                            return new LoadedTexture(atlas.textureView(), sampler, null);
                        }
                    }
                    Identifier id = Identifier.tryParse(path);
                    if (id != null) {
                        var resource = minecraft.getResourceManager().getResource(id);
                        if (resource.isPresent()) {
                            try (InputStream in = resource.get().open();
                                 NativeImage image = NativeImage.read(in)) {
                                return uploadImage(device, encoder, declaration.name(), image, sampler,
                                        declaration.mipmap());
                            }
                        }
                    }
                    return new LoadedTexture(blackView, sampler, null);
                }
                byte[] bytes = null;
                try (PackSource source = result.pack().openSource()) {
                    for (String candidate : new String[]{"shaders/" + path, path,
                            "shaders/tex/" + path}) {
                        bytes = source.readBytes(candidate);
                        if (bytes != null) {
                            break;
                        }
                    }
                }
                if (bytes != null && bytes.length > 8 && (bytes[0] & 0xff) == 0x89
                        && bytes[1] == 'P' && bytes[2] == 'N' && bytes[3] == 'G') {
                    try (NativeImage image = NativeImage.read(bytes)) {
                        return uploadImage(device, encoder, declaration.name(), image, sampler,
                                declaration.mipmap());
                    }
                }
                return new LoadedTexture(blackView, sampler, null);
            } catch (Throwable error) {
                CrythstShader.LOGGER.warn("Could not load shader pack texture {} ({})",
                        declaration.name(), path, error);
                return new LoadedTexture(blackView, sampler, null);
            }
        }

        LoadedTexture uploadImage(GpuDevice device, CommandEncoder encoder, String label,
                                  NativeImage image, GpuSampler sampler, boolean mipmap) {
            int width = image.getWidth();
            int height = image.getHeight();
            int levels = 1;
            if (mipmap && width > 0 && height > 0) {
                int max = Math.max(width, height);
                while ((1 << levels) <= max) {
                    levels++;
                }
                levels = Math.min(levels, 8);
            }
            GpuTexture texture = device.createTexture("Crythst texture " + label,
                    GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_COPY_DST,
                    GpuFormat.RGBA8_UNORM, width, height, 1, levels);
            byte[] pixels = new byte[width * height * 4];
            int index = 0;
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    int abgr = image.getPixel(x, y);
                    pixels[index++] = (byte) (abgr & 0xFF);
                    pixels[index++] = (byte) ((abgr >> 8) & 0xFF);
                    pixels[index++] = (byte) ((abgr >> 16) & 0xFF);
                    pixels[index++] = (byte) ((abgr >>> 24) & 0xFF);
                }
            }
            int levelW = width;
            int levelH = height;
            for (int level = 0; level < levels; level++) {
                ByteBuffer buffer = ByteBuffer.allocateDirect(pixels.length)
                        .order(ByteOrder.nativeOrder());
                buffer.put(pixels).flip();
                encoder.writeToTexture(texture, buffer, level, 0, 0, 0, levelW, levelH);
                if (level + 1 >= levels) {
                    break;
                }
                int nextW = Math.max(1, levelW / 2);
                int nextH = Math.max(1, levelH / 2);
                byte[] next = new byte[nextW * nextH * 4];
                for (int y = 0; y < nextH; y++) {
                    int y0 = Math.min(levelH - 1, y * 2);
                    int y1 = Math.min(levelH - 1, y0 + 1);
                    for (int x = 0; x < nextW; x++) {
                        int x0 = Math.min(levelW - 1, x * 2);
                        int x1 = Math.min(levelW - 1, x0 + 1);
                        for (int c = 0; c < 4; c++) {
                            int sum = (pixels[(y0 * levelW + x0) * 4 + c] & 0xFF)
                                    + (pixels[(y0 * levelW + x1) * 4 + c] & 0xFF)
                                    + (pixels[(y1 * levelW + x0) * 4 + c] & 0xFF)
                                    + (pixels[(y1 * levelW + x1) * 4 + c] & 0xFF);
                            next[(y * nextW + x) * 4 + c] = (byte) (sum / 4);
                        }
                    }
                }
                pixels = next;
                levelW = nextW;
                levelH = nextH;
            }
            GpuTextureView view = device.createTextureView(texture);
            if (mipmap && levels > 1) {
                sampler = RenderSystem.getSamplerCache().getClampToEdge(
                        sampler == null ? FilterMode.LINEAR : FilterMode.LINEAR, true);
            }
            return new LoadedTexture(view, sampler, texture);
        }

        void close() {
            for (StageRuntime stage : stages) {
                stage.close();
            }
            for (TargetSlot slot : colorTargets.values()) {
                slot.close();
            }
            colorTargets.clear();
            for (TextureTarget scratch : scratchByFormat.values()) {
                scratch.destroyBuffers();
            }
            scratchByFormat.clear();
            for (CompiledRenderPipeline pipeline : blitPipelines.values()) {
                if (pipeline != null) {
                    pipeline.close();
                }
            }
            blitPipelines.clear();
            for (LoadedTexture loaded : loadedTextures.values()) {
                if (loaded != null && loaded.ownedTexture != null) {
                    loaded.ownedTexture.close();
                }
            }
            loadedTextures.clear();
            for (TargetSlot slot : gauxTargets.values()) {
                slot.close();
            }
            gauxTargets.clear();
            if (depthCopy1 != null) {
                depthCopy1.destroyBuffers();
                depthCopy1 = null;
            }
            if (depthCopy2 != null) {
                depthCopy2.destroyBuffers();
                depthCopy2 = null;
            }
            if (shadowDepth != null) {
                shadowDepth.destroyBuffers();
                shadowDepth = null;
            }
            if (shadowColor0 != null) {
                shadowColor0.destroyBuffers();
                shadowColor0 = null;
            }
            if (shadowColor1 != null) {
                shadowColor1.destroyBuffers();
                shadowColor1 = null;
            }
            if (gbufferDepth != null) {
                gbufferDepth.destroyBuffers();
                gbufferDepth = null;
            }
            if (geometryRenderer != null) {
                geometryRenderer.close();
                geometryRenderer = null;
            }
            GeometryCapture.setActiveLayout(null, false);
            if (whiteView != null) {
                whiteView.close();
                whiteView = null;
            }
            if (whiteTexture != null) {
                whiteTexture.close();
                whiteTexture = null;
            }
            if (blackView != null) {
                blackView.close();
                blackView = null;
            }
            if (blackTexture != null) {
                blackTexture.close();
                blackTexture = null;
            }
            texturesReady = false;
        }
    }

    private static final class StageRuntime {
        final CompiledProgram program;
        final CompiledStage stage;
        final StageMetadata metadata;
        final Map<String, CompiledRenderPipeline> pipelines = new LinkedHashMap<>();
        boolean failed;
        GpuBuffer packedBuffer;
        final Map<String, GpuBuffer> blockBuffers = new LinkedHashMap<>();

        StageRuntime(CompiledProgram program, CompiledStage stage) {
            this.program = program;
            this.stage = stage;
            this.metadata = stage.metadata();
        }

        List<Integer> logicalTargets() {
            if (!metadata.outputTargets().isEmpty()) {
                return metadata.outputTargets();
            }
            return List.of(0);
        }

        Set<Integer> requiredColorTargets() {
            Set<Integer> required = new LinkedHashSet<>();
            for (StageMetadata.SamplerInfo sampler : metadata.samplers()) {
                int target = ActivePack.colortexIndex(sampler.name());
                if (target >= 0) {
                    required.add(target);
                }
            }
            return required;
        }

        CompiledRenderPipeline ensurePipeline(GpuDevice device, List<GpuFormat> formats) {
            if (failed) {
                return null;
            }
            StringBuilder key = new StringBuilder();
            for (GpuFormat format : formats) {
                key.append(format.name()).append(',');
            }
            String k = key.toString();
            if (pipelines.containsKey(k)) {
                return pipelines.get(k);
            }
            CompiledRenderPipeline compiled = createPipeline(device,
                    program.name() + "_" + k, stage.spirv(), metadata, formats);
            if (compiled == null) {
                failed = true;
                CrythstShader.LOGGER.warn("Could not compile Vulkan pipeline for shader program {}",
                        program.name());
                return null;
            }
            pipelines.put(k, compiled);
            return compiled;
        }

        void ensureBuffers(GpuDevice device) {
            if (metadata.uniformBlockSize() > 0 && packedBuffer == null) {
                packedBuffer = device.createBuffer(() -> "Crythst Shader " + program.name() + " uniforms",
                        GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST,
                        Math.max(16, metadata.uniformBlockSize()));
            }
            for (StageMetadata.BlockInfo block : metadata.blocks()) {
                if (!blockBuffers.containsKey(block.name())) {
                    blockBuffers.put(block.name(), device.createBuffer(
                            () -> "Crythst Shader " + program.name() + " " + block.name(),
                            GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST,
                            Math.max(16, block.size())));
                }
            }
        }

        void uploadUniforms(CommandEncoder encoder, FrameUniforms uniforms) {
            if (packedBuffer != null && metadata.uniformBlockSize() > 0) {
                ByteBuffer data = ByteBuffer.allocateDirect(Math.max(16, metadata.uniformBlockSize()))
                        .order(ByteOrder.nativeOrder());
                for (Map.Entry<String, Integer> entry : metadata.uniformOffsets().entrySet()) {
                    String name = entry.getKey();
                    int offset = entry.getValue();
                    String type = metadata.uniformTypes().get(name);
                    writeUniformValue(data, offset, type, name, uniforms);
                }
                data.position(0).limit(Math.max(16, metadata.uniformBlockSize()));
                encoder.writeToBuffer(packedBuffer.slice(0, data.limit()), data);
            }
            for (StageMetadata.BlockInfo block : metadata.blocks()) {
                GpuBuffer buffer = blockBuffers.get(block.name());
                if (buffer == null) {
                    continue;
                }
                ByteBuffer data = ByteBuffer.allocateDirect(Math.max(16, block.size()))
                        .order(ByteOrder.nativeOrder());
                for (Map.Entry<String, Integer> entry : block.fieldOffsets().entrySet()) {
                    String fieldName = entry.getKey();
                    String type = block.fieldTypes().get(fieldName);
                    writeUniformValue(data, entry.getValue(), type, fieldName, uniforms);
                }
                data.position(0).limit(Math.max(16, block.size()));
                encoder.writeToBuffer(buffer.slice(0, data.limit()), data);
            }
        }

        void bindPackedUniform(RenderPass pass) {
            if (packedBuffer != null && metadata.uniformBlockName() != null
                    && !metadata.uniformBlockName().isBlank()) {
                pass.setUniform(metadata.uniformBlockName(),
                        packedBuffer.slice(0, Math.max(16, metadata.uniformBlockSize())));
            }
        }

        void bindExplicitBlocks(RenderPass pass) {
            for (StageMetadata.BlockInfo block : metadata.blocks()) {
                GpuBuffer buffer = blockBuffers.get(block.name());
                if (buffer != null) {
                    pass.setUniform(block.name(), buffer.slice(0, Math.max(16, block.size())));
                }
            }
        }

        void close() {
            for (CompiledRenderPipeline pipeline : pipelines.values()) {
                if (pipeline != null) {
                    pipeline.close();
                }
            }
            pipelines.clear();
            if (packedBuffer != null) {
                packedBuffer.close();
                packedBuffer = null;
            }
            for (GpuBuffer buffer : blockBuffers.values()) {
                buffer.close();
            }
            blockBuffers.clear();
        }
    }

    // ---- Frame uniform packing ------------------------------------------

    static final class FrameUniforms {
        final int width;
        final int height;
        final float partialTick;
        final long gameTime;
        final float frameTime;
        final long frameCounter;
        final Matrix4f modelView;
        final Matrix4f modelViewInverse;
        final Matrix4f projection;
        final Matrix4f projectionInverse;
        final Matrix4f modelViewProjection;
        final Matrix4f previousModelView;
        final Matrix4f previousModelViewInverse;
        final Matrix4f previousProjection;
        final Matrix4f previousProjectionInverse;
        final Matrix4f shadowModelView;
        final Matrix4f shadowModelViewInverse;
        final Matrix4f shadowProjection;
        final Matrix4f shadowProjectionInverse;
        final float camX;
        final float camY;
        final float camZ;
        final float prevCamX;
        final float prevCamY;
        final float prevCamZ;
        final float sunAngle;
        final float rain;
        final float thunder;
        final float wetness;
        final int eyeInWater;
        final float near;
        final float far;
        final float fogStart;
        final float fogEnd;
        final float fogR;
        final float fogG;
        final float fogB;
        final float skyR;
        final float skyG;
        final float skyB;
        final float dayTime;
        final float worldDay;
        final float moonPhase;
        final float centerDepth;
        final float nightVision;
        final float blindness;
        // Per-draw geometry-pass context (shadow pass / terrain chunk offset).
        boolean shadowContext;
        float chunkX;
        float chunkY;
        float chunkZ;
        Matrix4f contextModelView;
        Matrix4f contextProjection;
        Matrix4f legacyModelView;

        FrameUniforms(FrameUniforms base) {
            this.width = base.width;
            this.height = base.height;
            this.partialTick = base.partialTick;
            this.gameTime = base.gameTime;
            this.frameTime = base.frameTime;
            this.frameCounter = base.frameCounter;
            this.modelView = base.modelView;
            this.modelViewInverse = base.modelViewInverse;
            this.projection = base.projection;
            this.projectionInverse = base.projectionInverse;
            this.modelViewProjection = base.modelViewProjection;
            this.previousModelView = base.previousModelView;
            this.previousModelViewInverse = base.previousModelViewInverse;
            this.previousProjection = base.previousProjection;
            this.previousProjectionInverse = base.previousProjectionInverse;
            this.shadowModelView = base.shadowModelView;
            this.shadowModelViewInverse = base.shadowModelViewInverse;
            this.shadowProjection = base.shadowProjection;
            this.shadowProjectionInverse = base.shadowProjectionInverse;
            this.camX = base.camX;
            this.camY = base.camY;
            this.camZ = base.camZ;
            this.prevCamX = base.prevCamX;
            this.prevCamY = base.prevCamY;
            this.prevCamZ = base.prevCamZ;
            this.sunAngle = base.sunAngle;
            this.rain = base.rain;
            this.thunder = base.thunder;
            this.wetness = base.wetness;
            this.eyeInWater = base.eyeInWater;
            this.near = base.near;
            this.far = base.far;
            this.fogStart = base.fogStart;
            this.fogEnd = base.fogEnd;
            this.fogR = base.fogR;
            this.fogG = base.fogG;
            this.fogB = base.fogB;
            this.skyR = base.skyR;
            this.skyG = base.skyG;
            this.skyB = base.skyB;
            this.dayTime = base.dayTime;
            this.worldDay = base.worldDay;
            this.moonPhase = base.moonPhase;
            this.centerDepth = base.centerDepth;
            this.nightVision = base.nightVision;
            this.blindness = base.blindness;
            this.shadowContext = base.shadowContext;
            this.chunkX = base.chunkX;
            this.chunkY = base.chunkY;
            this.chunkZ = base.chunkZ;
            this.contextModelView = base.contextModelView;
            this.contextProjection = base.contextProjection;
            this.legacyModelView = base.legacyModelView;
        }

        FrameUniforms forGeometry(boolean shadow, float chunkX, float chunkY, float chunkZ) {
            FrameUniforms copy = new FrameUniforms(this);
            copy.shadowContext = shadow;
            copy.chunkX = chunkX;
            copy.chunkY = chunkY;
            copy.chunkZ = chunkZ;
            Matrix4f mv = shadow ? this.shadowModelView : this.modelView;
            Matrix4f proj = shadow ? this.shadowProjection : this.projection;
            copy.contextModelView = mv;
            copy.contextProjection = proj;
            copy.legacyModelView = new Matrix4f(mv);
            return copy;
        }

        FrameUniforms(Minecraft minecraft, ShaderRenderRuntime runtime, int width, int height,
                      float partialTick) {
            this.width = width;
            this.height = height;
            this.partialTick = partialTick;
            this.frameTime = runtime.frameTimeSeconds;
            this.frameCounter = runtime.frameCounter;
            ClientLevel level = minecraft.level;
            this.gameTime = level == null ? 0L : level.getGameTime();
            GameRenderState grs = minecraft.gameRenderer == null ? null
                    : minecraft.gameRenderer.gameRenderState();
            LevelRenderState lrs = grs == null ? null : grs.levelRenderState;
            CameraRenderState crs = lrs == null ? null : lrs.cameraRenderState;
            Matrix4f mv = new Matrix4f();
            if (crs != null && crs.viewRotationMatrix != null
                    && (crs.viewRotationMatrix.m00() != 0 || crs.viewRotationMatrix.m11() != 0
                    || crs.viewRotationMatrix.m22() != 0 || crs.viewRotationMatrix.m33() != 0)) {
                mv.set(crs.viewRotationMatrix);
            }
            Matrix4f proj = new Matrix4f();
            if (crs != null && crs.projectionMatrix != null
                    && (crs.projectionMatrix.m00() != 0 || crs.projectionMatrix.m11() != 0
                    || crs.projectionMatrix.m33() != 0)) {
                proj.set(crs.projectionMatrix);
            } else {
                proj.perspective((float) Math.toRadians(70.0),
                        width / (float) Math.max(1, height), 0.05f, 256.0f);
            }
            this.modelView = mv;
            this.projection = proj;
            this.modelViewInverse = new Matrix4f(mv).invert();
            this.projectionInverse = new Matrix4f(proj).invert();
            this.modelViewProjection = new Matrix4f(proj).mul(mv);
            this.previousModelView = new Matrix4f(runtime.lastModelView);
            this.previousModelViewInverse = new Matrix4f(runtime.lastModelView).invert();
            this.previousProjection = new Matrix4f(runtime.lastProjection);
            this.previousProjectionInverse = new Matrix4f(runtime.lastProjection).invert();

            Camera camera = minecraft.gameRenderer == null ? null : minecraft.gameRenderer.mainCamera();
            double cx = 0, cy = 0, cz = 0;
            if (camera != null && camera.position() != null) {
                cx = camera.position().x;
                cy = camera.position().y;
                cz = camera.position().z;
            } else if (crs != null && crs.pos != null) {
                cx = crs.pos.x;
                cy = crs.pos.y;
                cz = crs.pos.z;
            }
            this.camX = (float) cx;
            this.camY = (float) cy;
            this.camZ = (float) cz;
            this.prevCamX = (float) runtime.lastCameraPos[0];
            this.prevCamY = (float) runtime.lastCameraPos[1];
            this.prevCamZ = (float) runtime.lastCameraPos[2];

            float sun = 0.0f;
            if (lrs != null && lrs.skyRenderState != null) {
                sun = lrs.skyRenderState.sunAngle;
            }
            if (sun == 0.0f) {
                sun = (float) ((gameTime % 24000L) / 24000.0 * Math.PI * 2.0);
            }
            this.sunAngle = sun;
            this.rain = level == null ? 0.0f : level.getRainLevel(partialTick);
            this.thunder = level == null ? 0.0f : level.getThunderLevel(partialTick);
            runtime.lastWetness = Math.max(this.rain, runtime.lastWetness * 0.98f);
            this.wetness = runtime.lastWetness;
            int eye = 0;
            if (crs != null && crs.fogType != null) {
                eye = switch (crs.fogType) {
                    case WATER -> 1;
                    case LAVA -> 2;
                    case POWDER_SNOW -> 3;
                    default -> 0;
                };
            }
            this.eyeInWater = eye;
            this.near = 0.05f;
            this.far = crs != null && crs.depthFar > 0 ? crs.depthFar : 256.0f;
            if (crs != null && crs.fogData != null) {
                this.fogStart = crs.fogData.environmentalStart;
                this.fogEnd = crs.fogData.environmentalEnd;
                org.joml.Vector4f fc = crs.fogData.color;
                this.fogR = fc == null ? 0.6f : fc.x;
                this.fogG = fc == null ? 0.7f : fc.y;
                this.fogB = fc == null ? 0.8f : fc.z;
            } else {
                this.fogStart = 0.0f;
                this.fogEnd = this.far;
                this.fogR = 0.6f;
                this.fogG = 0.7f;
                this.fogB = 0.8f;
            }
            float sr = 0.5f, sg = 0.7f, sb = 1.0f;
            if (lrs != null && lrs.skyRenderState != null && lrs.skyRenderState.skyColor != null) {
                sr = lrs.skyRenderState.skyColor.x();
                sg = lrs.skyRenderState.skyColor.y();
                sb = lrs.skyRenderState.skyColor.z();
            }
            this.skyR = sr;
            this.skyG = sg;
            this.skyB = sb;
            this.dayTime = (float) (gameTime % 24000L);
            this.worldDay = (float) (gameTime / 24000L);
            this.moonPhase = lrs == null || lrs.skyRenderState == null
                    || lrs.skyRenderState.moonPhase == null ? 0.0f
                    : lrs.skyRenderState.moonPhase.ordinal() / 8.0f;
            this.centerDepth = 0.5f;
            float night = 0.0f;
            float blind = 0.0f;
            if (minecraft.player != null) {
                if (minecraft.player.hasEffect(net.minecraft.world.effect.MobEffects.NIGHT_VISION)) {
                    night = 1.0f;
                }
                if (minecraft.player.hasEffect(net.minecraft.world.effect.MobEffects.BLINDNESS)) {
                    blind = 1.0f;
                }
            }
            this.nightVision = night;
            this.blindness = blind;

            // Approximate sun-driven shadow matrices (real shadow geometry is a
            // later geometry-pass milestone; matrices keep shaders well-defined).
            Vector3f sunDir = new Vector3f((float) Math.sin(sun) * 0.6f,
                    Math.max(0.05f, (float) Math.cos(sun)), 0.4f).normalize();
            float radius = runtime.shadowDistance();
            Matrix4f shadowView = new Matrix4f().lookAt(
                    new Vector3f(sunDir).mul(radius * 2.0f), new Vector3f(0, 0, 0),
                    new Vector3f(0, 1, 0));
            Matrix4f shadowProj = new Matrix4f().ortho(-radius, radius, -radius, radius,
                    0.1f, radius * 4.0f, true);
            this.shadowModelView = shadowView;
            this.shadowModelViewInverse = new Matrix4f(shadowView).invert();
            this.shadowProjection = shadowProj;
            this.shadowProjectionInverse = new Matrix4f(shadowProj).invert();
            this.shadowContext = false;
            this.chunkX = 0f;
            this.chunkY = 0f;
            this.chunkZ = 0f;
            this.contextModelView = this.modelView;
            this.contextProjection = this.projection;
            this.legacyModelView = this.modelView;
        }

        Matrix4f matrix(String name) {
            String lower = name.toLowerCase(Locale.ROOT);
            return switch (lower) {
                case "gl_modelviewmatrix" -> legacyModelView;
                case "gl_projectionmatrix" -> contextProjection;
                case "gl_modelviewprojectionmatrix" -> new Matrix4f(contextProjection).mul(legacyModelView);
                case "gl_normalmatrix" -> contextModelView;
                case "gbuffermodelview" -> modelView;
                case "modelviewmatrix" -> contextModelView;
                case "gbuffermodelviewinverse" -> modelViewInverse;
                case "modelviewmatrixinverse" -> new Matrix4f(contextModelView).invert();
                case "gbufferprojection" -> projection;
                case "projectionmatrix" -> contextProjection;
                case "gbufferprojectioninverse" -> projectionInverse;
                case "projectionmatrixinverse" -> new Matrix4f(contextProjection).invert();
                case "modelviewprojectionmatrix" -> new Matrix4f(contextProjection).mul(contextModelView);
                case "gbuffermodelviewprojection" -> modelViewProjection;
                case "gbufferpreviousmodelview", "previousmodelviewmatrix" -> previousModelView;
                case "gbufferpreviousmodelviewinverse" -> previousModelViewInverse;
                case "gbufferpreviousprojection", "previousprojectionmatrix" -> previousProjection;
                case "gbufferpreviousprojectioninverse" -> previousProjectionInverse;
                case "shadowmodelview" -> shadowModelView;
                case "shadowmodelviewinverse" -> shadowModelViewInverse;
                case "shadowprojection" -> shadowProjection;
                case "shadowprojectioninverse" -> shadowProjectionInverse;
                case "shadowmodelviewprojection" -> new Matrix4f(shadowProjection).mul(shadowModelView);
                default -> null;
            };
        }
    }

    private static int matrixBytes(String typeName) {
        try {
            if (typeName.length() == 4 && typeName.startsWith("mat")) {
                return 16 * (typeName.charAt(3) - '0');
            }
            if (typeName.startsWith("mat") && typeName.contains("x")) {
                int x = typeName.indexOf('x');
                return 16 * (typeName.charAt(x - 1) - '0');
            }
        } catch (RuntimeException ignored) {
        }
        return 64;
    }

    private static void writeMatrix(ByteBuffer data, int offset, String typeName, Matrix4f matrix) {
        int columns = 4;
        int rows = 4;
        try {
            if (typeName.length() == 4 && typeName.startsWith("mat")) {
                columns = typeName.charAt(3) - '0';
                rows = columns;
            } else if (typeName.startsWith("mat") && typeName.contains("x")) {
                int x = typeName.indexOf('x');
                columns = typeName.charAt(x - 1) - '0';
                rows = typeName.charAt(x + 1) - '0';
            }
        } catch (RuntimeException ignored) {
        }
        for (int c = 0; c < columns; c++) {
            for (int r = 0; r < 4; r++) {
                float value = r < rows ? matrix.get(r, c) : 0.0f;
                putFloat(data, offset + c * 16 + r * 4, value);
            }
        }
    }

    private static void writeUniformValue(ByteBuffer data, int offset, String typeName, String name,
                                          FrameUniforms u) {
        if (offset < 0 || offset >= data.capacity()) {
            return;
        }
        String type = typeName == null ? "float" : typeName;
        String lower = name.toLowerCase(Locale.ROOT);
        if (type.startsWith("mat") && type.contains("[")) {
            int count = 8;
            try {
                int open = type.indexOf('[');
                int close = type.indexOf(']', open);
                if (open >= 0 && close > open + 1) {
                    count = Math.max(1, Integer.parseInt(type.substring(open + 1, close).trim()));
                }
            } catch (RuntimeException ignored) {
            }
            Matrix4f matrix = u.matrix(name);
            if (matrix == null) {
                matrix = new Matrix4f();
            }
            String scalarType = type.substring(0, type.indexOf('['));
            int bytes = matrixBytes(scalarType);
            for (int i = 0; i < count; i++) {
                writeMatrix(data, offset + i * bytes, scalarType,
                        lower.equals("gl_texturematrix") ? new Matrix4f() : matrix);
            }
            return;
        }
        if (type.startsWith("mat")) {
            Matrix4f matrix = u.matrix(name);
            if (matrix == null) {
                matrix = new Matrix4f();
            }
            writeMatrix(data, offset, type, matrix);
            return;
        }
        if (type.equals("bool")) {
            putByte(data, offset, boolValue(lower, u) ? 1 : 0);
            return;
        }
        if (type.equals("int") || type.equals("uint")) {
            putInt(data, offset, intValue(lower, u));
            return;
        }
        if (type.equals("vec2")) {
            float a;
            float b;
            if (lower.equals("screensize") || lower.equals("viewsize") || lower.equals("resolution")
                    || lower.equals("view_res")) {
                a = u.width;
                b = u.height;
            } else if (lower.contains("pixel") || lower.equals("texelsize")) {
                a = 1.0f / Math.max(1, u.width);
                b = 1.0f / Math.max(1, u.height);
            } else if (lower.equals("atlassize")) {
                a = 1024;
                b = 1024;
            } else {
                a = floatValue(lower, u);
                b = a;
            }
            putFloat(data, offset, a);
            putFloat(data, offset + 4, b);
            return;
        }
        if (type.equals("ivec2") || type.equals("uvec2")) {
            int a;
            int b;
            if (lower.equals("eyebrightnesssmooth") || lower.equals("eyebrightness")) {
                a = 240;
                b = 240;
            } else if (lower.equals("atlassize") || lower.equals("screensize")) {
                a = u.width;
                b = u.height;
            } else {
                a = intValue(lower, u);
                b = a;
            }
            putInt(data, offset, a);
            putInt(data, offset + 4, b);
            return;
        }
        if (type.equals("vec3")) {
            float a;
            float b;
            float c;
            switch (lower) {
                case "cameraposition", "previouscameraposition" -> {
                    boolean prev = lower.startsWith("previous");
                    a = prev ? u.prevCamX : u.camX;
                    b = prev ? u.prevCamY : u.camY;
                    c = prev ? u.prevCamZ : u.camZ;
                }
                case "camerapositionfract" -> {
                    a = u.camX - (float) Math.floor(u.camX);
                    b = u.camY - (float) Math.floor(u.camY);
                    c = u.camZ - (float) Math.floor(u.camZ);
                }
                case "camerapositiontoprevious" -> {
                    a = u.camX - u.prevCamX;
                    b = u.camY - u.prevCamY;
                    c = u.camZ - u.prevCamZ;
                }
                case "sunposition", "shadowlightposition", "sundirection" -> {
                    a = (float) Math.sin(u.sunAngle) * 0.6f;
                    b = Math.max(0.05f, (float) Math.cos(u.sunAngle));
                    c = 0.4f;
                }
                case "moonposition" -> {
                    a = -(float) Math.sin(u.sunAngle) * 0.6f;
                    b = -Math.max(0.05f, (float) Math.cos(u.sunAngle));
                    c = -0.4f;
                }
                case "shadowsdirection" -> {
                    a = (float) Math.sin(u.sunAngle) * 0.6f;
                    b = Math.max(0.05f, (float) Math.cos(u.sunAngle));
                    c = 0.4f;
                }
                case "upposition" -> {
                    a = 0;
                    b = 1;
                    c = 0;
                }
                case "chunkoffset" -> {
                    a = u.chunkX;
                    b = u.chunkY;
                    c = u.chunkZ;
                }
                case "fogcolor" -> {
                    a = u.fogR;
                    b = u.fogG;
                    c = u.fogB;
                }
                case "skycolor" -> {
                    a = u.skyR;
                    b = u.skyG;
                    c = u.skyB;
                }
                case "suncolor" -> {
                    a = 1.0f;
                    b = 0.95f;
                    c = 0.85f;
                }
                case "mooncolor" -> {
                    a = 0.65f;
                    b = 0.72f;
                    c = 0.9f;
                }
                default -> {
                    a = floatValue(lower, u);
                    b = a;
                    c = a;
                }
            }
            putFloat(data, offset, a);
            putFloat(data, offset + 4, b);
            putFloat(data, offset + 8, c);
            return;
        }
        if (type.equals("ivec3") || type.equals("uvec3")) {
            int a = intValue(lower, u);
            putInt(data, offset, a);
            putInt(data, offset + 4, a);
            putInt(data, offset + 8, a);
            return;
        }
        if (type.equals("vec4")) {
            float a = 0;
            float b = 0;
            float c = 0;
            float d = 1;
            switch (lower) {
                case "fogcolor" -> {
                    a = u.fogR;
                    b = u.fogG;
                    c = u.fogB;
                    d = 1.0f;
                }
                case "entitycolor", "spritebounds" -> {
                    a = 1;
                    b = 1;
                    c = 1;
                    d = 1;
                }
                default -> {
                    float v = floatValue(lower, u);
                    a = v;
                    b = v;
                    c = v;
                    d = 1;
                }
            }
            putFloat(data, offset, a);
            putFloat(data, offset + 4, b);
            putFloat(data, offset + 8, c);
            putFloat(data, offset + 12, d);
            return;
        }
        if (type.equals("ivec4") || type.equals("uvec4")) {
            int a = intValue(lower, u);
            putInt(data, offset, a);
            putInt(data, offset + 4, a);
            putInt(data, offset + 8, a);
            putInt(data, offset + 12, 1);
            return;
        }
        putFloat(data, offset, floatValue(lower, u));
    }

    static void writeUniformValueForGeometry(ByteBuffer data, int offset, String typeName,
                                             String name, FrameUniforms u) {
        writeUniformValue(data, offset, typeName, name, u);
    }

    private static boolean boolValue(String lower, FrameUniforms u) {
        return switch (lower) {
            case "hidegui", "iseyeinwater" -> lower.equals("iseyeinwater") && u.eyeInWater != 0;
            case "isEyeInWater" -> u.eyeInWater != 0;
            default -> false;
        };
    }

    private static int intValue(String lower, FrameUniforms u) {
        return switch (lower) {
            case "viewwidth", "width", "screenwidth" -> u.width;
            case "viewheight", "height", "screenheight" -> u.height;
            case "framecounter" -> (int) u.frameCounter;
            case "worldtime" -> (int) u.dayTime;
            case "worldday" -> (int) u.worldDay;
            case "moonphase" -> (int) (u.moonPhase * 8.0f);
            case "iseyeinwater", "eyeinwater" -> u.eyeInWater;
            case "atlassize", "screensize" -> u.width;
            case "renderdistance" -> 12;
            default -> 0;
        };
    }

    private static float floatValue(String lower, FrameUniforms u) {
        return switch (lower) {
            case "viewwidth", "width", "screenwidth" -> u.width;
            case "viewheight", "height", "screenheight" -> u.height;
            case "aspectratio" -> u.width / (float) Math.max(1, u.height);
            case "fov" -> 70.0f;
            case "timeday", "daytime" -> u.dayTime / 24000.0f;
            case "near" -> u.near;
            case "far", "viewdistance" -> u.far;
            case "frametimecounter", "frametime" -> u.frameTime;
            case "sunangle", "shadowangle" -> u.sunAngle;
            case "rainstrength", "rainsintensity" -> u.rain;
            case "wetness" -> u.wetness;
            case "thunderstrength" -> u.thunder;
            case "realtimedelta" -> 0.0166f;
            case "renderdistance", "drawdistance" -> 12.0f;
            case "eyealtitude" -> u.camY;
            case "centerdepthsmooth" -> u.centerDepth;
            case "screenbrightness" -> 1.0f;
            case "fogstart" -> u.fogStart;
            case "fogend" -> u.fogEnd;
            case "fogdensity" -> u.fogEnd > u.fogStart
                    ? 1.0f / (u.fogEnd - u.fogStart) : 0.0f;
            case "nightvision" -> u.nightVision;
            case "blindness" -> u.blindness;
            case "darknessfactor", "darknesslightfactor" -> 0.0f;
            default -> 0.0f;
        };
    }

    private static void putByte(ByteBuffer data, int offset, int value) {
        if (offset < data.capacity()) {
            data.put(offset, (byte) value);
        }
    }

    private static void putInt(ByteBuffer data, int offset, int value) {
        if (offset + 4 <= data.capacity()) {
            data.putInt(offset, value);
        }
    }

    private static void putFloat(ByteBuffer data, int offset, float value) {
        if (offset + 4 <= data.capacity()) {
            data.putFloat(offset, value);
        }
    }

    /**
     * Generates and compiles a fullscreen-triangle vertex shader whose outputs
     * match the fragment stage's declared inputs (locations and types).
     */
    private static byte[] buildFullscreenVertex(StageMetadata metadata) {
        StringBuilder glsl = new StringBuilder();
        glsl.append("#version 330\n");
        List<StageMetadata.InterfaceInfo> inputs = new ArrayList<>();
        for (StageMetadata.InterfaceInfo info : metadata.inputs()) {
            if (info.builtin() != null || info.name() == null || info.name().isBlank()) {
                continue;
            }
            inputs.add(info);
            glsl.append("layout(location = ").append(Math.max(0, info.location()))
                    .append(") ").append(info.flat() ? "flat " : "")
                    .append("out ").append(info.typeName()).append(' ')
                    .append(info.name()).append(";\n");
        }
        glsl.append("void main() {\n");
        glsl.append("  vec2 crythstP = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));\n");
        glsl.append("  gl_Position = vec4(crythstP * 2.0 - 1.0, 0.0, 1.0);\n");
        glsl.append("  vec2 crythstFullscreenUV = crythstP;\n");
        for (StageMetadata.InterfaceInfo info : inputs) {
            String type = info.typeName();
            String value = switch (type) {
                case "vec2" -> "crythstFullscreenUV";
                case "vec3" -> "vec3(crythstFullscreenUV, 0.0)";
                case "vec4" -> "vec4(crythstFullscreenUV, 0.0, 1.0)";
                case "float" -> "0.5";
                case "bool" -> "false";
                default -> type + "(0.0)";
            };
            if (type.equals("ivec2") || type.equals("uvec2") || type.equals("ivec3")
                    || type.equals("uvec3") || type.equals("ivec4") || type.equals("uvec4")
                    || type.equals("int") || type.equals("uint")) {
                value = type + "(0)";
            }
            glsl.append("  ").append(info.name()).append(" = ").append(value).append(";\n");
        }
        glsl.append("}\n");
        PreprocessedSource source = new PreprocessedSource("crythst_fullscreen.vsh",
                glsl.toString(), 330, false, Set.of());
        IrModule vertexModule = GlslParser.parse(source, ProgramStage.VERTEX);
        SemanticAnalyzer.analyze(vertexModule);
        return SpirvCompiler.compile(vertexModule);
    }
}
