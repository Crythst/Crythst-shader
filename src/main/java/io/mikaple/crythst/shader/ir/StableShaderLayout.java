package io.mikaple.crythst.shader.ir;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Stage-independent std140 layout and descriptor binding assignment for the
 * legacy shaderpack ABI.
 *
 * <p>Vertex and fragment stages of an Iris program are compiled separately,
 * but a Vulkan graphics pipeline shares one descriptor set between them.
 * Assigning bindings and packed-uniform offsets purely from stage-local
 * declaration order makes the same uniform land at different offsets (and
 * sampler names at different bindings) in the vertex and fragment modules.
 * This class derives offsets and bindings deterministically from the uniform
 * name so both stages agree on a single layout, matching Iris' shared uniform
 * block behaviour.</p>
 */
public final class StableShaderLayout {
    public static final String PACKED_UNIFORM_NAME = "CrythstUniforms";
    public static final int PACKED_UNIFORM_BINDING = 0;
    private static final int SAMPLE_BINDING_BASE = 64;
    private static final int UNKNOWN_SAMPLER_BASE = 160;
    private static final int UNKNOWN_SAMPLER_SLOTS = 96;

    private static final Map<String, IrType> KNOWN_UNIFORMS = new LinkedHashMap<>();
    private static final Map<String, Integer> KNOWN_UNIFORM_OFFSETS = new LinkedHashMap<>();
    private static final int KNOWN_UNIFORM_SIZE;
    private static final Map<String, Integer> KNOWN_SAMPLERS = new LinkedHashMap<>();
    private static final int MAX_SAMPLER_BINDING;

