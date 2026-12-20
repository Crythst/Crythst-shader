package io.mikaple.crythst.shader;

import io.mikaple.crythst.shader.compile.ShadercComputeCompiler;
import io.mikaple.crythst.shader.compile.ShadercComputeCompiler.Resource;
import io.mikaple.crythst.shader.compile.ShadercComputeCompiler.ResourceKind;
import io.mikaple.crythst.shader.compile.ShadercComputeCompiler.Result;
import io.mikaple.crythst.shader.compile.ShaderCompiler;
import io.mikaple.crythst.shader.config.ShaderConfig;
import io.mikaple.crythst.shader.lang.PreprocessedSource;
import io.mikaple.crythst.shader.lang.Preprocessor;
import io.mikaple.crythst.shader.pack.PackSource;
import io.mikaple.crythst.shader.pack.ProgramStage;
import io.mikaple.crythst.shader.pack.ShaderPack;
import io.mikaple.crythst.shader.pack.ShaderPackDiscoverer;
import io.mikaple.crythst.shader.pack.ShaderProperties;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.net.JarURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

class ShadercComputeCompilerTest {
    private static final Path REVELATION_ZIP = Path.of(
            "/home/mikaple/.minecraft/versions/26.4.1-Fabric/shaderpacks/Revelation-dev (3).zip");

    @BeforeAll
    static void ensureLwjglNatives() throws Exception {
        if (System.getProperty("org.lwjgl.librarypath") != null) {
            return;
        }
        List<Path> javaJars = new ArrayList<>();
        URL core = ClassLoader.getSystemResource("org/lwjgl/system/Library.class");
        URL shaderc = ClassLoader.getSystemResource("org/lwjgl/util/shaderc/Shaderc.class");
        if (core != null && "jar".equals(core.getProtocol())) {
            javaJars.add(Path.of(((JarURLConnection) core.openConnection()).getJarFileURL().toURI()));
        }
        if (shaderc != null && "jar".equals(shaderc.getProtocol())) {
            javaJars.add(Path.of(((JarURLConnection) shaderc.openConnection()).getJarFileURL().toURI()));
        }
        if (javaJars.isEmpty()) {
            return;
        }
        List<Path> nativeJars = new ArrayList<>();
        String classifier = lwjglNativesClassifier();
        for (Path jar : javaJars) {
            Path versionDir = jar.getParent();
            Path moduleDir = versionDir == null ? null : versionDir.getParent();
            Path lwjglRoot = moduleDir == null ? null : moduleDir.getParent();
            if (lwjglRoot == null || !Files.isDirectory(lwjglRoot)) {
                continue;
            }
            try (var stream = Files.walk(lwjglRoot, 4)) {
                stream.filter(p -> {
                    String name = p.getFileName().toString();
                    return name.startsWith("lwjgl") && name.contains("-natives-")
                            && name.endsWith("-" + classifier + ".jar");
                }).forEach(nativeJars::add);
            }
        }
        if (nativeJars.isEmpty()) {
            return;
        }
        Path nativeDir = Files.createTempDirectory("crythst-lwjgl-natives-");
        byte[] buffer = new byte[8192];
        for (Path jarPath : nativeJars) {
            try (JarFile jar = new JarFile(jarPath.toFile())) {
                var entries = jar.entries();
                while (entries.hasMoreElements()) {
                    JarEntry entry = entries.nextElement();
                    String name = entry.getName();
                    if (entry.isDirectory()
                            || !(name.endsWith(".so") || name.endsWith(".dll")
                            || name.endsWith(".dylib"))) {
                        continue;
                    }
                    Path target = nativeDir.resolve(Path.of(name).getFileName().toString());
                    try (InputStream in = jar.getInputStream(entry)) {
                        Files.copy(in, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    }
                }
            }
        }
        System.setProperty("org.lwjgl.librarypath", nativeDir.toString());
    }

    private static String lwjglNativesClassifier() {
        String os = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT);
        String arch = System.getProperty("os.arch", "").toLowerCase(java.util.Locale.ROOT);
        boolean arm64 = arch.contains("aarch64") || arch.contains("arm64");
        if (os.contains("win")) {
            return arm64 ? "natives-windows-arm64" : "natives-windows";
        }
        if (os.contains("mac") || os.contains("darwin")) {
            return arm64 ? "natives-macos-arm64" : "natives-macos";
        }
        return arm64 ? "natives-linux-arm64" : "natives-linux";
    }

