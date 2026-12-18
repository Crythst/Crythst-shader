package io.mikaple.crythst.shader.render;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.CompareOp;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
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
import io.mikaple.crythst.shader.compile.CompiledProgram;
import io.mikaple.crythst.shader.compile.CompiledShaderPack;
import io.mikaple.crythst.shader.compile.CompiledStage;
import io.mikaple.crythst.shader.compile.StageMetadata;
import io.mikaple.crythst.shader.pack.ProgramKind;
import io.mikaple.crythst.shader.pack.ProgramStage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MappableRingBuffer;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.rendertype.PreparedRenderType;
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
 * Replays captured vanilla world geometry with compiled shaderpack
 * {@code shadow*} and {@code gbuffers_*} vertex+fragment programs into real
 * shadow and G-buffer targets using RenderPearl pipelines.
 */
final class GeometryRenderer {
    private final GeometryData.VertexLayout layout;
    private final List<GeometryProgram> programs = new ArrayList<>();
    private final Map<String, GeometryProgram> byName = new LinkedHashMap<>();
    private final Set<Integer> writtenTargets = new LinkedHashSet<>();
    private final Map<String, RenderPassLayout> layoutCache = new LinkedHashMap<>();
    private final UniformArena arena = new UniformArena();
    private boolean closed;
    private boolean loggedFailure;

    GeometryRenderer(CompiledShaderPack result, ShaderRenderRuntime.ActivePack pack) {
        List<GeometryProgram> collected = new ArrayList<>();
        List<StageMetadata> vertexMetas = new ArrayList<>();
        for (CompiledProgram program : result.programs()) {
            ProgramKind kind = program.kind();
            if (kind != ProgramKind.GBUFFER && kind != ProgramKind.SHADOW
                    && kind != ProgramKind.WORLD) {
                continue;
            }
            CompiledStage vertex = program.stage(ProgramStage.VERTEX);
            CompiledStage fragment = program.stage(ProgramStage.FRAGMENT);
            if (vertex == null || fragment == null || vertex.metadata() == null
                    || fragment.metadata() == null || vertex.spirv() == null
                    || fragment.spirv() == null || vertex.spirv().length < 20
                    || fragment.spirv().length < 20) {
                continue;
            }
            GeometryProgram runtime = new GeometryProgram(program, vertex, fragment, kind == ProgramKind.SHADOW);
            collected.add(runtime);
            vertexMetas.add(vertex.metadata());
        }
        if (collected.isEmpty()) {
            this.layout = null;
            return;
        }
        this.layout = GeometryData.VertexLayout.build(vertexMetas);
        collected.sort(Comparator.comparingInt((GeometryProgram p) -> p.shadow ? 1 : 0)
                .thenComparing(p -> p.program.name(), GeometryRenderer::compareProgramNames));
        for (GeometryProgram program : collected) {
            // Skip programs whose vertex stage uses unsupported inputs.
            if (!program.inputsSupported(this.layout)) {
                continue;
            }
            programs.add(program);
            byName.put(program.program.name().toLowerCase(Locale.ROOT), program);
            if (!program.shadow) {
                for (int target : program.rawOutputTargets()) {
                    if (target >= 0 && target <= 15) {
                        writtenTargets.add(target);
                    }
                }
                for (StageMetadata.SamplerInfo sampler : program.samplerInfos()) {
                    int target = colortexIndex(sampler.name());
                    if (target >= 0) {
                        writtenTargets.add(target);
                    }
                }
            }
        }
        if (!programs.isEmpty()) {
            GeometryCapture.setActiveLayout(this.layout, true);
        } else {
            GeometryCapture.setActiveLayout(null, false);
        }
    }

    boolean hasPrograms() {
        return !programs.isEmpty() && layout != null && !closed;
    }

    Set<Integer> writtenTargets() {
        return writtenTargets;
    }

    void close() {
        closed = true;
        for (GeometryProgram program : programs) {
            program.close();
        }
        programs.clear();
        byName.clear();
        arena.close();
        GeometryCapture.setActiveLayout(null, false);
    }

    private static int compareProgramNames(String a, String b) {
        return a.compareTo(b);
    }

