package io.mikaple.crythst.shader.pack;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** A discovered Iris or OptiFine shader pack. */
public final class ShaderPack {
    private final String id;
    private final String name;
    private final Path location;
    private final boolean archive;
    private final PackFormat format;
    private final String description;
    private final ShaderProperties properties;
    private final List<ShaderProgram> programs;
    private final List<String> files;
    private final RenderTargetConfig renderTargets;

    ShaderPack(String id, String name, Path location, boolean archive,
               PackFormat format, String description, ShaderProperties properties,
               List<ShaderProgram> programs, List<String> files,
               RenderTargetConfig renderTargets) {
        this.id = id;
        this.name = name;
        this.location = location;
        this.archive = archive;
        this.format = format;
        this.description = description;
        this.properties = properties;
        this.programs = Collections.unmodifiableList(new ArrayList<>(programs));
        this.files = Collections.unmodifiableList(new ArrayList<>(files));
        this.renderTargets = renderTargets == null ? RenderTargetConfig.empty() : renderTargets;
    }

    public String id() {
        return id;
    }

    public String name() {
        return name;
    }

    public Path location() {
        return location;
    }

    public boolean isArchive() {
        return archive;
    }

    public PackFormat format() {
        return format;
    }

    public String description() {
        return description;
    }

    public ShaderProperties properties() {
        return properties;
    }

    public List<ShaderProgram> programs() {
        return programs;
    }

    public List<ShaderProgram> programsInPipelineOrder() {
        List<ShaderProgram> ordered = new ArrayList<>(programs);
        ordered.sort(Comparator
                .comparingInt((ShaderProgram p) -> p.kind().pipelineOrder())
                .thenComparing(ShaderProgram::name));
        return ordered;
    }

    public List<String> files() {
        return files;
    }

    public RenderTargetConfig renderTargets() {
        return renderTargets;
    }

    /** Programs that can actually be compiled to Vulkan SPIR-V. */
    public List<ShaderProgram> supportedPrograms() {
        List<ShaderProgram> result = new ArrayList<>();
        for (ShaderProgram program : programs) {
            for (ProgramStage stage : program.sourceFiles().keySet()) {
                if (stage.supportedByVulkanBackend()) {
                    result.add(program);
                    break;
                }
            }
        }
        return result;
    }

    public PackSource openSource() {
        return archive ? PackSource.zip(location) : PackSource.directory(location);
    }

    /**
     * Resolves an include path from a shader source file. Relative paths are
     * tried against the including file's directory first, then the shaders
     * root, then {@code shaders/lib/}.
     */
    public static String resolveInclude(PackSource source, String currentFile, String requested) {
        String normalized = PackSource.normalize(requested);
        List<String> candidates = new ArrayList<>();
        int slash = currentFile.lastIndexOf('/');
        if (slash >= 0) {
            candidates.add(currentFile.substring(0, slash + 1) + normalized);
        }
        if (!normalized.startsWith("shaders/")) {
            candidates.add("shaders/" + normalized);
            candidates.add("shaders/lib/" + normalized);
        } else {
            candidates.add(normalized);
        }
        for (String candidate : candidates) {
            String cleaned = cleanPath(candidate);
            if (cleaned != null && source.exists(cleaned)) {
                return cleaned;
            }
        }
        return null;
    }

    private static String cleanPath(String path) {
        String[] parts = path.split("/");
        List<String> out = new ArrayList<>();
        for (String part : parts) {
            if (part.isEmpty() || part.equals(".")) {
                continue;
            }
            if (part.equals("..")) {
                if (out.isEmpty()) {
                    return null;
                }
                out.removeLast();
            } else {
                out.add(part);
            }
        }
        return String.join("/", out);
    }