    @Test
    void compilesSyntheticComputeShaderAndReflectsResources() throws Exception {
        String source = """
                layout(local_size_x = 8, local_size_y = 8) in;
                const vec2 workGroupsRender = vec2(0.5, 0.25);
                const ivec3 workGroups = ivec3(16, 16, 128);
                layout(rgba16f, location = 0) writeonly uniform image2D outImage;
                uniform sampler2D texA;
                uniform usampler2D texB;
                uniform sampler3D tex3d;
                layout(std430, binding = 7) readonly buffer Data { vec4 values[4]; } data;
                uniform vec3 tint;
                uniform float scale;
                uniform float scale;
                uniform mat4 transform = mat4(1.0);
                uniform bool flag;
                uniform ivec2 pair;
                void main() {
                    ivec2 p = ivec2(gl_GlobalInvocationID.xy);
                    vec4 v = texture(texA, vec2(0.5)) + texture(tex3d, vec3(0.5));
                    uvec4 u = texelFetch(texB, p, 0);
                    vec4 combined = v * transform + vec4(tint, scale)
                            * data.values[p.x & 3] * (flag ? 1.0 : 0.0)
                            + vec4(vec2(pair) + vec2(u.xy), 0.0, 0.0);
                    imageStore(outImage, p, combined);
                }
                """;

        Result result = ShadercComputeCompiler.compile("synthetic", source,
                List.of("#extension GL_KHR_shader_subgroup_arithmetic : enable"));

        assertValidSpirv(result.spirv());
        assertEquals(8, result.localSizeX());
        assertEquals(8, result.localSizeY());
        assertEquals(1, result.localSizeZ());
        assertEquals(0.5f, result.workGroupsRelativeX());
        assertEquals(0.25f, result.workGroupsRelativeY());
        assertEquals(16, result.workGroupsX());
        assertEquals(16, result.workGroupsY());
        assertEquals(128, result.workGroupsZ());

        assertEquals(0, result.uniformBlockBinding());
        assertEquals(96, result.uniformBlockSize());
        assertEquals(0, result.uniformOffsets().get("tint"));
        assertEquals(12, result.uniformOffsets().get("scale"));
        assertEquals(16, result.uniformOffsets().get("transform"));
        assertEquals(80, result.uniformOffsets().get("flag"));
        assertEquals(88, result.uniformOffsets().get("pair"));
        assertEquals("vec3", result.uniformTypes().get("tint"));
        assertEquals("float", result.uniformTypes().get("scale"));
        assertEquals("mat4", result.uniformTypes().get("transform"));
        assertEquals("bool", result.uniformTypes().get("flag"));
        assertEquals("ivec2", result.uniformTypes().get("pair"));
        assertFalse(result.uniformOffsets().containsKey("scale2"));
        assertEquals(5, result.uniformOffsets().size());

        assertTrue(result.rewrittenSource().startsWith("#version 460 core\n"));
        assertTrue(result.rewrittenSource().contains("#extension GL_KHR_shader_subgroup_arithmetic : enable"));
        assertTrue(result.rewrittenSource().contains(
                "layout(std140, set = 0, binding = 0) uniform CrythstUniforms"));
        assertFalse(result.rewrittenSource().contains("uniform float scale ="));

        Resource image = findResource(result, "outImage");
        assertNotNull(image);
        assertEquals(ResourceKind.STORAGE_IMAGE, image.kind());
        assertEquals("image2D", image.glslType());
        assertEquals(1, image.binding());
        assertTrue(result.rewrittenSource().contains("layout ( rgba16f , set = 0 , binding = 1 )"));
        assertFalse(result.rewrittenSource().contains("location = 0"));

        Resource texA = findResource(result, "texA");
        assertNotNull(texA);
        assertEquals(ResourceKind.COMBINED_SAMPLER, texA.kind());
        assertEquals("sampler2D", texA.glslType());
        assertEquals(2, texA.binding());

        Resource texB = findResource(result, "texB");
        assertNotNull(texB);
        assertEquals(ResourceKind.COMBINED_SAMPLER, texB.kind());
        assertEquals("usampler2D", texB.glslType());
        assertEquals(3, texB.binding());

        Resource tex3d = findResource(result, "tex3d");
        assertNotNull(tex3d);
        assertEquals(ResourceKind.COMBINED_SAMPLER, tex3d.kind());
        assertEquals("sampler3D", tex3d.glslType());
        assertEquals(4, tex3d.binding());

        Resource buffer = findResource(result, "data");
        assertNotNull(buffer);
        assertEquals(ResourceKind.STORAGE_BUFFER, buffer.kind());
        assertEquals("buffer", buffer.glslType());
        assertEquals(7, buffer.binding());
        assertTrue(result.rewrittenSource().contains("binding = 7"));

        Resource uniformBlock = result.resources().stream()
                .filter(r -> r.kind() == ResourceKind.UNIFORM_BUFFER)
                .findFirst().orElse(null);
        assertNotNull(uniformBlock);
        assertEquals(0, uniformBlock.binding());
    }

