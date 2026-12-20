package io.mikaple.crythst.shader.render;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import io.mikaple.crythst.shader.compile.StageMetadata;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Shared geometry representation and vertex-layout lowering for legacy
 * shaderpack vertex programs.
 *
 * <p>Vanilla terrain and feature geometry is captured in a compact CPU form
 * (section-local positions, colour, UV, lightmap, normal, tangent and block
 * id) and lowered on upload into whichever interleaved vertex layout the
 * active pack's vertex shaders expect ({@code vaPosition}, {@code gl_Vertex},
 * {@code mc_Entity}, ...).</p>
 */
public final class GeometryData {
    private GeometryData() {
    }

    public enum Semantic {
        POSITION, COLOR, UV0, UV1_F, UV2_F, UV1_I, UV2_I, NORMAL, TANGENT,
        ENTITY, MID_TEX, MID_BLOCK, ZERO, CUSTOM
    }

    public static Semantic semanticFor(String name) {
        String lower = name == null ? "" : name.toLowerCase(Locale.ROOT);
        return switch (lower) {
            case "vaposition", "gl_vertex", "position", "inposition" -> Semantic.POSITION;
            case "vacolor", "gl_color", "color", "incolor" -> Semantic.COLOR;
            case "vauv0", "uv0", "texcoord0", "inuv0" -> Semantic.UV0;
            case "vauv1" -> Semantic.UV1_I;
            case "vauv2" -> Semantic.UV2_I;
            case "gl_multitexcoord1", "__crythst_uv2f" -> Semantic.UV2_F;
            case "gl_multitexcoord2", "uv1" -> Semantic.UV1_F;
            case "vanormal", "gl_normal", "normal", "inormal" -> Semantic.NORMAL;
            case "at_tangent", "tangent" -> Semantic.TANGENT;
            case "mc_entity" -> Semantic.ENTITY;
            case "mc_midtexcoord" -> Semantic.MID_TEX;
            case "at_midblock" -> Semantic.MID_BLOCK;
            default -> Semantic.CUSTOM;
        };
    }

    public static GpuFormat formatForType(String typeName, int[] componentsOut) {
        String t = typeName == null ? "float" : typeName.trim();
        int components = 1;
        boolean signed = false;
        boolean integer = false;
        String lower = t.toLowerCase(java.util.Locale.ROOT);
        String base = lower;
        int digitsAt = lower.length();
        while (digitsAt > 0 && Character.isDigit(lower.charAt(digitsAt - 1))) {
            digitsAt--;
        }
        if (digitsAt < lower.length()) {
            base = lower.substring(0, digitsAt);
            try {
                components = Integer.parseInt(lower.substring(digitsAt));
            } catch (NumberFormatException ignored) {
                components = 1;
            }
        }
        switch (base) {
            case "int", "ivec" -> {
                signed = true;
                integer = true;
            }
            case "uint", "uvec" -> {
                integer = true;
            }
            case "bool", "bvec" -> {
                signed = true;
                integer = true;
            }
            case "float", "double", "vec", "dvec" -> {
            }
            default -> {
                // Unknown type names fall back to float scalars/vectors.
            }
        }
        components = Math.max(1, Math.min(4, components));
        if (componentsOut != null) {
            componentsOut[0] = components;
        }
        if (integer) {
            GpuFormat[] formats = signed
                    ? new GpuFormat[]{GpuFormat.R32_SINT, GpuFormat.R32_SINT, GpuFormat.RG32_SINT, GpuFormat.RGB32_SINT, GpuFormat.RGBA32_SINT}
                    : new GpuFormat[]{GpuFormat.R32_UINT, GpuFormat.R32_UINT, GpuFormat.RG32_UINT, GpuFormat.RGB32_UINT, GpuFormat.RGBA32_UINT};
            return formats[components];
        }
        return switch (components) {
            case 1 -> GpuFormat.R32_FLOAT;
            case 2 -> GpuFormat.RG32_FLOAT;
            case 3 -> GpuFormat.RGB32_FLOAT;
            default -> GpuFormat.RGBA32_FLOAT;
        };
    }

