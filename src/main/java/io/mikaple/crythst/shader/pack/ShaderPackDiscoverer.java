package io.mikaple.crythst.shader.pack;

import io.mikaple.crythst.shader.CrythstShader;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/** Discovers shader packs in {@code <gameDir>/shaderpacks}. */
public final class ShaderPackDiscoverer {
    private ShaderPackDiscoverer() {
    }

    public static List<ShaderPack> discover(Path shaderPacksDirectory) {
        List<ShaderPack> packs = new ArrayList<>();
        if (shaderPacksDirectory == null || !Files.isDirectory(shaderPacksDirectory)) {
            return packs;
        }
        List<Path> candidates = new ArrayList<>();
        try (Stream<Path> stream = Files.list(shaderPacksDirectory)) {
            stream.forEach(path -> {
                String fileName = path.getFileName().toString();
                if (fileName.startsWith(".")) {
                    return;
                }
                if (Files.isDirectory(path)) {
                    candidates.add(path);
                } else if (Files.isRegularFile(path)
                        && fileName.toLowerCase(java.util.Locale.ROOT).endsWith(".zip")) {
                    candidates.add(path);
                }
            });
        } catch (IOException error) {
            CrythstShader.LOGGER.warn("Could not list shaderpacks directory {}", shaderPacksDirectory, error);
        }
        candidates.sort(Comparator.comparing(path -> path.getFileName().toString().toLowerCase(java.util.Locale.ROOT)));
        for (Path candidate : candidates) {
            String fileName = candidate.getFileName().toString();
            boolean archive = Files.isRegularFile(candidate);
            if (!ShaderPack.looksLikePack(candidate, archive)) {
                continue;
            }
            String id = archive ? fileName.substring(0, fileName.length() - 4) : fileName;
            try {
                packs.add(ShaderPack.load(id, candidate, archive));
            } catch (IOException | RuntimeException error) {
                CrythstShader.LOGGER.warn("Skipping invalid shader pack {}: {}", candidate, error.getMessage());
            }
        }
        return packs;
    }

    public static ShaderPack findById(List<ShaderPack> packs, String id) {
        if (id == null || id.isBlank()) {
            return null;
        }
        for (ShaderPack pack : packs) {
            if (pack.id().equals(id)) {
                return pack;
            }
        }
        return null;
    }
}
