package io.mikaple.crythst.shader.compile;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Links separately compiled vertex/fragment stages by matching interface
 * variable names. Our per-stage semantic analysis assigns locations in
 * declaration order, which can differ between the vertex outputs and the
 * fragment inputs of the same program; Vulkan requires matching locations.
 * Fragment input locations are rewritten to the corresponding vertex output
 * locations and the cached metadata is updated accordingly.
 */
public final class SpirvLinker {
    private static final int OP_NAME = 5;
    private static final int OP_TYPE_BOOL = 20;
    private static final int OP_TYPE_INT = 21;
    private static final int OP_TYPE_FLOAT = 22;
    private static final int OP_TYPE_VECTOR = 23;
    private static final int OP_TYPE_MATRIX = 24;
    private static final int OP_TYPE_ARRAY = 28;
    private static final int OP_TYPE_POINTER = 32;
    private static final int OP_VARIABLE = 59;
    private static final int OP_DECORATE = 71;
    private static final int DEC_LOCATION = 30;
    private static final int DEC_BUILTIN = 11;
    private static final int SC_INPUT = 1;
    private static final int SC_OUTPUT = 3;

    private SpirvLinker() {
    }

    public record Result(CompiledStage vertex, CompiledStage fragment, int remapped,
                         int unmatched, int typeMismatch) {
    }

    private record Var(int id, int typeId, int location, boolean builtin, String name) {
    }

    public static Result link(CompiledStage vertex, CompiledStage fragment) {
        int[] vWords = toWords(vertex.spirv());
        int[] fWords = toWords(fragment.spirv());
        ModuleInfo vInfo = parse(vWords, SC_OUTPUT);
        ModuleInfo fInfo = parse(fWords, SC_INPUT);

        // Location -> name for vertex outputs, and name -> output variable.
        Map<String, Var> vertexByName = new LinkedHashMap<>();
        for (Var var : vInfo.vars.values()) {
            if (!var.builtin && var.location >= 0 && !var.name.isEmpty()) {
                vertexByName.putIfAbsent(var.name, var);
            }
        }
        Map<Integer, Integer> remap = new LinkedHashMap<>();
        Map<String, Integer> newLocationsByName = new LinkedHashMap<>();
        int remapped = 0;
        int unmatched = 0;
        int typeMismatch = 0;
        for (Var input : fInfo.vars.values()) {
            if (input.builtin || input.location < 0) {
                continue;
            }
            Var output = vertexByName.get(input.name);
            if (output == null) {
                unmatched++;
                continue;
            }
            String vType = vInfo.typeSig(output.typeId);
            String fType = fInfo.typeSig(input.typeId);
            if (vType == null || fType == null || !vType.equals(fType)) {
                typeMismatch++;
                continue;
            }
            newLocationsByName.put(input.name, output.location());
            if (input.location != output.location) {
                remap.put(input.id, output.location);
                remapped++;
            }
        }
        byte[] linkedSpirv = fragment.spirv();
        if (!remap.isEmpty()) {
            int[] patched = fWords.clone();
            for (int i = 5; i < patched.length; ) {
                int word = patched[i];
                int count = word >>> 16;
                int opcode = word & 0xFFFF;
                if (count <= 0) {
                    break;
                }
                if (opcode == OP_DECORATE && count >= 4 && patched[i + 2] == DEC_LOCATION) {
                    Integer newLocation = remap.get(patched[i + 1]);
                    if (newLocation != null) {
                        patched[i + 3] = newLocation;
                    }
                }
                i += count;
            }
            linkedSpirv = toBytes(patched);
        }
        StageMetadata fragmentMetadata = fragment.metadata();
        if (!newLocationsByName.isEmpty() && !fragmentMetadata.inputs().isEmpty()) {
            List<StageMetadata.InterfaceInfo> inputs = new ArrayList<>(fragmentMetadata.inputs().size());
            for (StageMetadata.InterfaceInfo info : fragmentMetadata.inputs()) {
                if (info.builtin() == null) {
                    Integer newLocation = newLocationsByName.get(info.name());
                    if (newLocation != null && newLocation != info.location()) {
                        info = new StageMetadata.InterfaceInfo(info.name(), info.typeName(),
                                newLocation, info.builtin(), info.flat());
                    }
                }
                inputs.add(info);
            }
            fragmentMetadata = new StageMetadata(fragmentMetadata.schemaVersion(),
                    fragmentMetadata.uniformBlockName(), fragmentMetadata.uniformBlockBinding(),
                    fragmentMetadata.uniformBlockSize(), fragmentMetadata.uniformOffsets(),
                    fragmentMetadata.uniformTypes(), fragmentMetadata.blocks(),
                    fragmentMetadata.samplers(), inputs, fragmentMetadata.outputTargets());
        }
        CompiledStage newFragment = fragment;
        if (linkedSpirv != fragment.spirv() || fragmentMetadata != fragment.metadata()) {
            newFragment = new CompiledStage(fragment.programName(), fragment.stage(),
                    fragment.cacheKey(), linkedSpirv, fragment.fromCache(),
                    fragment.compileMillis(), fragment.irText(), fragmentMetadata);
        }
        return new Result(vertex, newFragment, remapped, unmatched, typeMismatch);
    }

