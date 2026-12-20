package io.mikaple.crythst.shader.render;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexFormatElement;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import io.mikaple.crythst.shader.CrythstShader;
import io.mikaple.crythst.shader.compile.StageMetadata;
import io.mikaple.crythst.shader.mixin.client.StagedDrawAccessor;
import net.fabricmc.fabric.api.client.renderer.v1.mesh.QuadView;
import com.mojang.blaze3d.vertex.QuadInstance;
import net.minecraft.util.ARGB;
import net.minecraft.client.renderer.StagedVertexBuffer;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.rendertype.PreparedRenderType;
import net.minecraft.client.renderer.DynamicGpuData;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.EnumMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Per-frame capture of vanilla world geometry (terrain sections and feature
 * RenderType draws) so the shaderpack geometry programs can be replayed into
 * real G-buffer and shadow targets.
 */
public final class GeometryCapture {
    private GeometryCapture() {
    }

    public record TextureRef(GpuTextureView view, GpuSampler sampler) {
    }

    public record RenderTypeDraw(
            String name,
            GpuBuffer vertexBuffer,
            int vertexCount,
            GpuBuffer indexBuffer,
            IndexType indexType,
            int firstIndex,
            int indexCount,
            int baseVertex,
            PrimitiveTopology topology,
            Map<String, TextureRef> textures,
            boolean translucent) {
    }

    public record TerrainDraw(
            ChunkSectionLayer layer,
            int sectionX,
            int sectionY,
            int sectionZ,
            GpuBuffer indexBuffer,
            IndexType indexType,
            int firstIndex,
            int indexCount,
            int baseVertex,
            PrimitiveTopology topology) {
    }

    private record StagedKey(GpuBuffer vanillaVertexBuffer, int baseVertex) {
    }

    private record StagedBuffer(GpuBuffer buffer, int vertexCount, PrimitiveTopology topology) {
    }

    private record PendingStaged(StagedVertexBuffer.Draw draw, GpuBuffer buffer, int vertexCount,
                                 PrimitiveTopology topology, int vertexSize) {
    }

    private static volatile GeometryData.VertexLayout activeLayout;
    private static volatile boolean captureEnabled;
    public static final java.util.concurrent.atomic.AtomicInteger DBG_TERRAIN_CALLS = new java.util.concurrent.atomic.AtomicInteger();
    public static final java.util.concurrent.atomic.AtomicInteger DBG_TERRAIN_OFF = new java.util.concurrent.atomic.AtomicInteger();
    public static final java.util.concurrent.atomic.AtomicInteger DBG_TERRAIN_NOINFO = new java.util.concurrent.atomic.AtomicInteger();
    public static final java.util.concurrent.atomic.AtomicInteger DBG_STAGED_CALLS = new java.util.concurrent.atomic.AtomicInteger();
    public static final java.util.concurrent.atomic.AtomicInteger DBG_STAGED_PENDING = new java.util.concurrent.atomic.AtomicInteger();
    public static final java.util.concurrent.atomic.AtomicInteger DBG_RT_CALLS = new java.util.concurrent.atomic.AtomicInteger();
    public static final java.util.concurrent.atomic.AtomicInteger DBG_RT_MISSING = new java.util.concurrent.atomic.AtomicInteger();

    private final static List<RenderTypeDraw> RENDER_TYPE_DRAWS = new ArrayList<>();
    private final static List<TerrainDraw> TERRAIN_DRAWS = new ArrayList<>();
    private final static List<ChunkSectionInfoView> SECTION_INFOS = new ArrayList<>();
    private final static Map<StagedKey, StagedBuffer> STAGED = new ConcurrentHashMap<>();
    private final static List<PendingStaged> PENDING = new ArrayList<>();
    private final static List<GpuBuffer> OWNED_BUFFERS = new ArrayList<>();
    private final static Map<DynamicGpuData.ChunkSectionInfo, ChunkSectionInfoView> INFO_CACHE =
            new IdentityHashMap<>();
    private static final Map<Object, GeometryData.SourceMesh> MESH_SOURCES =
            java.util.Collections.synchronizedMap(new IdentityHashMap<>());