    public static final class VertexLayout {
        private static final AtomicInteger NEXT_ID = new AtomicInteger(1);

        public final int id = NEXT_ID.getAndIncrement();
        public final int stride;
        private final Map<Semantic, Slot> slots = new EnumMap<>(Semantic.class);
        private final Map<String, Slot> customSlots = new LinkedHashMap<>();

        public record Slot(Semantic semantic, int offset, GpuFormat format, int components) {
        }

        private VertexLayout(int stride, Map<Semantic, Slot> slots, Map<String, Slot> customSlots) {
            this.stride = stride;
            this.slots.putAll(slots);
            this.customSlots.putAll(customSlots);
        }

        public static VertexLayout build(List<StageMetadata> vertexStages) {
            Map<Semantic, List<InputRequirement>> requirements = new EnumMap<>(Semantic.class);
            Map<String, List<InputRequirement>> customRequirements = new LinkedHashMap<>();
            for (StageMetadata metadata : vertexStages) {
                if (metadata == null) {
                    continue;
                }
                for (StageMetadata.InterfaceInfo info : metadata.inputs()) {
                    if (info.builtin() != null || info.location() < 0 || info.name() == null
                            || info.name().isBlank() || info.typeName().startsWith("mat")) {
                        continue;
                    }
                    Semantic semantic = semanticFor(info.name());
                    InputRequirement req = new InputRequirement(info.name(), info.typeName());
                    if (semantic == Semantic.CUSTOM) {
                        customRequirements.computeIfAbsent(info.name(), ignored -> new ArrayList<>()).add(req);
                    } else {
                        requirements.computeIfAbsent(semantic, ignored -> new ArrayList<>()).add(req);
                    }
                }
            }
            int offset = 0;
            Map<Semantic, Slot> slots = new EnumMap<>(Semantic.class);
            Map<String, Slot> customSlots = new LinkedHashMap<>();
            List<Semantic> order = new ArrayList<>(requirements.keySet());
            order.sort(Comparator.comparingInt(Enum::ordinal));
            for (Semantic semantic : order) {
                List<InputRequirement> reqs = requirements.get(semantic);
                int components = 1;
                boolean integer = false;
                boolean unsigned = false;
                for (InputRequirement req : reqs) {
                    int[] c = new int[1];
                    GpuFormat fmt = formatForType(req.type, c);
                    components = Math.max(components, c[0]);
                    if (fmt.componentType() == GpuFormat.ComponentType.SINT_32) {
                        integer = true;
                    }
                    if (fmt.componentType() == GpuFormat.ComponentType.UINT_32) {
                        integer = true;
                        unsigned = true;
                    }
                }
                GpuFormat format;
                if (integer) {
                    if (unsigned) {
                        format = new GpuFormat[]{GpuFormat.R32_UINT, GpuFormat.R32_UINT, GpuFormat.RG32_UINT, GpuFormat.RGB32_UINT, GpuFormat.RGBA32_UINT}[components];
                    } else {
                        format = new GpuFormat[]{GpuFormat.R32_SINT, GpuFormat.R32_SINT, GpuFormat.RG32_SINT, GpuFormat.RGB32_SINT, GpuFormat.RGBA32_SINT}[components];
                    }
                } else {
                    format = new GpuFormat[]{GpuFormat.R32_FLOAT, GpuFormat.R32_FLOAT, GpuFormat.RG32_FLOAT, GpuFormat.RGB32_FLOAT, GpuFormat.RGBA32_FLOAT}[components];
                }
                offset = align(offset, format.byteAlignment());
                slots.put(semantic, new Slot(semantic, offset, format, format.componentCount()));
                offset += format.blockSize();
            }
            for (Map.Entry<String, List<InputRequirement>> entry : customRequirements.entrySet()) {
                int components = 1;
                boolean integer = false;
                boolean unsigned = false;
                for (InputRequirement req : entry.getValue()) {
                    int[] c = new int[1];
                    GpuFormat fmt = formatForType(req.type, c);
                    components = Math.max(components, c[0]);
                    if (fmt.componentType() == GpuFormat.ComponentType.SINT_32) {
                        integer = true;
                    }
                    if (fmt.componentType() == GpuFormat.ComponentType.UINT_32) {
                        integer = true;
                        unsigned = true;
                    }
                }
                GpuFormat chosen;
                if (integer) {
                    chosen = unsigned
                            ? new GpuFormat[]{GpuFormat.R32_UINT, GpuFormat.R32_UINT, GpuFormat.RG32_UINT, GpuFormat.RGB32_UINT, GpuFormat.RGBA32_UINT}[components]
                            : new GpuFormat[]{GpuFormat.R32_SINT, GpuFormat.R32_SINT, GpuFormat.RG32_SINT, GpuFormat.RGB32_SINT, GpuFormat.RGBA32_SINT}[components];
                } else {
                    chosen = new GpuFormat[]{GpuFormat.R32_FLOAT, GpuFormat.R32_FLOAT, GpuFormat.RG32_FLOAT, GpuFormat.RGB32_FLOAT, GpuFormat.RGBA32_FLOAT}[components];
                }
                offset = align(offset, chosen.byteAlignment());
                customSlots.put(entry.getKey(), new Slot(Semantic.CUSTOM, offset, chosen, chosen.componentCount()));
                offset += chosen.blockSize();
            }
            int stride = Math.max(4, align(offset, 4));
            return new VertexLayout(stride, slots, customSlots);
        }