    @Test
    void handlesLooseUniformArraysAndInitializers() throws Exception {
        String source = """
                layout(local_size_x = 1) in;
                writeonly uniform image2D outImage;
                uniform vec3[9] skySH;
                uniform mat4 textureMatrix = mat4(1.0);
                uniform vec4 palette[2] = vec4[2](vec4(1.0), vec4(0.0));
                void main() {
                    vec3 sum = skySH[gl_LocalInvocationIndex % 9u] + palette[0].xyz;
                    vec4 transformed = textureMatrix * vec4(sum, palette[1].w);
                    imageStore(outImage, ivec2(gl_LocalInvocationID.xy),
                            transformed + palette[1] + vec4(skySH[8], 0.0));
                }
                """;
        Result result = ShadercComputeCompiler.compile("arrays", source, List.of());
        assertValidSpirv(result.spirv());
        assertEquals(1, result.localSizeX());
        assertEquals(1, result.localSizeY());
        assertEquals(1, result.localSizeZ());
        assertNull(result.workGroupsRelativeX());
        assertNull(result.workGroupsRelativeY());
        assertNull(result.workGroupsX());
        assertNull(result.workGroupsY());
        assertNull(result.workGroupsZ());
        assertEquals("vec3[9]", result.uniformTypes().get("skySH"));
        assertEquals("mat4", result.uniformTypes().get("textureMatrix"));
        assertEquals("vec4[2]", result.uniformTypes().get("palette"));
        assertEquals(0, result.uniformOffsets().get("skySH"));
        assertEquals(144, result.uniformOffsets().get("textureMatrix"));
        assertEquals(208, result.uniformOffsets().get("palette"));
        // vec3[9] = 144, mat4 = 64, vec4[2] = 32 -> rounded to 16 = 240.
        assertEquals(240, result.uniformBlockSize());
        assertFalse(result.rewrittenSource().contains("= mat4"));
        assertFalse(result.rewrittenSource().contains("= vec4[2]"));
    }