    Set<Integer> render(Minecraft minecraft, GpuDevice device, CommandEncoder encoder,
                        ShaderRenderRuntime.FrameUniforms baseUniforms, RenderTarget main,
                        ShaderRenderRuntime.ActivePack pack) {
        Set<Integer> written = new LinkedHashSet<>();
        if (!hasPrograms()) {
            return written;
        }
        List<GeometryCapture.TerrainDraw> terrain = GeometryCapture.terrainDraws();
        List<GeometryCapture.RenderTypeDraw> renderTypes = GeometryCapture.renderTypeDraws();
        if (terrain.isEmpty() && renderTypes.isEmpty()) {
            return written;
        }
        GpuSampler linear = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
        GpuSampler nearest = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
        TextureLookup lookup = new TextureLookup(minecraft, device, encoder, pack, main, linear, nearest);

        int maxUniform = 16;
        for (GeometryProgram program : programs) {
            maxUniform = Math.max(maxUniform, program.packedSize);
        }
        long required = (long) Math.max(1, (terrain.size() + renderTypes.size()) * 2 + 8) * maxUniform;
        arena.begin(device, Math.min(required, 48L * 1024 * 1024));
        try {
            GeometryProgram shadow = findShadowProgram();
            if (shadow != null) {
                try {
                    renderShadowPass(shadow, terrain, renderTypes, baseUniforms, pack, lookup, encoder);
                } catch (Throwable error) {
                    logOnce("shadow", error);
                }
            }
            // Build gbuffer draw groups by program.
            Map<GeometryProgram, List<DrawCommand>> groups = new LinkedHashMap<>();
            for (GeometryCapture.TerrainDraw draw : terrain) {
                GeometryProgram program = chooseTerrainProgram(draw);
                if (program == null) {
                    continue;
                }
                GeometryData.TerrainGeometry geometry = GeometryData.terrainGeometry(
                        draw.sectionX(), draw.sectionY(), draw.sectionZ(), draw.layer());
                if (geometry == null) {
                    continue;
                }
                GpuBuffer vertexBuffer = geometry.ensureGpu(device, layout);
                if (vertexBuffer == null) {
                    continue;
                }
                float chunkX = draw.sectionX() - baseUniforms.camX;
                float chunkY = draw.sectionY() - baseUniforms.camY;
                float chunkZ = draw.sectionZ() - baseUniforms.camZ;
                groups.computeIfAbsent(program, ignored -> new ArrayList<>()).add(new DrawCommand(
                        program, vertexBuffer, draw.indexBuffer(), draw.indexType(),
                        draw.firstIndex(), draw.indexCount(), draw.baseVertex(), draw.topology(),
                        chunkX, chunkY, chunkZ, null, draw.layer() == ChunkSectionLayer.TRANSLUCENT));
            }
            for (GeometryCapture.RenderTypeDraw draw : renderTypes) {
                if (isSkippedRenderType(draw.name())) {
                    continue;
                }
                GeometryProgram program = chooseRenderTypeProgram(draw.name(), draw.translucent());
                if (program == null) {
                    continue;
                }
                groups.computeIfAbsent(program, ignored -> new ArrayList<>()).add(new DrawCommand(
                        program, draw.vertexBuffer(), draw.indexBuffer(), draw.indexType(),
                        draw.firstIndex(), draw.indexCount(), draw.baseVertex(), draw.topology(),
                        0f, 0f, 0f, draw.textures(), draw.translucent()));
            }
            for (Map.Entry<GeometryProgram, List<DrawCommand>> entry : groups.entrySet()) {
                GeometryProgram program = entry.getKey();
                try {
                    renderGbufferPass(program, entry.getValue(), baseUniforms, pack, lookup, encoder,
                            written);
                } catch (Throwable error) {
                    logOnce("gbuffer " + program.program.name(), error);
                }
            }
        } finally {
            arena.end();
        }
        return written;
    }

    private void logOnce(String what, Throwable error) {
        if (!loggedFailure) {
            loggedFailure = true;
            CrythstShader.LOGGER.error("Crythst Shader geometry pass ({}) failed", what, error);
        }
    }

    private GeometryProgram findShadowProgram() {
        GeometryProgram exact = byName.get("shadow");
        if (exact != null) {
            return exact;
        }
        for (GeometryProgram program : programs) {
            if (program.shadow) {
                return program;
            }
        }
        return null;
    }

    private GeometryProgram chooseTerrainProgram(GeometryCapture.TerrainDraw draw) {
        if (draw.layer() == ChunkSectionLayer.TRANSLUCENT) {
            GeometryProgram water = byName.get("gbuffers_water");
            if (water != null) {
                return water;
            }
        }
        GeometryProgram terrain = byName.get("gbuffers_terrain");
        if (terrain != null) {
            return terrain;
        }
        for (String fallback : new String[]{"gbuffers_textured", "gbuffers_entities", "gbuffers_basic"}) {
            GeometryProgram program = byName.get(fallback);
            if (program != null) {
                return program;
            }
        }
        return firstNonShadow();
    }

    private GeometryProgram firstNonShadow() {
        for (GeometryProgram program : programs) {
            if (!program.shadow) {
                return program;
            }
        }
        return null;
    }

    private static boolean isSkippedRenderType(String name) {
        String lower = name == null ? "" : name.toLowerCase(Locale.ROOT);
        return lower.contains("shadow") || lower.contains("outline") || lower.contains("glint")
                || lower.contains("debug") || lower.contains("crumbling")
                || lower.contains("water_mask") || lower.contains("screen_effect")
                || lower.contains("lines") || lower.equals("leash");
    }

