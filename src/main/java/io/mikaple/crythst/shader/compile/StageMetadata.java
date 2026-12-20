package io.mikaple.crythst.shader.compile;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.ArrayList;

/**
 * Reflection / binding metadata describing how the Vulkan render bridge must
 * bind a compiled stage. Serialized as JSON next to the cached SPIR-V so that
 * cache hits carry exactly the same information as freshly compiled stages.
 *
 * <p>This is a small Gson-friendly DTO: it is stored via
 * {@link io.mikaple.crythst.api.config.JsonConfigs} and parsed back with Gson.</p>
 */
public record StageMetadata(
        int schemaVersion,
        String uniformBlockName,
        int uniformBlockBinding,
        int uniformBlockSize,
        Map<String, Integer> uniformOffsets,
        Map<String, String> uniformTypes,
        List<BlockInfo> blocks,
        List<SamplerInfo> samplers,
        List<InterfaceInfo> inputs,
        List<Integer> outputTargets,
        List<ComputeResource> computeResources,
        int localSizeX,
        int localSizeY,
        int localSizeZ,
        float workGroupsRelativeX,
        float workGroupsRelativeY,
        int workGroupsX,
        int workGroupsY,
        int workGroupsZ) {

    public StageMetadata(int schemaVersion, String uniformBlockName, int uniformBlockBinding,
                         int uniformBlockSize, Map<String, Integer> uniformOffsets,
                         Map<String, String> uniformTypes, List<BlockInfo> blocks,
                         List<SamplerInfo> samplers, List<InterfaceInfo> inputs,
                         List<Integer> outputTargets) {
        this(schemaVersion, uniformBlockName, uniformBlockBinding, uniformBlockSize,
                uniformOffsets, uniformTypes, blocks, samplers, inputs, outputTargets,
                List.of(), 0, 0, 0, 0f, 0f, 0, 0, 0);
    }

    public StageMetadata(int schemaVersion, String uniformBlockName, int uniformBlockBinding,
                         int uniformBlockSize, Map<String, Integer> uniformOffsets,
                         Map<String, String> uniformTypes, List<BlockInfo> blocks,
                         List<SamplerInfo> samplers, List<InterfaceInfo> inputs) {
        this(schemaVersion, uniformBlockName, uniformBlockBinding, uniformBlockSize,
                uniformOffsets, uniformTypes, blocks, samplers, inputs, List.of());
    }

    /** Bump when the persisted JSON layout or semantics change. */
    public static final int SCHEMA_VERSION = 4;
    /** Name of the generated UBO carrying packed loose uniforms. */
    public static final String PACKED_UNIFORM_BLOCK_NAME = "CrythstUniforms";

    /** Descriptor resource used by a Vulkan compute stage. */
    public record ComputeResource(String name, String kind, int binding, String glslType) {
        public ComputeResource {
            name = name == null ? "" : name;
            kind = kind == null ? "" : kind;
            glslType = glslType == null ? "" : glslType;
        }
    }

    public StageMetadata {
        if (uniformBlockName == null || uniformBlockName.isEmpty()) {
            uniformBlockName = null;
        }
        uniformOffsets = copyMap(uniformOffsets);
        uniformTypes = copyMap(uniformTypes);
        blocks = blocks == null ? List.of() : List.copyOf(blocks);
        samplers = samplers == null ? List.of() : List.copyOf(samplers);
        inputs = inputs == null ? List.of() : List.copyOf(inputs);
        outputTargets = outputTargets == null ? List.of()
                : java.util.Collections.unmodifiableList(new ArrayList<>(outputTargets));
        computeResources = computeResources == null ? List.of() : List.copyOf(computeResources);
        localSizeX = Math.max(0, localSizeX);
        localSizeY = Math.max(0, localSizeY);
        localSizeZ = Math.max(0, localSizeZ);
        workGroupsX = Math.max(0, workGroupsX);
        workGroupsY = Math.max(0, workGroupsY);
        workGroupsZ = Math.max(0, workGroupsZ);
    }

    public static StageMetadata empty() {
        return new StageMetadata(SCHEMA_VERSION, null, -1, 0, Map.of(), Map.of(),
                List.of(), List.of(), List.of(), List.of());
    }

    public StageMetadata withOutputTargets(List<Integer> targets) {
        return new StageMetadata(schemaVersion, uniformBlockName, uniformBlockBinding,
                uniformBlockSize, uniformOffsets, uniformTypes, blocks, samplers, inputs,
                targets, computeResources, localSizeX, localSizeY, localSizeZ,
                workGroupsRelativeX, workGroupsRelativeY, workGroupsX, workGroupsY, workGroupsZ);
    }

    public boolean isCompute() {
        return !computeResources.isEmpty() || localSizeX > 0 || localSizeY > 0 || localSizeZ > 0;
    }

    private static <V> Map<String, V> copyMap(Map<String, V> map) {
        return map == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(map));
    }

    /** Whether this stage actually uses the generated packed-uniform block. */
    public boolean hasPackedUniformBlock() {
        return uniformBlockName != null && !uniformBlockName.isEmpty();
    }

    /** Explicit uniform block descriptor (descriptor variable = {@code name}). */
    public record BlockInfo(String name, String blockName, int binding, int size,
                            Map<String, Integer> fieldOffsets,
                            Map<String, String> fieldTypes,
                            List<String> fieldOrder) {
        public BlockInfo {
            name = name == null ? "" : name;
            blockName = blockName == null ? name : blockName;
            fieldOffsets = copyMap(fieldOffsets);
            fieldTypes = copyMap(fieldTypes);
            fieldOrder = fieldOrder == null ? List.of() : List.copyOf(fieldOrder);
        }
    }

    /** Sampler / storage-image descriptor binding. */
    public record SamplerInfo(String name, int binding, boolean storageImage, int imageFormat,
                              String samplerType) {
        public SamplerInfo(String name, int binding) {
            this(name, binding, false, 0, null);
        }

        public SamplerInfo(String name, int binding, boolean storageImage, int imageFormat) {
            this(name, binding, storageImage, imageFormat, null);
        }

        public SamplerInfo {
            name = name == null ? "" : name;
            imageFormat = Math.max(0, imageFormat);
            samplerType = samplerType == null || samplerType.isBlank() ? null : samplerType;
        }
    }

    /** Stage input (vertex attribute / fragment input) interface entry. */
    public record InterfaceInfo(String name, String typeName, int location, String builtin,
                                boolean flat) {
        public InterfaceInfo(String name, String typeName, int location, String builtin) {
            this(name, typeName, location, builtin, false);
        }

        public InterfaceInfo {
            name = name == null ? "" : name;
            typeName = typeName == null ? "" : typeName;
        }
    }
}