    static ShaderPack load(String id, Path location, boolean archive) throws IOException {
        try (PackSource source = archive ? PackSource.zip(location) : PackSource.directory(location)) {
            List<String> files = source.files();
            String propertiesText = source.readString("shaders/shaders.properties");
            ShaderProperties properties = propertiesText == null
                    ? ShaderProperties.parse("", source) : ShaderProperties.parse(propertiesText, source);
            boolean hasIrisDescriptor = source.exists("shaders/iris.properties")
                    || source.exists("iris.properties")
                    || properties.looksLikeIris();
            PackFormat format = hasIrisDescriptor ? PackFormat.IRIS : PackFormat.OPTIFINE;
            String description = readDescription(source);
            // Collect programs from the shaders root and dimension folders
            // such as world0/, world-1/, world1/. For each program/stage the
            // root file wins, otherwise world0, otherwise the first world dir.
            Map<String, Map<String, Map<ProgramStage, String>>> stagesByWorld = new LinkedHashMap<>();
            for (String file : files) {
                if (!file.startsWith("shaders/")) {
                    continue;
                }
                String rest = file.substring("shaders/".length());
                int slash = rest.indexOf('/');
                String world = "";
                String fileName = rest;
                if (slash >= 0) {
                    String dir = rest.substring(0, slash);
                    String tail = rest.substring(slash + 1);
                    if (!dir.startsWith("world") || dir.length() <= 5 || tail.indexOf('/') >= 0) {
                        continue;
                    }
                    world = dir;
                    fileName = tail;
                }
                int dot = fileName.lastIndexOf('.');
                if (dot <= 0) {
                    continue;
                }
                String extension = fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
                ProgramStage stage = ProgramStage.fromLegacyExtension(extension);
                if (stage == null) {
                    continue;
                }
                String baseName = fileName.substring(0, dot);
                stagesByWorld.computeIfAbsent(world, ignored -> new LinkedHashMap<>())
                        .computeIfAbsent(baseName, ignored -> new LinkedHashMap<>())
                        .put(stage, file);
            }
            Map<String, Map<ProgramStage, String>> stagesByName = new LinkedHashMap<>();
            List<String> worlds = new ArrayList<>(stagesByWorld.keySet());
            worlds.remove("");
            worlds.sort((a, b) -> {
                if (a.equals("world0")) return -1;
                if (b.equals("world0")) return 1;
                return a.compareTo(b);
            });
            for (String world : worlds) {
                for (Map.Entry<String, Map<ProgramStage, String>> entry : stagesByWorld.get(world).entrySet()) {
                    Map<ProgramStage, String> target = stagesByName.computeIfAbsent(
                            entry.getKey(), ignored -> new LinkedHashMap<>());
                    for (Map.Entry<ProgramStage, String> stageEntry : entry.getValue().entrySet()) {
                        target.putIfAbsent(stageEntry.getKey(), stageEntry.getValue());
                    }
                }
            }
            Map<String, Map<ProgramStage, String>> rootPrograms = stagesByWorld.getOrDefault("", Map.of());
            for (Map.Entry<String, Map<ProgramStage, String>> entry : rootPrograms.entrySet()) {
                Map<ProgramStage, String> target = stagesByName.computeIfAbsent(
                        entry.getKey(), ignored -> new LinkedHashMap<>());
                target.putAll(entry.getValue());
            }
            List<ShaderProgram> programs = new ArrayList<>();
            for (Map.Entry<String, Map<ProgramStage, String>> entry : stagesByName.entrySet()) {
                String baseName = entry.getKey();
                Map<ProgramStage, String> stageFiles = entry.getValue();
                if (!hasSupportedStage(stageFiles)) {
                    continue;
                }
                String chosenWorld = rootPrograms.containsKey(baseName) ? "" : "";
                if (!rootPrograms.containsKey(baseName)) {
                    for (String world : worlds) {
                        Map<String, Map<ProgramStage, String>> worldPrograms = stagesByWorld.get(world);
                        if (worldPrograms != null && worldPrograms.containsKey(baseName)) {
                            chosenWorld = world;
                            break;
                        }
                    }
                }
                programs.add(new ShaderProgram(baseName, ProgramKind.classify(baseName), stageFiles, chosenWorld));
            }
            if (programs.isEmpty()) {
                throw new IOException("No legacy shader programs found in " + location);
            }
            return new ShaderPack(id, displayName(location), location, archive, format,
                    description, properties, programs, files, RenderTargetConfig.parse(source,
                            mergedRenderTargetProperties(properties)));
        }
    }

    private static boolean hasSupportedStage(Map<ProgramStage, String> stages) {
        for (ProgramStage stage : stages.keySet()) {
            if (stage.supportedByVulkanBackend()) {
                return true;
            }
        }
        return false;
    }

    private static String displayName(Path location) {
        String fileName = location.getFileName().toString();
        if (fileName.endsWith(".zip")) {
            return fileName.substring(0, fileName.length() - 4);
        }
        return fileName;
    }

    private static String readDescription(PackSource source) {
        for (String candidate : List.of("shaders/description.txt",
                "shaders/description", "description.txt")) {
            try {
                String text = source.readString(candidate);
                if (text != null && !text.isBlank()) {
                    return text.strip();
                }
            } catch (IOException ignored) {
            }
        }
        String lang = null;
        try {
            lang = source.readString("shaders/lang/en_US.lang");
        } catch (IOException ignored) {
        }
        if (lang != null) {
            for (String line : lang.split("\\R")) {
                int eq = line.indexOf('=');
                if (eq > 0) {
                    String key = line.substring(0, eq).trim();
                    if (key.equals("pack.description") || key.equals("profile.description")) {
                        return line.substring(eq + 1).trim();
                    }
                }
            }
        }
        return "";
    }

    /** Quick check used by discovery to decide whether a path is a shader pack. */
    static boolean looksLikePack(Path location, boolean archive) {
        if (!archive && !Files.isDirectory(location)) {
            return false;
        }
        if (archive && !Files.isRegularFile(location)) {
            return false;
        }
        try (PackSource source = archive ? PackSource.zip(location) : PackSource.directory(location)) {
            for (String file : source.files()) {
                if (!file.startsWith("shaders/")) {
                    continue;
                }
                String lower = file.toLowerCase(Locale.ROOT);
                if (lower.contains("/include/") || lower.contains("/lib/") || lower.contains("/libs/")) {
                    continue;
                }
                if (lower.endsWith(".vsh") || lower.endsWith(".fsh")) {
                    return true;
                }
            }
        }
        return false;
    }

    private static Map<String, String> mergedRenderTargetProperties(ShaderProperties properties) {
        Map<String, String> merged = new LinkedHashMap<>(properties.constants());
        merged.putAll(properties.values());
        return merged;
    }
}