    private static final ThreadLocal<Deque<Map<ChunkSectionLayer, List<GeometryData.QuadCapture>>>>
            INDIGO_COMPILE_CONTEXTS = ThreadLocal.withInitial(ArrayDeque::new);
    public static final java.util.concurrent.atomic.AtomicInteger DBG_COMPILE =
            new java.util.concurrent.atomic.AtomicInteger();
    public static final java.util.concurrent.atomic.AtomicInteger DBG_INDIGO =
            new java.util.concurrent.atomic.AtomicInteger();
    public static final java.util.concurrent.atomic.AtomicInteger DBG_INDIGO_SKIP =
            new java.util.concurrent.atomic.AtomicInteger();
    public static final java.util.concurrent.atomic.AtomicInteger DBG_CONSUME =
            new java.util.concurrent.atomic.AtomicInteger();
    public static final java.util.concurrent.atomic.AtomicInteger DBG_LIGHT_LOG =
            new java.util.concurrent.atomic.AtomicInteger();

    /** Starts collecting Indigo-emitted terrain quads for this SectionCompiler.compile call. */
    public static void beginCompileContext() {
        INDIGO_COMPILE_CONTEXTS.get().push(new EnumMap<>(ChunkSectionLayer.class));
    }

    /** Finishes the current SectionCompiler.compile capture context. */
    public static void endCompileContext() {
        Deque<Map<ChunkSectionLayer, List<GeometryData.QuadCapture>>> stack = INDIGO_COMPILE_CONTEXTS.get();
        if (!stack.isEmpty()) {
            stack.pop();
        }
        if (stack.isEmpty()) {
            INDIGO_COMPILE_CONTEXTS.remove();
        }
    }

