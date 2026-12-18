package io.mikaple.crythst.shader.pack;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Read-only view over a shader pack directory or zip archive.
 *
 * <p>All paths are normalized relative paths using {@code /} separators and
 * never start with a slash.</p>
 */
public interface PackSource extends AutoCloseable {
    /** All file paths in the pack, normalized. */
    List<String> files();

    /** Whether the given normalized path exists as a file. */
    boolean exists(String path);

    /** Opens a file stream, or returns {@code null} when absent. */
    InputStream open(String path) throws IOException;

    default byte[] readBytes(String path) throws IOException {
        try (InputStream in = open(path)) {
            return in == null ? null : in.readAllBytes();
        }
    }

    default String readString(String path) throws IOException {
        byte[] bytes = readBytes(path);
        return bytes == null ? null : new String(bytes, StandardCharsets.UTF_8);
    }

    @Override
    default void close() {
    }

    static PackSource directory(Path root) {
        return new DirectorySource(root);
    }

    static PackSource zip(Path archive) {
        return new ZipSource(archive);
    }

    final class DirectorySource implements PackSource {
        private final Path root;
        private final List<String> files;

        DirectorySource(Path root) {
            this.root = root.toAbsolutePath().normalize();
            List<String> list = new ArrayList<>();
            if (Files.isDirectory(this.root)) {
                try (var stream = Files.walk(this.root)) {
                    stream.filter(Files::isRegularFile).forEach(path -> {
                        String relative = this.root.relativize(path).toString()
                                .replace('\\', '/');
                        list.add(relative);
                    });
                } catch (IOException ignored) {
                }
            }
            Collections.sort(list);
            this.files = List.copyOf(list);
        }

        Path root() {
            return root;
        }

        @Override
        public List<String> files() {
            return files;
        }

        @Override
        public boolean exists(String path) {
            return Files.isRegularFile(resolve(path));
        }

        @Override
        public InputStream open(String path) throws IOException {
            Path resolved = resolve(path);
            return Files.isRegularFile(resolved) ? Files.newInputStream(resolved) : null;
        }

        private Path resolve(String path) {
            String normalized = normalize(path);
            Path resolved = root.resolve(normalized).normalize();
            if (!resolved.startsWith(root)) {
                throw new IllegalArgumentException("Path escapes shader pack: " + path);
            }
            return resolved;
        }
    }

    final class ZipSource implements PackSource {
        private final Path archive;
        private final ZipFile zip;
        private final List<String> files;
        private final Map<String, ZipEntry> entriesByPath;

        ZipSource(Path archive) {
            this.archive = archive.toAbsolutePath().normalize();
            ZipFile opened = null;
            Map<String, ZipEntry> raw = new LinkedHashMap<>();
            try {
                opened = new ZipFile(this.archive.toFile());
                var entries = opened.entries();
                while (entries.hasMoreElements()) {
                    ZipEntry entry = entries.nextElement();
                    if (!entry.isDirectory()) {
                        raw.put(normalize(entry.getName()), entry);
                    }
                }
            } catch (IOException ignored) {
                // Treated as an empty pack; discovery skips packs without shaders/.
            }
            // Archives downloaded from GitHub-style repositories often wrap all
            // pack files in a single top-level directory (e.g. "PackName-dev/").
            // Strip that wrapper so the archive behaves like a normal pack zip.
            String wrapper = wrapperPrefix(raw.keySet());
            Map<String, ZipEntry> stripped = new LinkedHashMap<>();
            for (Map.Entry<String, ZipEntry> entry : raw.entrySet()) {
                String path = entry.getKey();
                if (wrapper != null && path.startsWith(wrapper)) {
                    path = path.substring(wrapper.length());
                }
                if (!path.isEmpty()) {
                    stripped.put(path, entry.getValue());
                }
            }
            List<String> list = new ArrayList<>(stripped.keySet());
            Collections.sort(list);
            this.zip = opened;
            this.entriesByPath = Map.copyOf(stripped);
            this.files = List.copyOf(list);
        }

        private static String wrapperPrefix(java.util.Set<String> paths) {
            if (paths.isEmpty()) {
                return null;
            }
            for (String path : paths) {
                if (path.startsWith("shaders/") || path.equals("shaders.properties")
                        || path.equals("iris.properties")) {
                    return null;
                }
            }
            String first = null;
            for (String path : paths) {
                int slash = path.indexOf('/');
                if (slash <= 0) {
                    return null;
                }
                String segment = path.substring(0, slash);
                if (first == null) {
                    first = segment;
                } else if (!first.equals(segment)) {
                    return null;
                }
            }
            return first == null ? null : first + "/";
        }

        @Override
        public List<String> files() {
            return files;
        }

        @Override
        public boolean exists(String path) {
            return zip != null && entriesByPath.containsKey(normalize(path));
        }

        @Override
        public InputStream open(String path) throws IOException {
            if (zip == null) {
                return null;
            }
            ZipEntry entry = entriesByPath.get(normalize(path));
            return entry == null ? null : zip.getInputStream(entry);
        }

        @Override
        public void close() {
            if (zip != null) {
                try {
                    zip.close();
                } catch (IOException ignored) {
                }
            }
        }
    }

    static String normalize(String path) {
        String normalized = path.replace('\\', '/');
        while (normalized.startsWith("/")) {
            normalized = normalized.substring(1);
        }
        return normalized;
    }
}