    private GeometryProgram chooseRenderTypeProgram(String name, boolean translucent) {
        String lower = name == null ? "" : name.toLowerCase(Locale.ROOT);
        String[] candidates;
        if (lower.contains("moving_block")) {
            candidates = new String[]{"gbuffers_block", "gbuffers_entities", "gbuffers_terrain"};
        } else if (lower.contains("beacon")) {
            candidates = new String[]{"gbuffers_beaconbeam", "gbuffers_textured", "gbuffers_entities"};
        } else if (lower.contains("end_portal") || lower.contains("end_gateway")
                || lower.contains("end_crystal") || lower.contains("dragon_rays")
                || lower.contains("energy_swirl") || lower.contains("eyes")) {
            candidates = new String[]{"gbuffers_textured", "gbuffers_entities", "gbuffers_basic"};
        } else if (lower.contains("particle")) {
            candidates = new String[]{"gbuffers_textured_lit", "gbuffers_textured", "gbuffers_entities"};
        } else if (lower.contains("text") || lower.contains("name_tag") || lower.contains("sign")) {
            candidates = new String[]{"gbuffers_text", "gbuffers_basic", "gbuffers_textured"};
        } else if (lower.contains("entity") || lower.contains("armor") || lower.contains("item")
                || lower.contains("player") || lower.contains("model")) {
            if (translucent) {
                candidates = new String[]{"gbuffers_entities_translucent", "gbuffers_entities",
                        "gbuffers_textured", "gbuffers_basic"};
            } else {
                candidates = new String[]{"gbuffers_entities", "gbuffers_textured", "gbuffers_basic"};
            }
        } else if (lower.contains("block")) {
            if (translucent) {
                candidates = new String[]{"gbuffers_block_translucent", "gbuffers_block",
                        "gbuffers_entities_translucent", "gbuffers_entities"};
            } else {
                candidates = new String[]{"gbuffers_block", "gbuffers_entities", "gbuffers_textured"};
            }
        } else {
            candidates = new String[]{"gbuffers_textured", "gbuffers_textured_lit",
                    "gbuffers_basic", "gbuffers_entities"};
        }
        for (String candidate : candidates) {
            GeometryProgram program = byName.get(candidate);
            if (program != null) {
                return program;
            }
        }
        return firstNonShadow();
    }

    private RenderPassLayout renderPassLayout(List<GpuFormat> colorFormats, GpuFormat depthFormat) {
        StringBuilder key = new StringBuilder();
        for (GpuFormat format : colorFormats) {
            key.append(format.name()).append(',');
        }
        key.append("|").append(depthFormat.name());
        String k = key.toString();
        RenderPassLayout existing = layoutCache.get(k);
        if (existing != null) {
            return existing;
        }
        List<GpuFormat> all = new ArrayList<>(colorFormats);
        all.add(depthFormat);
        GpuFormat[] formats = all.toArray(new GpuFormat[0]);
        RenderPassLayout layout = RenderPassLayout.simple("crythst_geometry_" + k, formats[0],
                java.util.Arrays.copyOfRange(formats, 1, formats.length));
        layoutCache.put(k, layout);
        return layout;
    }

    private void renderShadowPass(GeometryProgram program,
                                  List<GeometryCapture.TerrainDraw> terrain,
                                  List<GeometryCapture.RenderTypeDraw> renderTypes,
                                  ShaderRenderRuntime.FrameUniforms baseUniforms,
                                  ShaderRenderRuntime.ActivePack pack,
                                  TextureLookup lookup, CommandEncoder encoder) {
        if (pack.shadowDepth == null || pack.shadowDepth.getDepthTextureView() == null) {
            return;
        }
        List<Integer> targets = new ArrayList<>();
        for (int t : program.rawOutputTargets()) {
            if ((t == 0 || t == 1) && !targets.contains(t)) {
                targets.add(t);
            }
        }
        if (targets.isEmpty()) {
            targets.add(0);
        }
        List<GpuTextureView> views = new ArrayList<>();
        List<GpuFormat> formats = new ArrayList<>();
        for (int target : targets) {
            if (target == 0 && pack.shadowColor0 != null
                    && pack.shadowColor0.getColorTextureView() != null) {
                views.add(pack.shadowColor0.getColorTextureView());
                formats.add(GpuFormat.RGBA8_UNORM);
            } else if (target == 1 && pack.shadowColor1 != null
                    && pack.shadowColor1.getColorTextureView() != null) {
                views.add(pack.shadowColor1.getColorTextureView());
                formats.add(GpuFormat.RGBA8_UNORM);
            }
        }
        if (views.isEmpty()) {
            return;
        }
        // Ensure converted terrain vertex buffers and pipelines before opening
        // the render pass (buffer creation/upload is illegal inside a pass).
        for (GeometryCapture.TerrainDraw draw : terrain) {
            GeometryData.TerrainGeometry geometry = GeometryData.terrainGeometry(
                    draw.sectionX(), draw.sectionY(), draw.sectionZ(), draw.layer());
            if (geometry != null) {
                geometry.ensureGpu(RenderSystem.getDevice(), this.layout);
            }
        }
        RenderPassLayout layout = renderPassLayout(formats, GpuFormat.D32_FLOAT);
        Map<String, GeometryRenderer.Resolved> defaults = lookup.resolveDefaults(program, encoder);
        Map<PrimitiveTopology, CompiledRenderPipeline> pipelines = new LinkedHashMap<>();
        program.ensureBlockBuffers(RenderSystem.getDevice());
        java.util.Set<PrimitiveTopology> shadowTopologies = new java.util.LinkedHashSet<>();
        for (GeometryCapture.TerrainDraw draw : terrain) {
            shadowTopologies.add(draw.topology());
        }
        for (GeometryCapture.RenderTypeDraw draw : renderTypes) {
            if (!isSkippedRenderType(draw.name())) {
                shadowTopologies.add(draw.topology());
            }
        }
        for (PrimitiveTopology topology : shadowTopologies) {
            pipelines.put(topology, program.ensurePipeline(RenderSystem.getDevice(), this, formats,
                    layout, topology, true, pack));
        }
        RenderPassDescriptor.Builder descriptor = RenderPassDescriptor.builder(
                () -> "Crythst Shader " + program.program.name() + " (shadow)",
                layout);
        for (GpuTextureView view : views) {
            descriptor.withAttachment(view);
        }
        descriptor.withAttachment(pack.shadowDepth.getDepthTextureView());
        try (RenderPass pass = encoder.createRenderPass(descriptor.build())) {
            TextureLookup.BindingState bound = new TextureLookup.BindingState();
            for (GeometryCapture.TerrainDraw draw : terrain) {
                GeometryData.TerrainGeometry geometry = GeometryData.terrainGeometry(
                        draw.sectionX(), draw.sectionY(), draw.sectionZ(), draw.layer());
                if (geometry == null) {
                    continue;
                }
                GpuBuffer vertexBuffer = geometry.ensureGpu(RenderSystem.getDevice(), this.layout);
                if (vertexBuffer == null) {
                    continue;
                }
                float chunkX = draw.sectionX() - baseUniforms.camX;
                float chunkY = draw.sectionY() - baseUniforms.camY;
                float chunkZ = draw.sectionZ() - baseUniforms.camZ;
                DrawCommand command = new DrawCommand(program, vertexBuffer, draw.indexBuffer(),
                        draw.indexType(), draw.firstIndex(), draw.indexCount(), draw.baseVertex(),
                        draw.topology(), chunkX, chunkY, chunkZ, null, false);
                drawCommand(pass, command, true, baseUniforms, pack, lookup, defaults, pipelines,
                        encoder, bound, formats, layout);
            }
            for (GeometryCapture.RenderTypeDraw draw : renderTypes) {
                if (isSkippedRenderType(draw.name())) {
                    continue;
                }
                DrawCommand command = new DrawCommand(program, draw.vertexBuffer(), draw.indexBuffer(),
                        draw.indexType(), draw.firstIndex(), draw.indexCount(), draw.baseVertex(),
                        draw.topology(), 0f, 0f, 0f, draw.textures(), draw.translucent());
                drawCommand(pass, command, true, baseUniforms, pack, lookup, defaults, pipelines,
                        encoder, bound, formats, layout);
            }
        }
    }

