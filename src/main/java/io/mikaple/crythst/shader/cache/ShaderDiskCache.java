package io.mikaple.crythst.shader.cache;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import io.mikaple.crythst.api.config.JsonConfigs;
import io.mikaple.crythst.shader.CrythstShader;
import io.mikaple.crythst.shader.compile.StageMetadata;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Content-addressed on-disk cache for compiled shader artifacts.
 *
 * <p>Layout under the root directory:</p>
 * <pre>
 *   spv/&lt;first2&gt;/&lt;key&gt;.spv    raw SPIR-V words (little endian)
 *   meta/&lt;first2&gt;/&lt;key&gt;.json  binding/reflection metadata
 *   ir/&lt;first2&gt;/&lt;key&gt;.ir      optional textual IR dump
 * </pre>
 *
 * <p>Keys are lower-case SHA-256 hex strings; any other key is rejected to
 * prevent path traversal. Writes are atomic (temp file in the same directory
 * followed by a move).</p>
 */
public final class ShaderDiskCache {
    private static final int SPIRV_MAGIC = 0x07230203;
    private static final int SPIRV_MIN_BYTES = 20;
    private static final Gson GSON = new Gson();
    // uniformBlockName is omitted by Gson when null, so it is not required here.
    private static final List<String> METADATA_KEYS = List.of(
            "schemaVersion", "uniformBlockBinding", "uniformBlockSize",
            "uniformOffsets", "uniformTypes", "blocks", "samplers", "inputs", "outputTargets");

    private final Path root;

    public ShaderDiskCache(Path rootDirectory) {
        this.root = Objects.requireNonNull(rootDirectory, "rootDirectory")
                .toAbsolutePath().normalize();
    }

    public Path root() {
        return root;
    }

    // ---- SPIR-V ----------------------------------------------------------

    public Optional<byte[]> getSpirv(String key) {
        if (!HashUtil.isValidCacheKey(key) || key.length() < 2) {
            return Optional.empty();
        }
        Path file = artifactPath("spv", key, ".spv");
        if (!Files.isRegularFile(file)) {
            return Optional.empty();
        }
        try {
            byte[] bytes = Files.readAllBytes(file);
            if (!isValidSpirv(bytes)) {
                CrythstShader.LOGGER.warn("Ignoring corrupt cached SPIR-V {}", file);
                deleteQuietly(file);
                return Optional.empty();
            }
            return Optional.of(bytes);
        } catch (IOException error) {
            CrythstShader.LOGGER.warn("Could not read cached SPIR-V {}", file, error);
            return Optional.empty();
        }
    }

    public void putSpirv(String key, byte[] spv) {
        if (!HashUtil.isValidCacheKey(key) || key.length() < 2 || spv == null) {
            return;
        }
        if (!isValidSpirv(spv)) {
            CrythstShader.LOGGER.warn("Refusing to cache invalid SPIR-V for key {}", key);
            return;
        }
        writeAtomic(artifactPath("spv", key, ".spv"), spv);
    }

    /** Validates the SPIR-V header: magic, minimum size and word alignment. */
    public static boolean isValidSpirv(byte[] bytes) {
        if (bytes == null || bytes.length < SPIRV_MIN_BYTES || (bytes.length & 3) != 0) {
            return false;
        }
        int magic = (bytes[0] & 0xff)
                | ((bytes[1] & 0xff) << 8)
                | ((bytes[2] & 0xff) << 16)
                | ((bytes[3] & 0xff) << 24);
        return magic == SPIRV_MAGIC;
    }

    // ---- Metadata --------------------------------------------------------

    public Optional<StageMetadata> getMetadata(String key) {
        if (!HashUtil.isValidCacheKey(key) || key.length() < 2) {
            return Optional.empty();
        }
        Path file = artifactPath("meta", key, ".json");
        if (!Files.isRegularFile(file)) {
            return Optional.empty();
        }
        try {
            JsonObject object = JsonConfigs.readObject(file);
            if (object.isEmpty()) {
                deleteQuietly(file);
                return Optional.empty();
            }
            for (String required : METADATA_KEYS) {
                JsonElement member = object.get(required);
                if (member == null || member.isJsonNull()) {
                    deleteQuietly(file);
                    return Optional.empty();
                }
            }
            StageMetadata metadata = GSON.fromJson(object, StageMetadata.class);
            if (metadata == null || metadata.schemaVersion() != StageMetadata.SCHEMA_VERSION) {
                deleteQuietly(file);
                return Optional.empty();
            }
            return Optional.of(metadata);
        } catch (RuntimeException error) {
            CrythstShader.LOGGER.warn("Ignoring corrupt cached stage metadata {}", file);
            deleteQuietly(file);
            return Optional.empty();
        }
    }