        public List<CompiledRenderPipeline.CreateInfo.AttribBinding> bindingsFor(StageMetadata metadata) {
            List<CompiledRenderPipeline.CreateInfo.AttribBinding> result = new ArrayList<>();
            if (metadata == null) {
                return result;
            }
            for (StageMetadata.InterfaceInfo info : metadata.inputs()) {
                if (info.builtin() != null || info.location() < 0 || info.name() == null
                        || info.name().isBlank() || info.typeName().startsWith("mat")) {
                    continue;
                }
                Semantic semantic = semanticFor(info.name());
                Slot slot = semantic == Semantic.CUSTOM ? customSlots.get(info.name()) : slots.get(semantic);
                if (slot == null || !compatible(info.typeName(), slot)) {
                    return List.of();
                }
                result.add(new CompiledRenderPipeline.CreateInfo.AttribBinding(
                        0, info.location(), slot.offset(), slot.format()));
            }
            return result;
        }

        private static boolean compatible(String typeName, Slot slot) {
            int[] c = new int[1];
            GpuFormat required = formatForType(typeName, c);
            boolean inputInt = required.componentType() == GpuFormat.ComponentType.SINT_32
                    || required.componentType() == GpuFormat.ComponentType.UINT_32;
            boolean slotInt = slot.format().componentType() == GpuFormat.ComponentType.SINT_32
                    || slot.format().componentType() == GpuFormat.ComponentType.UINT_32;
            if (inputInt != slotInt) {
                return false;
            }
            return c[0] <= slot.format().componentCount();
        }

        public void writeVertex(ByteBuffer out, int offset, SourceVertex v) {
            for (Slot slot : slots.values()) {
                writeSlot(out, offset + slot.offset(), slot, v);
            }
            for (Slot slot : customSlots.values()) {
                writeSlot(out, offset + slot.offset(), slot, v);
            }
        }

