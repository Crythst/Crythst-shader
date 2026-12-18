package io.mikaple.crythst.shader;

import io.mikaple.crythst.shader.cache.ShaderDiskCache;
import io.mikaple.crythst.shader.compile.CompiledShaderPack;
import io.mikaple.crythst.shader.compile.CompileError;
import io.mikaple.crythst.shader.compile.ShaderCompiler;
import io.mikaple.crythst.shader.config.ShaderConfig;
import io.mikaple.crythst.shader.pack.ShaderPack;
import io.mikaple.crythst.shader.pack.ShaderPackDiscoverer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Opt-in compatibility probe for real-world shader packs. Run with
 * {@code CRYTHST_PROBE_PACKS=/path/to/shaderpacks ./glasew test --tests '*RealPackProbeTest*'}.
 */
class RealPackProbeTest {
    @TempDir
    Path temp;

    @Test
    void probeRealPacks() throws Exception {
        String dir = System.getenv("CRYTHST_PROBE_PACKS");
        String filter = System.getenv("CRYTHST_PROBE_FILTER");
        if (dir == null || dir.isBlank()) {
            return;
        }
        Path root = Path.of(dir);
        List<ShaderPack> packs = ShaderPackDiscoverer.discover(root);
        StringBuilder report = new StringBuilder();
        report.append("Packs discovered: ").append(packs.size()).append('\n');
        Path cacheDir = temp.resolve("cache");
        for (ShaderPack pack : packs) {
            if (filter != null && !filter.isBlank() && !pack.id().contains(filter)) {
                continue;
            }
            ShaderConfig config = new ShaderConfig();
            config.selectedPack = pack.id();
            ShaderCompiler compiler = new ShaderCompiler(config, new ShaderDiskCache(cacheDir));
            long start = System.currentTimeMillis();
            CompiledShaderPack result = compiler.compilePack(pack);
            long elapsed = System.currentTimeMillis() - start;
            report.append("\n=== ").append(pack.id()).append(" [").append(pack.format()).append("] ")
                    .append("programs=").append(pack.programs().size())
                    .append(" total=").append(result.totalStages())
                    .append(" compiled=").append(result.compiledStages())
                    .append(" failed=").append(result.failedStages())
                    .append(" ms=").append(elapsed).append('\n');
            List<String> errors = new ArrayList<>();
            for (CompileError error : result.errors()) {
                errors.add("  " + error.describe());
            }
            int shown = 0;
            for (String line : errors) {
                if (shown++ < 30) {
                    report.append(line).append('\n');
                }
            }
            if (errors.size() > 30) {
                report.append("  ... ").append(errors.size() - 30).append(" more errors\n");
            }
            String validate = System.getenv("CRYTHST_PROBE_VALIDATE");
            Path validator = Path.of("/usr/bin/spirv-val");
            if ("1".equals(validate) && Files.isExecutable(validator)) {
                int invalid = 0;
                for (var stage : result.allStages()) {
                    Path spv = temp.resolve("check.spv");
                    Files.write(spv, stage.spirv());
                    Process proc = new ProcessBuilder(validator.toString(), "--target-env",
                            "vulkan1.0", spv.toString()).redirectErrorStream(true).start();
                    String msg = new String(proc.getInputStream().readAllBytes());
                    if (proc.waitFor() != 0) {
                        invalid++;
                        if (invalid <= 10) {
                            report.append("  INVALID ").append(stage.programName()).append(" [")
                                    .append(stage.stage()).append("]: ")
                                    .append(msg.strip().replace("\n", " | ")).append('\n');
                        }
                    }
                }
                report.append("  spirv-val invalid stages: ").append(invalid).append('\n');
            }
        }
        Path reportFile = Path.of("build", "pack-probe.txt").toAbsolutePath();
        Files.createDirectories(reportFile.getParent());
        Files.writeString(reportFile, report.toString());
        assertTrue(Files.isRegularFile(reportFile));
    }