    /**
     * Fragment inputs that have no matching vertex output. Packs that supply a
     * geometry shader declare extra interface variables there; since Vulkan
     * pipelines here only carry vertex/fragment stages, callers can synthesize
     * those outputs in the vertex stage.
     */
    public static List<StageMetadata.InterfaceInfo> missingFragmentInputs(
            CompiledStage vertex, CompiledStage fragment) {
        List<StageMetadata.InterfaceInfo> missing = new ArrayList<>();
        if (vertex == null || fragment == null || fragment.metadata() == null) {
            return missing;
        }
        int[] vWords = toWords(vertex.spirv());
        ModuleInfo vInfo = parse(vWords, SC_OUTPUT);
        java.util.Set<String> vertexOutputNames = new java.util.HashSet<>();
        java.util.Set<Integer> usedLocations = new java.util.HashSet<>();
        int maxLocation = -1;
        for (Var var : vInfo.vars.values()) {
            if (!var.builtin && var.location >= 0) {
                vertexOutputNames.add(var.name);
                usedLocations.add(var.location());
                maxLocation = Math.max(maxLocation, var.location());
            }
        }
        for (StageMetadata.InterfaceInfo info : fragment.metadata().inputs()) {
            if (info.builtin() != null || info.name() == null || info.name().isBlank()) {
                continue;
            }
            // Stage linkers match by name first, but Vulkan consumes varyings by
            // location; geometry shaders often rename g_* outputs to v_* inputs
            // while preserving locations. Only synthesize truly missing slots.
            if (vertexOutputNames.contains(info.name())
                    || (info.location() >= 0 && usedLocations.contains(info.location()))) {
                continue;
            }
            int location = info.location() >= 0 && !usedLocations.contains(info.location())
                    ? info.location() : maxLocation + 1;
            while (usedLocations.contains(location)) {
                location++;
            }
            usedLocations.add(location);
            maxLocation = Math.max(maxLocation, location);
            missing.add(new StageMetadata.InterfaceInfo(info.name(), info.typeName(),
                    location, null, info.flat()));
        }
        return missing;
    }

    private static final class ModuleInfo {
        final Map<Integer, Var> vars = new LinkedHashMap<>();
        final Map<Integer, String> names = new LinkedHashMap<>();
        final Map<Integer, Integer> locations = new LinkedHashMap<>();
        final Map<Integer, Boolean> builtins = new LinkedHashMap<>();
        final Map<Integer, Integer> pointerTargets = new LinkedHashMap<>();
        final Map<Integer, int[]> instructions = new LinkedHashMap<>();
        final Map<Integer, int[]> firstWords = new LinkedHashMap<>();
        int[] words;

