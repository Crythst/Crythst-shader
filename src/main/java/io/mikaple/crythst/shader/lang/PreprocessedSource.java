package io.mikaple.crythst.shader.lang;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.List;
import java.util.ArrayList;

/** Result of preprocessing one legacy GLSL source file. */
public final class PreprocessedSource {
    private final String entryFile;
    private final String source;
    private final int version;
    private final boolean es;
    private final Set<String> includedFiles;
    private final List<Integer> outputTargets;

    public PreprocessedSource(String entryFile, String source, int version, boolean es,
                              Set<String> includedFiles) {
        this(entryFile, source, version, es, includedFiles, List.of());
    }

    public PreprocessedSource(String entryFile, String source, int version, boolean es,
                              Set<String> includedFiles, List<Integer> outputTargets) {
        this.entryFile = entryFile;
        this.source = source;
        this.version = version;
        this.es = es;
        this.includedFiles = Collections.unmodifiableSet(new LinkedHashSet<>(includedFiles));
        this.outputTargets = outputTargets == null ? List.of()
                : Collections.unmodifiableList(new ArrayList<>(outputTargets));
    }

    public String entryFile() {
        return entryFile;
    }

    public String source() {
        return source;
    }

    public int version() {
        return version;
    }

    public boolean es() {
        return es;
    }

    public Set<String> includedFiles() {
        return includedFiles;
    }

    /** Target indices from a DRAWBUFFERS / RENDERTARGETS comment, or empty. */
    public List<Integer> outputTargets() {
        return outputTargets;
    }
}