    private void renderGbufferPass(GeometryProgram program, List<DrawCommand> commands,
                                   ShaderRenderRuntime.FrameUniforms baseUniforms,
                                   ShaderRenderRuntime.ActivePack pack,
                                   TextureLookup lookup, CommandEncoder encoder,
                                   Set<Integer> written) {
        if (commands.isEmpty() || pack.gbufferDepth == null
                || pack.gbufferDepth.getDepthTextureView() == null) {
            return;
        }
        List<Integer> targets = new ArrayList<>();
        for (int t : program.rawOutputTargets()) {
            if (t >= 0 && t <= 15 && targets.size() < 4 && !targets.contains(t)) {
                targets.add(t);
            }
        }
        if (targets.isEmpty()) {
            targets.add(0);
        }
        List<GpuTextureView> views = new ArrayList<>();
        List<GpuFormat> formats = new ArrayList<>();
        for (int target : targets) {
            ShaderRenderRuntime.TargetSlot slot = pack.colorTargets.get(target);
            if (slot == null || slot.view == null) {
                continue;
            }
            views.add(slot.view);
            formats.add(slot.format);
        }
        if (views.isEmpty()) {
            return;
        }
        RenderPassLayout layout = renderPassLayout(formats, GpuFormat.D32_FLOAT);
        Map<String, GeometryRenderer.Resolved> defaults = lookup.resolveDefaults(program, encoder);
        Map<PrimitiveTopology, CompiledRenderPipeline> pipelines = new LinkedHashMap<>();
        program.ensureBlockBuffers(RenderSystem.getDevice());
        for (DrawCommand command : commands) {
            if (!pipelines.containsKey(command.topology())) {
                pipelines.put(command.topology(), program.ensurePipeline(RenderSystem.getDevice(),
                        this, formats, layout, command.topology(), false, pack));
            }
        }
        RenderPassDescriptor.Builder descriptor = RenderPassDescriptor.builder(
                () -> "Crythst Shader " + program.program.name(), layout);
        for (GpuTextureView view : views) {
            descriptor.withAttachment(view);
        }
        descriptor.withAttachment(pack.gbufferDepth.getDepthTextureView());
        try (RenderPass pass = encoder.createRenderPass(descriptor.build())) {
            TextureLookup.BindingState bound = new TextureLookup.BindingState();
            for (DrawCommand command : commands) {
                drawCommand(pass, command, false, baseUniforms, pack, lookup, defaults, pipelines,
                        encoder, bound, formats, layout);
            }
        }
        written.addAll(targets);
    }