    /** Captures one transformed Indigo terrain quad before it reaches SectionBufferBuilder. */
    public static void captureIndigoQuad(QuadView quad, org.joml.Vector3f offset,
                                         QuadInstance instance, int mcEntity) {
        if (quad == null || offset == null || instance == null) {
            return;
        }
        try {
            ChunkSectionLayer layer = quad.chunkLayer();
            if (layer == null) {
                return;
            }
            Deque<Map<ChunkSectionLayer, List<GeometryData.QuadCapture>>> stack = INDIGO_COMPILE_CONTEXTS.get();
            Map<ChunkSectionLayer, List<GeometryData.QuadCapture>> context = stack.peek();
            if (context == null) {
                if (DBG_INDIGO_SKIP.incrementAndGet() <= 8) {
                    CrythstShader.LOGGER.warn("Crythst indigo quad without compile context layer={} thread={}",
                            layer, Thread.currentThread().getName());
                }
                return;
            }
            GeometryData.QuadCapture capture = new GeometryData.QuadCapture();
            float minU = Float.MAX_VALUE, minV = Float.MAX_VALUE;
            float maxU = -Float.MAX_VALUE, maxV = -Float.MAX_VALUE;
            int color = instance.getColor();
            for (int corner = 0; corner < 4; corner++) {
                int p = corner * 3;
                capture.positions[p] = quad.x(corner) + offset.x;
                capture.positions[p + 1] = quad.y(corner) + offset.y;
                capture.positions[p + 2] = quad.z(corner) + offset.z;
                float u = quad.u(corner);
                float v = quad.v(corner);
                int uv = corner * 2;
                capture.uvs[uv] = u;
                capture.uvs[uv + 1] = v;
                minU = Math.min(minU, u);
                minV = Math.min(minV, v);
                maxU = Math.max(maxU, u);
                maxV = Math.max(maxV, v);
                int brightness = instance.getBrightness(corner) & 0xFF;
                int scaled = ARGB.scaleRGB(color, brightness);
                int c = corner * 4;
                capture.colors[c] = ARGB.red(scaled) / 255f;
                capture.colors[c + 1] = ARGB.green(scaled) / 255f;
                capture.colors[c + 2] = ARGB.blue(scaled) / 255f;
                capture.colors[c + 3] = ARGB.alpha(scaled) / 255f;
                int lm = quad.lightmap(corner);
                int light = (lm & 0xFF) | ((lm >>> 8) & 0xFF00);
                int l = corner * 2;
                capture.lights[l] = light & 0xFF;
                capture.lights[l + 1] = (light >> 8) & 0xFF;
                if (corner == 0 && DBG_LIGHT_LOG.incrementAndGet() <= 4) {
                    CrythstShader.LOGGER.info("Crythst indigo light raw=0x{} captured=({},{}) uv=({},{})",
                            Integer.toHexString(lm), (int) capture.lights[l], (int) capture.lights[l + 1],
                            quad.u(corner), quad.v(corner));
                }
            }
            capture.midU = (minU + maxU) * 0.5f;
            capture.midV = (minV + maxV) * 0.5f;
            org.joml.Vector3fc normal = quad.faceNormal();
            float nx = normal == null ? 0f : normal.x();
            float ny = normal == null ? 0f : normal.y();
            float nz = normal == null ? 0f : normal.z();
            float nlen = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
            if (nlen < 1e-6f) {
                net.minecraft.core.Direction face = quad.nominalFace();
                if (face == null) {
                    face = net.minecraft.core.Direction.UP;
                }
                nx = face.getStepX();
                ny = face.getStepY();
                nz = face.getStepZ();
                nlen = 1f;
            }
            capture.nx = nx / nlen;
            capture.ny = ny / nlen;
            capture.nz = nz / nlen;
            float e1x = capture.positions[3] - capture.positions[0];
            float e1y = capture.positions[4] - capture.positions[1];
            float e1z = capture.positions[5] - capture.positions[2];
            float e2x = capture.positions[6] - capture.positions[0];
            float e2y = capture.positions[7] - capture.positions[1];
            float e2z = capture.positions[8] - capture.positions[2];
            float du1 = capture.uvs[2] - capture.uvs[0];
            float dv1 = capture.uvs[3] - capture.uvs[1];
            float du2 = capture.uvs[4] - capture.uvs[0];
            float dv2 = capture.uvs[5] - capture.uvs[1];
            float det = du1 * dv2 - du2 * dv1;
            float tx, ty, tz;
            if (Math.abs(det) > 1e-8f) {
                float inv = 1f / det;
                tx = (e1x * dv2 - e2x * dv1) * inv;
                ty = (e1y * dv2 - e2y * dv1) * inv;
                tz = (e1z * dv2 - e2z * dv1) * inv;
            } else {
                tx = 1f;
                ty = 0f;
                tz = 0f;
            }
            float len = (float) Math.sqrt(tx * tx + ty * ty + tz * tz);
            if (len > 1e-6f) {
                tx /= len;
                ty /= len;
                tz /= len;
            } else {
                tx = 1f;
                ty = 0f;
                tz = 0f;
            }
            float dot = tx * capture.nx + ty * capture.ny + tz * capture.nz;
            tx -= capture.nx * dot;
            ty -= capture.ny * dot;
            tz -= capture.nz * dot;
            len = (float) Math.sqrt(tx * tx + ty * ty + tz * tz);
            if (len > 1e-6f) {
                capture.tx = tx / len;
                capture.ty = ty / len;
                capture.tz = tz / len;
            } else {
                capture.tx = 1f;
                capture.ty = 0f;
                capture.tz = 0f;
            }
            capture.tw = 1f;
            capture.mcEntity = mcEntity;
            context.computeIfAbsent(layer, ignored -> new ArrayList<>()).add(capture);
        } catch (Throwable error) {
            if (DBG_INDIGO_SKIP.incrementAndGet() <= 8) {
                CrythstShader.LOGGER.warn("Crythst indigo capture failed", error);
            }
        }
    }