        private static void writeSlot(ByteBuffer out, int at, Slot slot, SourceVertex v) {
            boolean integer = slot.format().componentType() == GpuFormat.ComponentType.SINT_32
                    || slot.format().componentType() == GpuFormat.ComponentType.UINT_32;
            float[] f = new float[4];
            int[] i = new int[4];
            switch (slot.semantic()) {
                case POSITION -> {
                    f[0] = v.x;
                    f[1] = v.y;
                    f[2] = v.z;
                    f[3] = 1f;
                }
                case COLOR -> {
                    f[0] = v.r;
                    f[1] = v.g;
                    f[2] = v.b;
                    f[3] = v.a;
                }
                case UV0 -> {
                    f[0] = v.u;
                    f[1] = v.v0;
                }
                case UV1_F -> {
                    f[0] = v.u1x;
                    f[1] = v.u1y;
                    f[3] = 1f;
                }
                case UV2_F -> {
                    f[0] = v.lightX;
                    f[1] = v.lightY;
                    f[3] = 1f;
                }
                case UV1_I -> {
                    i[0] = (int) v.u1x;
                    i[1] = (int) v.u1y;
                }
                case UV2_I -> {
                    i[0] = (int) Math.round(v.lightX);
                    i[1] = (int) Math.round(v.lightY);
                }
                case NORMAL -> {
                    f[0] = v.nx;
                    f[1] = v.ny;
                    f[2] = v.nz;
                }
                case TANGENT -> {
                    f[0] = v.tx;
                    f[1] = v.ty;
                    f[2] = v.tz;
                    f[3] = v.tw;
                }
                case ENTITY -> {
                    f[0] = v.mcEntity;
                    f[3] = 1f;
                }
                case MID_TEX -> {
                    f[0] = v.midU;
                    f[1] = v.midV;
                }
                case MID_BLOCK -> {
                    f[0] = v.midBlockX;
                    f[1] = v.midBlockY;
                    f[2] = v.midBlockZ;
                    f[3] = v.midBlockW;
                }
                default -> {
                }
            }
            int components = slot.components();
            for (int c = 0; c < components; c++) {
                int at2 = at + c * 4;
                if (integer || slot.format().componentType() == GpuFormat.ComponentType.UINT_32) {
                    out.putInt(at2, i[c]);
                } else {
                    out.putFloat(at2, f[c]);
                }
            }
        }
    }

    private record InputRequirement(String name, String type) {
    }

    private static int align(int value, int alignment) {
        return (value + alignment - 1) / alignment * alignment;
    }

    public static final class SourceVertex {
        public float x, y, z;
        public float r = 1, g = 1, b = 1, a = 1;
        public float u, v0;
        public float u1x, u1y;
        public float lightX = 240, lightY = 240;
        public float nx, ny, nz;
        public float tx = 1, ty, tz, tw = 1;
        public float mcEntity;
        public float midU, midV;
        public float midBlockX, midBlockY, midBlockZ, midBlockW;
    }

    public static final class SourceMesh {
        public static final int STRIDE = 52;
        public final byte[] data;
        public final int vertexCount;
        public int sectionX, sectionY, sectionZ;
        public ChunkSectionLayer layer;

        private SourceMesh(byte[] data, int vertexCount) {
            this.data = data;
            this.vertexCount = vertexCount;
        }

        public void decode(int vertex, SourceVertex out) {
            int at = vertex * STRIDE;
            out.x = readFloat(at);
            out.y = readFloat(at + 4);
            out.z = readFloat(at + 8);
            out.u = readFloat(at + 12);
            out.v0 = readFloat(at + 16);
            out.midU = readFloat(at + 20);
            out.midV = readFloat(at + 24);
            out.lightX = readFloat(at + 28);
            out.lightY = readFloat(at + 32);
            out.r = (data[at + 36] & 0xFF) / 255f;
            out.g = (data[at + 37] & 0xFF) / 255f;
            out.b = (data[at + 38] & 0xFF) / 255f;
            out.a = (data[at + 39] & 0xFF) / 255f;
            out.nx = data[at + 40] / 127f;
            out.ny = data[at + 41] / 127f;
            out.nz = data[at + 42] / 127f;
            out.tx = data[at + 44] / 127f;
            out.ty = data[at + 45] / 127f;
            out.tz = data[at + 46] / 127f;
            out.tw = (data[at + 47] & 0xFF) >= 128 ? -1f : 1f;
            out.mcEntity = readFloat(at + 48);
            out.u1x = 0;
            out.u1y = 0;
            out.midBlockX = out.midBlockY = out.midBlockZ = out.midBlockW = 0;
        }

