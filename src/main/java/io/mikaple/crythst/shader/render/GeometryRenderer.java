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
    private static final java.util.concurrent.atomic.AtomicInteger DBG_MISSING_TERRAIN =
            new java.util.concurrent.atomic.AtomicInteger();
    private final GeometryData.VertexLayout layout;
    private final List<GeometryProgram> programs = new ArrayList<>();
    private final Map<String, GeometryProgram> byName = new LinkedHashMap<>();
    private final Set<Integer> writtenTargets = new LinkedHashSet<>();
    private final Map<String, RenderPassLayout> layoutCache = new LinkedHashMap<>();
    private final Map<Integer, com.mojang.blaze3d.pipeline.TextureTarget> snapshotByTarget = new LinkedHashMap<>();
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

    Set<Integer> storageTargets() {
        Set<Integer> result = new LinkedHashSet<>();
        for (GeometryProgram program : programs) {
            for (StageMetadata.SamplerInfo sampler : program.samplerInfos()) {
                if (!sampler.storageImage()) {
                    continue;
                }
                int target = colortexIndex(sampler.name());
                if (target >= 0) {
                    result.add(target);
                }
            }
        }
        return result;
    }

    void close() {
        closed = true;
        for (GeometryProgram program : programs) {
            program.close();
        }
        programs.clear();
        byName.clear();
        for (com.mojang.blaze3d.pipeline.TextureTarget target : snapshotByTarget.values()) {
            try {
                target.destroyBuffers();
            } catch (Throwable ignored) {
            }
        }
        snapshotByTarget.clear();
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
            logDiagnostic("no geometry programs");
            return written;
        }
        List<GeometryCapture.TerrainDraw> terrain = GeometryCapture.terrainDraws();
        List<GeometryCapture.RenderTypeDraw> renderTypes = GeometryCapture.renderTypeDraws();
        if (terrain.isEmpty() && renderTypes.isEmpty()) {
            logDiagnostic("captured terrain=0 renderTypes=0 programs=" + programs.size());
            return written;
        }
        if (!loggedVertexDebug && !terrain.isEmpty()) {
            loggedVertexDebug = true;
            GeometryCapture.TerrainDraw d = terrain.get(0);
            GeometryData.TerrainGeometry geo = GeometryData.terrainGeometry(
                    d.sectionX(), d.sectionY(), d.sectionZ(), d.layer());
            StringBuilder sb = new StringBuilder();
            sb.append("firstDraw layer=").append(d.layer())
              .append(" section=").append(d.sectionX()).append(',').append(d.sectionY()).append(',').append(d.sectionZ())
              .append(" idxCount=").append(d.indexCount()).append(" firstIdx=").append(d.firstIndex())
              .append(" baseV=").append(d.baseVertex()).append(" idxType=").append(d.indexType())
              .append(" cam=").append(baseUniforms.camX).append(',').append(baseUniforms.camY).append(',').append(baseUniforms.camZ);
            if (geo != null) {
                GeometryData.SourceVertex v = new GeometryData.SourceVertex();
                geo.source.decode(0, v);
                float chunkX = d.sectionX() - baseUniforms.camX;
                float chunkY = d.sectionY() - baseUniforms.camY;
                float chunkZ = d.sectionZ() - baseUniforms.camZ;
                org.joml.Vector4f view = new org.joml.Vector4f(v.x + chunkX, v.y + chunkY, v.z + chunkZ, 1f);
                baseUniforms.modelView.transform(view);
                org.joml.Vector4f clip = new org.joml.Vector4f(view);
                baseUniforms.projectionVulkan.transform(clip);
                sb.append(" geoSection=").append(geo.source.sectionX).append(',').append(geo.source.sectionY).append(',').append(geo.source.sectionZ)
                  .append(" verts=").append(geo.source.vertexCount)
                  .append(" v0=(").append(v.x).append(',').append(v.y).append(',').append(v.z).append(")")
                  .append(" uv=(").append(v.u).append(',').append(v.v0).append(")")
                  .append(" light=(").append(v.lightX).append(',').append(v.lightY).append(")")
                  .append(" col=(").append(v.r).append(',').append(v.g).append(',').append(v.b).append(',').append(v.a).append(")")
                  .append(" n=(").append(v.nx).append(',').append(v.ny).append(',').append(v.nz).append(")")
                  .append(" chunk=").append(chunkX).append(',').append(chunkY).append(',').append(chunkZ)
                  .append(" clip=(").append(clip.x).append(',').append(clip.y).append(',').append(clip.z).append(',').append(clip.w).append(")")
                  .append(" mvT=(").append(baseUniforms.modelView.m30()).append(',').append(baseUniforms.modelView.m31()).append(',').append(baseUniforms.modelView.m32()).append(')')
                  .append(" projDiag=(").append(baseUniforms.projectionVulkan.m00()).append(',').append(baseUniforms.projectionVulkan.m11()).append(',').append(baseUniforms.projectionVulkan.m22()).append(',').append(baseUniforms.projectionVulkan.m23()).append(',').append(baseUniforms.projectionVulkan.m32()).append(',').append(baseUniforms.projectionVulkan.m33()).append(')');
                int totalVerts = 0, inFront = 0, inNdc = 0;
                float minW = Float.MAX_VALUE, maxW = -Float.MAX_VALUE;
                for (GeometryCapture.TerrainDraw td : terrain) {
                    GeometryData.TerrainGeometry tg = GeometryData.terrainGeometry(
                            td.sectionX(), td.sectionY(), td.sectionZ(), td.layer());
                    if (tg == null) continue;
                    float cx = td.sectionX() - baseUniforms.camX;
                    float cy = td.sectionY() - baseUniforms.camY;
                    float cz = td.sectionZ() - baseUniforms.camZ;
                    GeometryData.SourceVertex sv = new GeometryData.SourceVertex();
                    int count = Math.min(tg.source.vertexCount, 4096);
                    for (int i = 0; i < count; i++) {
                        tg.source.decode(i, sv);
                        org.joml.Vector4f vp = new org.joml.Vector4f(sv.x + cx, sv.y + cy, sv.z + cz, 1f);
                        baseUniforms.modelView.transform(vp);
                        org.joml.Vector4f cp = new org.joml.Vector4f(vp);
                        baseUniforms.projectionVulkan.transform(cp);
                        totalVerts++;
                        if (cp.w > 0) {
                            inFront++;
                            float nx = cp.x / cp.w, ny = cp.y / cp.w, nz = cp.z / cp.w;
                            if (Math.abs(nx) <= 1f && Math.abs(ny) <= 1f && nz >= 0f && nz <= 1f) inNdc++;
                        }
                        minW = Math.min(minW, cp.w);
                        maxW = Math.max(maxW, cp.w);
                    }
                }
                sb.append(" scan(draws=").append(terrain.size()).append(" verts=").append(totalVerts)
                  .append(" front=").append(inFront).append(" ndc=").append(inNdc)
                  .append(" wRange=").append(minW).append("..").append(maxW).append(')');
            }
            CrythstShader.LOGGER.info("Crythst geometry debug: {}", sb);
        }
        logDiagnostic("captured terrain=" + terrain.size() + " renderTypes=" + renderTypes.size()
                + " programs=" + programs.size()
                + " dbgT=" + GeometryCapture.DBG_TERRAIN_CALLS.get()
                + "/off" + GeometryCapture.DBG_TERRAIN_OFF.get()
                + "/noinfo" + GeometryCapture.DBG_TERRAIN_NOINFO.get()
                + " dbgS=" + GeometryCapture.DBG_STAGED_CALLS.get()
                + "/draws" + GeometryCapture.DBG_STAGED_PENDING.get()
                + " dbgRT=" + GeometryCapture.DBG_RT_CALLS.get()
                + "/miss" + GeometryCapture.DBG_RT_MISSING.get());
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
            if (shadow != null && !Boolean.getBoolean("crythst.shader.debugSkipShadow")) {
                try {
                    renderShadowPass(shadow, terrain, renderTypes, baseUniforms, pack, lookup, encoder);
                } catch (Throwable error) {
                    logOnce("shadow", error);
                }
            }
            // Build gbuffer draw groups by program.
            Map<GeometryProgram, List<DrawCommand>> groups = new LinkedHashMap<>();
            int dbgNullProgram = 0, dbgNullGeometry = 0, dbgNullBuffer = 0;
            for (GeometryCapture.TerrainDraw draw : terrain) {
                GeometryProgram program = chooseTerrainProgram(draw);
                if (program == null) {
                    dbgNullProgram++;
                    continue;
                }
                GeometryData.TerrainGeometry geometry = GeometryData.terrainGeometry(
                        draw.sectionX(), draw.sectionY(), draw.sectionZ(), draw.layer());
                if (geometry == null) {
                    dbgNullGeometry++;
                    if (DBG_MISSING_TERRAIN.incrementAndGet() <= 12) {
                        CrythstShader.LOGGER.info("Crythst geometry diagnostics: missing terrain geometry for section {},{},{} layer={} geomKeys={}",
                                draw.sectionX(), draw.sectionY(), draw.sectionZ(), draw.layer(),
                                GeometryData.debugTerrainKeys());
                    }
                    continue;
                }
                GpuBuffer vertexBuffer = geometry.ensureGpu(device, layout);
                if (vertexBuffer == null) {
                    dbgNullBuffer++;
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
            logDiagnostic("groups=" + groups.size() + " nullProg=" + dbgNullProgram
                    + " nullGeo=" + dbgNullGeometry + " nullBuf=" + dbgNullBuffer);
        } finally {
            arena.end();
        }
        logDiagnostic("written targets=" + written);
        return written;
    }

    private int diagnosticFrames;
    private boolean loggedCaptured;
    private boolean loggedVertexDebug;
    private boolean loggedWritten;

    private void logDiagnostic(String text) {
        boolean captured = text.startsWith("captured terrain=")
                && !text.startsWith("captured terrain=0");
        boolean written = text.startsWith("written targets=")
                && !text.equals("written targets=[]");
        if (captured) {
            if (loggedCaptured && !Boolean.getBoolean("crythst.shader.debugGeometryVerbose")) return;
            loggedCaptured = true;
        } else if (written) {
            if (loggedWritten) return;
            loggedWritten = true;
        } else if (diagnosticFrames++ >= 4) {
            return;
        }
        CrythstShader.LOGGER.info("Crythst geometry diagnostics: {}", text);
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
        Map<String, GeometryRenderer.Resolved> shadowOverrides = new LinkedHashMap<>();
        Resolved shadowFallback = new Resolved(pack.whiteView, lookup.nearest);
        for (String shadowSampler : new String[]{"shadowtex", "shadowtex0", "shadowtex1", "shadow",
                "shadowcolor0", "shadowcolor1"}) {
            shadowOverrides.put(shadowSampler, shadowFallback);
        }
        java.util.Set<GpuTexture> shadowAttached = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        for (GpuTextureView view : views) {
            if (view != null) shadowAttached.add(view.texture());
        }
        if (pack.shadowDepth != null && pack.shadowDepth.getDepthTexture() != null) {
            shadowAttached.add(pack.shadowDepth.getDepthTexture());
        }
        TextureLookup shadowLookup = lookup.withSamplerOverrides(shadowOverrides)
                .withForbiddenTextures(shadowAttached);
        Map<String, GeometryRenderer.Resolved> defaults = shadowLookup.resolveDefaults(program, encoder);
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
                drawCommand(pass, command, true, baseUniforms, pack, shadowLookup, defaults, pipelines,
                        encoder, bound, formats, layout);
            }
            for (GeometryCapture.RenderTypeDraw draw : renderTypes) {
                if (isSkippedRenderType(draw.name())) {
                    continue;
                }
                DrawCommand command = new DrawCommand(program, draw.vertexBuffer(), draw.indexBuffer(),
                        draw.indexType(), draw.firstIndex(), draw.indexCount(), draw.baseVertex(),
                        draw.topology(), 0f, 0f, 0f, draw.textures(), draw.translucent());
                drawCommand(pass, command, true, baseUniforms, pack, shadowLookup, defaults, pipelines,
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
        // Programs often declare every colortex sampler globally even when only a
        // subset is used. A texture that is an attachment of this pass cannot be
        // bound as a sampled texture in Vulkan, so snapshot any attachment that is
        // also referenced as a sampler and bind the snapshot instead.
        Map<Integer, GeometryRenderer.Resolved> overrides = new LinkedHashMap<>();
        java.util.Set<Integer> targetSet = new java.util.LinkedHashSet<>(targets);
        GpuDevice gpuDevice = RenderSystem.getDevice();
        for (StageMetadata.SamplerInfo sampler : program.samplerInfos()) {
            int idx = colortexIndex(sampler.name());
            if (idx < 0 || !targetSet.contains(idx) || overrides.containsKey(idx)) {
                continue;
            }
            ShaderRenderRuntime.TargetSlot slot = pack.colorTargets.get(idx);
            if (slot == null || slot.texture == null || slot.view == null) {
                continue;
            }
            int width = Math.max(1, slot.width);
            int height = Math.max(1, slot.height);
            com.mojang.blaze3d.pipeline.TextureTarget snapshot = snapshotByTarget.get(idx);
            if (snapshot == null) {
                snapshot = new com.mojang.blaze3d.pipeline.TextureTarget(
                        "crythst_geometry_snapshot_" + idx, width, height, slot.format, null);
                snapshotByTarget.put(idx, snapshot);
            } else if (snapshot.width != width || snapshot.height != height) {
                snapshot.resize(width, height);
            }
            encoder.copyTextureToTexture(slot.texture, snapshot.getColorTexture(),
                    0, 0, 0, 0, 0, width, height);
            overrides.put(idx, new Resolved(snapshot.getColorTextureView(), lookup.linear));
        }
        java.util.Set<GpuTexture> passAttached = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        for (GpuTextureView view : views) {
            if (view != null) passAttached.add(view.texture());
        }
        if (pack.gbufferDepth != null && pack.gbufferDepth.getDepthTexture() != null) {
            passAttached.add(pack.gbufferDepth.getDepthTexture());
        }
        TextureLookup passLookup = lookup.withTargetOverrides(overrides)
                .withForbiddenTextures(passAttached);
        Map<String, GeometryRenderer.Resolved> defaults = passLookup.resolveDefaults(program, encoder);
        Map<PrimitiveTopology, CompiledRenderPipeline> pipelines = new LinkedHashMap<>();
        program.ensureBlockBuffers(gpuDevice);
        for (DrawCommand command : commands) {
            if (!pipelines.containsKey(command.topology())) {
                pipelines.put(command.topology(), program.ensurePipeline(gpuDevice,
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
                drawCommand(pass, command, false, baseUniforms, pack, passLookup, defaults, pipelines,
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
        if (Boolean.getBoolean("crythst.shader.debugNoGeometryDraw")) {
            return;
        }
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

    static byte[] remapDescriptorBindings(byte[] spirv, Map<String, Integer> bindings) {
        if (spirv == null || spirv.length < 20 || spirv.length % 4 != 0 || bindings == null
                || bindings.isEmpty()) {
            return spirv;
        }
        int wordCount = spirv.length / 4;
        int[] words = new int[wordCount];
        java.nio.ByteBuffer buffer = java.nio.ByteBuffer.wrap(spirv)
                .order(java.nio.ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < wordCount; i++) {
            words[i] = buffer.getInt();
        }
        Map<Integer, String> names = new LinkedHashMap<>();
        int i = 5;
        while (i < wordCount) {
            int first = words[i];
            int wc = first >>> 16;
            int op = first & 0xFFFF;
            if (wc <= 0 || i + wc > wordCount) {
                break;
            }
            if (op == 5 && wc >= 3) {
                int id = words[i + 1];
                StringBuilder sb = new StringBuilder();
                outer:
                for (int w = i + 2; w < i + wc; w++) {
                    int word = words[w];
                    for (int b = 0; b < 4; b++) {
                        int ch = (word >>> (b * 8)) & 0xFF;
                        if (ch == 0) {
                            break outer;
                        }
                        sb.append((char) ch);
                    }
                }
                names.put(id, sb.toString());
            }
            i += wc;
        }
        boolean changed = false;
        i = 5;
        while (i < wordCount) {
            int first = words[i];
            int wc = first >>> 16;
            int op = first & 0xFFFF;
            if (wc <= 0 || i + wc > wordCount) {
                break;
            }
            if (op == 71 && wc >= 4 && words[i + 2] == 33) {
                String name = names.get(words[i + 1]);
                Integer mapped = name == null ? null : bindings.get(name);
                if (mapped != null && words[i + 3] != mapped) {
                    words[i + 3] = mapped;
                    changed = true;
                }
            }
            i += wc;
        }
        if (!changed) {
            return spirv;
        }
        java.nio.ByteBuffer out = java.nio.ByteBuffer.allocate(spirv.length)
                .order(java.nio.ByteOrder.LITTLE_ENDIAN);
        for (int word : words) {
            out.putInt(word);
        }
        return out.array();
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
        final Map<String, Integer> unifiedBindings;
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
            this.unifiedBindings = buildUnifiedBindings(stages);
            Set<String> seen = new LinkedHashSet<>();
            for (StageMetadata metadata : stages) {
                for (StageMetadata.SamplerInfo sampler : metadata.samplers()) {
                    if (seen.add(sampler.name())) {
                        Integer binding = unifiedBindings.get(sampler.name());
                        samplers.add(new StageMetadata.SamplerInfo(sampler.name(),
                                binding == null ? sampler.binding() : binding,
                                sampler.storageImage(), sampler.imageFormat()));
                    }
                }
            }
        }

        private static Map<String, Integer> buildUnifiedBindings(List<StageMetadata> stages) {
            Map<String, Integer> map = new LinkedHashMap<>();
            int next = 0;
            for (StageMetadata metadata : stages) {
                if (metadata.hasPackedUniformBlock() && metadata.uniformBlockSize() > 0) {
                    String name = metadata.uniformBlockName();
                    if (!map.containsKey(name)) {
                        map.put(name, next++);
                    }
                }
                for (StageMetadata.BlockInfo block : metadata.blocks()) {
                    if (!map.containsKey(block.name())) {
                        map.put(block.name(), next++);
                    }
                }
                for (StageMetadata.SamplerInfo sampler : metadata.samplers()) {
                    if (!map.containsKey(sampler.name())) {
                        map.put(sampler.name(), next++);
                    }
                }
            }
            return map;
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
                byte[] vertexSpirv = remapDescriptorBindings(vertexStage.spirv(), unifiedBindings);
                byte[] fragmentSpirv = remapDescriptorBindings(fragmentStage.spirv(), unifiedBindings);
                List<SpvModule> modules = new ArrayList<>();
                modules.add(device.createSpvModule(program.name() + ".vsh",
                        copyOffHeap(vertexSpirv), ShaderType.VERTEX, "main"));
                modules.add(device.createSpvModule(program.name() + ".fsh",
                        copyOffHeap(fragmentSpirv), ShaderType.FRAGMENT, "main"));
                List<CompiledRenderPipeline.CreateInfo.Uniform> uniforms = new ArrayList<>();
                Map<Integer, String> bindings = new LinkedHashMap<>();
                boolean uniformConflict = false;
                for (StageMetadata metadata : stages) {
                    if (metadata.hasPackedUniformBlock()) {
                        int binding = unifiedBinding(metadata.uniformBlockName(),
                                metadata.uniformBlockBinding());
                        uniformConflict |= !addUniform(uniforms, bindings, uniforms.size(),
                                metadata.uniformBlockName(), binding,
                                UniformType.UNIFORM_BUFFER);
                    }
                    for (StageMetadata.BlockInfo block : metadata.blocks()) {
                        int binding = unifiedBinding(block.name(), block.binding());
                        uniformConflict |= !addUniform(uniforms, bindings, uniforms.size(),
                                block.name(), binding, UniformType.UNIFORM_BUFFER);
                    }
                }
                for (StageMetadata.SamplerInfo sampler : samplers) {
                    uniformConflict |= !addUniform(uniforms, bindings, uniforms.size(),
                            sampler.name(), sampler.binding(),
                            UniformType.COMBINED_IMAGE_SAMPLER,
                            sampler.storageImage() ? StoragePipelineCompiler.STORAGE_IMAGE_MARKER : null);
                }
                if (uniformConflict) {
                    failed = true;
                    CrythstShader.LOGGER.warn("Crythst geometry pipeline uniform binding conflict for {}",
                            program.name());
                    for (SpvModule module : modules) {
                        module.close();
                    }
                    return null;
                }
                List<ColorTargetState> colorTargets = new ArrayList<>();
                for (int i = 0; i < formats.size(); i++) {
                    colorTargets.add(ColorTargetState.DEFAULT);
                }
                DepthStencilState depthState = new DepthStencilState(CompareOp.LESS_THAN_OR_EQUAL, true);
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
                CompiledRenderPipeline compiled = StoragePipelineCompiler.compile(device, info, modules);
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

        private int unifiedBinding(String name, int fallback) {
            Integer value = unifiedBindings.get(name);
            return value == null ? fallback : value;
        }

        private boolean addUniform(List<CompiledRenderPipeline.CreateInfo.Uniform> uniforms,
                                   Map<Integer, String> bindings, int index, String name, int binding,
                                   UniformType type) {
            return addUniform(uniforms, bindings, index, name, binding, type, null);
        }

        private boolean addUniform(List<CompiledRenderPipeline.CreateInfo.Uniform> uniforms,
                                   Map<Integer, String> bindings, int index, String name, int binding,
                                   UniformType type, com.mojang.renderpearl.api.GpuFormat gpuFormat) {
            String existing = bindings.putIfAbsent(binding, name + ":" + type);
            if (existing != null && !existing.equals(name + ":" + type)) {
                return false;
            }
            if (existing == null) {
                uniforms.add(new CompiledRenderPipeline.CreateInfo.Uniform(name, 0, binding, type, gpuFormat));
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
        final Map<Integer, Resolved> targetOverrides;
        final Map<String, Resolved> samplerOverrides;
        final java.util.Set<GpuTexture> forbiddenTextures;

        TextureLookup(Minecraft minecraft, GpuDevice device, CommandEncoder encoder,
                      ShaderRenderRuntime.ActivePack pack, RenderTarget main,
                      GpuSampler linear, GpuSampler nearest) {
            this(minecraft, device, encoder, pack, main, linear, nearest, null, Map.of(), Map.of(), java.util.Set.of());
        }

        TextureLookup(Minecraft minecraft, GpuDevice device, CommandEncoder encoder,
                      ShaderRenderRuntime.ActivePack pack, RenderTarget main,
                      GpuSampler linear, GpuSampler nearest, GpuTextureView knownAtlasView,
                      Map<Integer, Resolved> targetOverrides, Map<String, Resolved> samplerOverrides,
                      java.util.Set<GpuTexture> forbiddenTextures) {
            this.minecraft = minecraft;
            this.device = device;
            this.encoder = encoder;
            this.pack = pack;
            this.main = main;
            this.linear = linear;
            this.nearest = nearest;
            this.targetOverrides = targetOverrides == null ? Map.of() : targetOverrides;
            this.samplerOverrides = samplerOverrides == null ? Map.of() : samplerOverrides;
            this.forbiddenTextures = forbiddenTextures == null ? java.util.Set.of() : forbiddenTextures;
            GpuTextureView atlas = knownAtlasView;
            if (atlas == null) {
                try {
                    var texture = minecraft.getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS);
                    atlas = texture == null ? null : texture.textureView();
                } catch (Throwable ignored) {
                }
            }
            this.atlasView = atlas != null ? atlas : pack.whiteView;
        }

        TextureLookup withTargetOverrides(Map<Integer, Resolved> overrides) {
            if (overrides == null || overrides.isEmpty()) {
                return this;
            }
            return new TextureLookup(minecraft, device, encoder, pack, main, linear, nearest,
                    atlasView, overrides, samplerOverrides, forbiddenTextures);
        }

        TextureLookup withSamplerOverrides(Map<String, Resolved> overrides) {
            if (overrides == null || overrides.isEmpty()) {
                return this;
            }
            return new TextureLookup(minecraft, device, encoder, pack, main, linear, nearest,
                    atlasView, targetOverrides, overrides, forbiddenTextures);
        }

        TextureLookup withForbiddenTextures(java.util.Set<GpuTexture> forbidden) {
            if (forbidden == null || forbidden.isEmpty()) {
                return this;
            }
            return new TextureLookup(minecraft, device, encoder, pack, main, linear, nearest,
                    atlasView, targetOverrides, samplerOverrides, forbidden);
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
            Resolved overrideByName = samplerOverrides.get(name);
            if (overrideByName != null) {
                return overrideByName;
            }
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
            ShaderRenderRuntime.CustomImageSlot customImage = pack.customImagesByName.get(name);
            if (customImage != null && customImage.target.view != null) {
                return new Resolved(customImage.target.view, nearest);
            }
            int target = colortexIndex(name);
            if (target >= 0) {
                Resolved override = targetOverrides.get(target);
                if (override != null) {
                    return override;
                }
                ShaderRenderRuntime.TargetSlot slot = pack.colorTargets.get(target);
                return slot != null && slot.view != null
                        ? new Resolved(slot.view, linear)
                        : new Resolved(pack.blackView, linear);
            }
            if (lower.startsWith("depthtex")) {
                int index = trailingNumber(name);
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
                        if (resolved.view() != null && forbiddenTextures.contains(resolved.view().texture())) {
                            resolved = new Resolved(pack.whiteView, resolved.sampler());
                        }
                        pass.setUniform(name, resolved.view(), resolved.sampler());
                    }
                    continue;
                }
                resolved = defaults.get(name);
                if (resolved == null) {
                    resolved = resolve(program, name, command.textures, encoder);
                    defaults.put(name, resolved);
                }
                if (resolved.view() != null && forbiddenTextures.contains(resolved.view().texture())) {
                    resolved = new Resolved(pack.whiteView, resolved.sampler());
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