    /** Takes all Indigo-emitted quads for a layer from the active compile context. */
    public static List<GeometryData.QuadCapture> consumeIndigoQuads(ChunkSectionLayer layer) {
        if (layer == null) {
            return List.of();
        }
        Map<ChunkSectionLayer, List<GeometryData.QuadCapture>> context =
                INDIGO_COMPILE_CONTEXTS.get().peek();
        if (context == null) {
            return List.of();
        }
        List<GeometryData.QuadCapture> quads = context.remove(layer);
        return quads == null ? List.of() : quads;
    }

    public record ChunkSectionInfoView(int x, int y, int z) {
    }

    private record ChunkSectionInfoKey(int x, int y, int z) {
    }

    private static final Map<ChunkSectionInfoKey, ChunkSectionInfoView> INFO_BY_VALUE =
            new ConcurrentHashMap<>();
    private record SectionSliceKey(GpuBuffer buffer, long offset) {
    }
    private static final Map<SectionSliceKey, DynamicGpuData.ChunkSectionInfo> SECTION_BY_SLICE =
            new ConcurrentHashMap<>();

    public static void registerSectionSlice(GpuBufferSlice slice, DynamicGpuData.ChunkSectionInfo info) {
        if (slice == null || slice.buffer() == null || info == null) {
            return;
        }
        SECTION_BY_SLICE.put(new SectionSliceKey(slice.buffer(), slice.offset()), info);
    }

    public static void setActiveLayout(GeometryData.VertexLayout layout, boolean enabled) {
        activeLayout = layout;
        captureEnabled = enabled && layout != null;
    }

    public static GeometryData.VertexLayout activeLayout() {
        return activeLayout;
    }

    public static boolean isEnabled() {
        return captureEnabled && activeLayout != null;
    }

    public static void beginFrame() {
        synchronized (RENDER_TYPE_DRAWS) {
            RENDER_TYPE_DRAWS.clear();
        }
        synchronized (TERRAIN_DRAWS) {
            TERRAIN_DRAWS.clear();
        }
        synchronized (SECTION_INFOS) {
            SECTION_INFOS.clear();
        }
        STAGED.clear();
        PENDING.clear();
        SECTION_BY_SLICE.clear();
        // Close previous frame's per-draw uploads; RenderPearl defers destruction.
        synchronized (OWNED_BUFFERS) {
            for (GpuBuffer buffer : OWNED_BUFFERS) {
                try {
                    buffer.close();
                } catch (RuntimeException ignored) {
                }
            }
            OWNED_BUFFERS.clear();
        }
    }

    public static void registerMeshSource(Object meshData, GeometryData.SourceMesh source) {
        if (meshData != null && source != null) {
            MESH_SOURCES.put(meshData, source);
        }
    }

    public static GeometryData.SourceMesh takeMeshSource(Object meshData) {
        return meshData == null ? null : MESH_SOURCES.remove(meshData);
    }

    public static void tagMeshSource(Object meshData, int sectionX, int sectionY, int sectionZ) {
        if (meshData == null) {
            return;
        }
        GeometryData.SourceMesh source = MESH_SOURCES.get(meshData);
        if (source != null) {
            source.sectionX = sectionX;
            source.sectionY = sectionY;
            source.sectionZ = sectionZ;
        }
    }

    public static void setSectionUpdateOrigin(GeometryData.SourceMesh source, int x, int y, int z) {
        if (source != null) {
            source.sectionX = x;
            source.sectionY = y;
            source.sectionZ = z;
        }
    }

    public static void setLastSectionInfos(List<DynamicGpuData.ChunkSectionInfo> infos) {
        synchronized (SECTION_INFOS) {
            SECTION_INFOS.clear();
            if (infos == null) {
                return;
            }
            for (DynamicGpuData.ChunkSectionInfo info : infos) {
                INFO_BY_VALUE.put(new ChunkSectionInfoKey(info.x(), info.y(), info.z()),
                        new ChunkSectionInfoView(info.x(), info.y(), info.z()));
                SECTION_INFOS.add(new ChunkSectionInfoView(info.x(), info.y(), info.z()));
            }
        }
    }