        public ByteBuffer encode(VertexLayout layout) {
            int size = vertexCount * layout.stride;
            ByteBuffer out = ByteBuffer.allocateDirect(Math.max(layout.stride, size))
                    .order(ByteOrder.nativeOrder());
            SourceVertex vertex = new SourceVertex();
            for (int i = 0; i < vertexCount; i++) {
                decode(i, vertex);
                layout.writeVertex(out, i * layout.stride, vertex);
            }
            out.position(0);
            out.limit(vertexCount * layout.stride);
            return out;
        }

        private float readFloat(int at) {
            int bits = (data[at] & 0xFF) | ((data[at + 1] & 0xFF) << 8)
                    | ((data[at + 2] & 0xFF) << 16) | ((data[at + 3] & 0xFF) << 24);
            return Float.intBitsToFloat(bits);
        }

        public static SourceMesh fromQuads(List<QuadCapture> quads, ChunkSectionLayer layer) {
            int vertexCount = quads.size() * 4;
            byte[] data = new byte[vertexCount * STRIDE];
            SourceVertex vertex = new SourceVertex();
            int index = 0;
            for (QuadCapture quad : quads) {
                for (int corner = 0; corner < 4; corner++) {
                    quad.fill(corner, vertex);
                    int at = (index++) * STRIDE;
                    putFloat(data, at, vertex.x);
                    putFloat(data, at + 4, vertex.y);
                    putFloat(data, at + 8, vertex.z);
                    putFloat(data, at + 12, vertex.u);
                    putFloat(data, at + 16, vertex.v0);
                    putFloat(data, at + 20, vertex.midU);
                    putFloat(data, at + 24, vertex.midV);
                    putFloat(data, at + 28, vertex.lightX);
                    putFloat(data, at + 32, vertex.lightY);
                    data[at + 36] = (byte) Math.round(Math.max(0, Math.min(1, vertex.r)) * 255f);
                    data[at + 37] = (byte) Math.round(Math.max(0, Math.min(1, vertex.g)) * 255f);
                    data[at + 38] = (byte) Math.round(Math.max(0, Math.min(1, vertex.b)) * 255f);
                    data[at + 39] = (byte) Math.round(Math.max(0, Math.min(1, vertex.a)) * 255f);
                    data[at + 40] = (byte) Math.round(Math.max(-1, Math.min(1, vertex.nx)) * 127f);
                    data[at + 41] = (byte) Math.round(Math.max(-1, Math.min(1, vertex.ny)) * 127f);
                    data[at + 42] = (byte) Math.round(Math.max(-1, Math.min(1, vertex.nz)) * 127f);
                    data[at + 43] = 0;
                    data[at + 44] = (byte) Math.round(Math.max(-1, Math.min(1, vertex.tx)) * 127f);
                    data[at + 45] = (byte) Math.round(Math.max(-1, Math.min(1, vertex.ty)) * 127f);
                    data[at + 46] = (byte) Math.round(Math.max(-1, Math.min(1, vertex.tz)) * 127f);
                    data[at + 47] = (byte) (vertex.tw < 0 ? 128 : 0);
                    putFloat(data, at + 48, vertex.mcEntity);
                }
            }
            SourceMesh mesh = new SourceMesh(data, vertexCount);
            mesh.layer = layer;
            return mesh;
        }

        private static void putFloat(byte[] data, int at, float value) {
            int bits = Float.floatToIntBits(value);
            data[at] = (byte) bits;
            data[at + 1] = (byte) (bits >> 8);
            data[at + 2] = (byte) (bits >> 16);
            data[at + 3] = (byte) (bits >> 24);
        }
    }

    public static final class QuadCapture {
        public final float[] positions = new float[12];
        public final float[] uvs = new float[8];
        public final float[] colors = new float[16];
        public final float[] lights = new float[8];
        public float nx, ny, nz;
        public float tx = 1, ty, tz, tw = 1;
        public float midU, midV;
        public float mcEntity;