    public void putMetadata(String key, StageMetadata metadata) {
        if (!HashUtil.isValidCacheKey(key) || key.length() < 2 || metadata == null) {
            return;
        }
        try {
            JsonElement tree = GSON.toJsonTree(metadata);
            if (!tree.isJsonObject()) {
                return;
            }
            JsonConfigs.writeAtomic(artifactPath("meta", key, ".json"), tree.getAsJsonObject());
        } catch (IOException | RuntimeException error) {
            CrythstShader.LOGGER.warn("Could not cache stage metadata for key {}", key, error);
        }
    }

    // ---- IR text ---------------------------------------------------------

    public Optional<String> getIr(String key) {
        if (!HashUtil.isValidCacheKey(key) || key.length() < 2) {
            return Optional.empty();
        }
        Path file = artifactPath("ir", key, ".ir");
        if (!Files.isRegularFile(file)) {
            return Optional.empty();
        }
        try {
            return Optional.of(Files.readString(file, StandardCharsets.UTF_8));
        } catch (IOException error) {
            CrythstShader.LOGGER.warn("Could not read cached IR text {}", file, error);
            return Optional.empty();
        }
    }

    public void putIr(String key, String irText) {
        if (!HashUtil.isValidCacheKey(key) || key.length() < 2 || irText == null) {
            return;
        }
        writeAtomic(artifactPath("ir", key, ".ir"), irText.getBytes(StandardCharsets.UTF_8));
    }

    // ---- Maintenance -----------------------------------------------------

    /** Removes all cached artifacts managed by this cache. */
    public void clear() {
        deleteRecursively(root.resolve("spv"));
        deleteRecursively(root.resolve("meta"));
        deleteRecursively(root.resolve("ir"));
    }

    /** Best-effort cache size/count summary. */
    public CacheStats stats() {
        long spv = 0;
        long meta = 0;
        long ir = 0;
        long bytes = 0;
        long[] values = new long[2];
        for (String dir : List.of("spv", "meta", "ir")) {
            values = scan(root.resolve(dir));
            switch (dir) {
                case "spv" -> spv = values[0];
                case "meta" -> meta = values[0];
                default -> ir = values[0];
            }
            bytes += values[1];
        }
        return new CacheStats(spv, meta, ir, bytes);
    }

    private static long[] scan(Path directory) {
        if (!Files.isDirectory(directory)) {
            return new long[]{0, 0};
        }
        long[] result = new long[2];
        try (Stream<Path> stream = Files.walk(directory)) {
            stream.filter(Files::isRegularFile).forEach(path -> {
                result[0]++;
                try {
                    result[1] += Files.size(path);
                } catch (IOException ignored) {
                }
            });
        } catch (IOException ignored) {
        }
        return result;
    }

    /** Counts and total byte size of cached artifacts. */
    public record CacheStats(long spirvEntries, long metadataEntries, long irEntries,
                             long totalBytes) {
        public long totalEntries() {
            return spirvEntries + metadataEntries + irEntries;
        }
    }

    // ---- Internals -------------------------------------------------------

    private Path artifactPath(String kind, String key, String extension) {
        Path directory = root.resolve(kind).resolve(key.substring(0, 2));
        return directory.resolve(key + extension);
    }

    private void writeAtomic(Path target, byte[] data) {
        Path parent = target.getParent();
        Path temporary = null;
        try {
            Files.createDirectories(parent);
            temporary = Files.createTempFile(parent, target.getFileName().toString(), ".tmp");
            Files.write(temporary, data);
            try {
                Files.move(temporary, target,
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            }
            temporary = null;
        } catch (IOException error) {
            CrythstShader.LOGGER.warn("Could not write shader cache file {}", target, error);
        } finally {
            if (temporary != null) {
                deleteQuietly(temporary);
            }
        }
    }

    private static void deleteQuietly(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException ignored) {
        }
    }

    private static void deleteRecursively(Path directory) {
        if (!Files.exists(directory)) {
            return;
        }
        try (Stream<Path> stream = Files.walk(directory)) {
            stream.sorted(Comparator.reverseOrder()).forEach(ShaderDiskCache::deleteQuietly);
        } catch (IOException error) {
            CrythstShader.LOGGER.warn("Could not clear shader cache directory {}", directory, error);
        }
    }
}
