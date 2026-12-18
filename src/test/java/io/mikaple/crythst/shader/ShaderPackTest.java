package io.mikaple.crythst.shader;

import io.mikaple.crythst.shader.pack.ProgramKind;
import io.mikaple.crythst.shader.pack.ProgramStage;
import io.mikaple.crythst.shader.pack.ShaderPack;
import io.mikaple.crythst.shader.pack.ShaderPackDiscoverer;
import io.mikaple.crythst.shader.pack.ShaderProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ShaderPackTest {
    @TempDir
    Path temp;

    @Test
    void discoversDirectoryAndZipPacksAndParsesOptions() throws Exception {
        Path packs = temp.resolve("shaderpacks");
        Path dir = packs.resolve("SimplePack");
        Files.createDirectories(dir.resolve("shaders"));
        Files.writeString(dir.resolve("shaders/shaders.properties"), """
                # iris-like pack
                screen.SHADOWS=<empty> Shadows
                option.SHADOWS.default=true
                screen.QUALITY=cycle Quality
                option.QUALITY.values=low medium high
                option.QUALITY.default=medium
                screen.BLOOM=slider Bloom
                slider.BLOOM=0.0 1.0 0.1
                option.BLOOM.default=0.5
                profile.Low=SHADOWS false
                """);
        Files.writeString(dir.resolve("shaders/final.fsh"), """
                #version 330
                uniform sampler2D colortex0;
                in vec2 texcoord;
                out vec4 fragColor;
                void main() { fragColor = texture(colortex0, texcoord); }
                """);
        Files.writeString(dir.resolve("shaders/final.vsh"), """
                #version 330
                in vec3 vaPosition;
                void main() { gl_Position = vec4(vaPosition, 1.0); }
                """);
        Files.writeString(dir.resolve("shaders/description.txt"), "A tiny test pack");

        Path zipPack = packs.resolve("ZipPack.zip");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(zipPack))) {
            zip.putNextEntry(new ZipEntry("shaders/composite.fsh"));
            zip.write("""
                    #version 330
                    uniform sampler2D colortex0;
                    out vec4 fragColor;
                    void main() { fragColor = texture(colortex0, gl_FragCoord.xy / vec2(854.0, 480.0)); }
                    """.getBytes());
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("shaders/iris.properties"));
            zip.write("# iris\n".getBytes());
            zip.closeEntry();
        }

        List<ShaderPack> discovered = ShaderPackDiscoverer.discover(packs);
        assertEquals(2, discovered.size());

        ShaderPack simple = ShaderPackDiscoverer.findById(discovered, "SimplePack");
        assertNotNull(simple);
        assertEquals("A tiny test pack", simple.description());
        assertEquals(ProgramKind.FINAL, simple.programs().getFirst().kind());
        assertEquals(2, simple.programs().getFirst().sourceFiles().size());
        ShaderProperties properties = simple.properties();
        assertEquals(3, properties.options().size());
        assertEquals("true", properties.option("SHADOWS").defaultValue());
        assertEquals(List.of("low", "medium", "high"), properties.option("QUALITY").values());
        assertEquals(0.0, properties.option("BLOOM").min());
        assertEquals(1.0, properties.option("BLOOM").max());
        assertTrue(properties.profiles().containsKey("Low"));

        ShaderPack zip = ShaderPackDiscoverer.findById(discovered, "ZipPack");
        assertNotNull(zip);
        assertTrue(zip.isArchive());
        assertEquals(ProgramKind.COMPOSITE, zip.programs().getFirst().kind());
        assertTrue(zip.programs().getFirst().hasStage(ProgramStage.FRAGMENT));
    }

    @Test
    void discoversZipWithTopLevelWrapperDirectory(@TempDir Path dir) throws Exception {
        Path wrapped = dir.resolve("Revelation-dev (3).zip");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(wrapped))) {
            zip.putNextEntry(new ZipEntry("Revelation-dev/"));
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("Revelation-dev/shaders/composite.fsh"));
            zip.write("""
                    #version 150 compatibility
                    uniform sampler2D colortex0;
                    /* DRAWBUFFERS:0 */
                    out vec4 fragColor;
                    void main() {
                        fragColor = texture(colortex0, gl_TexCoord[0].st);
                    }
                    """.getBytes());
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("Revelation-dev/shaders/shaders.properties"));
            zip.write("profile.NAME=Test\n".getBytes());
            zip.closeEntry();
        }
        List<ShaderPack> discovered = ShaderPackDiscoverer.discover(dir);
        assertEquals(1, discovered.size(), "wrapped zip pack should be discovered");
        ShaderPack pack = ShaderPackDiscoverer.findById(discovered, "Revelation-dev (3)");
        assertNotNull(pack);
        assertEquals(1, pack.programs().size());
        try (var source = pack.openSource()) {
            assertNotNull(source.readString("shaders/composite.fsh"));
            assertNotNull(source.readString("shaders/shaders.properties"));
        }
    }
}