        public void fill(int corner, SourceVertex out) {
            int p = corner * 3;
            int uv = corner * 2;
            int c = corner * 4;
            int l = corner * 2;
            out.x = positions[p];
            out.y = positions[p + 1];
            out.z = positions[p + 2];
            out.u = uvs[uv];
            out.v0 = uvs[uv + 1];
            out.midU = midU;
            out.midV = midV;
            out.r = colors[c];
            out.g = colors[c + 1];
            out.b = colors[c + 2];
            out.a = colors[c + 3];
            out.lightX = lights[l];
            out.lightY = lights[l + 1];
            out.nx = nx;
            out.ny = ny;
            out.nz = nz;
            out.tx = tx;
            out.ty = ty;
            out.tz = tz;
            out.tw = tw;
            out.mcEntity = mcEntity;
            out.u1x = 0;
            out.u1y = 0;
            out.midBlockX = out.midBlockY = out.midBlockZ = out.midBlockW = 0;
        }
    }

    public static final class TerrainGeometry {
        public final SourceMesh source;
        private VertexLayout layout;
        private GpuBuffer buffer;
        private boolean closed;

        public TerrainGeometry(SourceMesh source) {
            this.source = source;
        }

        public GpuBuffer ensureGpu(GpuDevice device, VertexLayout activeLayout) {
            if (closed || activeLayout == null) {
                return null;
            }
            if (buffer != null && layout == activeLayout) {
                return buffer;
            }
            if (buffer != null) {
                buffer.close();
                buffer = null;
            }
            ByteBuffer encoded = source.encode(activeLayout);
            buffer = device.createBuffer(() -> "Crythst shaderpack terrain vertices",
                    GpuBuffer.USAGE_VERTEX, encoded);
            layout = activeLayout;
            return buffer;
        }

        public void close() {
            closed = true;
            if (buffer != null) {
                buffer.close();
                buffer = null;
            }
        }
    }

    private static final Map<Long, Map<Integer, TerrainGeometry>> TERRAIN = new ConcurrentHashMap<>();

    public static void registerTerrainGeometry(SourceMesh source) {
        if (source == null) {
            return;
        }
        long key = sectionKey(source.sectionX, source.sectionY, source.sectionZ);
        Map<Integer, TerrainGeometry> map = TERRAIN.computeIfAbsent(key,
                ignored -> new ConcurrentHashMap<>());
        TerrainGeometry previous = map.put(source.layer.ordinal(), new TerrainGeometry(source));
        if (previous != null) {
            previous.close();
        }
    }

    private static long sectionKey(int x, int y, int z) {
        long sx = x >> 4;
        long sy = y >> 4;
        long sz = z >> 4;
        return (sx & 0x3FFFFFL) << 42 | (sz & 0x3FFFFFL) << 20 | (sy & 0xFFFFFL);
    }

    public static String debugTerrainKeys() {
        return TERRAIN.keySet().toString();
    }

    public static TerrainGeometry terrainGeometry(int sectionOriginX, int sectionOriginY,
                                                  int sectionOriginZ, ChunkSectionLayer layer) {
        Map<Integer, TerrainGeometry> map = TERRAIN.get(sectionKey(sectionOriginX,
                sectionOriginY, sectionOriginZ));
        return map == null ? null : map.get(layer.ordinal());
    }

    public static void unregisterTerrainGeometry(SourceMesh source) {
        if (source == null) {
            return;
        }
        long key = sectionKey(source.sectionX, source.sectionY, source.sectionZ);
        Map<Integer, TerrainGeometry> map = TERRAIN.get(key);
        if (map != null) {
            map.computeIfPresent(source.layer.ordinal(), (k, g) -> {
                if (g.source == source) {
                    g.close();
                    return null;
                }
                return g;
            });
            if (map.isEmpty()) {
                TERRAIN.remove(key);
            }
        }
    }
}
