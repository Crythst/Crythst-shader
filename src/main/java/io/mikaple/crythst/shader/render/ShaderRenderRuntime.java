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
import com.mojang.renderpearl.backend.vulkan.VulkanGpuBuffer;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuSampler;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTextureView;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import io.mikaple.crythst.shader.CrythstShader;
import io.mikaple.crythst.shader.compile.AsyncShaderCompiler;
import io.mikaple.crythst.shader.compile.CompiledProgram;
import io.mikaple.crythst.shader.compile.CompiledShaderPack;
import io.mikaple.crythst.shader.compile.CompiledStage;
import io.mikaple.crythst.shader.compile.ShaderCompiler;
import io.mikaple.crythst.shader.compile.ShadercComputeCompiler;
import io.mikaple.crythst.shader.compile.StageMetadata;
import io.mikaple.crythst.shader.config.ShaderConfig;
import io.mikaple.crythst.shader.ir.IrModule;
import io.mikaple.crythst.shader.lang.GlslParser;
import io.mikaple.crythst.shader.lang.PreprocessedSource;
import io.mikaple.crythst.shader.lang.SemanticAnalyzer;
import io.mikaple.crythst.shader.pack.CustomUniformProgram;
import io.mikaple.crythst.shader.pack.PackSource;
import io.mikaple.crythst.shader.pack.PackTextureLoader;
import io.mikaple.crythst.shader.pack.ProgramKind;
import io.mikaple.crythst.shader.pack.ProgramStage;
import io.mikaple.crythst.shader.pack.RenderTargetConfig;
import io.mikaple.crythst.shader.pack.ShaderProperties;
import io.mikaple.crythst.shader.pack.Value;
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
import net.minecraft.client.Screenshot;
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
    private long lastFrameNanos;
    private long frameTimeBaseNanos;
    float deltaSeconds = 1.0f / 60.0f;
    private static volatile boolean wireframeEnabled;
    private final String autoCaptureDir = System.getProperty("crythst.shader.autoCapture", "");
    private final int autoCaptureFrames = Math.max(1, Integer.getInteger("crythst.shader.autoCaptureFrames", 1));
    private final int autoCaptureDelay = Math.max(0, Integer.getInteger("crythst.shader.autoCaptureDelay", 2));
    private final String autoCapturePrefix = System.getProperty("crythst.shader.autoCapturePrefix", "frame");
    private final boolean autoCaptureExit = Boolean.parseBoolean(System.getProperty("crythst.shader.autoCaptureExit", "true"));
    private long autoCaptureFirstFrameNanos;
    private int autoCaptureSeenFrames;
    private int autoCaptureScheduled;
    private int autoCaptureWritten;
    private boolean autoCaptureExitStarted;
    private boolean sceneReadyThisFrame;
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
        long now = System.nanoTime();
        if (lastFrameNanos != 0L) {
            float dt = (now - lastFrameNanos) / 1_000_000_000.0f;
            if (dt > 0.0f && dt < 1.0f) {
                this.deltaSeconds = dt;
            }
        }
        this.lastFrameNanos = now;
        // Compute the animation clock in double precision relative to a base:
        // converting System.nanoTime() (~1e15..1e18) to float first quantises it
        // to ~0.1-1 s steps, which makes every time-driven shader effect jitter.
        if (this.frameTimeBaseNanos == 0L) {
            this.frameTimeBaseNanos = now;
        }
        this.frameTimeSeconds = (float) (((now - this.frameTimeBaseNanos) / 1_000_000_000.0) % 3600.0);
        this.frameCounter++;
        this.partialTick = partialTick;
    }

    private synchronized void maybeAutoCapture(Minecraft minecraft, RenderTarget main, boolean sceneReady) {
        if (autoCaptureDir == null || autoCaptureDir.isBlank() || minecraft == null || main == null) {
            return;
        }
        long now = System.nanoTime();
        if (autoCaptureFirstFrameNanos == 0L) {
            autoCaptureFirstFrameNanos = now;
        }
        if (sceneReady) {
            autoCaptureSeenFrames++;
        }
        long timeoutMs = Long.getLong("crythst.shader.autoCaptureTimeoutMs", 25000L);
        boolean timeout = now - autoCaptureFirstFrameNanos > timeoutMs * 1_000_000L;
        if (autoCaptureSeenFrames < autoCaptureDelay && !timeout) {
            return;
        }
        // Keep at most one readback outstanding; captures are taken on
        // consecutive scene frames so the debug tool can inspect a few PNGs.
        if (autoCaptureScheduled >= autoCaptureFrames) {
            return;
        }
        if (autoCaptureScheduled - autoCaptureWritten >= 1) {
            return;
        }
        int index = autoCaptureScheduled++;
        java.io.File dir = new java.io.File(autoCaptureDir);
        if (!dir.exists() && !dir.mkdirs()) {
            CrythstShader.LOGGER.warn("Crythst auto capture: cannot create directory {}", dir);
            return;
        }
        java.io.File file = new java.io.File(dir, autoCapturePrefix + "_" + String.format("%03d", index) + ".png");
        try {
            if (Boolean.getBoolean("crythst.shader.debugCaptureRed")) {
                com.mojang.blaze3d.systems.RenderSystem.getDevice().createCommandEncoder()
                        .clearColorTexture(main.getColorTexture(), new org.joml.Vector4f(1f, 0f, 0f, 1f));
            }
            Screenshot.takeScreenshot(main, image -> {
                try {
                    if (image != null) {
                        try {
                            image.writeToFile(file);
                        } finally {
                            image.close();
                        }
                        CrythstShader.LOGGER.info("Crythst auto capture saved {}", file);
                    }
                } catch (Throwable error) {
                    CrythstShader.LOGGER.warn("Crythst auto capture failed for {}", file, error);
                } finally {
                    boolean done;
                    synchronized (ShaderRenderRuntime.this) {
                        autoCaptureWritten++;
                        done = autoCaptureWritten >= autoCaptureFrames && autoCaptureExit && !autoCaptureExitStarted;
                        if (done) {
                            autoCaptureExitStarted = true;
                        }
                    }
                    if (done) {
                        CrythstShader.LOGGER.info("Crythst auto capture complete ({} frame(s)); exiting",
                                autoCaptureWritten);
                        Minecraft mc = Minecraft.getInstance();
                        if (mc != null) {
                            mc.stop();
                        }
                        Thread watchdog = new Thread(() -> {
                            try {
                                Thread.sleep(3000L);
                            } catch (InterruptedException ignored) {
                            }
                            Runtime.getRuntime().halt(0);
                        }, "crythst-auto-capture-exit");
                        watchdog.setDaemon(true);
                        watchdog.start();
                    }
                }
            });
        } catch (Throwable error) {
            CrythstShader.LOGGER.warn("Crythst auto capture scheduling failed", error);
        }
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
        // OptiFine/Iris format names use the per-channel bit depth: 8 means
        // unorm, 16 means half float and 32 means float (so "RGBA16" is
        // RGBA16F, not RGBA16 unorm). Suffixes win over the shorthand.
        return switch (name.trim().toUpperCase(Locale.ROOT)) {
            case "RGBA8", "RGBA8_UNORM", "RGBA" -> GpuFormat.RGBA8_UNORM;
            case "RGBA16", "RGBA16F", "RGBA16_FLOAT" -> GpuFormat.RGBA16_FLOAT;
            case "RGBA32", "RGBA32F", "RGBA32_FLOAT" -> GpuFormat.RGBA32_FLOAT;
            case "RGBA8UI", "RGBA8_UINT" -> GpuFormat.RGBA8_UINT;
            case "RGBA16UI", "RGBA16_UINT" -> GpuFormat.RGBA16_UINT;
            case "RGBA32UI", "RGBA32_UINT" -> GpuFormat.RGBA32_UINT;
            case "RGBA8I", "RGBA8_SINT" -> GpuFormat.RGBA8_SINT;
            case "RGBA16I", "RGBA16_SINT" -> GpuFormat.RGBA16_SINT;
            case "RGBA32I", "RGBA32_SINT" -> GpuFormat.RGBA32_SINT;
            case "RGB10_A2", "RGB10A2_UNORM" -> GpuFormat.RGB10A2_UNORM;
            case "R11F_G11F_B10F", "RG11B10_FLOAT" -> GpuFormat.RG11B10_FLOAT;
            // Vulkan/RenderPearl render-attachment support for packed 3-channel
            // formats is not guaranteed across drivers (and was observed to
            // silently drop writes for RGB8/RGB16F). Lower them to their RGBA
            // equivalents; shaders still sample only .rgb.
            case "RGB8", "RGB8_UNORM" -> GpuFormat.RGBA8_UNORM;
            case "RGB8I", "RGB8_SINT" -> GpuFormat.RGBA8_SINT;
            case "RGB8UI", "RGB8_UINT" -> GpuFormat.RGBA8_UINT;
            case "RGB16", "RGB16F", "RGB16_FLOAT" -> GpuFormat.RGBA16_FLOAT;
            case "RGB32", "RGB32F", "RGB32_FLOAT" -> GpuFormat.RGBA32_FLOAT;
            case "R8", "R8_UNORM" -> GpuFormat.R8_UNORM;
            case "R8I", "R8_SINT" -> GpuFormat.R8_SINT;
            case "R8UI", "R8_UINT" -> GpuFormat.R8_UINT;
            case "RG8", "RG8_UNORM" -> GpuFormat.RG8_UNORM;
            case "RG8I" -> GpuFormat.RG8_SINT;
            case "RG8UI" -> GpuFormat.RG8_UINT;
            case "RG16", "RG16F", "RG16_FLOAT" -> GpuFormat.RG16_FLOAT;
            case "RG16I" -> GpuFormat.RG16_SINT;
            case "RG16UI" -> GpuFormat.RG16_UINT;
            case "R16", "R16F", "R16_FLOAT" -> GpuFormat.R16_FLOAT;
            case "R16I" -> GpuFormat.R16_SINT;
            case "R16UI", "R16_UINT" -> GpuFormat.R16_UINT;
            case "R32", "R32F", "R32_FLOAT" -> GpuFormat.R32_FLOAT;
            case "R32UI", "R32_UINT" -> GpuFormat.R32_UINT;
            case "RG32", "RG32F", "RG32_FLOAT" -> GpuFormat.RG32_FLOAT;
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

    private static List<CompiledRenderPipeline.CreateInfo.Uniform> uniformsFor(
            StageMetadata metadata, Map<String, Integer> bindingOverride) {
        return uniformsFor(List.of(metadata), bindingOverride);
    }

    private static List<CompiledRenderPipeline.CreateInfo.Uniform> uniformsFor(
            List<StageMetadata> metadataList, Map<String, Integer> bindingOverride) {
        List<CompiledRenderPipeline.CreateInfo.Uniform> uniforms = new ArrayList<>();
        java.util.Set<String> added = new java.util.LinkedHashSet<>();
        for (StageMetadata metadata : metadataList) {
            if (metadata.hasPackedUniformBlock() && metadata.uniformBlockName() != null
                    && !metadata.uniformBlockName().isBlank() && added.add(metadata.uniformBlockName())) {
                int binding = bindingOverride == null ? metadata.uniformBlockBinding()
                        : bindingOverride.getOrDefault(metadata.uniformBlockName(), metadata.uniformBlockBinding());
                uniforms.add(new CompiledRenderPipeline.CreateInfo.Uniform(
                        metadata.uniformBlockName(), 0, binding,
                        UniformType.UNIFORM_BUFFER, null));
            }
            for (StageMetadata.BlockInfo block : metadata.blocks()) {
                if (!added.add(block.name())) {
                    continue;
                }
                int binding = bindingOverride == null ? block.binding()
                        : bindingOverride.getOrDefault(block.name(), block.binding());
                uniforms.add(new CompiledRenderPipeline.CreateInfo.Uniform(
                        block.name(), 0, binding, UniformType.UNIFORM_BUFFER, null));
            }
            for (StageMetadata.SamplerInfo sampler : metadata.samplers()) {
                if (!added.add(sampler.name())) {
                    continue;
                }
                int binding = bindingOverride == null ? sampler.binding()
                        : bindingOverride.getOrDefault(sampler.name(), sampler.binding());
                uniforms.add(new CompiledRenderPipeline.CreateInfo.Uniform(
                        sampler.name(), 0, binding,
                        UniformType.COMBINED_IMAGE_SAMPLER,
                        sampler.storageImage() ? StoragePipelineCompiler.STORAGE_IMAGE_MARKER : null));
            }
        }
        return uniforms;
    }

    private static Map<String, Integer> unifiedFullscreenBindings(StageMetadata metadata) {
        return unifiedFullscreenBindings(List.of(metadata));
    }

    private static Map<String, Integer> unifiedFullscreenBindings(List<StageMetadata> metadataList) {
        Map<String, Integer> map = new LinkedHashMap<>();
        int next = 0;
        for (StageMetadata metadata : metadataList) {
            if (metadata.hasPackedUniformBlock() && metadata.uniformBlockSize() > 0) {
                map.putIfAbsent(metadata.uniformBlockName(), next++);
            }
            for (StageMetadata.BlockInfo block : metadata.blocks()) {
                map.putIfAbsent(block.name(), next++);
            }
            for (StageMetadata.SamplerInfo sampler : metadata.samplers()) {
                map.putIfAbsent(sampler.name(), next++);
            }
        }
        return map;
    }

    private static CompiledRenderPipeline createPipeline(GpuDevice device, String name,
                                                         byte[] fragmentSpirv, StageMetadata metadata,
                                                         List<GpuFormat> formats) {
        return createPipeline(device, name, fragmentSpirv, metadata, formats, null);
    }

    private static CompiledRenderPipeline createPipeline(GpuDevice device, String name,
                                                         byte[] fragmentSpirv, StageMetadata metadata,
                                                         List<GpuFormat> formats,
                                                         Map<String, Integer> bindingOverride) {
        return createPipeline(device, name, null, fragmentSpirv, metadata, null,
                null, List.of(), formats, bindingOverride);
    }

    private static CompiledRenderPipeline createPipeline(GpuDevice device, String name,
                                                         byte[] vertexSpirvOverride,
                                                         byte[] fragmentSpirv,
                                                         StageMetadata metadata,
                                                         StageMetadata vertexMetadata,
                                                         GeometryData.VertexLayout vertexLayout,
                                                         List<CompiledRenderPipeline.CreateInfo.AttribBinding> vertexBindings,
                                                         List<GpuFormat> formats,
                                                         Map<String, Integer> bindingOverride) {
        try {
            byte[] vertexSpirv = vertexSpirvOverride != null ? vertexSpirvOverride
                    : buildFullscreenVertex(metadata);
            List<SpvModule> modules = new ArrayList<>();
            ByteBuffer vertexBuffer = copyOffHeap(vertexSpirv);
            SpvModule vertexModule = device.createSpvModule(
                    vertexSpirvOverride != null ? name + ".vsh" : "crythst_shader_fullscreen.vsh",
                    vertexBuffer, ShaderType.VERTEX, "main");
            modules.add(vertexModule);
            ByteBuffer fragmentBuffer = copyOffHeap(fragmentSpirv);
            SpvModule fragmentModule = device.createSpvModule(name + ".fsh", fragmentBuffer,
                    ShaderType.FRAGMENT, "main");
            modules.add(fragmentModule);
            List<ColorTargetState> colorTargets = new ArrayList<>();
            for (int i = 0; i < formats.size(); i++) {
                colorTargets.add(ColorTargetState.DEFAULT);
            }
            List<CompiledRenderPipeline.CreateInfo.VertexBuffer> vertexBuffers =
                    vertexLayout != null && vertexBindings != null && !vertexBindings.isEmpty()
                            ? List.of(new CompiledRenderPipeline.CreateInfo.VertexBuffer(
                                    0, vertexLayout.stride, 0))
                            : List.of();
            List<StageMetadata> metas = new ArrayList<>();
            if (vertexMetadata != null) {
                metas.add(vertexMetadata);
            }
            metas.add(metadata);
            RenderPassLayout layout = layoutForFormats(formats);
            CompiledRenderPipeline.CreateInfo info = new CompiledRenderPipeline.CreateInfo(
                    "crythst_shader/" + name,
                    List.copyOf(modules),
                    vertexBuffers,
                    vertexBindings == null ? List.of() : vertexBindings,
                    uniformsFor(metas, bindingOverride),
                    0,
                    null,
                    wireframeEnabled ? PolygonMode.WIREFRAME : PolygonMode.FILL,
                    false,
                    List.copyOf(colorTargets),
                    PrimitiveTopology.TRIANGLES,
                    layout.subpass(0));
            return StoragePipelineCompiler.compile(device, info, modules);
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

    private static final Map<String, byte[]> PROBE_SPIRV = new LinkedHashMap<>();
    private static final Map<String, StageMetadata> PROBE_METADATA = new LinkedHashMap<>();

    static synchronized byte[] probeSpirv(String kind) {
        byte[] cached = PROBE_SPIRV.get(kind);
        if (cached != null) {
            return cached;
        }
        String body = switch (kind) {
            case "const" -> "fragColor = vec4(0.25, 0.5, 0.75, 1.0);";
            case "texel" -> "fragColor = texelFetch(source, ivec2(gl_FragCoord.xy), 0);";
            case "texel0" -> "fragColor = texelFetch(source, ivec2(10, 10), 0);";
            case "sample" -> "fragColor = texture(source, vec2(0.5, 0.5));";
            case "frag" -> "fragColor = vec4(gl_FragCoord.x / 1200.0, gl_FragCoord.y / 675.0, 0.0, 1.0);";
            case "combo" -> "vec4 a = texelFetch(source, ivec2(10, 10), 0); vec4 b = texture(source, vec2(0.5, 0.5)); fragColor = vec4(a.r, b.g, gl_FragCoord.x / 1200.0, 1.0);";
            case "uniform" -> "fragColor = vec4(skyColor, 1.0);";
            case "matrix" -> "fragColor = vec4(projectionMatrix[0].x, projectionMatrix[1].y, projectionMatrix[2].z, 1.0);";
            case "luts" -> "vec4 a = texture(transmittanceLut, vec2(0.5, 0.5)); vec4 b = texture(scatteringLut, vec3(0.5, 0.5, 0.5)); fragColor = vec4(a.r, b.r, a.a, 1.0);";
            case "depth" -> "float d = texelFetch(depthtex0, ivec2(gl_FragCoord.xy), 0).x; fragColor = vec4(d, d, d, 1.0);";
            case "mat" -> "uvec4 m = texelFetch(colortex7, ivec2(gl_FragCoord.xy), 0); fragColor = vec4(float(m.y) / 255.0, float(m.x & 255u) / 255.0, float(m.a) / 255.0, 1.0);";
            case "complex" -> "fragColor = vec4(s.a * helper(0.5), 1.0);";
            case "lod" -> "vec4 a = textureLod(transmittanceLut, vec2(0.5, 0.5), 0.0); vec4 b = textureLod(scatteringLut, vec3(0.5, 0.5, 0.5), 0.0); fragColor = vec4(a.r, b.r, a.g, 1.0);";
            case "lod2" -> "vec4 a = textureLod(transmittanceLut, vec2(0.2, 0.5), 0.0); vec4 b = textureLod(scatteringLut, vec3(0.2, 0.5, 0.5), 0.0); fragColor = vec4(a.r, b.r, a.g, 1.0);";
            case "pinv" -> "fragColor = vec4(abs(gbufferProjectionInverse[0].x), abs(gbufferProjectionInverse[1].y), abs(gbufferProjectionInverse[2].z), 1.0);";
            case "pinv2" -> "fragColor = vec4(abs(gbufferProjectionInverse[2].w), abs(gbufferProjectionInverse[3].z), abs(gbufferProjectionInverse[3].w), 1.0);";
            case "mv" -> "vec3 d = mat3(gbufferModelViewInverse) * vec3(0.0, 0.0, -1.0); fragColor = vec4(d * 0.5 + 0.5, 1.0);";
            case "ray" -> "vec2 uv = gl_FragCoord.xy / viewSize; vec2 ndc = uv * 2.0 - 1.0; float d = texelFetch(depthtex0, ivec2(gl_FragCoord.xy), 0).x; vec4 p = gbufferProjectionInverse * vec4(ndc, d * 2.0 - 1.0, 1.0); vec3 viewPos = p.xyz / p.w; vec3 worldPos = mat3(gbufferModelViewInverse) * viewPos; vec3 dir = normalize(worldPos); fragColor = vec4(dir * 0.5 + 0.5, 1.0);";
            case "c0x100" -> "vec4 c = texelFetch(colortex0, ivec2(gl_FragCoord.xy), 0); fragColor = vec4(c.rgb * 100.0, 1.0);";
            case "c0x1e6" -> "vec4 c = texelFetch(colortex0, ivec2(gl_FragCoord.xy), 0); fragColor = vec4(c.rgb * 1000000.0, 1.0);";
            case "c0nan" -> "vec4 c = texelFetch(colortex0, ivec2(gl_FragCoord.xy), 0); float x = c.r; fragColor = vec4(x != x ? 1.0 : 0.0, abs(x) > 1e30 ? 1.0 : 0.0, x > 0.0 ? 1.0 : 0.0, 1.0);";
            case "fogp" -> "fragColor = vec4(blindness, darknessFactor, smoothstep(12.0, 2.0, darknessFactor * 5.0), 1.0);";
            case "c11" -> "uvec4 d = texelFetch(colortex11, ivec2(gl_FragCoord.xy) / 2, 0); float tx = float(d.y & 65535u) / 65535.0; float ty = float(d.y >> 16) / 65535.0; fragColor = vec4(tx, ty, float(d.x & 255u) / 255.0, 1.0);";
            case "c6" -> "fragColor = vec4(texelFetch(colortex6, ivec2(gl_FragCoord.xy), 0).rgb, 1.0);";
            case "c8" -> "fragColor = vec4(texelFetch(colortex8, ivec2(gl_FragCoord.xy), 0).rgb * 0.5 + 0.5, 1.0);";
            case "c7" -> "uvec4 m = texelFetch(colortex7, ivec2(gl_FragCoord.xy), 0); fragColor = vec4(float(m.x & 255u) / 255.0, float(m.y & 255u) / 255.0, float(m.z & 255u) / 255.0, 1.0);";
            default -> "fragColor = vec4(1.0, 0.0, 1.0, 1.0);";
        };
        String source;
        if (kind.equals("uniform")) {
            source = "#version 330\nuniform vec3 skyColor;\nout vec4 fragColor;\nvoid main() {\n" + body + "\n}\n";
        } else if (kind.equals("matrix")) {
            source = "#version 330\nuniform mat4 projectionMatrix;\nout vec4 fragColor;\nvoid main() {\n" + body + "\n}\n";
        } else if (kind.equals("luts")) {
            source = "#version 330\nuniform sampler2D transmittanceLut;\nuniform sampler3D scatteringLut;\nout vec4 fragColor;\nvoid main() {\n" + body + "\n}\n";
        } else if (kind.equals("depth")) {
            source = "#version 330\nuniform sampler2D depthtex0;\nout vec4 fragColor;\nvoid main() {\n" + body + "\n}\n";
        } else if (kind.equals("mat")) {
            source = "#version 330\nuniform usampler2D colortex7;\nout vec4 fragColor;\nvoid main() {\n" + body + "\n}\n";
        } else if (kind.equals("complex")) {
            source = "#version 330\nstruct S { vec3 a; float b; };\nconst S s = S(vec3(0.2, 0.4, 0.8), 0.5);\n"
                    + "float helper(float x) { return x * 2.0; }\nout vec4 fragColor;\nvoid main() {\n" + body + "\n}\n";
        } else if (kind.equals("lod") || kind.equals("lod2")) {
            source = "#version 330\nuniform sampler2D transmittanceLut;\nuniform sampler3D scatteringLut;\nout vec4 fragColor;\nvoid main() {\n" + body + "\n}\n";
        } else if (kind.equals("pinv") || kind.equals("pinv2")) {
            source = "#version 330\nuniform mat4 gbufferProjectionInverse;\nout vec4 fragColor;\nvoid main() {\n" + body + "\n}\n";
        } else if (kind.equals("mv")) {
            source = "#version 330\nuniform mat4 gbufferModelViewInverse;\nout vec4 fragColor;\nvoid main() {\n" + body + "\n}\n";
        } else if (kind.equals("ray")) {
            source = "#version 330\nuniform mat4 gbufferProjectionInverse;\nuniform mat4 gbufferModelViewInverse;\nuniform vec2 viewSize;\nuniform sampler2D depthtex0;\nout vec4 fragColor;\nvoid main() {\n" + body + "\n}\n";
        } else if (kind.equals("c0x100") || kind.equals("c0x1e6") || kind.equals("c0nan")) {
            source = "#version 330\nuniform sampler2D colortex0;\nout vec4 fragColor;\nvoid main() {\n" + body + "\n}\n";
        } else if (kind.equals("fogp")) {
            source = "#version 330\nuniform float blindness;\nuniform float darknessFactor;\nout vec4 fragColor;\nvoid main() {\n" + body + "\n}\n";
        } else if (kind.equals("c11") || kind.equals("c7")) {
            String sampler = kind.equals("c11") ? "colortex11" : "colortex7";
            source = "#version 330\nuniform usampler2D " + sampler + ";\nout vec4 fragColor;\nvoid main() {\n" + body + "\n}\n";
        } else if (kind.equals("c6") || kind.equals("c8")) {
            String sampler = kind.equals("c6") ? "colortex6" : "colortex8";
            source = "#version 330\nuniform sampler2D " + sampler + ";\nout vec4 fragColor;\nvoid main() {\n" + body + "\n}\n";
        } else {
            source = "#version 330\nuniform sampler2D source;\nout vec4 fragColor;\nvoid main() {\n" + body + "\n}\n";
        }
        IrModule module = GlslParser.parse(new PreprocessedSource("crythst_probe_" + kind + ".fsh",
                source, 330, false, Set.of()), ProgramStage.FRAGMENT);
        SemanticAnalyzer.analyze(module);
        PROBE_SPIRV.put(kind, SpirvCompiler.compile(module));
        PROBE_METADATA.put(kind, ShaderCompiler.buildMetadata(module));
        return PROBE_SPIRV.get(kind);
    }

    static synchronized StageMetadata probeMetadata(String kind) {
        probeSpirv(kind);
        return PROBE_METADATA.get(kind);
    }

    // ---- Active pack state ----------------------------------------------

    static final class TargetSlot {
        int width;
        int height;
        int depth = 1;
        GpuFormat format;
        GpuTexture texture;
        GpuTextureView view;
        boolean storage;
        GpuTexture altTexture;
        GpuTextureView altView;

        void ensure(GpuDevice device, int width, int height, GpuFormat format, float[] clearColor) {
            ensure(device, width, height, format, clearColor, false);
        }

        void ensure(GpuDevice device, int width, int height, GpuFormat format, float[] clearColor,
                    boolean storage) {
            ensure(device, width, height, 1, format, clearColor, storage);
        }

        void ensure(GpuDevice device, int width, int height, int depth, GpuFormat format,
                    float[] clearColor, boolean storage) {
            if (texture != null && this.width == width && this.height == height
                    && this.depth == depth && this.format == format && this.storage == storage) {
                return;
            }
            close();
            this.width = width;
            this.height = height;
            this.depth = depth;
            this.format = format;
            this.storage = storage;
            if (depth > 1) {
                VulkanDevice vkDevice = VulkanCompute.unwrapDevice(device);
                texture = new VulkanTexture3D(vkDevice, "Crythst Shader 3D target",
                        format, width, height, depth, storage);
                view = device.createTextureView(texture);
                return;
            }
            int usage = GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_COPY_SRC
                    | GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_RENDER_ATTACHMENT;
            if (storage) {
                usage |= VulkanCompute.USAGE_STORAGE_IMAGE;
            }
            texture = device.createTexture("Crythst Shader colortex target",
                    usage, format, width, height, 1, 1);
            view = device.createTextureView(texture);
            if (clearColor != null) {
                device.createCommandEncoder().clearColorTexture(texture,
                        new Vector4f(clearColor[0], clearColor[1], clearColor[2], clearColor[3]));
            }
        }

        GpuTextureView viewForRead(boolean flipped) {
            return flipped && altView != null ? altView : view;
        }

        GpuTextureView ensureAlt(GpuDevice device) {
            if (altTexture == null || altView == null || altTexture.isClosed()) {
                if (depth > 1) {
                    VulkanDevice vkDevice = VulkanCompute.unwrapDevice(device);
                    altTexture = new VulkanTexture3D(vkDevice, "Crythst Shader 3D ping-pong",
                            format, width, height, depth, storage);
                    altView = device.createTextureView(altTexture);
                    return altView;
                }
                int usage = GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_COPY_SRC
                        | GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_RENDER_ATTACHMENT;
                if (storage) {
                    usage |= VulkanCompute.USAGE_STORAGE_IMAGE;
                }
                altTexture = device.createTexture("Crythst Shader colortex ping-pong",
                        usage, format, width, height, 1, 1);
                altView = device.createTextureView(altTexture);
            }
            return altView;
        }

        void swapAlt() {
            GpuTexture oldTexture = texture;
            GpuTextureView oldView = view;
            texture = altTexture;
            view = altView;
            altTexture = oldTexture;
            altView = oldView;
        }

        void closeAlt() {
            if (altView != null) {
                altView.close();
                altView = null;
            }
            if (altTexture != null) {
                altTexture.close();
                altTexture = null;
            }
        }

        void close() {
            closeAlt();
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

    static final class CustomImageSlot {
        final RenderTargetConfig.PackImage spec;
        final TargetSlot target = new TargetSlot();

        CustomImageSlot(RenderTargetConfig.PackImage spec) {
            this.spec = spec;
        }
    }

    static final class ActivePack {
        final CompiledShaderPack result;
        final RenderTargetConfig targetConfig;
        final CustomUniformProgram customUniforms;
        final List<StageRuntime> stages = new ArrayList<>();
        final List<StageRuntime> setupStages = new ArrayList<>();
        final List<StageRuntime> prepareStages = new ArrayList<>();
        final Set<Integer> neededTargets = new LinkedHashSet<>();
        final Set<Integer> computeStorageTargets = new LinkedHashSet<>();
        final Map<String, Map<Integer, Boolean>> explicitFlips = new LinkedHashMap<>();
        final Set<Integer> finalFlipped = new LinkedHashSet<>();
        final boolean hasComputeStages;
        final Map<Integer, TargetSlot> colorTargets = new LinkedHashMap<>();
        final Map<Integer, GpuBuffer> computeStorageBuffers = new LinkedHashMap<>();
        VulkanCompute vulkanCompute;
        boolean setupComputeRan;
        int setupComputeWidth;
        int setupComputeHeight;
        final Map<GpuFormat, TextureTarget> scratchByFormat = new LinkedHashMap<>();
        final Map<GpuFormat, CompiledRenderPipeline> blitPipelines = new LinkedHashMap<>();
        final Map<String, LoadedTexture> loadedTextures = new LinkedHashMap<>();
        final Map<String, RenderTargetConfig.PackTexture> globalDeclaredTextures = new LinkedHashMap<>();
        final Map<String, Map<String, List<Map.Entry<String, RenderTargetConfig.PackTexture>>>>
                stagedDeclaredTextures = new LinkedHashMap<>();
        boolean declaredTextureIndexReady;
        final Map<Integer, TargetSlot> gauxTargets = new LinkedHashMap<>();
        final Map<String, CustomImageSlot> customImagesByName = new LinkedHashMap<>();
        final Map<String, CustomImageSlot> customImagesBySampler = new LinkedHashMap<>();
        TextureTarget shadowDepth;
        TextureTarget shadowColor0;
        TextureTarget shadowColor1;
        TextureTarget gbufferDepth;
        GpuTextureView mainDepthView;
        int shadowResolution = 2048;
        float shadowDistance = 128.0f;
        GeometryRenderer geometryRenderer;
        final Set<Integer> geometryWrittenTargets = new LinkedHashSet<>();
        final boolean hasFinal;
        int diagnosticFrames;
        boolean loggedSceneReady;
        GpuTexture whiteTexture;
        GpuTextureView whiteView;
        GpuTexture blackTexture;
        GpuTextureView blackView;
        boolean texturesReady;

        ActivePack(CompiledShaderPack result) {
            this.result = result;
            this.targetConfig = result.pack() == null || result.pack().renderTargets() == null
                    ? RenderTargetConfig.empty() : result.pack().renderTargets();
            if (Boolean.getBoolean("crythst.shader.debugTextures")) {
                CrythstShader.LOGGER.info("Crythst pack declared textures: {}",
                        targetConfig.textures().keySet());
            }
            this.customUniforms = result.pack() == null || result.pack().properties() == null
                    ? CustomUniformProgram.parse(java.util.Map.of())
                    : CustomUniformProgram.parse(result.pack().properties().values());
            if (result.pack() != null && result.pack().properties() != null) {
                for (Map.Entry<String, String> entry : result.pack().properties().values().entrySet()) {
                    String key = entry.getKey();
                    if (key == null || !key.startsWith("flip.")) {
                        continue;
                    }
                    String rest = key.substring("flip.".length());
                    int dot = rest.lastIndexOf('.');
                    if (dot <= 0 || dot >= rest.length() - 1) {
                        continue;
                    }
                    String program = rest.substring(0, dot);
                    if (program.indexOf('/') >= 0) {
                        continue; // plain overworld program directives only
                    }
                    String buffer = rest.substring(dot + 1).trim().toLowerCase(Locale.ROOT);
                    if (!buffer.startsWith("colortex")) {
                        continue;
                    }
                    int index;
                    try {
                        index = Integer.parseInt(buffer.substring("colortex".length()));
                    } catch (NumberFormatException ignored) {
                        continue;
                    }
                    boolean shouldFlip = !ShaderCompiler.isFalseValue(entry.getValue());
                    explicitFlips.computeIfAbsent(program, ignored -> new LinkedHashMap<>())
                            .put(index, shouldFlip);
                }
            }
            this.geometryRenderer = new GeometryRenderer(result, this);
            List<StageRuntime> collected = new ArrayList<>();
            for (CompiledProgram program : result.programs()) {
                ProgramKind kind = program.kind();
                if (kind == ProgramKind.SETUP || kind == ProgramKind.PREPARE) {
                    CompiledStage compute = program.stage(ProgramStage.COMPUTE);
                    if (compute != null && compute.metadata() != null && compute.spirv() != null
                            && compute.spirv().length >= 20) {
                        StageRuntime runtime = new StageRuntime(program, compute);
                        if (kind == ProgramKind.SETUP) {
                            setupStages.add(runtime);
                        } else {
                            prepareStages.add(runtime);
                        }
                    }
                    continue;
                }
                if (kind != ProgramKind.DEFERRED && kind != ProgramKind.COMPOSITE
                        && kind != ProgramKind.FINAL) {
                    continue;
                }
                for (ProgramStage programStage : new ProgramStage[]{ProgramStage.COMPUTE, ProgramStage.FRAGMENT}) {
                    CompiledStage stage = program.stage(programStage);
                    if (stage == null || stage.metadata() == null || stage.spirv() == null
                            || stage.spirv().length < 20) {
                        continue;
                    }
                    CompiledStage vertexStage = programStage == ProgramStage.FRAGMENT
                            ? program.stage(ProgramStage.VERTEX) : null;
                    if (vertexStage != null && (vertexStage.metadata() == null
                            || vertexStage.spirv() == null || vertexStage.spirv().length < 20)) {
                        vertexStage = null;
                    }
                    collected.add(new StageRuntime(program, stage, vertexStage));
                }
            }
            collected.sort(Comparator
                    .comparingInt((StageRuntime s) -> s.program.kind().pipelineOrder())
                    .thenComparing(s -> s.program.name(), ActivePack::compareProgramNames)
                    .thenComparingInt(StageRuntime::stageSortOrder));
            stages.addAll(collected);
            setupStages.sort(Comparator.comparing((StageRuntime s) -> s.program.name(),
                    ActivePack::compareProgramNames));
            prepareStages.sort(Comparator.comparing((StageRuntime s) -> s.program.name(),
                    ActivePack::compareProgramNames));
            boolean finalFound = false;
            List<StageRuntime> allStages = new ArrayList<>();
            allStages.addAll(setupStages);
            allStages.addAll(prepareStages);
            allStages.addAll(stages);
            for (StageRuntime stage : allStages) {
                if (!stage.isCompute() && stage.program.kind() == ProgramKind.FINAL) {
                    finalFound = true;
                }
                if (stage.isCompute()) {
                    neededTargets.addAll(stage.computeSampledTargets());
                    Set<Integer> storage = stage.computeStorageTargets();
                    neededTargets.addAll(storage);
                    computeStorageTargets.addAll(storage);
                    for (StageMetadata.ComputeResource resource : stage.metadata.computeResources()) {
                        if ("COMBINED_SAMPLER".equals(resource.kind())) {
                            int target = ActivePack.colortexIndex(resource.name());
                            if (target >= 0) {
                                neededTargets.add(target);
                            }
                        }
                    }
                    continue;
                }
                if (stage.program.kind() != ProgramKind.FINAL
                        && stage.program.kind() != ProgramKind.SHADOW) {
                    for (int target : stage.logicalTargets()) {
                        if (target >= 0 && target <= 15) {
                            neededTargets.add(target);
                        }
                    }
                }
                for (StageMetadata meta : stage.renderMetadata) {
                    for (StageMetadata.SamplerInfo sampler : meta.samplers()) {
                        int target = colortexIndex(sampler.name());
                        if (target >= 0) {
                            neededTargets.add(target);
                            if (sampler.storageImage()) {
                                computeStorageTargets.add(target);
                            }
                        }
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
                Set<Integer> geometryStorage = geometryRenderer.storageTargets();
                neededTargets.addAll(geometryStorage);
                computeStorageTargets.addAll(geometryStorage);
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
            boolean compute = !setupStages.isEmpty() || !prepareStages.isEmpty();
            if (!compute) {
                for (StageRuntime stage : stages) {
                    if (stage.isCompute()) {
                        compute = true;
                        break;
                    }
                }
            }
            this.hasComputeStages = compute;
            Set<Integer> flips = new LinkedHashSet<>();
            for (StageRuntime stage : stages) {
                stage.stageFlipped = java.util.Collections.unmodifiableSet(new LinkedHashSet<>(flips));
                if (stage.isCompute()) {
                    continue;
                }
                Map<Integer, Boolean> programFlips = explicitFlips.get(stage.program.name());
                for (int buffer : stage.logicalTargets()) {
                    Boolean directive = programFlips == null ? null : programFlips.get(buffer);
                    if (!Boolean.FALSE.equals(directive)) {
                        if (!flips.remove(buffer)) {
                            flips.add(buffer);
                        }
                    }
                }
                if (programFlips != null) {
                    for (Map.Entry<Integer, Boolean> entry : programFlips.entrySet()) {
                        if (Boolean.TRUE.equals(entry.getValue())) {
                            if (!flips.remove(entry.getKey())) {
                                flips.add(entry.getKey());
                            }
                        }
                    }
                }
            }
            finalFlipped.addAll(flips);
        }

        private static int compareProgramNames(String a, String b) {
            String prefixA = programPrefix(a);
            String prefixB = programPrefix(b);
            int cmp = prefixA.compareTo(prefixB);
            if (cmp != 0) {
                return cmp;
            }
            int numberA = programNumber(a, prefixA.length());
            int numberB = programNumber(b, prefixB.length());
            if (numberA != numberB) {
                return Integer.compare(numberA, numberB);
            }
            return programSuffix(a, prefixA.length()).compareTo(programSuffix(b, prefixB.length()));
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

        private static String programPrefix(String name) {
            int i = 0;
            while (i < name.length() && Character.isLetter(name.charAt(i))) {
                i++;
            }
            return name.substring(0, i);
        }

        private static int programNumber(String name, int offset) {
            int i = offset;
            while (i < name.length() && Character.isDigit(name.charAt(i))) {
                i++;
            }
            if (i == offset) {
                return -1;
            }
            try {
                return Integer.parseInt(name.substring(offset, i));
            } catch (NumberFormatException ignored) {
                return -1;
            }
        }

        private static String programSuffix(String name, int prefixLength) {
            int i = prefixLength;
            while (i < name.length() && Character.isDigit(name.charAt(i))) {
                i++;
            }
            return name.substring(i);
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

        int targetWidth(int index, int screenWidth) {
            RenderTargetConfig.BufferSize size = targetConfig.bufferSize(index);
            return size == null ? screenWidth : size.resolveWidth(screenWidth);
        }

        int targetHeight(int index, int screenHeight) {
            RenderTargetConfig.BufferSize size = targetConfig.bufferSize(index);
            return size == null ? screenHeight : size.resolveHeight(screenHeight);
        }

        void ensureTargets(GpuDevice device, int width, int height) {
            for (int index : neededTargets) {
                TargetSlot slot = colorTargets.computeIfAbsent(index, ignored -> new TargetSlot());
                RenderTargetConfig.Target spec = targetConfig.target(index);
                slot.ensure(device, targetWidth(index, width), targetHeight(index, height),
                        gpuFormat(spec.format()), spec.clearColor(),
                        computeStorageTargets.contains(index));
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

        void blitRegion(CommandEncoder encoder, GpuTextureView destination, GpuFormat format,
                        GpuTextureView source, GpuSampler sampler,
                        int x, int y, int width, int height) {
            GpuDevice device = RenderSystem.getDevice();
            CompiledRenderPipeline pipeline = blitPipelines.computeIfAbsent(format,
                    fmt -> createPipeline(device, "crythst_blit_" + fmt.name(),
                            blitSpirv(), blitMetadataInfo(), List.of(fmt)));
            if (pipeline == null) {
                return;
            }
            RenderPassDescriptor.Builder descriptor = RenderPassDescriptor.builder(
                    () -> "Crythst Shader debug blit", layoutForFormats(List.of(format)));
            descriptor.withAttachment(destination);
            try (RenderPass pass = encoder.createRenderPass(descriptor.build())) {
                pass.setPipeline(pipeline);
                pass.setUniform("source", source, sampler);
                pass.setViewport(x, y, width, height);
                pass.enableScissor(x, y, width, height);
                pass.draw(3, 1, 0, 0);
            }
        }

        void ensureCustomImages(GpuDevice device, int screenWidth, int screenHeight) {
            var declarations = targetConfig.images();
            if (declarations.isEmpty()) {
                return;
            }
            for (var entry : declarations.entrySet()) {
                RenderTargetConfig.PackImage image = entry.getValue();
                CustomImageSlot slot = customImagesByName.get(entry.getKey());
                if (slot == null) {
                    slot = new CustomImageSlot(image);
                    customImagesByName.put(entry.getKey(), slot);
                    if (image.samplerName() != null && !image.samplerName().isBlank()) {
                        customImagesBySampler.put(image.samplerName(), slot);
                    }
                }
                int width = image.resolveWidth(screenWidth);
                int height = image.resolveHeight(screenHeight);
                int depth = image.resolveDepth(Math.max(screenWidth, screenHeight));
                GpuFormat format = gpuFormat(image.internalFormat());
                if (slot.target.texture == null) {
                    CrythstShader.LOGGER.info("Crythst custom image create {} sampler={} {}x{}x{} {}",
                            entry.getKey(), image.samplerName(), width, height, depth, format);
                }
                // diagnostic level disabled to avoid per-frame noise
                slot.target.ensure(device, width, height, depth, format,
                        depth > 1 ? null : new float[]{0f, 0f, 0f, 0f}, true);
                if (diagnosticFrames < 1 && slot.target.texture != null
                        && customImagesByName.size() == declarations.size()) {
                    // trace handled by caller
                }
            }
        }

        // ---- Vulkan compute support --------------------------------------

        private static long vkImageView(GpuTextureView view) {
            if (view instanceof VulkanGpuTextureView vkView) {
                return vkView.vkImageView();
            }
            return 0L;
        }

        private static long vkSampler(GpuSampler sampler) {
            if (sampler instanceof VulkanGpuSampler vkSampler) {
                return vkSampler.vkSampler();
            }
            return 0L;
        }

        private static long vkBuffer(GpuBuffer buffer) {
            if (buffer instanceof VulkanGpuBuffer vkBuffer) {
                return vkBuffer.vkBuffer();
            }
            return 0L;
        }

        VulkanCompute ensureVulkanCompute(GpuDevice device, CommandEncoder encoder) {
            if (vulkanCompute == null) {
                vulkanCompute = new VulkanCompute(device, encoder);
            }
            return vulkanCompute;
        }

        long computeStorageBufferSize(int binding) {
            try {
                if (result.pack() != null && result.pack().properties() != null) {
                    String value = result.pack().properties().get("bufferObject." + binding);
                    if (value != null && !value.isBlank()) {
                        double parsed = Double.parseDouble(value.trim().replaceAll("[fFdD]$", ""));
                        if (parsed >= 4.0 && parsed <= 256.0 * 1024 * 1024) {
                            return (long) Math.ceil(parsed);
                        }
                    }
                }
            } catch (RuntimeException ignored) {
            }
            return 4096L;
        }

        GpuBuffer ensureComputeStorageBuffer(GpuDevice device, CommandEncoder encoder, int binding) {
            GpuBuffer existing = computeStorageBuffers.get(binding);
            if (existing != null && !existing.isClosed()) {
                return existing;
            }
            VulkanCompute compute = ensureVulkanCompute(device, encoder);
            long size = computeStorageBufferSize(binding);
            VulkanStorageBuffer buffer = new VulkanStorageBuffer(compute.device,
                    "Crythst Shader storage buffer " + binding, size);
            computeStorageBuffers.put(binding, buffer);
            int zeroLength = (int) Math.min(size, 64L * 1024L);
            ByteBuffer zeros = ByteBuffer.allocateDirect(zeroLength).order(ByteOrder.nativeOrder());
            encoder.writeToBuffer(buffer.slice(0, zeroLength), zeros);
            return buffer;
        }

        GpuTexture computeDummyStorageTexture;
        GpuTextureView computeDummyStorageView;

        GpuTextureView computeDummyStorageView(GpuDevice device) {
            if (computeDummyStorageView == null || computeDummyStorageView.isClosed()
                    || computeDummyStorageTexture == null || computeDummyStorageTexture.isClosed()) {
                computeDummyStorageTexture = device.createTexture("Crythst Shader dummy storage image",
                        GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_COPY_DST
                                | VulkanCompute.USAGE_STORAGE_IMAGE,
                        GpuFormat.RGBA16_FLOAT, 1, 1, 1, 1);
                computeDummyStorageView = device.createTextureView(computeDummyStorageTexture);
            }
            return computeDummyStorageView;
        }

        record SampledView(long view, long sampler) {
        }

        SampledView resolveComputeSampler(GpuDevice device, CommandEncoder encoder,
                                          Minecraft minecraft, String stageName, String name,
                                          GpuSampler linear, GpuSampler nearest,
                                          Set<Integer> flippedTargets) {
            LoadedTexture override = resolveDeclaredTexture(device, encoder, minecraft, stageName, name);
            if (override != null && override.view() != null) {
                return new SampledView(vkImageView(override.view()),
                        vkSampler(override.sampler() == null ? nearest : override.sampler()));
            }
            CustomImageSlot customImage = customImagesBySampler.get(name);
            if (customImage != null && customImage.target.view != null) {
                boolean integerFormat = customImage.target.format != null
                        && customImage.target.format.componentType() == GpuFormat.ComponentType.UINT_32
                        || customImage.target.format != null
                        && customImage.target.format.componentType() == GpuFormat.ComponentType.SINT_32;
                return new SampledView(vkImageView(customImage.target.view),
                        vkSampler(integerFormat ? nearest : linear));
            }
            int target = colortexIndex(name);
            if (target >= 0) {
                TargetSlot slot = colorTargets.get(target);
                GpuTextureView view = slot == null || slot.view == null ? null
                        : slot.viewForRead(flippedTargets.contains(target));
                if (view != null) {
                    return new SampledView(vkImageView(view), vkSampler(linear));
                }
            }
            if (name.startsWith("depthtex")) {
                GpuTextureView view = gbufferDepth != null && gbufferDepth.getDepthTextureView() != null
                        ? gbufferDepth.getDepthTextureView() : mainDepthView;
                if (view == null) {
                    return new SampledView(vkImageView(whiteView), vkSampler(nearest));
                }
                return new SampledView(vkImageView(view), vkSampler(nearest));
            }
            if (name.startsWith("shadowtex") || name.equals("shadow")) {
                if (shadowDepth != null && shadowDepth.getDepthTextureView() != null) {
                    return new SampledView(vkImageView(shadowDepth.getDepthTextureView()), vkSampler(nearest));
                }
                return new SampledView(vkImageView(whiteView), vkSampler(nearest));
            }
            if (name.equals("shadowcolor0") && shadowColor0 != null
                    && shadowColor0.getColorTextureView() != null) {
                return new SampledView(vkImageView(shadowColor0.getColorTextureView()), vkSampler(nearest));
            }
            if (name.equals("shadowcolor1") && shadowColor1 != null
                    && shadowColor1.getColorTextureView() != null) {
                return new SampledView(vkImageView(shadowColor1.getColorTextureView()), vkSampler(nearest));
            }
            if (name.startsWith("gaux")) {
                TargetSlot slot = gauxTargets.get(trailingNumber(name));
                if (slot != null && slot.view != null) {
                    return new SampledView(vkImageView(slot.view), vkSampler(linear));
                }
            }
            return new SampledView(vkImageView(blackView), vkSampler(nearest));
        }

        long resolveStorageImageView(GpuDevice device, String name,
                                     Map<Integer, GpuTextureView> overrides,
                                     Map<String, GpuTextureView> customOverrides,
                                     Set<Integer> flippedTargets) {
            int target = colortexIndex(name);
            if (target >= 0) {
                GpuTextureView view = overrides.get(target);
                if (view == null) {
                    TargetSlot slot = colorTargets.get(target);
                    view = slot == null ? null : slot.viewForRead(flippedTargets.contains(target));
                }
                if (view != null) {
                    return vkImageView(view);
                }
            }
            CustomImageSlot custom = customImagesByName.get(name);
            if (custom != null) {
                GpuTextureView view = customOverrides.get(name);
                if (view == null) {
                    view = custom.target.view;
                }
                if (view != null) {
                    return vkImageView(view);
                }
            }
            return vkImageView(computeDummyStorageView(device));
        }

        private static void copyTextureFullDepth(CommandEncoder encoder, VulkanCompute compute,
                                                 GpuTexture source, GpuTexture destination,
                                                 int width, int height, int depth) {
            if (depth <= 1) {
                encoder.copyTextureToTexture(source, destination, 0, 0, 0, 0, 0, width, height);
                return;
            }
            if (source instanceof com.mojang.renderpearl.backend.vulkan.VulkanGpuTexture vkSrc
                    && destination instanceof com.mojang.renderpearl.backend.vulkan.VulkanGpuTexture vkDst) {
                compute.copyImage3D(vkSrc.vkImage(), vkDst.vkImage(), width, height, depth);
            }
        }

        boolean executeComputeStage(StageRuntime stage, Minecraft minecraft, GpuDevice device,
                                    CommandEncoder encoder, FrameUniforms uniforms, long pool,
                                    GpuSampler linear, GpuSampler nearest,
                                    Set<Integer> writtenTargets) {
            if (stage.failed) {
                return false;
            }
            try {
                VulkanCompute compute = ensureVulkanCompute(device, encoder);
                stage.ensureBuffers(device);
                List<VulkanCompute.ResourceSpec> specs = stage.computeResourceSpecs();
                for (VulkanCompute.ResourceSpec spec : specs) {
                    if ("STORAGE_BUFFER".equals(spec.kind())) {
                        ensureComputeStorageBuffer(device, encoder, spec.binding());
                    }
                }
                stage.uploadUniforms(encoder, uniforms);
                VulkanCompute.Pipeline pipeline = compute.pipeline(
                        stage.program.name() + "/compute", stage.stage.spirv(), specs);

                Set<Integer> sampledTargets = stage.computeSampledTargets();
                Set<Integer> storageTargets = stage.computeStorageTargets();
                Map<Integer, GpuTextureView> storageOverrides = Map.of();
                Map<String, GpuTextureView> customStorageOverrides = Map.of();
                for (int target : storageTargets) {
                    TargetSlot slot = colorTargets.get(target);
                    if (slot != null && slot.texture != null && stage.stageFlipped.contains(target)) {
                        slot.ensureAlt(device);
                    }
                }

                List<VulkanCompute.Binding> bindings = new ArrayList<>();
                for (VulkanCompute.ResourceSpec spec : specs) {
                    switch (spec.kind()) {
                        case "UNIFORM_BUFFER" -> {
                            GpuBuffer buffer = null;
                            if (stage.metadata.hasPackedUniformBlock()
                                    && spec.binding() == stage.metadata.uniformBlockBinding()) {
                                buffer = stage.packedBuffer;
                            }
                            if (buffer == null) {
                                buffer = stage.blockBuffers.get(spec.name());
                            }
                            if (buffer == null) {
                                buffer = ensureComputeStorageBuffer(device, encoder, 1000 + spec.binding());
                            }
                            bindings.add(VulkanCompute.Binding.buffer(vkBuffer(buffer), buffer.size()));
                        }
                        case "STORAGE_BUFFER" -> {
                            GpuBuffer buffer = ensureComputeStorageBuffer(device, encoder, spec.binding());
                            bindings.add(VulkanCompute.Binding.buffer(vkBuffer(buffer), buffer.size()));
                        }
                        case "COMBINED_SAMPLER" -> {
                            SampledView sampled = resolveComputeSampler(device, encoder, minecraft,
                                    stage.program.name(), spec.name(), linear, nearest,
                                    stage.stageFlipped);
                            bindings.add(VulkanCompute.Binding.image(sampled.view(), sampled.sampler()));
                        }
                        case "STORAGE_IMAGE" -> {
                            long view = resolveStorageImageView(device, spec.name(),
                                    storageOverrides, customStorageOverrides, stage.stageFlipped);
                            bindings.add(VulkanCompute.Binding.image(view, 0L));
                        }
                        default -> throw new IllegalArgumentException(
                                "Unsupported compute resource kind " + spec.kind());
                    }
                }

                int localX = Math.max(1, stage.metadata.localSizeX());
                int localY = Math.max(1, stage.metadata.localSizeY());
                int localZ = Math.max(1, stage.metadata.localSizeZ());
                int groupsX;
                int groupsY;
                int groupsZ;
                if (stage.metadata.workGroupsX() > 0 && stage.metadata.workGroupsY() > 0) {
                    groupsX = stage.metadata.workGroupsX();
                    groupsY = stage.metadata.workGroupsY();
                    groupsZ = Math.max(1, stage.metadata.workGroupsZ());
                } else if (stage.metadata.workGroupsRelativeX() > 0f
                        || stage.metadata.workGroupsRelativeY() > 0f) {
                    float relX = stage.metadata.workGroupsRelativeX() > 0f
                            ? stage.metadata.workGroupsRelativeX() : 1f;
                    float relY = stage.metadata.workGroupsRelativeY() > 0f
                            ? stage.metadata.workGroupsRelativeY() : 1f;
                    groupsX = (int) Math.ceil(Math.ceil(uniforms.width * relX) / localX);
                    groupsY = (int) Math.ceil(Math.ceil(uniforms.height * relY) / localY);
                    groupsZ = 1;
                } else {
                    groupsX = (int) Math.ceil(uniforms.width / (double) localX);
                    groupsY = (int) Math.ceil(uniforms.height / (double) localY);
                    groupsZ = 1;
                }
                compute.dispatch(pipeline, pool, bindings, groupsX, groupsY, groupsZ);

                if (writtenTargets != null) {
                    writtenTargets.addAll(storageTargets);
                }
                return true;
            } catch (Throwable error) {
                stage.failed = true;
                CrythstShader.LOGGER.error("Crythst compute pass {} failed", stage.program.name(), error);
                return false;
            }
        }

        private static long rssMiB() {
            try {
                for (String line : java.nio.file.Files.readAllLines(java.nio.file.Path.of("/proc/self/status"))) {
                    if (line.startsWith("VmRSS:")) {
                        String digits = line.replaceAll("[^0-9]", "");
                        return Long.parseLong(digits) / 1024L;
                    }
                }
            } catch (Throwable ignored) {
            }
            return -1L;
        }

        void render(Minecraft minecraft, RenderTarget main, ShaderRenderRuntime runtime) {
            GpuDevice device = RenderSystem.getDevice();
            mainDepthView = main.getDepthTextureView();
            if (diagnosticFrames < 1) CrythstShader.LOGGER.info("Crythst trace: render begin rss={}", rssMiB());
            ensureTextures(device);
            long traceStart = System.nanoTime();
            if (diagnosticFrames < 1) CrythstShader.LOGGER.info("Crythst trace: ensureTargets begin needed={} storage={}", neededTargets, computeStorageTargets);
            ensureTargets(device, main.width, main.height);
            if (diagnosticFrames < 1) CrythstShader.LOGGER.info("Crythst trace: ensureTargets done {}ms", (System.nanoTime() - traceStart) / 1_000_000L);
            traceStart = System.nanoTime();
            ensureCustomImages(device, main.width, main.height);
            if (diagnosticFrames < 1) CrythstShader.LOGGER.info("Crythst trace: ensureCustomImages done {}ms", (System.nanoTime() - traceStart) / 1_000_000L);
            CommandEncoder encoder = device.createCommandEncoder();
            if (Boolean.getBoolean("crythst.shader.debugClearMainGreen")) {
                encoder.clearColorTexture(main.getColorTexture(), new org.joml.Vector4f(0f, 1f, 0f, 1f));
            }
            traceStart = System.nanoTime();
            ensureAuxTargets(device, encoder, minecraft, main);
            if (diagnosticFrames < 1) CrythstShader.LOGGER.info("Crythst trace: ensureAuxTargets done {}ms", (System.nanoTime() - traceStart) / 1_000_000L);
            if (diagnosticFrames < 1) CrythstShader.LOGGER.info("Crythst trace: preload begin rss={}", rssMiB());
            preloadDeclaredTextures(device, encoder, minecraft);
            if (diagnosticFrames < 1) CrythstShader.LOGGER.info("Crythst trace: preload done rss={}", rssMiB());
            FrameUniforms frameUniforms = new FrameUniforms(minecraft, runtime,
                    main.width, main.height, runtime.partialTick);
            if (!customUniforms.isEmpty()) {
                Map<String, Object> standard = frameUniforms.customUniformContext();
                if (result.pack() != null && result.pack().properties() != null) {
                    for (ShaderProperties.ShaderOption option : result.pack().properties().options()) {
                        String value = option.defaultValue();
                        if (value == null) {
                            continue;
                        }
                        try {
                            standard.putIfAbsent(option.name(),
                                    Float.parseFloat(value.trim().replaceAll("[fFdD]$", "")));
                        } catch (NumberFormatException ignored) {
                        }
                    }
                }
                frameUniforms.customUniformValues = customUniforms.evaluateFrame(
                        standard, runtime.deltaSeconds);
            }
            GpuSampler linear = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
            GpuSampler nearest = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);

            // Clear declared render targets per frame.
            for (Map.Entry<Integer, TargetSlot> entry : colorTargets.entrySet()) {
                RenderTargetConfig.Target spec = targetConfig.target(entry.getKey());
                if (spec.clear() && entry.getValue().texture != null) {
                    Vector4f clearColor = new Vector4f(spec.clearColor()[0], spec.clearColor()[1],
                            spec.clearColor()[2], spec.clearColor()[3]);
                    encoder.clearColorTexture(entry.getValue().texture, clearColor);
                    if (entry.getValue().altTexture != null
                            && !entry.getValue().altTexture.isClosed()) {
                        encoder.clearColorTexture(entry.getValue().altTexture, clearColor);
                    }
                }
            }
            for (CustomImageSlot custom : customImagesByName.values()) {
                if (custom.spec.clear() && custom.target.texture != null) {
                    encoder.clearColorTexture(custom.target.texture,
                            new Vector4f(0f, 0f, 0f, 0f));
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
                // Geometry stages write forward-Z depth in [0,1] (near 0, far 1),
                // matching the OpenGL/Iris convention expected by shader packs.
                encoder.clearDepthTexture(gbufferDepth.getDepthTexture(), 1.0);
            }
            if (Boolean.getBoolean("crythst.shader.debugTarget8Red")) {
                TargetSlot t8 = colorTargets.get(8);
                if (t8 != null && t8.texture != null) {
                    encoder.clearColorTexture(t8.texture, new org.joml.Vector4f(1f, 0f, 0f, 1f));
                }
            }
            long computePool = 0L;
            Set<Integer> computeWrittenTargets = new LinkedHashSet<>();
            if (hasComputeStages) {
                try {
                    if (diagnosticFrames < 1) CrythstShader.LOGGER.info("Crythst trace: setup/prepare begin");
                    VulkanCompute compute = ensureVulkanCompute(device, encoder);
                    computePool = compute.beginFramePool();
                    if (!setupStages.isEmpty() && (!setupComputeRan
                            || setupComputeWidth != main.width || setupComputeHeight != main.height)) {
                        for (StageRuntime stage : setupStages) {
                            executeComputeStage(stage, minecraft, device, encoder, frameUniforms,
                                    computePool, linear, nearest, computeWrittenTargets);
                        }
                        setupComputeRan = true;
                        setupComputeWidth = main.width;
                        setupComputeHeight = main.height;
                    }
                    for (StageRuntime stage : prepareStages) {
                        executeComputeStage(stage, minecraft, device, encoder, frameUniforms,
                                computePool, linear, nearest, computeWrittenTargets);
                    }
                    if (diagnosticFrames < 1) CrythstShader.LOGGER.info("Crythst trace: setup/prepare done rss={}", rssMiB());
                } catch (Throwable error) {
                    CrythstShader.LOGGER.error("Crythst Shader setup/prepare compute pass failed", error);
                }
            }
            if (diagnosticFrames < 1 && frameUniforms.customUniformValues != null) {
                StringBuilder cu = new StringBuilder();
                for (String key : new String[]{"worldSunVector", "viewLightVector", "viewPixelSize",
                        "taaOffset", "worldTimeCounter", "sunlightSign", "moonlightMult", "eyeSkylightSmooth",
                        "meWeight", "wetnessCustom", "eyeAltitude", "viewWidth", "viewHeight"}) {
                    cu.append(key).append('=').append(frameUniforms.customUniformValues.get(key)).append(' ');
                }
                cu.append("camY=").append(frameUniforms.camY)
                        .append(" sunAngle=").append(frameUniforms.sunAngle)
                        .append(" dayTime=").append(frameUniforms.dayTime)
                        .append(" far=").append(frameUniforms.far)
                        .append(" eyeInWater=").append(frameUniforms.eyeInWater);
                CrythstShader.LOGGER.info("Crythst custom uniform diagnostics: {} atlas={}x{}",
                        cu, frameUniforms.atlasWidth, frameUniforms.atlasHeight);
                if (frameUniforms.customUniformValues != null) {
                    StringBuilder keys = new StringBuilder();
                    for (String key : new String[]{"gbufferProjection0", "gbufferProjection1",
                            "gbufferProjectionInverse0", "gbufferProjectionInverse1",
                            "shadowModelView0", "shadowModelViewInverse2", "screenSize", "pixelSize",
                            "taaJitter", "previousTaaJitter", "taaJitterToPrevious"}) {
                        keys.append(key).append('=').append(frameUniforms.customUniformValues.get(key)).append(' ');
                    }
                    CrythstShader.LOGGER.info("Crythst custom uniform sample count={}: {}",
                            frameUniforms.customUniformValues.size(), keys);
                }
            }
            if (diagnosticFrames < 1) CrythstShader.LOGGER.info("Crythst trace: geometry begin");
            geometryWrittenTargets.clear();
            if (geometryRenderer != null && geometryRenderer.hasPrograms()) {
                if (!Boolean.getBoolean("crythst.shader.debugSkipGeometry")) {
                    try {
                        geometryWrittenTargets.addAll(geometryRenderer.render(minecraft, device, encoder,
                                frameUniforms, main, this));
                    } catch (Throwable error) {
                        CrythstShader.LOGGER.error("Crythst Shader geometry pass failed", error);
                    }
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

            if (diagnosticFrames < 1) CrythstShader.LOGGER.info("Crythst trace: geometry done rss={}", rssMiB());
            GpuFormat mainFormat = main.getColorTexture().getFormat();
            Set<Integer> snapshotted = new LinkedHashSet<>();
            // colortex0 contains the vanilla main render. A target only becomes
            // valid after a successfully executed fullscreen stage writes it.
            Set<Integer> validTargets = new LinkedHashSet<>();
            validTargets.addAll(neededTargets);
            validTargets.addAll(geometryWrittenTargets);
            validTargets.addAll(computeWrittenTargets);
            if (seededColortex0) {
                validTargets.add(0);
            }
            boolean finalExecuted = false;
            boolean colortex0Dirty = false;
            StringBuilder diagExecuted = new StringBuilder();
            StringBuilder diagSkipped = new StringBuilder();
            String debugTargetProperty = System.getProperty("crythst.shader.debugTarget");
            String debugGridProperty = System.getProperty("crythst.shader.debugTargets");
            boolean debugOverride = (debugTargetProperty != null && !debugTargetProperty.isBlank())
                    || (debugGridProperty != null && !debugGridProperty.isBlank());
            if (Boolean.getBoolean("crythst.shader.debugColortex0Red")) {
                TargetSlot t0 = colorTargets.get(0);
                if (t0 != null && t0.texture != null) {
                    encoder.clearColorTexture(t0.texture, new org.joml.Vector4f(1f, 0f, 0f, 1f));
                }
            }
            String dbgExposure = System.getProperty("crythst.shader.debugExposureValue");
            if (dbgExposure != null && !dbgExposure.isBlank()) {
                GpuBuffer ebuf = ensureComputeStorageBuffer(device, encoder, 1);
                ByteBuffer one = ByteBuffer.allocateDirect(4).order(ByteOrder.LITTLE_ENDIAN);
                one.putFloat(Float.parseFloat(dbgExposure.trim())).flip();
                encoder.writeToBuffer(ebuf.slice(512L, 4L), one);
            }
            int stageLimit = Boolean.getBoolean("crythst.shader.debugSkipStages") ? 0 : stages.size();
            String debugStageFilter = System.getProperty("crythst.shader.debugStages");
            for (int stageIndex = 0; stageIndex < stageLimit; stageIndex++) {
                StageRuntime stage = stages.get(stageIndex);
                if (stage.failed) {
                    continue;
                }
                if ("composite13".equals(stage.program.name())
                        && Boolean.getBoolean("crythst.shader.debugColortex12One")) {
                    TargetSlot t12 = colorTargets.get(12);
                    if (t12 != null && t12.texture != null) {
                        encoder.clearColorTexture(t12.texture, new org.joml.Vector4f(1f, 1f, 1f, 1f));
                    }
                }
                if (debugStageFilter != null && !debugStageFilter.isBlank()) {
                    boolean matched = false;
                    for (String token : debugStageFilter.split(",")) {
                        if (token.trim().equals(stage.program.name())) {
                            matched = true;
                            break;
                        }
                    }
                    if (!matched) {
                        continue;
                    }
                }
                if ("deferred10".equals(stage.program.name())
                        && Boolean.getBoolean("crythst.shader.debugFillTarget9NoCloud")) {
                    TargetSlot t9 = colorTargets.get(9);
                    if (t9 != null && t9.texture != null) {
                        encoder.clearColorTexture(t9.texture, new org.joml.Vector4f(0f, 0f, 0f, 1f));
                    }
                }
                if (stage.isCompute()) {
                    if (diagnosticFrames < 1) CrythstShader.LOGGER.info("Crythst trace: compute {} rss={}", stage.program.name(), rssMiB());
                    if (computePool == 0L) {
                        diagSkipped.append(stage.program.name()).append("[no-compute-pool] ");
                        continue;
                    }
                    Set<Integer> stageWritten = new LinkedHashSet<>();
                    boolean ran = executeComputeStage(stage, minecraft, device, encoder,
                            frameUniforms, computePool, linear, nearest, stageWritten);
                    if (!ran) {
                        diagSkipped.append(stage.program.name()).append("[compute-failed] ");
                        continue;
                    }
                    if ("composite12".equals(stage.program.name())) {
                        String postExposure = System.getProperty("crythst.shader.debugExposureValue");
                        GpuBuffer ebuf = computeStorageBuffers.get(1);
                        if (postExposure != null && !postExposure.isBlank() && ebuf != null) {
                            ByteBuffer one = ByteBuffer.allocateDirect(4).order(ByteOrder.LITTLE_ENDIAN);
                            one.putFloat(Float.parseFloat(postExposure.trim())).flip();
                            encoder.writeToBuffer(ebuf.slice(512L, 4L), one);
                        }
                    }
                    computeWrittenTargets.addAll(stageWritten);
                    validTargets.addAll(stageWritten);
                    for (int target : stageWritten) {
                        if (target == 0) {
                            colortex0Dirty = true;
                        }
                    }
                    diagExecuted.append(stage.program.name()).append("(c) ");
                    continue;
                }
                if (diagnosticFrames < 1) CrythstShader.LOGGER.info("Crythst trace: fragment {}", stage.program.name());
                if (stage.isDiscardOnly()) {
                    diagSkipped.append(stage.program.name()).append("[noop] ");
                    continue;
                }
                boolean isFinal = stage.program.kind() == ProgramKind.FINAL;
                if (isFinal && debugOverride) {
                    diagSkipped.append(stage.program.name()).append("[debug] ");
                    continue;
                }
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
                    diagSkipped.append(stage.program.name()).append('[').append(missingTargets).append("] ");
                    continue;
                }
                if (isFinal && !validTargets.contains(0)) {
                    diagSkipped.append(stage.program.name()).append("[no-colortex0] ");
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
                        slot.ensure(device, targetWidth(target, main.width),
                                targetHeight(target, main.height), gpuFormat(spec.format()),
                                spec.clearColor(), computeStorageTargets.contains(target));
                        if (stage.stageFlipped.contains(target)) {
                            attachments.add(slot.view);
                        } else {
                            attachments.add(slot.ensureAlt(device));
                        }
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

                snapshotted.clear();
                Set<Integer> writtenLogical = new LinkedHashSet<>();
                if (outputMain && !isFinal) {
                    writtenLogical.add(0);
                } else if (!outputMain && !isShadow) {
                    writtenLogical.addAll(logicalTargets);
                }
                for (String samplerName : stage.samplerNames) {
                    int target = colortexIndex(samplerName);
                    if (target < 0 || !stage.stageFlipped.contains(target)) {
                        continue;
                    }
                    TargetSlot slot = colorTargets.get(target);
                    if (slot != null && slot.texture != null) {
                        slot.ensureAlt(device);
                    }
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
                    stage.bindFullscreenVertex(pass);
                    stage.bindPackedUniform(pass);
                    stage.bindExplicitBlocks(pass);
                    for (String name : stage.samplerNames) {
                        GpuTextureView view;
                        GpuSampler chosen = nearest;
                        StageMetadata.SamplerInfo samplerInfo = stage.samplerInfoByName.get(name);
                        if (samplerInfo != null && samplerInfo.storageImage()) {
                            CustomImageSlot customImage = customImagesByName.get(name);
                            if (customImage != null && customImage.target.view != null) {
                                view = customImage.target.view;
                            } else {
                                int storageTarget = colortexIndex(name);
                                TargetSlot storageSlot = storageTarget < 0 ? null
                                        : colorTargets.get(storageTarget);
                                if (storageSlot == null || storageSlot.view == null) {
                                    view = blackView;
                                } else {
                                    view = storageSlot.viewForRead(
                                            stage.stageFlipped.contains(storageTarget));
                                }
                            }
                            pass.setUniform(name, view, nearest);
                            continue;
                        }
                        java.util.Set<Integer> writtenTargets = outputMain
                                ? java.util.Set.of() : new java.util.LinkedHashSet<>(logicalTargets);
                        LoadedTexture override = resolveDeclaredTexture(device, encoder, minecraft,
                                stage.program.name(), name, samplerInfo, writtenTargets);
                        int target = colortexIndex(name);
                        if (override != null && override.view != null) {
                            view = override.view;
                            chosen = override.sampler == null ? nearest : override.sampler;
                        } else if (customImagesBySampler.containsKey(name)) {
                            CustomImageSlot custom = customImagesBySampler.get(name);
                            view = custom.target.view == null ? blackView : custom.target.view;
                            boolean integerFormat = custom.target.format != null
                                    && (custom.target.format.componentType() == GpuFormat.ComponentType.UINT_32
                                    || custom.target.format.componentType() == GpuFormat.ComponentType.SINT_32);
                            chosen = integerFormat ? nearest : linear;
                        } else if (target >= 0) {
                            int resolvedTarget = target;
                            // Presentation fallback: if a final program expects
                            // an LDR/history target that was never produced, feed
                            // it the current colortex0 scene instead of black.
                            if (!validTargets.contains(target)) {
                                resolvedTarget = 0;
                            }
                            TargetSlot slot = colorTargets.get(resolvedTarget);
                            if (slot == null || slot.view == null) {
                                view = blackView;
                            } else {
                                boolean targetFlipped = stage.stageFlipped.contains(resolvedTarget);
                                if (targetFlipped) {
                                    slot.ensureAlt(device);
                                }
                                view = slot.viewForRead(targetFlipped);
                                if (Boolean.getBoolean("crythst.shader.debugTextures")
                                        && resolvedTarget == 7) {
                                    CrythstShader.LOGGER.info(
                                            "Crythst bind stage={} sampler={} flips={} flipped={} view={} main={} alt={}",
                                            stage.program.name(), name, stage.stageFlipped,
                                            targetFlipped,
                                            view == slot.view ? "main" : (view == slot.altView ? "alt" : "other"),
                                            slot.view == slot.view, slot.altView != null);
                                }
                            }
                            chosen = linear;
                        } else if (name.startsWith("depthtex")) {
                            int depthIndex = trailingNumber(name);
                            if (Boolean.getBoolean("crythst.shader.debugDepthWhite")) {
                                view = whiteView;
                            } else if (gbufferDepth != null && gbufferDepth.getDepthTextureView() != null) {
                                // depthtex0/1/2 all expose the scene depth that the
                                // geometry pass wrote. Copies of depth textures cannot
                                // be sampled reliably, so share the live depth view.
                                view = gbufferDepth.getDepthTextureView();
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
                        if (isFinal && "colortex8".equals(name)
                                && System.getProperty("crythst.shader.debugFinal8") != null) {
                            TargetSlot dbgSlot = colorTargets.get(8);
                            CrythstShader.LOGGER.info("Crythst final debug: name={} target={} slotFmt={} slotSize={}x{} viewIsSlot={} viewClass={}",
                                    name, target, dbgSlot == null ? null : dbgSlot.format,
                                    dbgSlot == null ? 0 : dbgSlot.width, dbgSlot == null ? 0 : dbgSlot.height,
                                    dbgSlot != null && view == dbgSlot.view,
                                    view == null ? "null" : view.getClass().getName());
                            if ("white".equals(System.getProperty("crythst.shader.debugFinal8"))) {
                                view = whiteView;
                                chosen = nearest;
                            }
                        }
                        pass.setUniform(name, view, chosen);
                    }
                    pass.draw(3, 1, 0, 0);
                }
                diagExecuted.append(stage.program.name()).append(' ');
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
            if (!debugOverride && !finalExecuted && colortex0Dirty) {
                TargetSlot scene = colorTargets.get(0);
                if (scene != null && scene.view != null
                        && main.getColorTextureView() != null) {
                    GpuTextureView sceneView = scene.viewForRead(finalFlipped.contains(0));
                    blit(encoder, main.getColorTextureView(), mainFormat,
                            sceneView, main.width, main.height, linear);
                }
            }
            String dbgComputeProbe = System.getProperty("crythst.shader.debugComputeProbe");
            if (dbgComputeProbe != null && !dbgComputeProbe.isBlank()) {
                try {
                    boolean combo = "combo".equalsIgnoreCase(dbgComputeProbe)
                            || "combo2".equalsIgnoreCase(dbgComputeProbe);
                    String color = "green".equalsIgnoreCase(dbgComputeProbe) ? "0.0, 1.0, 0.0, 1.0"
                            : "1.0, 0.0, 1.0, 1.0";
                    String probeSource;
                    if ("combo2".equalsIgnoreCase(dbgComputeProbe)) {
                        probeSource = "layout(local_size_x = 16, local_size_y = 16) in;\n"
                                + "const vec2 workGroupsRender = vec2(1.0, 1.0);\n"
                                + "layout(std430, binding = 1) readonly buffer ExposureData { uint histogram[128]; float value; } exposure;\n"
                                + "uniform sampler2D colortex0;\n"
                                + "writeonly uniform image2D colorimg8;\n"
                                + "void main() { ivec2 p = ivec2(gl_GlobalInvocationID.xy);\n"
                                + "vec4 c = texelFetch(colortex0, p, 0);\n"
                                + "imageStore(colorimg8, p, vec4(exposure.value * 0.01, c.r * 1000.0, c.g * 1000.0, 1.0)); }\n";
                    } else if (combo) {
                        probeSource = "layout(local_size_x = 16, local_size_y = 16) in;\n"
                                + "const vec2 workGroupsRender = vec2(1.0, 1.0);\n"
                                + "layout(std430, binding = 1) readonly buffer ExposureData { uint histogram[128]; float value; } exposure;\n"
                                + "uniform sampler2D colortex0;\n"
                                + "writeonly uniform image2D colorimg8;\n"
                                + "void main() { ivec2 p = ivec2(gl_GlobalInvocationID.xy);\n"
                                + "vec4 c = texelFetch(colortex0, p, 0);\n"
                                + "imageStore(colorimg8, p, vec4(exposure.value, c.r, 0.0, 1.0)); }\n";
                    } else {
                        probeSource = "layout(local_size_x = 16, local_size_y = 16) in;\n"
                                + "const vec2 workGroupsRender = vec2(1.0, 1.0);\n"
                                + "writeonly uniform image2D colorimg8;\n"
                                + "void main() { ivec2 p = ivec2(gl_GlobalInvocationID.xy);\n"
                                + "imageStore(colorimg8, p, vec4(" + color + ")); }\n";
                    }
                    ShadercComputeCompiler.Result probeResult = ShadercComputeCompiler.compile(
                            "crythst_debug_compute_probe", probeSource, List.of());
                    List<VulkanCompute.ResourceSpec> probeSpecs = new ArrayList<>();
                    List<VulkanCompute.Binding> probeBindings = new ArrayList<>();
                    for (ShadercComputeCompiler.Resource r : probeResult.resources()) {
                        probeSpecs.add(new VulkanCompute.ResourceSpec(r.name(), r.kind().name(),
                                r.binding(), r.glslType()));
                        switch (r.kind()) {
                            case STORAGE_IMAGE -> {
                                TargetSlot probeSlot = colorTargets.get(8);
                                probeBindings.add(VulkanCompute.Binding.image(
                                        vkImageView(probeSlot == null ? null : probeSlot.view), 0L));
                            }
                            case COMBINED_SAMPLER -> {
                                SampledView sv = resolveComputeSampler(device, encoder, minecraft,
                                        "crythst_debug_compute_probe", r.name(), linear, nearest,
                                        Set.of());
                                probeBindings.add(VulkanCompute.Binding.image(sv.view(), sv.sampler()));
                            }
                            case UNIFORM_BUFFER -> {
                                GpuBuffer buf = ensureComputeStorageBuffer(device, encoder, 1000 + r.binding());
                                probeBindings.add(VulkanCompute.Binding.buffer(vkBuffer(buf), buf.size()));
                            }
                            case STORAGE_BUFFER -> {
                                GpuBuffer buf = ensureComputeStorageBuffer(device, encoder, r.binding());
                                probeBindings.add(VulkanCompute.Binding.buffer(vkBuffer(buf), buf.size()));
                            }
                        }
                    }
                    VulkanCompute probeCompute = ensureVulkanCompute(device, encoder);
                    VulkanCompute.Pipeline probePipeline = probeCompute.pipeline(
                            "crythst_debug_compute_probe", probeResult.spirv(), probeSpecs);
                    int probeGX = (int) Math.ceil(main.width / 16.0);
                    int probeGY = (int) Math.ceil(main.height / 16.0);
                    probeCompute.dispatch(probePipeline, computePool, probeBindings, probeGX, probeGY, 1);
                    CrythstShader.LOGGER.info("Crythst debug compute probe ran resources={} groups={}x{}",
                            probeSpecs, probeGX, probeGY);
                } catch (Throwable error) {
                    CrythstShader.LOGGER.error("Crythst debug compute probe failed", error);
                }
            }
            if (Boolean.getBoolean("crythst.shader.debugTarget8RedLate")) {
                TargetSlot t8 = colorTargets.get(8);
                if (t8 != null && t8.texture != null) {
                    encoder.clearColorTexture(t8.texture, new org.joml.Vector4f(1f, 0f, 0f, 1f));
                }
            }
            String debugTarget = debugTargetProperty;
            if (debugTarget != null && !debugTarget.isBlank() && !debugTarget.equalsIgnoreCase("main")
                    && main.getColorTextureView() != null) {
                try {
                    TargetSlot slot = null;
                    GpuTextureView debugView = null;
                    int index = -1;
                    try {
                        index = Integer.parseInt(debugTarget.trim());
                    } catch (NumberFormatException ignored) {
                    }
                    if (index >= 0) {
                        slot = colorTargets.get(index);
                        if (slot != null && slot.view != null) {
                            if (finalFlipped.contains(index)) {
                                slot.ensureAlt(device);
                            }
                            debugView = slot.viewForRead(finalFlipped.contains(index));
                        }
                    }
                    if (slot == null) {
                        for (var custom : customImagesByName.values()) {
                            if (custom.target != null && custom.spec != null
                                    && custom.spec.name().equals(debugTarget.trim())) {
                                slot = custom.target;
                                debugView = slot.view;
                                break;
                            }
                        }
                    }
                    if (slot != null && debugView != null) {
                        blit(encoder, main.getColorTextureView(), mainFormat,
                                debugView, Math.min(main.width, slot.width),
                                Math.min(main.height, slot.height), linear);
                    }
                } catch (RuntimeException ignored) {
                }
            }
            if (debugGridProperty != null && !debugGridProperty.isBlank()
                    && main.getColorTextureView() != null) {
                try {
                    String[] tokens = debugGridProperty.split(",");
                    int count = tokens.length;
                    if (count > 0) {
                        int cols = (int) Math.ceil(Math.sqrt(count));
                        int rows = (int) Math.ceil(count / (double) cols);
                        int tileW = Math.max(1, main.width / cols);
                        int tileH = Math.max(1, main.height / rows);
                        for (int i = 0; i < count; i++) {
                            String token = tokens[i].trim();
                            TargetSlot slot = null;
                            GpuTextureView gridView = null;
                            int parsedTarget = -1;
                            try {
                                parsedTarget = Integer.parseInt(token);
                            } catch (NumberFormatException ignored) {
                            }
                            if (parsedTarget >= 0) {
                                slot = colorTargets.get(parsedTarget);
                                if (slot != null && slot.view != null) {
                                    if (finalFlipped.contains(parsedTarget)) {
                                        slot.ensureAlt(device);
                                    }
                                    gridView = slot.viewForRead(finalFlipped.contains(parsedTarget));
                                }
                            } else {
                                for (var custom : customImagesByName.values()) {
                                    if (custom.spec.name().equals(token)) {
                                        slot = custom.target;
                                        gridView = slot.view;
                                        break;
                                    }
                                }
                            }
                            if (slot == null || gridView == null) {
                                continue;
                            }
                            int col = i % cols;
                            int row = i / cols;
                            int x = col * tileW;
                            int y = row * tileH;
                            blitRegion(encoder, main.getColorTextureView(), mainFormat,
                                    gridView, linear, x, y, tileW, tileH);
                        }
                    }
                } catch (RuntimeException ignored) {
                }
            }
            String debugProbe = System.getProperty("crythst.shader.debugProbe");
            if (debugProbe != null && !debugProbe.isBlank() && main.getColorTextureView() != null) {
                try {
                    String kind = debugProbe.trim();
                    StageMetadata probeMeta = probeMetadata(kind);
                    CompiledRenderPipeline probePipeline = createPipeline(device,
                            "crythst_probe_" + kind, probeSpirv(kind), probeMeta,
                            List.of(mainFormat));
                    if (probePipeline != null) {
                        GpuBuffer probeUbo = null;
                        if (probeMeta.hasPackedUniformBlock() && probeMeta.uniformBlockSize() > 0) {
                            int size = Math.max(16, probeMeta.uniformBlockSize());
                            ByteBuffer pdata = ByteBuffer.allocateDirect(size)
                                    .order(ByteOrder.LITTLE_ENDIAN);
                            for (Map.Entry<String, Integer> entry : probeMeta.uniformOffsets().entrySet()) {
                                writeUniformValue(pdata, entry.getValue(),
                                        probeMeta.uniformTypes().get(entry.getKey()),
                                        entry.getKey(), frameUniforms);
                            }
                            probeUbo = device.createBuffer(() -> "Crythst probe uniform buffer",
                                    GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST, size);
                            pdata.position(0).limit(size);
                            encoder.writeToBuffer(probeUbo.slice(0, size), pdata);
                        }
                        RenderPassDescriptor.Builder probeDesc = RenderPassDescriptor.builder(
                                () -> "Crythst debug probe", layoutForFormats(List.of(mainFormat)));
                        probeDesc.withAttachment(main.getColorTextureView());
                        try (RenderPass probePass = encoder.createRenderPass(probeDesc.build())) {
                            probePass.setPipeline(probePipeline);
                            if (probeUbo != null) {
                                probePass.setUniform(probeMeta.uniformBlockName(),
                                        probeUbo.slice(0, Math.max(16, probeMeta.uniformBlockSize())));
                            }
                            for (StageMetadata.SamplerInfo probeSampler : probeMeta.samplers()) {
                                String psName = probeSampler.name();
                                GpuTextureView pv = blackView;
                                GpuSampler pgs = nearest;
                                LoadedTexture pov = resolveDeclaredTexture(device, encoder, minecraft,
                                        "crythst_probe_" + kind, psName);
                                if (pov != null && pov.view() != null) {
                                    pv = pov.view();
                                    pgs = pov.sampler() == null ? linear : pov.sampler();
                                } else if (psName.equals("source")) {
                                    TargetSlot probeSlot = colorTargets.get(8);
                                    pv = probeSlot == null || probeSlot.view == null ? whiteView : probeSlot.view;
                                    pgs = linear;
                                } else if (psName.startsWith("depthtex")) {
                                    GpuTextureView depthView = gbufferDepth != null
                                            && gbufferDepth.getDepthTextureView() != null
                                            ? gbufferDepth.getDepthTextureView() : main.getDepthTextureView();
                                    pv = depthView == null ? whiteView : depthView;
                                    pgs = nearest;
                                } else {
                                    int probeTarget = colortexIndex(psName);
                                    if (probeTarget >= 0) {
                                        TargetSlot probeSlot = colorTargets.get(probeTarget);
                                        pv = probeSlot == null || probeSlot.view == null ? whiteView : probeSlot.view;
                                        pgs = linear;
                                    }
                                }
                                probePass.setUniform(psName, pv, pgs);
                            }
                            probePass.draw(3, 1, 0, 0);
                        }
                        if (probeUbo != null) {
                            probeUbo.close();
                        }
                    }
                } catch (Throwable error) {
                    CrythstShader.LOGGER.error("Crythst probe failed", error);
                }
            }
            if (runtime.frameCounter % 30L == 0L) {
                CrythstShader.LOGGER.info("Crythst compute pool diagnostics: created={} destroyed={} heapUsed={}MiB heapMax={}MiB",
                        VulkanCompute.POOLS_CREATED.get(), VulkanCompute.POOLS_DESTROYED.get(),
                        (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / (1024 * 1024),
                        Runtime.getRuntime().maxMemory() / (1024 * 1024));
            }
            boolean sceneReady = !geometryWrittenTargets.isEmpty();
            if (!sceneReady && !loggedSceneReady && diagnosticFrames < 2) {
                diagnosticFrames++;
                CrythstShader.LOGGER.info(
                        "Crythst runtime diagnostics: geometryWritten={} seeded0={} valid={} mainFmt={} mainSize={}x{} executed=[{}] skipped=[{}] final={} dirty0={}",
                        geometryWrittenTargets, seededColortex0, validTargets, mainFormat, main.width, main.height,
                        diagExecuted.toString().trim(), diagSkipped.toString().trim(),
                        finalExecuted, colortex0Dirty);
            } else if (sceneReady && !loggedSceneReady) {
                loggedSceneReady = true;
                CrythstShader.LOGGER.info(
                        "Crythst runtime diagnostics: geometryWritten={} seeded0={} valid={} mainFmt={} mainSize={}x{} executed=[{}] skipped=[{}] final={} dirty0={}",
                        geometryWrittenTargets, seededColortex0, validTargets, mainFormat, main.width, main.height,
                        diagExecuted.toString().trim(), diagSkipped.toString().trim(),
                        finalExecuted, colortex0Dirty);
            } else if (loggedSceneReady && runtime.frameCounter % 60L == 0L) {
                CrythstShader.LOGGER.info(
                        "Crythst runtime diagnostics: geometryWritten={} seeded0={} valid={} mainFmt={} mainSize={}x{} executed=[{}] skipped=[{}] final={} dirty0={}",
                        geometryWrittenTargets, seededColortex0, validTargets, mainFormat, main.width, main.height,
                        diagExecuted.toString().trim(), diagSkipped.toString().trim(),
                        finalExecuted, colortex0Dirty);
            }
            runtime.lastModelView.set(frameUniforms.modelView);
            runtime.lastProjection.set(frameUniforms.projection);
            runtime.lastCameraPos[0] = frameUniforms.camX;
            runtime.lastCameraPos[1] = frameUniforms.camY;
            runtime.lastCameraPos[2] = frameUniforms.camZ;
            runtime.maybeAutoCapture(minecraft, main, !geometryWrittenTargets.isEmpty());
        }

        void ensureAuxTargets(GpuDevice device, CommandEncoder encoder, Minecraft minecraft,
                              RenderTarget main) {
            int width = main.width;
            int height = main.height;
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
            if (Boolean.getBoolean("crythst.shader.debugTextures")) {
                CrythstShader.LOGGER.info("Crythst declared textures: {}", declarations.keySet());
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

        private static final java.util.Set<String> TEXTURE_STAGE_GROUPS = java.util.Set.of(
                "setup", "begin", "shadowcomp", "prepare", "gbuffers", "deferred", "composite");

        private void ensureDeclaredTextureIndex() {
            if (declaredTextureIndexReady) {
                return;
            }
            for (Map.Entry<String, RenderTargetConfig.PackTexture> entry : targetConfig.textures().entrySet()) {
                String key = entry.getKey();
                if (key == null) {
                    continue;
                }
                int dot = key.indexOf('.');
                String stageGroup = dot > 0 ? key.substring(0, dot) : null;
                if (stageGroup != null && TEXTURE_STAGE_GROUPS.contains(stageGroup)) {
                    String rest = key.substring(dot + 1);
                    int suffix = rest.indexOf('.');
                    String samplerKey = suffix >= 0 ? rest.substring(0, suffix) : rest;
                    stagedDeclaredTextures
                            .computeIfAbsent(stageGroup, ignored -> new LinkedHashMap<>())
                            .computeIfAbsent(samplerKey, ignored -> new ArrayList<>())
                            .add(entry);
                } else {
                    globalDeclaredTextures.put(key, entry.getValue());
                }
            }
            declaredTextureIndexReady = true;
        }

        private static String textureStageGroup(String stageName) {
            if (stageName == null || stageName.isBlank()) {
                return null;
            }
            if (stageName.startsWith("deferred")) {
                return "deferred";
            }
            if (stageName.startsWith("composite") || stageName.equals("final")) {
                return "composite";
            }
            if (stageName.startsWith("gbuffers") || stageName.equals("shadow")) {
                return "gbuffers";
            }
            return TEXTURE_STAGE_GROUPS.contains(stageName) ? stageName : null;
        }

        private static boolean textureMatchesSampler(RenderTargetConfig.PackTexture declaration,
                                                     StageMetadata.SamplerInfo samplerInfo) {
            if (declaration == null) {
                return false;
            }
            if (samplerInfo == null || samplerInfo.samplerType() == null) {
                return true;
            }
            String samplerType = samplerInfo.samplerType().toLowerCase(Locale.ROOT);
            String declaredType = declaration.type() == null
                    ? "TEXTURE_2D" : declaration.type().toUpperCase(Locale.ROOT);
            return switch (declaredType) {
                case "TEXTURE_3D" -> samplerType.contains("3d") && !samplerType.contains("cube");
                case "TEXTURE_2D" -> samplerType.contains("2d") && !samplerType.contains("array");
                case "TEXTURE_1D" -> samplerType.contains("1d");
                default -> true;
            };
        }

        private LoadedTexture loadDeclaredTextureEntry(GpuDevice device, CommandEncoder encoder,
                                                       Minecraft minecraft, String key,
                                                       RenderTargetConfig.PackTexture declaration) {
            LoadedTexture loaded = loadedTextures.get(key);
            if (loaded != null) {
                return loaded;
            }
            if (Boolean.getBoolean("crythst.shader.debugTextures")) {
                CrythstShader.LOGGER.info("Crythst loading texture {} -> {} type={} fmt={} {}x{}x{}",
                        key, declaration.path(), declaration.type(), declaration.format(),
                        declaration.width(), declaration.height(), declaration.depth());
            }
            loaded = loadDeclaredTexture(device, encoder, minecraft, declaration);
            loadedTextures.put(key, loaded);
            return loaded;
        }

        LoadedTexture resolveDeclaredTexture(GpuDevice device, CommandEncoder encoder,
                                             Minecraft minecraft, String stageName,
                                             String samplerName) {
            return resolveDeclaredTexture(device, encoder, minecraft, stageName, samplerName,
                    null, null);
        }

        LoadedTexture resolveDeclaredTexture(GpuDevice device, CommandEncoder encoder,
                                             Minecraft minecraft, String stageName,
                                             String samplerName,
                                             StageMetadata.SamplerInfo samplerInfo,
                                             java.util.Set<Integer> writtenTargets) {
            if (targetConfig.textures().isEmpty()) {
                return null;
            }
            ensureDeclaredTextureIndex();
            String stageGroup = textureStageGroup(stageName);
            if (stageGroup != null && samplerName != null) {
                Map<String, List<Map.Entry<String, RenderTargetConfig.PackTexture>>> bySampler =
                        stagedDeclaredTextures.get(stageGroup);
                if (bySampler != null) {
                    List<Map.Entry<String, RenderTargetConfig.PackTexture>> entries =
                            bySampler.get(samplerName);
                    if (entries != null) {
                        int target = colortexIndex(samplerName);
                        boolean renderedHere = target >= 0 && writtenTargets != null
                                && writtenTargets.contains(target);
                        if (!renderedHere) {
                            for (Map.Entry<String, RenderTargetConfig.PackTexture> entry : entries) {
                                if (textureMatchesSampler(entry.getValue(), samplerInfo)) {
                                    if (Boolean.getBoolean("crythst.shader.debugTextures")) {
                                        CrythstShader.LOGGER.info(
                                                "Crythst staged texture override stage={} sampler={} type={} -> {} ({})",
                                                stageName, samplerName, samplerInfo == null ? null
                                                        : samplerInfo.samplerType(),
                                                entry.getKey(), entry.getValue().path());
                                    }
                                    return loadDeclaredTextureEntry(device, encoder, minecraft,
                                            entry.getKey(), entry.getValue());
                                }
                            }
                        }
                    }
                }
            }
            String noiseAlias = samplerName != null && samplerName.equals("noisetex") ? "noise" : null;
            String[] candidates = new String[]{
                    stageName == null || samplerName == null ? null : stageName + "." + samplerName,
                    samplerName, noiseAlias};
            for (String key : candidates) {
                if (key == null) {
                    continue;
                }
                RenderTargetConfig.PackTexture declaration = globalDeclaredTextures.get(key);
                if (declaration == null) {
                    declaration = targetConfig.textures().get(key);
                }
                if (declaration != null) {
                    return loadDeclaredTextureEntry(device, encoder, minecraft, key, declaration);
                }
            }
            return null;
        }

        private boolean declaredTextureClamp(RenderTargetConfig.PackTexture declaration) {
            if (declaration == null || declaration.external() || declaration.path() == null) {
                return true;
            }
            try (PackSource source = result.pack().openSource()) {
                for (String candidate : new String[]{declaration.path() + ".mcmeta",
                        "shaders/" + declaration.path() + ".mcmeta"}) {
                    String meta = source.readString(candidate);
                    if (meta != null) {
                        int keyIndex = meta.indexOf("\"clamp\"");
                        if (keyIndex >= 0) {
                            int colon = meta.indexOf(':', keyIndex + 7);
                            if (colon >= 0) {
                                String tail = meta.substring(colon + 1).trim().toLowerCase(Locale.ROOT);
                                if (tail.startsWith("true")) {
                                    return true;
                                }
                                if (tail.startsWith("false")) {
                                    return false;
                                }
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            return true;
        }

        LoadedTexture loadDeclaredTexture(GpuDevice device, CommandEncoder encoder,
                                          Minecraft minecraft,
                                          RenderTargetConfig.PackTexture declaration) {
            FilterMode declaredFilter = declaration.nearest() ? FilterMode.NEAREST : FilterMode.LINEAR;
            boolean declaredClamp = declaredTextureClamp(declaration);
            GpuSampler sampler = declaredClamp
                    ? RenderSystem.getSamplerCache().getClampToEdge(declaredFilter, false)
                    : RenderSystem.getSamplerCache().getRepeat(declaredFilter, false);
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
                String lowerPath = path.toLowerCase(Locale.ROOT);
                boolean raw = declaration.pixelFormat() != null || declaration.pixelType() != null
                        || lowerPath.endsWith(".bin") || lowerPath.endsWith(".dat");
                if (!raw) {
                    PackTextureLoader.DecodedImage8 image;
                    try (PackSource source = result.pack().openSource()) {
                        image = PackTextureLoader.loadImageRgba8(source, declaration);
                    }
                    if (image == null) {
                        return new LoadedTexture(blackView, sampler, null);
                    }
                    return uploadDecodedImage8(device, encoder, declaration, image,
                            declaration.nearest() ? FilterMode.NEAREST : FilterMode.LINEAR, declaredClamp);
                }
                PackTextureLoader.DecodedTexture decoded;
                try (PackSource source = result.pack().openSource()) {
                    decoded = PackTextureLoader.load(source, declaration);
                }
                if (decoded == null) {
                    return new LoadedTexture(blackView, sampler, null);
                }
                return uploadDecodedTexture(device, encoder, declaration, decoded,
                        declaration.nearest() ? FilterMode.NEAREST : FilterMode.LINEAR, declaredClamp);
            } catch (Throwable error) {
                CrythstShader.LOGGER.warn("Could not load shader pack texture {} ({})",
                        declaration.name(), path, error);
                return new LoadedTexture(blackView, sampler, null);
            }
        }

        private static GpuFormat decodedTextureFormat(RenderTargetConfig.PackTexture declaration,
                                                      PackTextureLoader.DecodedTexture decoded) {
            String format = declaration.format() == null ? "" : declaration.format().toUpperCase(Locale.ROOT);
            return switch (format) {
                case "R8", "R8_UNORM" -> GpuFormat.R8_UNORM;
                case "RG8", "RG8_UNORM" -> GpuFormat.RG8_UNORM;
                // Keep raw 3D/LUT textures on formats that Vulkan drivers
                // reliably expose as filterable sampled images.
                case "RGB8", "RGB8_UNORM" -> GpuFormat.RGBA8_UNORM;
                case "RGBA8", "RGBA8_UNORM", "SRGB8_ALPHA8" -> GpuFormat.RGBA8_UNORM;
                case "R16F" -> GpuFormat.R16_FLOAT;
                case "RG16F" -> GpuFormat.RG16_FLOAT;
                case "RGB16F" -> GpuFormat.RGBA16_FLOAT;
                case "RGBA16F", "R11F_G11F_B10F", "RGB10_A2", "RGBA16" -> GpuFormat.RGBA16_FLOAT;
                case "R32F" -> GpuFormat.R32_FLOAT;
                case "RG32F" -> GpuFormat.RG32_FLOAT;
                case "RGBA32F" -> GpuFormat.RGBA32_FLOAT;
                default -> decoded.sourceIsByte() ? GpuFormat.RGBA8_UNORM : GpuFormat.RGBA16_FLOAT;
            };
        }

        private static ByteBuffer encodeDecodedTexture(PackTextureLoader.DecodedTexture decoded,
                                                      GpuFormat format) {
            float[] pixels = decoded.peekPixelsRGBA();
            int pixelCount = pixels.length / 4;
            boolean half = switch (format) {
                case R16_FLOAT, RG16_FLOAT, RGB16_FLOAT, RGBA16_FLOAT, RGBA16_UNORM -> true;
                default -> false;
            };
            boolean fullFloat = switch (format) {
                case R32_FLOAT, RG32_FLOAT, RGB32_FLOAT, RGBA32_FLOAT -> true;
                default -> false;
            };
            boolean byteFormat = !half && !fullFloat;
            int channels = switch (format) {
                case R8_UNORM, R8_SNORM, R8_UINT, R8_SINT, R16_FLOAT, R16_UNORM,
                        R16_SNORM, R16_UINT, R16_SINT, R32_FLOAT, R32_UINT, R32_SINT -> 1;
                case RG8_UNORM, RG8_SNORM, RG8_UINT, RG8_SINT, RG16_FLOAT, RG16_UNORM,
                        RG16_SNORM, RG16_UINT, RG16_SINT, RG32_FLOAT, RG32_UINT, RG32_SINT -> 2;
                case RGB8_UNORM, RGB8_SNORM, RGB8_UINT, RGB8_SINT, RGB16_FLOAT, RGB16_UNORM,
                        RGB16_SNORM, RGB16_UINT, RGB16_SINT, RGB32_FLOAT, RGB32_UINT, RGB32_SINT -> 3;
                default -> 4;
            };
            int bytesPerComponent = byteFormat ? 1 : (fullFloat ? 4 : 2);
            int bytesPerPixel = channels * bytesPerComponent;
            ByteBuffer out = MemoryUtil.memAlloc(pixelCount * bytesPerPixel)
                    .order(ByteOrder.nativeOrder());
            for (int i = 0; i < pixelCount; i++) {
                int base = i * 4;
                for (int c = 0; c < channels; c++) {
                    float value = pixels[base + Math.min(c, 3)];
                    if (byteFormat) {
                        out.put((byte) Math.max(0, Math.min(255, Math.round(value * 255f))));
                    } else if (fullFloat) {
                        out.putFloat(value);
                    } else {
                        putHalfFloat(out, value);
                    }
                }
            }
            out.flip();
            return out;
        }

        private static void putHalfFloat(ByteBuffer out, float value) {
            int bits = Float.floatToRawIntBits(value);
            int sign = (bits >>> 16) & 0x8000;
            int exponent = ((bits >>> 23) & 0xff) - 127 + 15;
            int mantissa = bits & 0x7fffff;
            int half;
            if (exponent <= 0) {
                if (exponent < -10) {
                    half = sign;
                } else {
                    mantissa |= 0x800000;
                    int shift = 14 - exponent;
                    half = sign | ((mantissa + (1 << (shift - 1))) >>> shift);
                }
            } else if (exponent >= 31) {
                half = sign | 0x7c00 | (mantissa == 0 ? 0 : 1);
            } else {
                int rounded = mantissa + 0x1000;
                if ((rounded & 0x800000) != 0) {
                    rounded = 0;
                    exponent++;
                    if (exponent >= 31) {
                        half = sign | 0x7c00;
                        out.putShort((short) half);
                        return;
                    }
                }
                half = sign | (exponent << 10) | (rounded >>> 13);
            }
            out.putShort((short) half);
        }

        LoadedTexture uploadDecodedImage8(GpuDevice device, CommandEncoder encoder,
                                          RenderTargetConfig.PackTexture declaration,
                                          PackTextureLoader.DecodedImage8 image,
                                          FilterMode filter, boolean clamp) {
            GpuSampler sampler = clamp
                    ? RenderSystem.getSamplerCache().getClampToEdge(filter, false)
                    : RenderSystem.getSamplerCache().getRepeat(filter, false);
            GpuTexture texture = device.createTexture("Crythst texture " + declaration.name(),
                    GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_COPY_DST,
                    GpuFormat.RGBA8_UNORM, image.width(), image.height(), 1, 1);
            ByteBuffer data = MemoryUtil.memAlloc(image.pixelsRGBA8().length);
            try {
                data.put(image.pixelsRGBA8()).flip();
                encoder.writeToTexture(texture, data, 0, 0, 0, 0,
                        image.width(), image.height());
            } finally {
                MemoryUtil.memFree(data);
            }
            GpuTextureView view = device.createTextureView(texture);
            return new LoadedTexture(view, sampler, texture);
        }

        LoadedTexture uploadDecodedTexture(GpuDevice device, CommandEncoder encoder,
                                           RenderTargetConfig.PackTexture declaration,
                                           PackTextureLoader.DecodedTexture decoded,
                                           FilterMode filter, boolean clamp) {
            GpuFormat format = decodedTextureFormat(declaration, decoded);
            ByteBuffer data = encodeDecodedTexture(decoded, format);
            GpuSampler sampler = clamp
                    ? RenderSystem.getSamplerCache().getClampToEdge(filter, false)
                    : RenderSystem.getSamplerCache().getRepeat(filter, false);
            boolean is3D = decoded.depth() > 1 || declaration.is3D();
            try {
                if (is3D) {
                    VulkanDevice vkDevice = VulkanCompute.unwrapDevice(device);
                    VulkanTexture3D texture = new VulkanTexture3D(vkDevice,
                            "Crythst 3D texture " + declaration.name(), format,
                            decoded.width(), decoded.height(), Math.max(1, decoded.depth()));
                    texture.upload(data, decoded.width(), decoded.height(), Math.max(1, decoded.depth()));
                    GpuTextureView view = device.createTextureView(texture);
                    return new LoadedTexture(view, sampler, texture);
                }
                GpuTexture texture = device.createTexture("Crythst texture " + declaration.name(),
                        GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_COPY_DST,
                        format, decoded.width(), decoded.height(), 1, 1);
                encoder.writeToTexture(texture, data, 0, 0, 0, 0,
                        decoded.width(), decoded.height());
                GpuTextureView view = device.createTextureView(texture);
                return new LoadedTexture(view, sampler, texture);
            } finally {
                MemoryUtil.memFree(data);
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
            for (StageRuntime stage : setupStages) {
                stage.close();
            }
            for (StageRuntime stage : prepareStages) {
                stage.close();
            }
            setupStages.clear();
            prepareStages.clear();
            if (vulkanCompute != null) {
                vulkanCompute.close();
                vulkanCompute = null;
            }
            for (GpuBuffer buffer : computeStorageBuffers.values()) {
                if (buffer != null) {
                    buffer.close();
                }
            }
            computeStorageBuffers.clear();
            if (computeDummyStorageView != null) {
                computeDummyStorageView.close();
                computeDummyStorageView = null;
            }
            if (computeDummyStorageTexture != null) {
                computeDummyStorageTexture.close();
                computeDummyStorageTexture = null;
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
            for (CustomImageSlot custom : customImagesByName.values()) {
                custom.target.close();
            }
            customImagesByName.clear();
            customImagesBySampler.clear();
            for (TargetSlot slot : gauxTargets.values()) {
                slot.close();
            }
            gauxTargets.clear();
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
        final CompiledStage vertexStage;
        final StageMetadata vertexMetadata;
        final List<StageMetadata> renderMetadata;
        final List<String> samplerNames;
        final Map<String, StageMetadata.SamplerInfo> samplerInfoByName = new LinkedHashMap<>();
        Set<Integer> stageFlipped = Set.of();
        final GeometryData.VertexLayout fullscreenVertexLayout;
        final List<CompiledRenderPipeline.CreateInfo.AttribBinding> fullscreenVertexBindings;
        final Map<String, CompiledRenderPipeline> pipelines = new LinkedHashMap<>();
        boolean failed;
        GpuBuffer packedBuffer;
        GpuBuffer fullscreenVertexBuffer;
        final Map<String, GpuBuffer> blockBuffers = new LinkedHashMap<>();

        StageRuntime(CompiledProgram program, CompiledStage stage) {
            this(program, stage, null);
        }

        StageRuntime(CompiledProgram program, CompiledStage stage, CompiledStage vertexStage) {
            this.program = program;
            this.stage = stage;
            this.metadata = stage.metadata();
            this.vertexStage = vertexStage;
            this.vertexMetadata = vertexStage == null ? null : vertexStage.metadata();
            List<StageMetadata> metas = new ArrayList<>();
            if (this.vertexMetadata != null) {
                metas.add(this.vertexMetadata);
            }
            metas.add(this.metadata);
            this.renderMetadata = List.copyOf(metas);
            LinkedHashSet<String> names = new LinkedHashSet<>();
            for (StageMetadata meta : this.renderMetadata) {
                for (StageMetadata.SamplerInfo info : meta.samplers()) {
                    names.add(info.name());
                    samplerInfoByName.putIfAbsent(info.name(), info);
                }
            }
            this.samplerNames = List.copyOf(names);
            GeometryData.VertexLayout layout = null;
            List<CompiledRenderPipeline.CreateInfo.AttribBinding> bindings = List.of();
            if (this.vertexMetadata != null) {
                layout = GeometryData.VertexLayout.build(List.of(this.vertexMetadata));
                bindings = layout.bindingsFor(this.vertexMetadata);
                if (bindings.isEmpty()) {
                    layout = null;
                    bindings = List.of();
                }
            }
            this.fullscreenVertexLayout = layout;
            this.fullscreenVertexBindings = bindings;
        }

        boolean isCompute() {
            return stage.stage() == ProgramStage.COMPUTE || metadata.isCompute();
        }

        int stageSortOrder() {
            return isCompute() ? 0 : 1;
        }

        Set<Integer> computeSampledTargets() {
            Set<Integer> result = new LinkedHashSet<>();
            for (StageMetadata.ComputeResource resource : metadata.computeResources()) {
                if ("COMBINED_SAMPLER".equals(resource.kind())) {
                    int target = ActivePack.colortexIndex(resource.name());
                    if (target >= 0 && target <= 15) {
                        result.add(target);
                    }
                }
            }
            return result;
        }

        Set<Integer> computeStorageTargets() {
            Set<Integer> result = new LinkedHashSet<>();
            for (StageMetadata.ComputeResource resource : metadata.computeResources()) {
                if ("STORAGE_IMAGE".equals(resource.kind())) {
                    int target = ActivePack.colortexIndex(resource.name());
                    if (target >= 0 && target <= 15) {
                        result.add(target);
                    }
                }
            }
            return result;
        }

        List<VulkanCompute.ResourceSpec> computeResourceSpecs() {
            List<VulkanCompute.ResourceSpec> result = new ArrayList<>();
            Set<Integer> bindings = new LinkedHashSet<>();
            for (StageMetadata.ComputeResource resource : metadata.computeResources()) {
                result.add(new VulkanCompute.ResourceSpec(resource.name(), resource.kind(),
                        resource.binding(), resource.glslType()));
                bindings.add(resource.binding());
            }
            if (metadata.hasPackedUniformBlock() && metadata.uniformBlockSize() > 0
                    && !bindings.contains(metadata.uniformBlockBinding())) {
                result.add(new VulkanCompute.ResourceSpec(
                        metadata.uniformBlockName() == null ? "CrythstUniforms" : metadata.uniformBlockName(),
                        "UNIFORM_BUFFER", metadata.uniformBlockBinding(), "uniform"));
            }
            return result;
        }

        List<Integer> logicalTargets() {
            if (isCompute()) {
                return new ArrayList<>(computeStorageTargets());
            }
            if (!metadata.outputTargets().isEmpty()) {
                return metadata.outputTargets();
            }
            return List.of(0);
        }

        boolean isDiscardOnly() {
            String ir = stage.irText();
            if (ir == null || ir.isBlank()) {
                return metadata.samplers().isEmpty()
                        && metadata.blocks().isEmpty()
                        && !metadata.hasPackedUniformBlock()
                        && metadata.outputTargets().equals(List.of(0));
            }
            int main = ir.indexOf("function void main() {");
            if (main < 0) {
                return false;
            }
            int end = ir.lastIndexOf('}');
            if (end <= main) {
                return false;
            }
            String body = ir.substring(main + "function void main() {".length(), end).trim();
            String stripped = body.replace("discard;", "")
                    .replace("{", "").replace("}", "").replace(";", "").trim();
            return stripped.isEmpty() && body.contains("discard");
        }

        Set<Integer> requiredColorTargets() {
            if (isCompute()) {
                return computeSampledTargets();
            }
            Set<Integer> required = new LinkedHashSet<>();
            for (String name : samplerNames) {
                int target = ActivePack.colortexIndex(name);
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
            Map<String, Integer> unifiedBindings = unifiedFullscreenBindings(renderMetadata);
            byte[] remappedSpirv = GeometryRenderer.remapDescriptorBindings(stage.spirv(), unifiedBindings);
            byte[] remappedVertex = vertexStage == null ? null
                    : GeometryRenderer.remapDescriptorBindings(vertexStage.spirv(), unifiedBindings);
            CompiledRenderPipeline compiled = createPipeline(device,
                    program.name() + "_" + k, remappedVertex, remappedSpirv, metadata, vertexMetadata,
                    fullscreenVertexLayout, fullscreenVertexBindings, formats, unifiedBindings);
            if (compiled == null) {
                failed = true;
                CrythstShader.LOGGER.warn("Could not compile Vulkan pipeline for shader program {}",
                        program.name());
                return null;
            }
            pipelines.put(k, compiled);
            return compiled;
        }

        int maxPackedUniformSize() {
            int size = 0;
            for (StageMetadata meta : renderMetadata) {
                if (meta.hasPackedUniformBlock()) {
                    size = Math.max(size, meta.uniformBlockSize());
                }
            }
            return size;
        }

        String packedUniformBlockName() {
            for (StageMetadata meta : renderMetadata) {
                if (meta.hasPackedUniformBlock() && meta.uniformBlockName() != null
                        && !meta.uniformBlockName().isBlank()) {
                    return meta.uniformBlockName();
                }
            }
            return null;
        }

        void ensureBuffers(GpuDevice device) {
            int packedSize = maxPackedUniformSize();
            if (packedSize > 0 && packedBuffer == null) {
                packedBuffer = device.createBuffer(() -> "Crythst Shader " + program.name() + " uniforms",
                        GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST,
                        Math.max(16, packedSize));
            }
            for (StageMetadata meta : renderMetadata) {
                for (StageMetadata.BlockInfo block : meta.blocks()) {
                    if (!blockBuffers.containsKey(block.name())) {
                        blockBuffers.put(block.name(), device.createBuffer(
                                () -> "Crythst Shader " + program.name() + " " + block.name(),
                                GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST,
                                Math.max(16, block.size())));
                    }
                }
            }
            if (fullscreenVertexLayout != null && fullscreenVertexBuffer == null) {
                int stride = fullscreenVertexLayout.stride;
                ByteBuffer data = ByteBuffer.allocateDirect(3 * stride)
                        .order(ByteOrder.nativeOrder());
                GeometryData.SourceVertex vertex = new GeometryData.SourceVertex();
                float[][] positions = new float[][]{{0f, 0f}, {2f, 0f}, {0f, 2f}};
                for (int i = 0; i < 3; i++) {
                    vertex.x = positions[i][0];
                    vertex.y = positions[i][1];
                    vertex.z = 0f;
                    vertex.u = positions[i][0];
                    vertex.v0 = positions[i][1];
                    vertex.r = 1f; vertex.g = 1f; vertex.b = 1f; vertex.a = 1f;
                    vertex.nx = 0f; vertex.ny = 0f; vertex.nz = 1f;
                    fullscreenVertexLayout.writeVertex(data, i * stride, vertex);
                }
                data.position(0);
                data.limit(3 * stride);
                fullscreenVertexBuffer = device.createBuffer(
                        () -> "Crythst Shader " + program.name() + " fullscreen vertices",
                        GpuBuffer.USAGE_VERTEX, data);
            }
        }

        void uploadUniforms(CommandEncoder encoder, FrameUniforms uniforms) {
            int packedSize = maxPackedUniformSize();
            if (packedBuffer != null && packedSize > 0) {
                ByteBuffer data = ByteBuffer.allocateDirect(Math.max(16, packedSize))
                        .order(ByteOrder.nativeOrder());
                for (StageMetadata meta : renderMetadata) {
                    if (!meta.hasPackedUniformBlock() || meta.uniformBlockSize() <= 0) {
                        continue;
                    }
                    for (Map.Entry<String, Integer> entry : meta.uniformOffsets().entrySet()) {
                        String name = entry.getKey();
                        int offset = entry.getValue();
                        String type = meta.uniformTypes().get(name);
                        writeUniformValue(data, offset, type, name, uniforms);
                    }
                }
                data.position(0).limit(Math.max(16, packedSize));
                encoder.writeToBuffer(packedBuffer.slice(0, data.limit()), data);
            }
            for (StageMetadata meta : renderMetadata) {
                for (StageMetadata.BlockInfo block : meta.blocks()) {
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
        }

        void bindPackedUniform(RenderPass pass) {
            String blockName = packedUniformBlockName();
            int packedSize = maxPackedUniformSize();
            if (packedBuffer != null && blockName != null && packedSize > 0) {
                pass.setUniform(blockName, packedBuffer.slice(0, Math.max(16, packedSize)));
            }
        }

        void bindExplicitBlocks(RenderPass pass) {
            for (StageMetadata meta : renderMetadata) {
                for (StageMetadata.BlockInfo block : meta.blocks()) {
                    GpuBuffer buffer = blockBuffers.get(block.name());
                    if (buffer != null) {
                        pass.setUniform(block.name(), buffer.slice(0, Math.max(16, block.size())));
                    }
                }
            }
        }

        void bindFullscreenVertex(RenderPass pass) {
            if (fullscreenVertexBuffer != null) {
                pass.setVertexBuffer(0, fullscreenVertexBuffer.slice());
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
            if (fullscreenVertexBuffer != null) {
                fullscreenVertexBuffer.close();
                fullscreenVertexBuffer = null;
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
        final Matrix4f projectionVulkan;
        final Matrix4f projectionVulkanInverse;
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
        final float shadowAngle;
        final Vector3f sunDirWorld;
        final Vector3f moonDirWorld;
        final Vector3f activeLightWorld;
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
        final int biomeCategory;
        final int biomePrecipitation;
        final int atlasWidth;
        final int atlasHeight;
        final float fov;
        Map<String, Value> customUniformValues = Map.of();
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
            this.projectionVulkan = base.projectionVulkan;
            this.projectionVulkanInverse = base.projectionVulkanInverse;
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
            this.shadowAngle = base.shadowAngle;
            this.sunDirWorld = base.sunDirWorld;
            this.moonDirWorld = base.moonDirWorld;
            this.activeLightWorld = base.activeLightWorld;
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
            this.biomeCategory = base.biomeCategory;
            this.biomePrecipitation = base.biomePrecipitation;
            this.atlasWidth = base.atlasWidth;
            this.atlasHeight = base.atlasHeight;
            this.fov = base.fov;
            this.customUniformValues = base.customUniformValues;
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
            long overworldClock = 0L;
            long defaultClock = 0L;
            if (level != null) {
                try {
                    overworldClock = level.getOverworldClockTime();
                    defaultClock = level.getDefaultClockTime();
                } catch (Throwable ignored) {
                }
            }
            // Iris uses the dimension clock (getDefaultClockTime) directly; its
            // zero value is a valid time of day (world tick 0), not "missing".
            long clockTicks = defaultClock;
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
            float aspect = width / (float) Math.max(1, height);
            float nearPlane = 0.05f;
            float farPlane = crs != null && crs.depthFar > 0 ? crs.depthFar : 256.0f;
            float fovDeg = 70.0f;
            if (minecraft.options != null) {
                try {
                    fovDeg = minecraft.options.fov().get();
                } catch (Throwable ignored) {
                }
            }
            if (!(fovDeg >= 15.0f && fovDeg <= 160.0f)) {
                fovDeg = 70.0f;
            }
            float fovY = (float) Math.toRadians(fovDeg);
            this.fov = fovDeg;
            this.near = nearPlane;
            this.far = farPlane;
            // Shader pack stages expect Iris/OpenGL conventions: GL projection
            // math with NDC z in [-1, 1] combined with depth texture values in
            // [0, 1] where near = 0 and far = 1.
            Matrix4f proj = new Matrix4f().perspective(fovY, aspect, nearPlane, farPlane);
            // Geometry vertex stages render directly through Vulkan pipelines and
            // therefore need clip-space z in [0, 1] (forward Z, near = 0).
            Matrix4f projVulkan = new Matrix4f().setPerspective(fovY, aspect, nearPlane, farPlane, true);
            this.modelView = mv;
            this.projection = proj;
            this.projectionVulkan = projVulkan;
            this.modelViewInverse = new Matrix4f(mv).invert();
            this.projectionInverse = new Matrix4f(proj).invert();
            this.projectionVulkanInverse = new Matrix4f(projVulkan).invert();
            this.modelViewProjection = new Matrix4f(proj).mul(mv);
            this.previousModelView = new Matrix4f(runtime.lastModelView);
            this.previousModelViewInverse = new Matrix4f(runtime.lastModelView).invert();
            this.previousProjection = new Matrix4f(runtime.lastProjection);
            this.previousProjectionInverse = new Matrix4f(runtime.lastProjection).invert();

            Camera camera = minecraft.gameRenderer == null ? null : minecraft.gameRenderer.mainCamera();
            double cx = 0, cy = 0, cz = 0;
            // Prefer the render-state camera position: it is produced in the same
            // frame as the view rotation matrix we use for gbufferModelView, so the
            // two stay consistent (mixing the live Camera object with the render
            // state's rotation makes the world jitter between ticks).
            if (crs != null && crs.pos != null) {
                cx = crs.pos.x;
                cy = crs.pos.y;
                cz = crs.pos.z;
            } else if (camera != null && camera.position() != null) {
                cx = camera.position().x;
                cy = camera.position().y;
                cz = camera.position().z;
            }
            this.camX = (float) cx;
            this.camY = (float) cy;
            this.camZ = (float) cz;
            this.prevCamX = (float) runtime.lastCameraPos[0];
            this.prevCamY = (float) runtime.lastCameraPos[1];
            this.prevCamZ = (float) runtime.lastCameraPos[2];

            long dayTicks = Math.floorMod(clockTicks, 24000L);
            float sunAttrDeg = 0.0f;
            float moonAttrDeg = 0.0f;
            int attrMoonPhase = -1;
            try {
                Camera mainCamera = minecraft.gameRenderer == null ? null
                        : minecraft.gameRenderer.mainCamera();
                if (mainCamera != null) {
                    var probe = mainCamera.attributeProbe();
                    Float sunValue = probe.getValue(net.minecraft.world.attribute.EnvironmentAttributes.SUN_ANGLE, partialTick);
                    Float moonValue = probe.getValue(net.minecraft.world.attribute.EnvironmentAttributes.MOON_ANGLE, partialTick);
                    if (sunValue != null) sunAttrDeg = sunValue;
                    if (moonValue != null) moonAttrDeg = moonValue;
                    var phase = probe.getValue(net.minecraft.world.attribute.EnvironmentAttributes.MOON_PHASE, partialTick);
                    if (phase != null) attrMoonPhase = phase.index();
                }
            } catch (Throwable ignored) {
                if (lrs != null && lrs.skyRenderState != null) {
                    sunAttrDeg = (float) Math.toDegrees(lrs.skyRenderState.sunAngle);
                    moonAttrDeg = (float) Math.toDegrees(lrs.skyRenderState.moonAngle);
                }
            }
            String dbgSunAttr = System.getProperty("crythst.shader.debugSunAttr");
            if (dbgSunAttr != null && !dbgSunAttr.isBlank()) {
                try {
                    float forced = Float.parseFloat(dbgSunAttr.trim());
                    sunAttrDeg = forced;
                    moonAttrDeg = forced + 180.0f;
                } catch (NumberFormatException ignored) {
                }
            }
            float sunClockDeg = wrapDegrees(sunAttrDeg + 90.0f);
            boolean isDay = sunClockDeg < 180.0f;
            float shadowClockDeg = wrapDegrees((isDay ? sunAttrDeg : moonAttrDeg) + 90.0f);
            this.sunAngle = sunClockDeg / 360.0f;
            this.shadowAngle = shadowClockDeg / 360.0f;
            float sunPathRotation = -35.0f; // matches Revelation's config.glsl
            this.sunDirWorld = celestialDirection(sunAttrDeg, sunPathRotation);
            this.moonDirWorld = celestialDirection(moonAttrDeg, sunPathRotation);
            this.activeLightWorld = new Vector3f(isDay ? this.sunDirWorld : this.moonDirWorld);
            if (runtime.frameCounter <= 1) {
                CrythstShader.LOGGER.info(
                        "Crythst time diagnostics: gameTime={} defaultClock={} overworldClock={} sunAttrDeg={} moonAttrDeg={} sunAngle={} shadowAngle={} isDay={} sunDir={} activeLight={} dayTicks={} projDiag={},{},{},{},{},{}",
                        gameTime, defaultClock, overworldClock, sunAttrDeg, moonAttrDeg,
                        this.sunAngle, this.shadowAngle, isDay, this.sunDirWorld,
                        this.activeLightWorld, dayTicks,
                        this.projection.m00(), this.projection.m11(), this.projection.m22(),
                        this.projection.m23(), this.projection.m32(), this.projection.m33());
            }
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
            this.dayTime = (float) dayTicks;
            this.worldDay = (float) (clockTicks / 24000L);
            this.moonPhase = attrMoonPhase >= 0 ? attrMoonPhase / 8.0f
                    : (lrs == null || lrs.skyRenderState == null
                    || lrs.skyRenderState.moonPhase == null ? 0.0f
                    : lrs.skyRenderState.moonPhase.ordinal() / 8.0f);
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

            int biomeCategory = 5; // plains
            int biomePrecipitation = 0;
            try {
                if (level != null && minecraft.player != null) {
                    var biomeHolder = level.getBiome(minecraft.player.blockPosition());
                    String path = biomeHolder.unwrapKey()
                            .map(key -> key.identifier().getPath())
                            .orElse("plains");
                    biomeCategory = CustomUniformProgram.biomeCategoryId(path);
                    biomePrecipitation = switch (biomeCategory) {
                        case 1, 7 -> 2; // taiga/icy -> snow
                        case 4, 6, 8, 12, 16, 18 -> 0; // dry categories
                        default -> 1;
                    };
                }
            } catch (Throwable ignored) {
            }
            this.biomeCategory = biomeCategory;
            this.biomePrecipitation = biomePrecipitation;
            int atlasW = 1024;
            int atlasH = 1024;
            try {
                var atlasTexture = minecraft.getTextureManager()
                        .getTexture(net.minecraft.client.renderer.texture.TextureAtlas.LOCATION_BLOCKS);
                if (atlasTexture != null && atlasTexture.textureView() != null
                        && atlasTexture.textureView().texture() != null) {
                    atlasW = atlasTexture.textureView().texture().getWidth(0);
                    atlasH = atlasTexture.textureView().texture().getHeight(0);
                }
            } catch (Throwable ignored) {
            }
            this.atlasWidth = atlasW;
            this.atlasHeight = atlasH;

            // Approximate sun/moon-driven shadow matrices (real shadow geometry
            // is a later geometry-pass milestone; matrices keep shaders well-defined).
            Vector3f lightDir = new Vector3f(this.activeLightWorld);
            if (Math.abs(lightDir.x) < 1e-4f && Math.abs(lightDir.z) < 1e-4f) {
                lightDir.z = 0.01f;
                lightDir.normalize();
            }
            float radius = runtime.shadowDistance();
            Vector3f shadowUp = Math.abs(lightDir.y) > 0.98f
                    ? new Vector3f(0, 0, 1) : new Vector3f(0, 1, 0);
            Matrix4f shadowView = new Matrix4f().lookAt(
                    new Vector3f(lightDir).mul(radius * 2.0f), new Vector3f(0, 0, 0),
                    shadowUp);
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

        static float wrapDegrees(float degrees) {
            float wrapped = degrees % 360.0f;
            if (wrapped < 0.0f) {
                wrapped += 360.0f;
            }
            return wrapped;
        }

        static Vector3f celestialDirection(float attributeDegrees, float sunPathRotationDegrees) {
            Vector4f v = new Vector4f(0.0f, 100.0f, 0.0f, 1.0f);
            Matrix4f m = new Matrix4f();
            m.rotate(new org.joml.Quaternionf().rotationY((float) Math.toRadians(-90.0)));
            m.rotate(new org.joml.Quaternionf().rotationZ((float) Math.toRadians(sunPathRotationDegrees)));
            m.rotate(new org.joml.Quaternionf().rotationX((float) Math.toRadians(attributeDegrees)));
            m.transform(v);
            Vector3f dir = new Vector3f(v.x, v.y, v.z);
            if (dir.lengthSquared() < 1e-12f) {
                return new Vector3f(0.0f, 1.0f, 0.0f);
            }
            return dir.normalize();
        }

        Vector3f worldToViewDirection(Vector3f worldDirection) {
            Vector3f result = new Vector3f(worldDirection);
            this.modelView.transformPosition(result);
            return result;
        }

        Vector3f sunDirView() {
            return worldToViewDirection(this.sunDirWorld);
        }

        Vector3f moonDirView() {
            return worldToViewDirection(this.moonDirWorld);
        }

        Vector3f activeLightView() {
            return worldToViewDirection(this.activeLightWorld);
        }

        Map<String, Object> customUniformContext() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("viewWidth", (float) width);
            map.put("viewHeight", (float) height);
            map.put("aspectRatio", width / (float) Math.max(1, height));
            map.put("near", near);
            map.put("far", far);
            map.put("fov", fov);
            map.put("frameCounter", frameCounter);
            map.put("frameTime", frameTime);
            map.put("frameTimeCounter", frameTime);
            map.put("worldTime", (int) dayTime);
            map.put("worldDay", (int) worldDay);
            map.put("moonPhase", (int) (moonPhase * 8.0f));
            map.put("sunAngle", sunAngle);
            map.put("shadowAngle", shadowAngle);
            map.put("rainStrength", rain);
            map.put("thunderStrength", thunder);
            map.put("wetness", wetness);
            map.put("eyeAltitude", camY);
            map.put("isEyeInWater", eyeInWater);
            map.put("nightVision", nightVision);
            map.put("blindness", blindness);
            map.put("screenBrightness", 1.0f);
            map.put("centerDepthSmooth", centerDepth);
            map.put("biome_category", biomeCategory);
            map.put("biome_precipitation", biomePrecipitation);
            map.put("eyeBrightness", new int[]{240, 240});
            map.put("eyeBrightnessSmooth", new int[]{240, 240});
            map.put("cameraPosition", new Vector3f(camX, camY, camZ));
            map.put("previousCameraPosition", new Vector3f(prevCamX, prevCamY, prevCamZ));
            Vector3f activeLight = activeLightView();
            Vector3f sunPos = sunDirView();
            map.put("shadowLightPosition", activeLight);
            map.put("sunPosition", sunPos);
            map.put("moonPosition", moonDirView());
            map.put("upPosition", new Vector3f(0f, 1f, 0f));
            map.put("gbufferModelView", modelView);
            map.put("modelViewMatrix", modelView);
            map.put("gbufferModelViewInverse", modelViewInverse);
            map.put("modelViewMatrixInverse", modelViewInverse);
            map.put("gbufferProjection", projection);
            map.put("projectionMatrix", projection);
            map.put("gbufferProjectionInverse", projectionInverse);
            map.put("projectionMatrixInverse", projectionInverse);
            map.put("gbufferPreviousModelView", previousModelView);
            map.put("gbufferPreviousModelViewInverse", previousModelViewInverse);
            map.put("gbufferPreviousProjection", previousProjection);
            map.put("gbufferPreviousProjectionInverse", previousProjectionInverse);
            map.put("shadowModelView", shadowModelView);
            map.put("shadowModelViewInverse", shadowModelViewInverse);
            map.put("shadowProjection", shadowProjection);
            map.put("shadowProjectionInverse", shadowProjectionInverse);
            map.put("fogStart", fogStart);
            map.put("fogEnd", fogEnd);
            map.put("fogColor", new Vector3f(fogR, fogG, fogB));
            map.put("skyColor", new Vector3f(skyR, skyG, skyB));
            return map;
        }

        Matrix4f matrix(String name) {
            return matrix(name, false);
        }

        Matrix4f matrix(String name, boolean geometryStage) {
            String lower = name.toLowerCase(Locale.ROOT);
            Matrix4f projectionForStage = geometryStage
                    ? (shadowContext ? shadowProjection : projectionVulkan)
                    : projection;
            Matrix4f projectionInverseForStage = geometryStage
                    ? (shadowContext ? shadowProjectionInverse : projectionVulkanInverse)
                    : projectionInverse;
            return switch (lower) {
                case "gl_modelviewmatrix" -> legacyModelView;
                case "gl_projectionmatrix", "gl_projectionmatrixinverse" ->
                        lower.endsWith("inverse") ? projectionInverseForStage : projectionForStage;
                case "gl_modelviewprojectionmatrix" -> new Matrix4f(projectionForStage).mul(legacyModelView);
                case "gl_normalmatrix" -> contextModelView;
                case "gbuffermodelview" -> modelView;
                case "modelviewmatrix" -> contextModelView;
                case "gbuffermodelviewinverse" -> modelViewInverse;
                case "modelviewmatrixinverse" -> new Matrix4f(contextModelView).invert();
                case "gbufferprojection" -> projectionForStage;
                case "projectionmatrix" -> projectionForStage;
                case "gbufferprojectioninverse" -> projectionInverseForStage;
                case "projectionmatrixinverse" -> projectionInverseForStage;
                case "modelviewprojectionmatrix", "gbuffermodelviewprojection" ->
                        new Matrix4f(projectionForStage).mul(contextModelView);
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
                // JOML Matrix4f.get(column, row); std140/GLSL matrices are
                // column-major, so write column c, row r at c*16 + r*4.
                float value = r < rows ? matrix.get(c, r) : 0.0f;
                putFloat(data, offset + c * 16 + r * 4, value);
            }
        }
    }

    private static String normalizeGlslType(String typeName) {
        if (typeName == null) {
            return "float";
        }
        return switch (typeName) {
            case "int2" -> "ivec2";
            case "int3" -> "ivec3";
            case "int4" -> "ivec4";
            case "uint2" -> "uvec2";
            case "uint3" -> "uvec3";
            case "uint4" -> "uvec4";
            case "bool2" -> "bvec2";
            case "bool3" -> "bvec3";
            case "bool4" -> "bvec4";
            default -> typeName;
        };
    }

    private static void writeUniformValue(ByteBuffer data, int offset, String typeName, String name,
                                          FrameUniforms u) {
        writeUniformValue(data, offset, typeName, name, u, false);
    }

    private static void writeUniformValue(ByteBuffer data, int offset, String typeName, String name,
                                          FrameUniforms u, boolean geometryStage) {
        if (offset < 0 || offset >= data.capacity()) {
            return;
        }
        String type = normalizeGlslType(typeName);
        String lower = name.toLowerCase(Locale.ROOT);
        if (u.customUniformValues != null && !u.customUniformValues.isEmpty()) {
            Value custom = u.customUniformValues.get(name);
            if (custom != null) {
                writeCustomUniformValue(data, offset, type, custom);
                return;
            }
        }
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
            Matrix4f matrix = u.matrix(name, geometryStage);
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
            Matrix4f matrix = u.matrix(name, geometryStage);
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
                a = u.atlasWidth;
                b = u.atlasHeight;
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
            } else if (lower.equals("atlassize")) {
                a = u.atlasWidth;
                b = u.atlasHeight;
            } else if (lower.equals("screensize")) {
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
                case "sunposition" -> {
                    Vector3f d = u.sunDirView();
                    a = d.x; b = d.y; c = d.z;
                }
                case "shadowlightposition" -> {
                    Vector3f d = u.activeLightView();
                    a = d.x; b = d.y; c = d.z;
                }
                case "sundirection" -> {
                    Vector3f d = u.sunDirWorld;
                    a = d.x; b = d.y; c = d.z;
                }
                case "moonposition" -> {
                    Vector3f d = u.moonDirView();
                    a = d.x; b = d.y; c = d.z;
                }
                case "shadowsdirection" -> {
                    Vector3f d = u.activeLightView();
                    a = d.x; b = d.y; c = d.z;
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

    private static void writeCustomUniformValue(ByteBuffer data, int offset, String typeName,
                                                Value value) {
        if (value == null) {
            return;
        }
        String type = normalizeGlslType(typeName == null ? null : typeName.trim().toLowerCase(Locale.ROOT));
        if (type.equals("mat2") || type.equals("mat3") || type.equals("mat4")) {
            int n = type.equals("mat2") ? 2 : (type.equals("mat3") ? 3 : 4);
            float[] components = value.floatArray();
            for (int c = 0; c < n; c++) {
                for (int r = 0; r < n; r++) {
                    int index = c * n + r;
                    float component = index < components.length ? components[index] : 0f;
                    putFloat(data, offset + c * 16 + r * 4, component);
                }
            }
            return;
        }
        if (type.equals("bool")) {
            putInt(data, offset, value.booleanValue() ? 1 : 0);
            return;
        }
        if (type.equals("int") || type.equals("uint")) {
            putInt(data, offset, value.intValue());
            return;
        }
        if (type.equals("float")) {
            putFloat(data, offset, value.floatValue());
            return;
        }
        if (type.startsWith("vec") || type.startsWith("ivec") || type.startsWith("uvec")
                || type.startsWith("bvec")) {
            int count = 4;
            if (type.endsWith("2")) {
                count = 2;
            } else if (type.endsWith("3")) {
                count = 3;
            }
            boolean integer = type.startsWith("ivec") || type.startsWith("uvec");
            boolean bool = type.startsWith("bvec");
            for (int i = 0; i < count; i++) {
                if (bool) {
                    putInt(data, offset + i * 4, value.componentInt(i) != 0 ? 1 : 0);
                } else if (integer) {
                    putInt(data, offset + i * 4, value.componentInt(i));
                } else {
                    putFloat(data, offset + i * 4, value.componentFloat(i));
                }
            }
            return;
        }
        putFloat(data, offset, value.floatValue());
    }

    static void writeUniformValueForGeometry(ByteBuffer data, int offset, String typeName,
                                             String name, FrameUniforms u) {
        writeUniformValue(data, offset, typeName, name, u, true);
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
            case "fov" -> u.fov;
            case "timeday", "daytime" -> u.dayTime / 24000.0f;
            case "near" -> u.near;
            case "far", "viewdistance" -> u.far;
            case "frametimecounter", "frametime" -> u.frameTime;
            case "sunangle" -> u.sunAngle;
            case "shadowangle" -> u.shadowAngle;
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