    static {
        // Matrices
        put("gl_ModelViewMatrix", IrType.MAT4);
        put("gl_ModelViewProjectionMatrix", IrType.MAT4);
        put("gl_ProjectionMatrix", IrType.MAT4);
        put("gl_NormalMatrix", IrType.MAT3);
        put("gl_TextureMatrix", IrType.array(IrType.MAT4, 8));
        put("modelViewMatrix", IrType.MAT4);
        put("modelViewMatrixInverse", IrType.MAT4);
        put("projectionMatrix", IrType.MAT4);
        put("projectionMatrixInverse", IrType.MAT4);
        put("gbufferModelView", IrType.MAT4);
        put("gbufferModelViewInverse", IrType.MAT4);
        put("gbufferProjection", IrType.MAT4);
        put("gbufferProjectionInverse", IrType.MAT4);
        put("gbufferPreviousModelView", IrType.MAT4);
        put("gbufferPreviousModelViewInverse", IrType.MAT4);
        put("gbufferPreviousProjection", IrType.MAT4);
        put("gbufferPreviousProjectionInverse", IrType.MAT4);
        put("gbufferModelViewProjection", IrType.MAT4);
        put("previousModelViewMatrix", IrType.MAT4);
        put("previousProjectionMatrix", IrType.MAT4);
        put("shadowModelView", IrType.MAT4);
        put("shadowModelViewInverse", IrType.MAT4);
        put("shadowProjection", IrType.MAT4);
        put("shadowProjectionInverse", IrType.MAT4);
        put("shadowModelViewProjection", IrType.MAT4);
        put("dhProjection", IrType.MAT4);
        put("dhProjectionInverse", IrType.MAT4);
        put("dhPreviousProjection", IrType.MAT4);
        put("dhPreviousProjectionInverse", IrType.MAT4);
        put("dhShadowProjection", IrType.MAT4);
        put("dhShadowModelView", IrType.MAT4);
        put("dhShadowProjectionInverse", IrType.MAT4);
        put("shadowModelViewProj0", IrType.MAT4);
        put("shadowModelViewProj1", IrType.MAT4);
        put("shadowModelViewProj2", IrType.MAT4);
        put("shadowModelViewProj3", IrType.MAT4);

        // Vec4
        put("gl_FogColor", IrType.FLOAT4);
        put("fogColor", IrType.FLOAT4);
        put("entityColor", IrType.FLOAT4);
        put("spriteBounds", IrType.FLOAT4);
        put("lodProjection0", IrType.FLOAT4);

        // Vec3
        put("cameraPosition", IrType.FLOAT3);
        put("previousCameraPosition", IrType.FLOAT3);
        put("cameraPositionFract", IrType.FLOAT3);
        put("cameraPositionToPrevious", IrType.FLOAT3);
        put("cameraMovement", IrType.FLOAT3);
        put("chunkOffset", IrType.FLOAT3);
        put("sunPosition", IrType.FLOAT3);
        put("moonPosition", IrType.FLOAT3);
        put("upPosition", IrType.FLOAT3);
        put("shadowLightPosition", IrType.FLOAT3);
        put("fogColorVec3", IrType.FLOAT3);
        put("skyColor", IrType.FLOAT3);
        put("sunColor", IrType.FLOAT3);
        put("moonColor", IrType.FLOAT3);
        put("sunDirection", IrType.FLOAT3);
        put("shadowDirection", IrType.FLOAT3);
        put("light_dir", IrType.FLOAT3);
        put("shadowLightDirection", IrType.FLOAT3);
        put("voxelOrigin", IrType.FLOAT3);
        put("voxelOffset", IrType.FLOAT3);
        put("voxelMovement", IrType.FLOAT3);

        // Vec2
        put("screenSize", IrType.FLOAT2);
        put("pixelSize", IrType.FLOAT2);
        put("viewSize", IrType.FLOAT2);
        put("atlasSize", IrType.FLOAT2);
        put("taaJitter", IrType.FLOAT2);
        put("taaOffset", IrType.FLOAT2);
        put("taa_offset", IrType.FLOAT2);
        put("taa_jitter", IrType.FLOAT2);
        put("texelSize", IrType.FLOAT2);
        put("jitterRaw", IrType.FLOAT2);
        put("ssbResolution", IrType.FLOAT2);
        put("view_res", IrType.FLOAT2);
        put("view_pixel_size", IrType.FLOAT2);
        put("lodProjectionInverse0", IrType.FLOAT2);
        put("lodPreviousProjection0", IrType.FLOAT2);

        // Ints
        put("frameCounter", IrType.INT);
        put("worldTime", IrType.INT);
        put("worldDay", IrType.INT);
        put("moonPhase", IrType.INT);
        put("isEyeInWater", IrType.INT);
        put("hideGUI", IrType.INT);
        put("hideGui", IrType.INT);
        put("heldItemId", IrType.INT);
        put("heldBlockLightValue", IrType.INT);
        put("heldItemId2", IrType.INT);
        put("heldBlockLightValue2", IrType.INT);
        put("entityId", IrType.INT);
        put("blockEntityId", IrType.INT);
        put("currentRenderedItemId", IrType.INT);
        put("fogMode", IrType.INT);
        put("renderStage", IrType.INT);
        put("dhRenderDistance", IrType.INT);
        put("dhMaterialId", IrType.INT);
        put("eyeBrightness", IrType.INT2);
        put("eyeBrightnessSmooth", IrType.INT2);
        put("gl_Fog", IrType.FLOAT);

        // Floats
        for (String name : List.of(
                "viewWidth", "viewHeight", "screenWidth", "screenHeight", "aspectRatio",
                "near", "far", "frameTime", "frameTimeCounter", "sunAngle", "shadowAngle",
                "rainStrength", "wetness", "eyeAltitude", "renderScale", "thunderStrength",
                "nightVision", "blindness", "screenBrightness", "fogDensity", "fogStart",
                "fogEnd", "centerDepthSmooth", "darknessFactor", "darknessLightFactor",
                "dhNearPlane", "dhFarPlane", "alphaTestRef", "spreadAngle", "rainyMieBeta",
                "renderDistance", "cloudTime", "shadowMapResolution", "shadowDistance",
                "fov", "worldTimeFloat", "timeOfDay", "dayTime", "realTimeDelta",
                "frameTimeDelta")) {
            put(name, IrType.FLOAT);
        }

        List<String> sortedUniforms = new ArrayList<>(KNOWN_UNIFORMS.keySet());
        sortedUniforms.sort(Comparator.naturalOrder());
        int offset = 0;
        for (String name : sortedUniforms) {
            IrType type = KNOWN_UNIFORMS.get(name);
            int align = Math.max(4, Std140Layout.alignOf(type));
            offset = Std140Layout.roundUp(offset, align);
            KNOWN_UNIFORM_OFFSETS.put(name, offset);
            offset += Std140Layout.sizeOf(type);
        }
        KNOWN_UNIFORM_SIZE = Std140Layout.roundUp(Math.max(offset, 16), 16);

        // Samplers: deterministic bindings by name.
        for (String name : List.of(
                "shadowtex0", "shadowtex0HW", "shadowtex1", "shadowtex1HW", "shadow",
                "shadowcolor0", "shadowcolor1", "noisetex", "gtexture", "tex", "lightmap",
                "normals", "specular", "depthtex0", "depthtex1", "depthtex2",
                "gaux1", "gaux2", "gaux3", "gaux4", "skybox", "colored_lights_img",
                "dhDepthTex0", "dhDepthTex1", "dhDepthTex2", "dhDepthTex",
                "dhWaterDepthTex", "dhNoiseTex", "dhTerrainTex", "voxel_img",
                "shadowcolorimg0", "shadowcolorimg1")) {
            KNOWN_SAMPLERS.put(name, SAMPLE_BINDING_BASE + KNOWN_SAMPLERS.size());
        }
        for (int i = 0; i < 16; i++) {
            KNOWN_SAMPLERS.put("colortex" + i, SAMPLE_BINDING_BASE + KNOWN_SAMPLERS.size());
        }
        for (int i = 0; i < 16; i++) {
            KNOWN_SAMPLERS.put("colorimg" + i, SAMPLE_BINDING_BASE + KNOWN_SAMPLERS.size());
        }
        int max = SAMPLE_BINDING_BASE + KNOWN_SAMPLERS.size();
        for (int i = 1; i <= 4; i++) {
            max = Math.max(max, KNOWN_SAMPLERS.get("gaux" + i));
        }
        MAX_SAMPLER_BINDING = Math.max(max, UNKNOWN_SAMPLER_BASE + UNKNOWN_SAMPLER_SLOTS);
    }