    public static void captureChunkSectionInfo(DynamicGpuData.ChunkSectionInfo info) {
        if (info == null) {
            return;
        }
        INFO_BY_VALUE.putIfAbsent(new ChunkSectionInfoKey(info.x(), info.y(), info.z()),
                new ChunkSectionInfoView(info.x(), info.y(), info.z()));
    }

    // ---- Staged feature geometry ----------------------------------------

    public static void captureStagedDraws(List<StagedVertexBuffer.Draw> draws) {
        PENDING.clear();
        DBG_STAGED_CALLS.incrementAndGet();
        if (draws != null) { DBG_STAGED_PENDING.addAndGet(draws.size()); }
        if (!isEnabled() || draws == null || draws.isEmpty()) {
            return;
        }
        GeometryData.VertexLayout layout = activeLayout;
        GpuDevice device = RenderSystem.getDevice();
        GeometryData.SourceVertex vertex = new GeometryData.SourceVertex();
        for (StagedVertexBuffer.Draw draw : draws) {
            StagedDrawAccessor access = (StagedDrawAccessor) (Object) draw;
            if (access.crythstVertexCount() <= 0) {
                continue;
            }
            VertexFormat format = access.crythstFormat();
            int vertexSize = format.getVertexSize();
            int vertexCount = access.crythstVertexCount();
            int total = 0;
            List<ByteBuffer> slices = new ArrayList<>();
            for (var slice : access.crythstVertexBufferSlices()) {
                ByteBuffer buffer = slice.byteBuffer().duplicate();
                buffer.position(0);
                buffer.limit(slice.size());
                total += buffer.remaining();
                slices.add(buffer);
            }
            byte[] raw = new byte[total];
            int cursor = 0;
            for (ByteBuffer slice : slices) {
                int len = slice.remaining();
                slice.get(raw, cursor, len);
                cursor += len;
            }
            if (total < vertexCount * vertexSize) {
                continue;
            }
            ByteBuffer out = ByteBuffer.allocateDirect(vertexCount * layout.stride)
                    .order(ByteOrder.nativeOrder());
            ByteBuffer in = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
            VertexFormatElement position = format.getElement("Position");
            VertexFormatElement color = format.getElement("Color");
            VertexFormatElement uv0 = format.getElement("UV0");
            VertexFormatElement uv1 = format.getElement("UV1");
            VertexFormatElement uv2 = format.getElement("UV2");
            VertexFormatElement normal = format.getElement("Normal");
            for (int i = 0; i < vertexCount; i++) {
                int base = i * vertexSize;
                vertex.r = vertex.g = vertex.b = vertex.a = 1f;
                vertex.u = vertex.v0 = 0f;
                vertex.u1x = vertex.u1y = 0f;
                vertex.lightX = vertex.lightY = 240f;
                vertex.nx = vertex.ny = 0f;
                vertex.nz = 1f;
                vertex.tx = 1f;
                vertex.ty = vertex.tz = 0f;
                vertex.tw = 1f;
                vertex.mcEntity = 0f;
                vertex.midU = vertex.midV = 0f;
                if (position != null) {
                    int at = base + position.offset();
                    vertex.x = in.getFloat(at);
                    vertex.y = in.getFloat(at + 4);
                    vertex.z = in.getFloat(at + 8);
                }
                if (color != null) {
                    int at = base + color.offset();
                    vertex.r = (raw[at] & 0xFF) / 255f;
                    vertex.g = (raw[at + 1] & 0xFF) / 255f;
                    vertex.b = (raw[at + 2] & 0xFF) / 255f;
                    vertex.a = (raw[at + 3] & 0xFF) / 255f;
                }
                if (uv0 != null) {
                    int at = base + uv0.offset();
                    vertex.u = in.getFloat(at);
                    vertex.v0 = in.getFloat(at + 4);
                }
                if (uv1 != null) {
                    int at = base + uv1.offset();
                    vertex.u1x = in.getShort(at);
                    vertex.u1y = in.getShort(at + 2);
                }
                if (uv2 != null) {
                    int at = base + uv2.offset();
                    vertex.lightX = in.getShort(at);
                    vertex.lightY = in.getShort(at + 2);
                }
                if (normal != null) {
                    int at = base + normal.offset();
                    vertex.nx = clampUnit(raw[at] / 127f);
                    vertex.ny = clampUnit(raw[at + 1] / 127f);
                    vertex.nz = clampUnit(raw[at + 2] / 127f);
                }
                layout.writeVertex(out, i * layout.stride, vertex);
            }
            out.position(0);
            out.limit(vertexCount * layout.stride);
            try {
                GpuBuffer buffer = device.createBuffer(() -> "Crythst shaderpack feature vertices",
                        GpuBuffer.USAGE_VERTEX, out);
                PENDING.add(new PendingStaged(draw, buffer, vertexCount,
                        access.crythstPrimitiveTopology(), vertexSize));
                synchronized (OWNED_BUFFERS) {
                    OWNED_BUFFERS.add(buffer);
                }
            } catch (Throwable error) {
                CrythstShader.LOGGER.warn("Failed to upload shaderpack feature geometry: {}", error.toString());
                return;
            }
        }
    }