    @Test
    void debugSingleStage() throws Exception {
        String zip = System.getenv("CRYTHST_DEBUG_ZIP");
        String entry = System.getenv("CRYTHST_DEBUG_ENTRY");
        String program = System.getenv("CRYTHST_DEBUG_PROGRAM");
        String stageName = System.getenv("CRYTHST_DEBUG_STAGE");
        if (zip == null || entry == null) {
            return;
        }
        Path archive = Path.of(zip);
        Path parent = archive.getParent();
        List<ShaderPack> packs = ShaderPackDiscoverer.discover(parent);
        ShaderPack pack = ShaderPackDiscoverer.findById(packs,
                archive.getFileName().toString().replaceFirst("\\.zip$", ""));
        if (pack == null) {
            Files.writeString(Path.of("build", "pack-debug.txt"), "pack not found");
            return;
        }
        ShaderConfig config = new ShaderConfig();
        config.selectedPack = pack.id();
        ShaderCompiler compiler = new ShaderCompiler(config, new ShaderDiskCache(temp.resolve("dbgcache")));
        String outText;
        try (var source = pack.openSource()) {
            String debugLine = System.getenv("CRYTHST_DEBUG_LINE");
            if (debugLine != null && !debugLine.isBlank()) {
                var stage = stageName == null ? io.mikaple.crythst.shader.pack.ProgramStage.FRAGMENT
                        : io.mikaple.crythst.shader.pack.ProgramStage.valueOf(stageName);
                var defs = ShaderCompiler.buildDefines(pack, config, stage, program == null ? "debug" : program);
                var pre = new io.mikaple.crythst.shader.lang.Preprocessor(source).defineAll(defs)
                        .lockMacros(ShaderCompiler.optionNames(pack));
                for (var option : pack.properties().options()) {
                    if (option.kind() == io.mikaple.crythst.shader.pack.ShaderProperties.ShaderOption.Kind.PROFILE
                            || option.defineStyle()) {
                        continue;
                    }
                    String v = config.option(pack.id(), option.name(), option.defaultValue());
                    if (v != null && !v.isEmpty()) {
                        pre.overrideConst(option.name(), v);
                    }
                }
                var processed = pre.process(entry);
                String[] lines = processed.source().split("\n", -1);
                int center = Integer.parseInt(debugLine.trim());
                StringBuilder dump = new StringBuilder();
                dump.append("defines=").append(defs).append("\n");
                dump.append("options=").append(pack.properties().options().stream()
                        .map(o -> o.name() + "=" + o.defaultValue() + "/" + o.kind() + "/define=" + o.defineStyle()).toList())
                        .append("\n");
                for (int i = Math.max(0, center - 3); i < Math.min(lines.length, center + 2); i++) {
                    dump.append(i + 1).append(": ").append(lines[i]).append("\n");
                }
                Files.writeString(Path.of("build", "pack-debug.txt").toAbsolutePath(), dump.toString());
                return;
            }
            var compiled = compiler.compileStage(pack, source,
                    program == null ? "debug" : program,
                    stageName == null ? io.mikaple.crythst.shader.pack.ProgramStage.FRAGMENT
                            : io.mikaple.crythst.shader.pack.ProgramStage.valueOf(stageName),
                    entry, config);
            outText = "OK " + compiled;
            if ("1".equals(System.getenv("CRYTHST_DEBUG_DIS"))) {
                Path spv = temp.resolve("dbg.spv");
                Files.write(spv, compiled.spirv());
                Files.write(Path.of("build", "dbg.spv"), compiled.spirv());
                Process proc = new ProcessBuilder("/usr/bin/spirv-dis", spv.toString())
                        .redirectErrorStream(true).start();
                outText = new String(proc.getInputStream().readAllBytes());
            }
        } catch (Throwable error) {
            java.io.StringWriter sw = new java.io.StringWriter();
            error.printStackTrace(new java.io.PrintWriter(sw));
            outText = sw.toString();
        }
        Path reportFile = Path.of("build", "pack-debug.txt").toAbsolutePath();
        Files.createDirectories(reportFile.getParent());
        Files.writeString(reportFile, outText);
    }
}



// validate5











// probe v3

// probe v3 old

// probe v4

// probe v4 old