    @Test
    void compilesRevelationKeyComputeStages() throws Exception {
        if (!Files.isRegularFile(REVELATION_ZIP)) {
            return;
        }
        ShaderPack pack = findRevelationPack();
        ShaderConfig config = new ShaderConfig();
        config.selectedPack = pack.id();

        Result grade = compilePackStage(pack, config, "shaders/world0/composite13.csh", "composite13");
        assertValidSpirv(grade.spirv());
        assertEquals(16, grade.localSizeX());
        assertEquals(16, grade.localSizeY());
        assertEquals(1, grade.localSizeZ());
        assertEquals(1.0f, grade.workGroupsRelativeX());
        assertEquals(1.0f, grade.workGroupsRelativeY());
        assertNull(grade.workGroupsX());
        assertEquals(3, grade.uniformBlockBinding());
        assertTrue(grade.uniformBlockSize() > 0);
        assertTrue(grade.uniformOffsets().containsKey("frameCounter"));
        assertTrue(grade.uniformOffsets().containsKey("viewSize"));
        assertEquals("mat4", grade.uniformTypes().get("gbufferModelView"));
        assertResource(grade, "colorimg8", ResourceKind.STORAGE_IMAGE, "image2D");
        for (String sampler : List.of("colortex0", "colortex4", "colortex6", "colortex12")) {
            assertResource(grade, sampler, ResourceKind.COMBINED_SAMPLER, "sampler2D");
        }
        assertResource(grade, "exposure", ResourceKind.STORAGE_BUFFER, "buffer");
        // All three declared SSBOs are rewritten with unique bindings even when
        // shaderc's optimizer drops the unused ones from the SPIR-V.
        assertTrue(grade.rewrittenSource().contains("buffer GlobalData"));
        assertTrue(grade.rewrittenSource().contains("buffer CloudData"));
        Resource exposure = findResource(grade, "exposure");
        assertNotNull(exposure);
        assertEquals(ResourceKind.STORAGE_BUFFER, exposure.kind());
        assertEquals(1, exposure.binding());

        Result translucent = compilePackStage(pack, config, "shaders/world0/composite4.csh", "composite4");
        assertValidSpirv(translucent.spirv());
        assertEquals(16, translucent.localSizeX());
        assertEquals(16, translucent.localSizeY());
        assertResource(translucent, "colorimg0", ResourceKind.STORAGE_IMAGE, "image2D");
        assertResource(translucent, "colorimg3", ResourceKind.STORAGE_IMAGE, "image2D");
        assertResource(translucent, "colortex4", ResourceKind.COMBINED_SAMPLER, "sampler2D");
        assertResource(translucent, "global", ResourceKind.STORAGE_BUFFER, "buffer");

        Result clouds = compilePackStage(pack, config, "shaders/world0/deferred2.csh", "deferred2");
        assertValidSpirv(clouds.spirv());
        assertEquals(16, clouds.localSizeX());
        assertEquals(16, clouds.localSizeY());
        assertNotNull(clouds.workGroupsRelativeX());
        assertNotNull(clouds.workGroupsRelativeY());
        assertResource(clouds, "cloudOriginImg", ResourceKind.STORAGE_IMAGE, "image2D");
        assertResource(clouds, "colortex7", ResourceKind.COMBINED_SAMPLER, "usampler2D");
        assertResource(clouds, "stbnVec2Tex", ResourceKind.COMBINED_SAMPLER, "sampler3D");
        assertResource(clouds, "cloudMapTex", ResourceKind.COMBINED_SAMPLER, "sampler2D");

        Result setup = compilePackStage(pack, config, "shaders/world0/setup.csh", "setup");
        assertValidSpirv(setup.spirv());
        assertEquals(16, setup.localSizeX());
        assertEquals(16, setup.localSizeY());
        assertEquals(16, setup.workGroupsX());
        assertEquals(16, setup.workGroupsY());
        assertEquals(1, setup.workGroupsZ());
        assertNull(setup.workGroupsRelativeX());
        assertResource(setup, "skyMapImg", ResourceKind.STORAGE_IMAGE, "image2D");

        Result prepareA = compilePackStage(pack, config, "shaders/world0/prepare_a.csh", "prepare_a");
        assertValidSpirv(prepareA.spirv());
        assertEquals(16, prepareA.localSizeX());
        assertEquals(16, prepareA.localSizeY());
        assertEquals(16, prepareA.workGroupsX());
        assertEquals(16, prepareA.workGroupsY());
        assertEquals(1, prepareA.workGroupsZ());
        // skyMapImg/skyMapTex expand to colorimg5/colortex5 via Load.glsl.
        assertResource(prepareA, "colorimg5", ResourceKind.STORAGE_IMAGE, "image2D");
        assertResource(prepareA, "colortex5", ResourceKind.COMBINED_SAMPLER, "sampler2D");

        Result prepare = compilePackStage(pack, config, "shaders/world0/prepare.csh", "prepare");
        assertValidSpirv(prepare.spirv());
        assertEquals(1, prepare.localSizeX());
        assertEquals(1, prepare.localSizeY());
        assertEquals(1, prepare.workGroupsX());
        assertEquals(1, prepare.workGroupsY());
        assertEquals(1, prepare.workGroupsZ());
        assertResource(prepare, "global", ResourceKind.STORAGE_BUFFER, "buffer");
        assertResource(prepare, "cloud", ResourceKind.STORAGE_BUFFER, "buffer");
        assertTrue(prepare.rewrittenSource().contains("buffer ExposureData"));

        // Subgroup extension from the entry file must be carried through by the caller.
        Result autoExposure = compilePackStage(pack, config,
                "shaders/world0/composite12.csh", "composite12");
        assertValidSpirv(autoExposure.spirv());
        assertTrue(autoExposure.rewrittenSource().contains(
                "#extension GL_KHR_shader_subgroup_arithmetic : enable"));
        assertResource(autoExposure, "exposure", ResourceKind.STORAGE_BUFFER, "buffer");
    }