    private static float clampUnit(float v) {
        return Math.max(-1f, Math.min(1f, v));
    }

    public static void finishStagedCapture(GpuBuffer vanillaVertexBuffer) {
        if (vanillaVertexBuffer == null) {
            PENDING.clear();
            return;
        }
        for (PendingStaged pending : PENDING) {
            StagedDrawAccessor access = (StagedDrawAccessor) (Object) pending.draw();
            int baseVertex = pending.vertexSize() <= 0 ? 0 : access.crythstVertexOffset() / pending.vertexSize();
            STAGED.put(new StagedKey(vanillaVertexBuffer, baseVertex),
                    new StagedBuffer(pending.buffer(), pending.vertexCount(), pending.topology()));
        }
        PENDING.clear();
    }

    // ---- RenderType feature draws ---------------------------------------

    public static void captureRenderType(String name, List<PreparedRenderType.Texture> textures,
                                         StagedVertexBuffer.ExecuteInfo info) {
        DBG_RT_CALLS.incrementAndGet();
        if (!isEnabled() || info == null) {
            return;
        }
        StagedBuffer converted = STAGED.get(new StagedKey(info.vertexBuffer(), info.baseVertex()));
        if (converted == null) {
            DBG_RT_MISSING.incrementAndGet();
            return;
        }
        Map<String, TextureRef> refs = new LinkedHashMap<>();
        if (textures != null) {
            for (PreparedRenderType.Texture texture : textures) {
                refs.put(texture.name(), new TextureRef(texture.textureView(), texture.sampler()));
            }
        }
        RenderTypeDraw draw = new RenderTypeDraw(name, converted.buffer(), converted.vertexCount(),
                info.indexBuffer(), info.indexType(), info.firstIndex(), info.indexCount(),
                info.baseVertex(), info.topology(), refs, isTranslucent(name));
        synchronized (RENDER_TYPE_DRAWS) {
            RENDER_TYPE_DRAWS.add(draw);
        }
    }

    private static boolean isTranslucent(String name) {
        String lower = name == null ? "" : name.toLowerCase(java.util.Locale.ROOT);
        return lower.contains("translucent") || lower.contains("glass") || lower.contains("water");
    }

    // ---- Terrain draws ---------------------------------------------------

    public static void captureTerrainDraw(ChunkSectionLayer layer,
                                          DynamicGpuData.ChunkSectionInfo info,
                                          GpuBufferSlice customIndexBuffer,
                                          GpuBuffer defaultIndexBuffer,
                                          IndexType indexType,
                                          int firstIndex, int indexCount, int baseVertex) {
        if (!isEnabled() || info == null || indexCount <= 0) {
            return;
        }
        GpuBuffer indexBuffer = customIndexBuffer != null ? customIndexBuffer.buffer() : defaultIndexBuffer;
        if (indexBuffer == null) {
            return;
        }
        TerrainDraw draw = new TerrainDraw(layer, info.x(), info.y(), info.z(), indexBuffer,
                indexType, firstIndex, indexCount, baseVertex, PrimitiveTopology.QUADS);
        synchronized (TERRAIN_DRAWS) {
            TERRAIN_DRAWS.add(draw);
        }
    }