    private void drawCommand(RenderPass pass, DrawCommand command, boolean shadow,
                             ShaderRenderRuntime.FrameUniforms baseUniforms,
                             ShaderRenderRuntime.ActivePack pack, TextureLookup lookup,
                             Map<String, Resolved> defaults,
                             Map<PrimitiveTopology, CompiledRenderPipeline> pipelines,
                             CommandEncoder encoder, TextureLookup.BindingState bound,
                             List<GpuFormat> formats, RenderPassLayout layout) {
        GeometryProgram program = command.program;
        CompiledRenderPipeline pipeline = pipelines.get(command.topology);
        if (pipeline == null) {
            pipeline = program.ensurePipeline(RenderSystem.getDevice(), this, formats,
                    layout, command.topology, shadow, pack);
            pipelines.put(command.topology, pipeline);
        }
        if (pipeline == null) {
            return;
        }
        pass.setPipeline(pipeline);
        ShaderRenderRuntime.FrameUniforms uniforms = baseUniforms.forGeometry(shadow,
                command.chunkX, command.chunkY, command.chunkZ);
        if (program.packedName != null) {
            ByteBuffer packed = writePackedUniforms(program, uniforms);
            if (packed != null) {
                GpuBufferSlice slice = arena.allocate(program.packedSize, packed);
                if (slice != null) {
                    pass.setUniform(program.packedName, slice);
                }
            }
        }
        for (Map.Entry<String, GpuBuffer> block : program.blockBuffers.entrySet()) {
            pass.setUniform(block.getKey(), block.getValue());
        }
        lookup.bindTextures(pass, program, command, defaults, encoder, bound);
        pass.setVertexBuffer(0, command.vertexBuffer.slice());
        pass.setIndexBuffer(command.indexBuffer, command.indexType);
        pass.drawIndexed(command.indexCount, 1, command.firstIndex, command.baseVertex, 0);
    }

    private ByteBuffer writePackedUniforms(GeometryProgram program,
                                           ShaderRenderRuntime.FrameUniforms uniforms) {
        ByteBuffer data = ByteBuffer.allocateDirect(Math.max(16, program.packedSize))
                .order(ByteOrder.LITTLE_ENDIAN);
        boolean wrote = false;
        for (StageMetadata metadata : program.stages) {
            if (!metadata.hasPackedUniformBlock() || metadata.uniformBlockSize() <= 0) {
                continue;
            }
            for (Map.Entry<String, Integer> entry : metadata.uniformOffsets().entrySet()) {
                String name = entry.getKey();
                int offset = entry.getValue();
                String type = metadata.uniformTypes().get(name);
                if (offset >= 0 && offset < data.capacity()) {
                    // writeUniformValue is package-private inside ShaderRenderRuntime; use helper
                    GeometryRenderer.writeUniform(data, offset, type, name, uniforms);
                    wrote = true;
                }
            }
        }
        if (!wrote) {
            return null;
        }
        data.position(0);
        data.limit(Math.max(16, program.packedSize));
        return data;
    }

    private static void writeUniform(ByteBuffer data, int offset, String type, String name,
                                     ShaderRenderRuntime.FrameUniforms uniforms) {
        ShaderRenderRuntime.writeUniformValueForGeometry(data, offset, type, name, uniforms);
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
        int i = 0;
        while (i < suffix.length() && Character.isDigit(suffix.charAt(i))) {
            i++;
        }
        if (i == 0) {
            return -1;
        }
        try {
            return Integer.parseInt(suffix.substring(0, i));
        } catch (NumberFormatException ignored) {
            return -1;
        }
    }