        String typeSig(int typeId) {
            return typeSig(typeId, 0);
        }

        String typeSig(int typeId, int depth) {
            if (depth > 8) {
                return null;
            }
            int[] ins = firstWords.get(typeId);
            if (ins == null) {
                return null;
            }
            int opcode = ins[0] & 0xFFFF;
            return switch (opcode) {
                case OP_TYPE_BOOL -> "b";
                case OP_TYPE_FLOAT -> "f" + ins[2];
                case OP_TYPE_INT -> "i" + ins[2] + (ins[3] != 0 ? "s" : "u");
                case OP_TYPE_VECTOR -> {
                    String comp = typeSig(ins[2], depth + 1);
                    yield comp == null ? null : comp + "x" + ins[3];
                }
                case OP_TYPE_MATRIX -> {
                    String comp = typeSig(ins[2], depth + 1);
                    yield comp == null ? null : comp + "m" + ins[3];
                }
                case OP_TYPE_ARRAY -> {
                    String comp = typeSig(ins[2], depth + 1);
                    yield comp == null ? null : comp + "[" + ins[3] + "]";
                }
                case OP_TYPE_POINTER -> typeSig(ins[3], depth + 1);
                default -> null;
            };
        }
    }

    private static ModuleInfo parse(int[] words, int storageClass) {
        ModuleInfo info = new ModuleInfo();
        info.words = words;
        for (int i = 5; i < words.length; ) {
            int word = words[i];
            int count = word >>> 16;
            int opcode = word & 0xFFFF;
            if (count <= 0) {
                break;
            }
            if (opcode == OP_NAME && count >= 3) {
                info.names.put(words[i + 1], readString(words, i + 2, i + count));
            } else if (opcode == OP_DECORATE && count >= 3) {
                int target = words[i + 1];
                int dec = words[i + 2];
                if (dec == DEC_LOCATION && count >= 4) {
                    info.locations.put(target, words[i + 3]);
                } else if (dec == DEC_BUILTIN) {
                    info.builtins.put(target, true);
                }
            } else if (opcode == OP_TYPE_POINTER && count >= 4) {
                info.pointerTargets.put(words[i + 1], words[i + 3]);
            } else if (opcode >= OP_TYPE_BOOL && opcode <= OP_TYPE_ARRAY + 2) {
                info.firstWords.put(words[i + 1], java.util.Arrays.copyOfRange(words, i, i + count));
            }
            i += count;
        }
        for (int i = 5; i < words.length; ) {
            int word = words[i];
            int count = word >>> 16;
            int opcode = word & 0xFFFF;
            if (count <= 0) {
                break;
            }
            if (opcode == OP_VARIABLE && count >= 4 && words[i + 3] == storageClass) {
                int pointerType = words[i + 1];
                int id = words[i + 2];
                int typeId = info.pointerTargets.getOrDefault(pointerType, -1);
                Var var = new Var(id, typeId, info.locations.getOrDefault(id, -1),
                        info.builtins.containsKey(id), info.names.getOrDefault(id, ""));
                info.vars.put(id, var);
            }
            i += count;
        }
        return info;
    }

    private static String readString(int[] words, int start, int end) {
        StringBuilder builder = new StringBuilder();
        outer:
        for (int i = start; i < end; i++) {
            int word = words[i];
            for (int shift = 0; shift < 32; shift += 8) {
                int c = (word >>> shift) & 0xFF;
                if (c == 0) {
                    break outer;
                }
                builder.append((char) c);
            }
        }
        return builder.toString();
    }

    private static int[] toWords(byte[] bytes) {
        ByteBuffer buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        int[] words = new int[bytes.length / 4];
        for (int i = 0; i < words.length; i++) {
            words[i] = buffer.getInt();
        }
        return words;
    }

    private static byte[] toBytes(int[] words) {
        ByteBuffer buffer = ByteBuffer.allocate(words.length * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (int word : words) {
            buffer.putInt(word);
        }
        return buffer.array();
    }
}