    public static void captureTerrainGroupDraw(ChunkSectionLayer layer,
                                               GpuBufferSlice vertexBuffer,
                                               GpuBufferSlice customIndexBuffer,
                                               IndexType groupIndexType,
                                               RenderPass.Draw<GpuBufferSlice[]> draw,
                                               GpuBufferSlice[] sectionUbos,
                                               GpuBufferSlice[] chunkSectionInfos,
                                               GpuBuffer defaultIndexBuffer,
                                               IndexType defaultIndexType) {
        DBG_TERRAIN_CALLS.incrementAndGet();
        if (!isEnabled()) { DBG_TERRAIN_OFF.incrementAndGet(); }
        if (!isEnabled() || draw == null || draw.indexCount() <= 0) {
            return;
        }
        // Resolve which section uniform this draw uses without uploading anything.
        final GpuBufferSlice[] capturedSlice = new GpuBufferSlice[1];
        RenderPass.UniformUploader recorder = new RenderPass.UniformUploader() {
            @Override
            public void setUniform(String name, GpuBufferSlice buffer) {
                if ("ChunkSection".equals(name)) {
                    capturedSlice[0] = buffer;
                }
            }

            @Override
            public void pushConstants(ByteBuffer buffer) {
            }
        };
        if (draw.uniformUploaderConsumer() != null) {
            try {
                draw.uniformUploaderConsumer().accept(sectionUbos, recorder);
            } catch (Throwable ignored) {
            }
        }
        DynamicGpuData.ChunkSectionInfo info = null;
        GpuBufferSlice slice = capturedSlice[0];
        if (slice != null && slice.buffer() != null) {
            info = SECTION_BY_SLICE.get(new SectionSliceKey(slice.buffer(), slice.offset()));
        }
        if (info == null) {
            // Fallback: decode directly if the section UBO happens to be mappable.
            info = decodeSectionInfo(slice);
        }
        if (info == null) { DBG_TERRAIN_NOINFO.incrementAndGet(); }
        if (info != null) {
            IndexType type = groupIndexType != null ? groupIndexType : defaultIndexType;
            captureTerrainDraw(layer, info, customIndexBuffer,
                    customIndexBuffer != null ? null : defaultIndexBuffer,
                    type, draw.firstIndex(), draw.indexCount(), draw.baseVertex());
        }
    }

    private static DynamicGpuData.ChunkSectionInfo decodeSectionInfo(GpuBufferSlice slice) {
        if (slice == null || slice.buffer() == null) {
            return null;
        }
        try {
            if ((slice.buffer().usage() & GpuBuffer.USAGE_MAP_READ) == 0) {
                return null;
            }
            try (GpuBufferSlice.MappedView view = slice.map(true, false)) {
                ByteBuffer data = view.data();
                int x = data.getInt(0);
                int y = data.getInt(4);
                int z = data.getInt(8);
                return new DynamicGpuData.ChunkSectionInfo(x, y, z, data.getFloat(12), 0, 0);
            }
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static List<RenderTypeDraw> renderTypeDraws() {
        synchronized (RENDER_TYPE_DRAWS) {
            return List.copyOf(RENDER_TYPE_DRAWS);
        }
    }

    public static List<TerrainDraw> terrainDraws() {
        synchronized (TERRAIN_DRAWS) {
            return List.copyOf(TERRAIN_DRAWS);
        }
    }

    /** Releases frame buffers after the geometry pass has been recorded. */
    public static void endFrame() {
        synchronized (RENDER_TYPE_DRAWS) {
            RENDER_TYPE_DRAWS.clear();
        }
        synchronized (TERRAIN_DRAWS) {
            TERRAIN_DRAWS.clear();
        }
        STAGED.clear();
    }
}