    private StableShaderLayout() {
    }

    private static void put(String name, IrType type) {
        KNOWN_UNIFORMS.put(name, type);
    }

    public static int knownUniformSize() {
        return KNOWN_UNIFORM_SIZE;
    }

    /** Layouts loose uniforms at stage-independent offsets and returns block size. */
    public static int layout(List<IrVariable> looseUniforms) {
        int end = KNOWN_UNIFORM_SIZE;
        List<IrVariable> unknown = new ArrayList<>();
        for (IrVariable variable : looseUniforms) {
            Integer known = KNOWN_UNIFORM_OFFSETS.get(variable.name);
            if (known != null) {
                variable.uniformOffset = known;
            } else {
                unknown.add(variable);
            }
        }
        if (!unknown.isEmpty()) {
            unknown.sort(Comparator.comparing(v -> v.name));
            int offset = Std140Layout.roundUp(KNOWN_UNIFORM_SIZE, 16);
            for (IrVariable variable : unknown) {
                int size = Std140Layout.sizeOf(variable.type);
                int align = Math.max(4, Std140Layout.alignOf(variable.type));
                offset = Std140Layout.roundUp(offset, align);
                variable.uniformOffset = offset;
                offset += size;
                end = Math.max(end, offset);
            }
        }
        return Std140Layout.roundUp(Math.max(end, KNOWN_UNIFORM_SIZE), 16);
    }

    /** Stable descriptor binding for sampler/image uniforms shared by both stages. */
    public static int samplerBinding(String name) {
        Integer known = KNOWN_SAMPLERS.get(name);
        if (known != null) {
            return known;
        }
        String lower = name == null ? "" : name.toLowerCase(Locale.ROOT);
        Integer lowerKnown = KNOWN_SAMPLERS.get(lower);
        if (lowerKnown != null) {
            return lowerKnown;
        }
        return UNKNOWN_SAMPLER_BASE + ((hash(String.valueOf(name)) & 0x7fffffff) % UNKNOWN_SAMPLER_SLOTS);
    }

    /** Stable descriptor binding for an explicit std140 uniform block. */
    public static int blockBinding(String instanceName) {
        return 8 + ((hash(String.valueOf(instanceName)) & 0x7fffffff) % 24);
    }

    public static int maxSamplerBinding() {
        return MAX_SAMPLER_BINDING;
    }

    private static int hash(String text) {
        int hash = 0x811c9dc5;
        if (text != null) {
            for (int i = 0; i < text.length(); i++) {
                hash ^= text.charAt(i);
                hash *= 0x01000193;
            }
        }
        return hash;
    }
}