    @Test
    void compilesAllRevelationWorld0ComputeStages() throws Exception {
        if (!Files.isRegularFile(REVELATION_ZIP)) {
            return;
        }
        ShaderPack pack = findRevelationPack();
        ShaderConfig config = new ShaderConfig();
        config.selectedPack = pack.id();
        List<String> computeEntries = new ArrayList<>();
        for (String file : pack.files()) {
            if (file.startsWith("shaders/world0/") && file.endsWith(".csh")) {
                computeEntries.add(file);
            }
        }
        assertFalse(computeEntries.isEmpty());
        Map<String, String> failures = new LinkedHashMap<>();
        int compiled = 0;
        for (String entry : computeEntries) {
            String name = entry.substring(entry.lastIndexOf('/') + 1,
                    entry.length() - ".csh".length());
            try {
                Result result = compilePackStage(pack, config, entry, name);
                assertValidSpirv(result.spirv());
                compiled++;
            } catch (Throwable error) {
                failures.put(entry, error.getClass().getSimpleName() + ": " + error.getMessage());
            }
        }
        if (!failures.isEmpty()) {
            fail("Revelation world0 compute stages failed (" + compiled + "/"
                    + computeEntries.size() + " compiled):\n" + failures);
        }
        assertEquals(computeEntries.size(), compiled);
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private static ShaderPack findRevelationPack() {
        List<ShaderPack> packs = ShaderPackDiscoverer.discover(REVELATION_ZIP.getParent());
        ShaderPack pack = ShaderPackDiscoverer.findById(packs, "Revelation-dev (3)");
        assertNotNull(pack, "Revelation pack not discovered from " + REVELATION_ZIP);
        return pack;
    }

    private static Result compilePackStage(ShaderPack pack, ShaderConfig config,
                                           String entryFile, String programName) throws Exception {
        try (PackSource source = pack.openSource()) {
            Map<String, String> defines = ShaderCompiler.buildDefines(pack, config,
                    ProgramStage.COMPUTE, programName);
            Preprocessor preprocessor = new Preprocessor(source).defineAll(defines);
            if (pack.properties() != null) {
                for (ShaderProperties.ShaderOption option : pack.properties().options()) {
                    if (option.kind() == ShaderProperties.ShaderOption.Kind.PROFILE
                            || option.defineStyle()) {
                        continue;
                    }
                    String value = config.option(pack.id(), option.name(), option.defaultValue());
                    if (value != null && !value.isEmpty()) {
                        preprocessor.overrideConst(option.name(), value);
                    }
                }
            }
            PreprocessedSource processed = preprocessor.process(entryFile);
            List<String> extensions = collectExtensionLines(source, processed);
            return ShadercComputeCompiler.compile(programName, processed.source(), extensions);
        }
    }

    private static final Pattern EXTENSION_LINE = Pattern.compile("^\\s*#extension\\s+(.+)$");

    private static List<String> collectExtensionLines(PackSource source,
                                                      PreprocessedSource processed) throws Exception {
        List<String> lines = new ArrayList<>();
        for (String file : processed.includedFiles()) {
            String text = source.readString(file);
            if (text == null) {
                continue;
            }
            for (String raw : text.split("\\R")) {
                String line = raw.strip();
                int comment = line.indexOf("//");
                if (comment >= 0) {
                    line = line.substring(0, comment).strip();
                }
                if (line.startsWith("//")) {
                    continue;
                }
                Matcher matcher = EXTENSION_LINE.matcher(line);
                if (matcher.matches()) {
                    lines.add("#extension " + matcher.group(1).strip());
                }
            }
        }
        return lines;
    }

    private static Resource findResource(Result result, String name) {
        for (Resource resource : result.resources()) {
            if (resource.name().equals(name)) {
                return resource;
            }
        }
        return null;
    }

    private static void assertResource(Result result, String name, ResourceKind kind, String glslType) {
        Resource resource = findResource(result, name);
        assertNotNull(resource, () -> "missing resource " + name + " in " + result.resources());
        assertEquals(kind, resource.kind(), "kind for " + name);
        assertEquals(glslType, resource.glslType(), "glsl type for " + name);
        assertTrue(resource.binding() >= 0, "binding for " + name);
    }

    private static void assertValidSpirv(byte[] spirv) throws Exception {
        assertNotNull(spirv);
        assertTrue(spirv.length >= 20 && spirv.length % 4 == 0);
        ByteBuffer buffer = ByteBuffer.wrap(spirv).order(ByteOrder.LITTLE_ENDIAN);
        int magic = buffer.getInt();
        assertEquals(0x07230203, magic, "SPIR-V magic");
        int version = buffer.getInt();
        assertEquals(1, (version >>> 16) & 0xff, "SPIR-V major version");
        assertEquals(5, (version >>> 8) & 0xff, "SPIR-V minor version");
        // Ensure all resource bindings are unique.
        Path validator = Path.of("/usr/bin/spirv-val");
        if (Files.isExecutable(validator)) {
            Path temp = Files.createTempFile("crythst-compute-", ".spv");
            try {
                Files.write(temp, spirv);
                Process process = new ProcessBuilder(validator.toString(), "--target-env",
                        "vulkan1.2", temp.toString()).redirectErrorStream(true).start();
                String output = new String(process.getInputStream().readAllBytes());
                int exit = process.waitFor();
                if (exit != 0) {
                    fail("spirv-val rejected SPIR-V: " + output);
                }
            } finally {
                Files.deleteIfExists(temp);
            }
        }
    }
}