    private static int trailingNumber(String name) {
        if (name == null) {
            return -1;
        }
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

    private record DrawCommand(
            GeometryProgram program,
            GpuBuffer vertexBuffer,
            GpuBuffer indexBuffer,
            com.mojang.renderpearl.api.pipeline.IndexType indexType,
            int firstIndex,
            int indexCount,
            int baseVertex,
            PrimitiveTopology topology,
            float chunkX,
            float chunkY,
            float chunkZ,
            Map<String, GeometryCapture.TextureRef> textures,
            boolean translucent) {
    }

    record Resolved(GpuTextureView view, GpuSampler sampler) {
    }

    private static final class GeometryProgram {
        final CompiledProgram program;
        final CompiledStage vertexStage;
        final CompiledStage fragmentStage;
        final List<StageMetadata> stages;
        final boolean shadow;
        final List<StageMetadata.SamplerInfo> samplers = new ArrayList<>();
        final Map<String, GpuBuffer> blockBuffers = new LinkedHashMap<>();
        final Map<String, CompiledRenderPipeline> pipelines = new LinkedHashMap<>();
        final String packedName;
        final int packedSize;
        boolean failed;

        GeometryProgram(CompiledProgram program, CompiledStage vertexStage,
                        CompiledStage fragmentStage, boolean shadow) {
            this.program = program;
            this.vertexStage = vertexStage;
            this.fragmentStage = fragmentStage;
            this.shadow = shadow;
            this.stages = List.of(vertexStage.metadata(), fragmentStage.metadata());
            StageMetadata v = vertexStage.metadata();
            StageMetadata f = fragmentStage.metadata();
            this.packedName = v.hasPackedUniformBlock() ? v.uniformBlockName()
                    : f.hasPackedUniformBlock() ? f.uniformBlockName() : null;
            this.packedSize = Math.max(v.uniformBlockSize(), f.uniformBlockSize());
            Set<String> seen = new LinkedHashSet<>();
            for (StageMetadata metadata : stages) {
                for (StageMetadata.SamplerInfo sampler : metadata.samplers()) {
                    if (seen.add(sampler.name() + "@" + sampler.binding())) {
                        samplers.add(sampler);
                    }
                }
            }
        }

        boolean inputsSupported(GeometryData.VertexLayout layout) {
            List<CompiledRenderPipeline.CreateInfo.AttribBinding> bindings =
                    layout.bindingsFor(vertexStage.metadata());
            int required = 0;
            for (StageMetadata.InterfaceInfo info : vertexStage.metadata().inputs()) {
                if (info.builtin() == null && info.location() >= 0) {
                    required++;
                }
            }
            return bindings.size() == required;
        }

        List<StageMetadata.SamplerInfo> samplerInfos() {
            return samplers;
        }

        List<Integer> rawOutputTargets() {
            List<Integer> targets = fragmentStage.metadata().outputTargets();
            return targets == null || targets.isEmpty() ? List.of(0) : targets;
        }

        CompiledRenderPipeline ensurePipeline(GpuDevice device, GeometryRenderer renderer,
                                              List<GpuFormat> formats, RenderPassLayout layout,
                                              PrimitiveTopology topology, boolean shadow,
                                              ShaderRenderRuntime.ActivePack pack) {
            if (failed) {
                return null;
            }
            String key = topology.name() + ":" + shadow + ":" + formats;
            if (pipelines.containsKey(key)) {
                return pipelines.get(key);
            }
            try {
                ensureBlockBuffers(device);
                List<SpvModule> modules = new ArrayList<>();
                modules.add(device.createSpvModule(program.name() + ".vsh",
                        copyOffHeap(vertexStage.spirv()), ShaderType.VERTEX, "main"));
                modules.add(device.createSpvModule(program.name() + ".fsh",
                        copyOffHeap(fragmentStage.spirv()), ShaderType.FRAGMENT, "main"));
                List<CompiledRenderPipeline.CreateInfo.Uniform> uniforms = new ArrayList<>();
                Map<Integer, String> bindings = new LinkedHashMap<>();
                boolean uniformConflict = false;
                for (StageMetadata metadata : stages) {
                    if (metadata.hasPackedUniformBlock()) {
                        uniformConflict |= !addUniform(uniforms, bindings, uniforms.size(),
                                metadata.uniformBlockName(), metadata.uniformBlockBinding(),
                                UniformType.UNIFORM_BUFFER);
                    }
                    for (StageMetadata.BlockInfo block : metadata.blocks()) {
                        uniformConflict |= !addUniform(uniforms, bindings, uniforms.size(),
                                block.name(), block.binding(), UniformType.UNIFORM_BUFFER);
                    }
                    for (StageMetadata.SamplerInfo sampler : metadata.samplers()) {
                        uniformConflict |= !addUniform(uniforms, bindings, uniforms.size(),
                                sampler.name(), sampler.binding(),
                                UniformType.COMBINED_IMAGE_SAMPLER);
                    }
                }
                if (uniformConflict) {
                    failed = true;
                    for (SpvModule module : modules) {
                        module.close();
                    }
                    return null;
                }
                List<ColorTargetState> colorTargets = new ArrayList<>();
                for (int i = 0; i < formats.size(); i++) {
                    colorTargets.add(ColorTargetState.DEFAULT);
                }
                DepthStencilState depthState = shadow
                        ? new DepthStencilState(CompareOp.LESS_THAN_OR_EQUAL, true)
                        : new DepthStencilState(CompareOp.GREATER_THAN_OR_EQUAL, true);
                CompiledRenderPipeline.CreateInfo info = new CompiledRenderPipeline.CreateInfo(
                        "crythst_geometry/" + program.name() + "_" + key,
                        List.copyOf(modules),
                        List.of(new CompiledRenderPipeline.CreateInfo.VertexBuffer(0,
                                renderer.layout.stride, 0)),
                        renderer.layout.bindingsFor(vertexStage.metadata()),
                        List.copyOf(uniforms),
                        0,
                        depthState,
                        PolygonMode.FILL,
                        false,
                        List.copyOf(colorTargets),
                        topology,
                        layout.subpass(0));
                CompiledRenderPipeline.Pending pending = device.compilePipeline(info);
                for (SpvModule module : modules) {
                    module.close();
                }
                CompiledRenderPipeline compiled = pending.finishCompile();
                if (compiled == null) {
                    failed = true;
                    return null;
                }
                pipelines.put(key, compiled);
                return compiled;
            } catch (Throwable error) {
                failed = true;
                CrythstShader.LOGGER.warn("Could not create shaderpack geometry pipeline for {}: {}",
                        program.name(), error.toString());
                return null;
            }
        }

        private boolean addUniform(List<CompiledRenderPipeline.CreateInfo.Uniform> uniforms,
                                   Map<Integer, String> bindings, int index, String name, int binding,
                                   UniformType type) {
            String existing = bindings.putIfAbsent(binding, name + ":" + type);
            if (existing != null && !existing.equals(name + ":" + type)) {
                return false;
            }
            if (existing == null) {
                uniforms.add(new CompiledRenderPipeline.CreateInfo.Uniform(name, 0, binding, type, null));
            }
            return true;
        }

        void ensureBlockBuffers(GpuDevice device) {
            for (StageMetadata metadata : stages) {
                for (StageMetadata.BlockInfo block : metadata.blocks()) {
                    if (!blockBuffers.containsKey(block.name())) {
                        ByteBuffer zeros = ByteBuffer.allocateDirect(Math.max(16, block.size()));
                        MemoryUtil.memSet(MemoryUtil.memAddress(zeros), 0, zeros.capacity());
                        blockBuffers.put(block.name(), device.createBuffer(
                                () -> "Crythst geometry block " + block.name(),
                                GpuBuffer.USAGE_UNIFORM, zeros));
                    }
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
            for (GpuBuffer buffer : blockBuffers.values()) {
                buffer.close();
            }
            blockBuffers.clear();
        }
    }

    private static ByteBuffer copyOffHeap(byte[] bytes) {
        ByteBuffer buffer = MemoryUtil.memCalloc(bytes.length);
        buffer.put(bytes).flip();
        return buffer;
    }

    /** Resolves shaderpack sampler names to captured/declared GPU textures. */
    private static final class TextureLookup {
        final Minecraft minecraft;
        final GpuDevice device;
        final CommandEncoder encoder;
        final ShaderRenderRuntime.ActivePack pack;
        final RenderTarget main;
        final GpuSampler linear;
        final GpuSampler nearest;
        final GpuTextureView atlasView;

        TextureLookup(Minecraft minecraft, GpuDevice device, CommandEncoder encoder,
                      ShaderRenderRuntime.ActivePack pack, RenderTarget main,
                      GpuSampler linear, GpuSampler nearest) {
            this.minecraft = minecraft;
            this.device = device;
            this.encoder = encoder;
            this.pack = pack;
            this.main = main;
            this.linear = linear;
            this.nearest = nearest;
            GpuTextureView atlas = null;
            try {
                var texture = minecraft.getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS);
                atlas = texture == null ? null : texture.textureView();
            } catch (Throwable ignored) {
            }
            this.atlasView = atlas != null ? atlas : pack.whiteView;
        }

        static final class BindingState {
            final Map<Integer, Resolved> lastByBinding = new LinkedHashMap<>();
        }

        Map<String, Resolved> resolveDefaults(GeometryProgram program, CommandEncoder encoder) {
            Map<String, Resolved> map = new LinkedHashMap<>();
            for (StageMetadata.SamplerInfo sampler : program.samplerInfos()) {
                String name = sampler.name();
                if (isPerDraw(name)) {
                    continue;
                }
                map.put(name, resolve(program, name, null, encoder));
            }
            return map;
        }

        static boolean isPerDraw(String name) {
            String lower = name.toLowerCase(Locale.ROOT);
            return lower.equals("gtexture") || lower.equals("tex") || lower.equals("texture")
                    || lower.equals("gtexture0") || lower.equals("lightmap");
        }

        Resolved resolve(GeometryProgram program, String name,
                         Map<String, GeometryCapture.TextureRef> drawTextures,
                         CommandEncoder encoder) {
            String lower = name.toLowerCase(Locale.ROOT);
            if (lower.equals("gtexture") || lower.equals("tex") || lower.equals("texture")
                    || lower.equals("gtexture0")) {
                if (drawTextures != null) {
                    GeometryCapture.TextureRef ref = drawTextures.get("Sampler0");
                    if (ref != null && ref.view() != null) {
                        return new Resolved(ref.view(), ref.sampler() == null ? linear : ref.sampler());
                    }
                }
                return new Resolved(atlasView, linear);
            }
            if (lower.equals("lightmap")) {
                if (drawTextures != null) {
                    GeometryCapture.TextureRef ref = drawTextures.get("Sampler2");
                    if (ref != null && ref.view() != null) {
                        return new Resolved(ref.view(), ref.sampler() == null ? linear : ref.sampler());
                    }
                }
                try {
                    return new Resolved(minecraft.gameRenderer.lightmap(), linear);
                } catch (Throwable ignored) {
                    return new Resolved(pack.whiteView, linear);
                }
            }
            if (lower.contains("shadowtex") || lower.equals("shadow")) {
                if (pack.shadowDepth != null && pack.shadowDepth.getDepthTextureView() != null) {
                    return new Resolved(pack.shadowDepth.getDepthTextureView(), nearest);
                }
                return new Resolved(pack.whiteView, nearest);
            }
            if (lower.equals("shadowcolor0")) {
                return pack.shadowColor0 != null && pack.shadowColor0.getColorTextureView() != null
                        ? new Resolved(pack.shadowColor0.getColorTextureView(), linear)
                        : new Resolved(pack.blackView, linear);
            }
            if (lower.equals("shadowcolor1")) {
                return pack.shadowColor1 != null && pack.shadowColor1.getColorTextureView() != null
                        ? new Resolved(pack.shadowColor1.getColorTextureView(), linear)
                        : new Resolved(pack.blackView, linear);
            }
            int target = colortexIndex(name);
            if (target >= 0) {
                ShaderRenderRuntime.TargetSlot slot = pack.colorTargets.get(target);
                return slot != null && slot.view != null
                        ? new Resolved(slot.view, linear)
                        : new Resolved(pack.blackView, linear);
            }
            if (lower.startsWith("depthtex")) {
                int index = trailingNumber(name);
                if (index == 1 && pack.depthCopy1 != null
                        && pack.depthCopy1.getDepthTextureView() != null) {
                    return new Resolved(pack.depthCopy1.getDepthTextureView(), nearest);
                }
                if (index == 2 && pack.depthCopy2 != null
                        && pack.depthCopy2.getDepthTextureView() != null) {
                    return new Resolved(pack.depthCopy2.getDepthTextureView(), nearest);
                }
                if (main.getDepthTextureView() != null) {
                    return new Resolved(main.getDepthTextureView(), nearest);
                }
                return new Resolved(pack.whiteView, nearest);
            }
            if (lower.startsWith("gaux")) {
                int index = trailingNumber(name);
                ShaderRenderRuntime.TargetSlot slot = pack.gauxTargets.get(index);
                return slot != null && slot.view != null
                        ? new Resolved(slot.view, linear)
                        : new Resolved(pack.blackView, linear);
            }
            try {
                var declared = pack.resolveDeclaredTexture(device, encoder, minecraft,
                        program.program.name(), name);
                if (declared != null && declared.view() != null) {
                    return new Resolved(declared.view(),
                            declared.sampler() == null ? linear : declared.sampler());
                }
            } catch (Throwable ignored) {
            }
            if (lower.equals("normals") || lower.equals("specular") || lower.equals("noisetex")) {
                return new Resolved(pack.whiteView, linear);
            }
            return new Resolved(pack.whiteView, linear);
        }

        void bindTextures(RenderPass pass, GeometryProgram program, DrawCommand command,
                          Map<String, Resolved> defaults, CommandEncoder encoder,
                          BindingState state) {
            for (StageMetadata.SamplerInfo sampler : program.samplerInfos()) {
                String name = sampler.name();
                Resolved resolved;
                if (isPerDraw(name)) {
                    resolved = resolve(program, name, command.textures, encoder);
                    if (resolved != null) {
                        pass.setUniform(name, resolved.view(), resolved.sampler());
                    }
                    continue;
                }
                resolved = defaults.get(name);
                if (resolved == null) {
                    resolved = resolve(program, name, command.textures, encoder);
                    defaults.put(name, resolved);
                }
                Resolved previous = state.lastByBinding.get(sampler.binding());
                if (previous != null && previous.view() == resolved.view()
                        && previous.sampler() == resolved.sampler()) {
                    continue;
                }
                state.lastByBinding.put(sampler.binding(), resolved);
                pass.setUniform(name, resolved.view(), resolved.sampler());
            }
        }
    }

    /** Per-frame host-visible uniform buffer ring for geometry draw uniforms. */
    private static final class UniformArena implements AutoCloseable {
        private MappableRingBuffer ring;
        private int capacity;
        private int alignment = 256;
        private int cursor;
        private GpuBuffer current;
        private GpuBufferSlice.MappedView mappedView;
        private ByteBuffer mapped;

        void begin(GpuDevice device, long required) {
            this.alignment = Math.max(16, device.getDeviceInfo().limits().minUniformOffsetAlignment());
            int wanted = (int) Math.min(Integer.MAX_VALUE - 8L, Math.max(262144L, required));
            wanted = Integer.highestOneBit(Math.max(1, wanted - 1)) << 1;
            if (ring == null || capacity < wanted) {
                close();
                capacity = wanted;
                ring = new MappableRingBuffer(() -> "Crythst geometry uniforms",
                        GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_MAP_WRITE, capacity);
            }
            cursor = 0;
            current = ring.currentBuffer();
            mappedView = current.slice(0L, capacity).map(false, true);
            mapped = mappedView.data().order(ByteOrder.nativeOrder());
        }

        GpuBufferSlice allocate(long blockSize, ByteBuffer data) {
            if (current == null || mapped == null) {
                return null;
            }
            int length = (int) Math.min(Integer.MAX_VALUE, Math.max(16L, blockSize));
            int offset = (cursor + alignment - 1) / alignment * alignment;
            if (offset + length > capacity) {
                return null;
            }
            mapped.position(offset);
            ByteBuffer source = data.duplicate();
            source.position(0);
            source.limit(Math.min(source.capacity(), length));
            mapped.put(source);
            cursor = offset + length;
            return current.slice(offset, length);
        }

        void end() {
            if (mappedView != null) {
                mappedView.close();
                mappedView = null;
                mapped = null;
            }
            current = null;
            if (ring != null) {
                ring.rotate();
            }
        }

        @Override
        public void close() {
            if (mappedView != null) {
                mappedView.close();
                mappedView = null;
            }
            mapped = null;
            current = null;
            if (ring != null) {
                ring.close();
                ring = null;
            }
            capacity = 0;
        }
    }
}
