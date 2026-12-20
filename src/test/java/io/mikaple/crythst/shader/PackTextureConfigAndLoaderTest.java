package io.mikaple.crythst.shader;

import io.mikaple.crythst.shader.pack.PackSource;
import io.mikaple.crythst.shader.pack.PackTextureLoader;
import io.mikaple.crythst.shader.pack.RenderTargetConfig;
import io.mikaple.crythst.shader.pack.ShaderProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PackTextureConfigAndLoaderTest {
    @TempDir
    Path temp;

    @Test
    void parsesCustomTexturesImagesAndBufferSizesFromProperties() throws Exception {
        String properties = """
                texture.noise = texture/noise.png
                customTexture.scatteringLut = texture/atmosphere/Scattering_lum.bin TEXTURE_3D RGBA16F 256 128 32 RGBA HALF_FLOAT
                customTexture.transmittanceLut = texture/atmosphere/Transmittance.bin TEXTURE_2D RGBA16F 256 64 RGBA HALF_FLOAT
                customTexture.baseNoiseTex = texture/atmosphere/cloud/PerlinWorley_128.bin TEXTURE_3D R8 128 128 128 RED UNSIGNED_BYTE
                customTexture.stbnVec2Tex = texture/stbn_vec2_2Dx1D_128x128x64.dat TEXTURE_3D RG8 128 128 64 RG UNSIGNED_BYTE
                customTexture.brdfLutTex = texture/BRDF_GGX_VNDF_512_16F.dat TEXTURE_2D RG16F 512 512 RG HALF_FLOAT
                customTexture.cloudMapTex = texture/atmosphere/cloud/CloudMap.png
                customTexture.cirroLutTex = texture/atmosphere/cloud/CirrusLutRDR2.jpg
                customTexture.atlas2D = minecraft:textures/atlas/blocks.png
                customTexture.flagsTex = texture/flags.png TEXTURE_2D RGBA8 16 8 RGBA UNSIGNED_BYTE false true
                texture.deferred.colortex4 = texture/cloud.bin TEXTURE_3D RGBA8 128 64 32 RGBA UNSIGNED_BYTE

                #ifndef CLOUD_TAAU_ENABLED
                image.cloudOriginImg = cloudOriginTex RGBA RGBA16F HALF_FLOAT false true 1.0 1.0
                #elif CLOUD_TAAU_SCALE == 2
                image.cloudOriginImg = cloudOriginTex RGBA RGBA16F HALF_FLOAT false true 0.5 0.5
                #elif CLOUD_TAAU_SCALE == 3
                image.cloudOriginImg = cloudOriginTex RGBA RGBA16F HALF_FLOAT false true 0.333333 0.333333
                #elif CLOUD_TAAU_SCALE == 4
                image.cloudOriginImg = cloudOriginTex RGBA RGBA16F HALF_FLOAT false true 0.25 0.25
                #endif
                image.cloudShadowImg = cloudShadowTex RED R8 UNSIGNED_BYTE false false 512 512

                # size.buffer.colortex3 = 1.0 0.5
                size.buffer.colortex5 = 256 256
                size.buffer.colortex11 = 0.5 0.5
                """;
        Map<String, String> values = ShaderProperties.parse(properties).values();
        RenderTargetConfig config = RenderTargetConfig.parse(null, values);

        assertEquals(11, config.textures().size());
        RenderTargetConfig.PackTexture scattering = config.texture("scatteringLut");
        assertNotNull(scattering);
        assertEquals("texture/atmosphere/Scattering_lum.bin", scattering.path());
        assertEquals("TEXTURE_3D", scattering.type());
        assertTrue(scattering.is3D());
        assertEquals("RGBA16F", scattering.format());
        assertEquals(256, scattering.width());
        assertEquals(128, scattering.height());
        assertEquals(32, scattering.depth());
        assertEquals("RGBA", scattering.pixelFormat());
        assertEquals("HALF_FLOAT", scattering.pixelType());
        assertTrue(scattering.mipmap());
        assertFalse(scattering.nearest());
        assertFalse(scattering.external());

        RenderTargetConfig.PackTexture transmittance = config.texture("transmittanceLut");
        assertEquals("TEXTURE_2D", transmittance.type());
        assertEquals("RGBA16F", transmittance.format());
        assertEquals(256, transmittance.width());
        assertEquals(64, transmittance.height());
        assertEquals(1, transmittance.depth());
        assertEquals("RGBA", transmittance.pixelFormat());
        assertEquals("HALF_FLOAT", transmittance.pixelType());

        RenderTargetConfig.PackTexture baseNoise = config.texture("baseNoiseTex");
        assertEquals("TEXTURE_3D", baseNoise.type());
        assertEquals("R8", baseNoise.format());
        assertEquals(128, baseNoise.width());
        assertEquals(128, baseNoise.height());
        assertEquals(128, baseNoise.depth());
        assertEquals("RED", baseNoise.pixelFormat());
        assertEquals("UNSIGNED_BYTE", baseNoise.pixelType());

        RenderTargetConfig.PackTexture stbn = config.texture("stbnVec2Tex");
        assertEquals("RG8", stbn.format());
        assertEquals(64, stbn.depth());
        assertEquals("RG", stbn.pixelFormat());
        assertEquals("UNSIGNED_BYTE", stbn.pixelType());

        RenderTargetConfig.PackTexture brdf = config.texture("brdfLutTex");
        assertEquals("TEXTURE_2D", brdf.type());
        assertEquals("RG16F", brdf.format());
        assertEquals(512, brdf.width());
        assertEquals(512, brdf.height());
        assertEquals(1, brdf.depth());
        assertEquals("RG", brdf.pixelFormat());
        assertEquals("HALF_FLOAT", brdf.pixelType());

        RenderTargetConfig.PackTexture cloudMap = config.texture("cloudMapTex");
        assertEquals("texture/atmosphere/cloud/CloudMap.png", cloudMap.path());
        assertEquals("TEXTURE_2D", cloudMap.type());
        assertEquals("RGBA8", cloudMap.format());
        assertEquals(0, cloudMap.width());
        assertEquals(0, cloudMap.height());
        assertEquals(1, cloudMap.depth());
        assertNull(cloudMap.pixelFormat());
        assertNull(cloudMap.pixelType());
        assertFalse(cloudMap.external());

        RenderTargetConfig.PackTexture cirro = config.texture("cirroLutTex");
        assertEquals("texture/atmosphere/cloud/CirrusLutRDR2.jpg", cirro.path());
        assertEquals("TEXTURE_2D", cirro.type());

        RenderTargetConfig.PackTexture atlas = config.texture("atlas2D");
        assertEquals("minecraft:textures/atlas/blocks.png", atlas.path());
        assertTrue(atlas.external());
        assertEquals("TEXTURE_2D", atlas.type());

        RenderTargetConfig.PackTexture flags = config.texture("flagsTex");
        assertEquals(16, flags.width());
        assertEquals(8, flags.height());
        assertEquals("RGBA", flags.pixelFormat());
        assertEquals("UNSIGNED_BYTE", flags.pixelType());
        assertFalse(flags.mipmap());
        assertTrue(flags.nearest());

        assertNotNull(config.texture("noise"));
        assertEquals("texture/noise.png", config.texture("noise").path());

        RenderTargetConfig.PackTexture deferred = config.texture("deferred.colortex4");
        assertEquals("TEXTURE_3D", deferred.type());
        assertEquals("RGBA8", deferred.format());
        assertEquals(128, deferred.width());
        assertEquals(64, deferred.height());
        assertEquals(32, deferred.depth());

        RenderTargetConfig.PackImage origin = config.image("cloudOriginImg");
        assertNotNull(origin);
        assertEquals("cloudOriginTex", origin.samplerName());
        assertEquals("RGBA", origin.pixelFormat());
        assertEquals("RGBA16F", origin.internalFormat());
        assertEquals("HALF_FLOAT", origin.pixelType());
        assertFalse(origin.clear());
        assertTrue(origin.relative());
        assertEquals(0.25f, origin.width(), 0.0001f);
        assertEquals(0.25f, origin.height(), 0.0001f);
        assertEquals(1f, origin.depth(), 0.0001f);
        assertEquals(256, origin.resolveWidth(1024));
        assertEquals(256, origin.resolveHeight(1024));

        RenderTargetConfig.PackImage shadow = config.image("cloudShadowImg");
        assertNotNull(shadow);
        assertEquals("cloudShadowTex", shadow.samplerName());
        assertEquals("RED", shadow.pixelFormat());
        assertEquals("R8", shadow.internalFormat());
        assertEquals("UNSIGNED_BYTE", shadow.pixelType());
        assertFalse(shadow.clear());
        assertFalse(shadow.relative());
        assertEquals(512f, shadow.width(), 0.0001f);
        assertEquals(512f, shadow.height(), 0.0001f);
        assertEquals(512, shadow.resolveWidth(1920));
        assertEquals(512, shadow.resolveHeight(1080));

        RenderTargetConfig.BufferSize sky = config.bufferSize(5);
        assertNotNull(sky);
        assertEquals(256f, sky.width(), 0.0001f);
        assertEquals(256f, sky.height(), 0.0001f);
        assertFalse(sky.relativeWidth());
        assertFalse(sky.relativeHeight());
        assertFalse(sky.relative());
        assertEquals(256, sky.resolveWidth(1920));
        assertEquals(256, sky.resolveHeight(1080));

        RenderTargetConfig.BufferSize fog = config.bufferSize(11);
        assertNotNull(fog);
        assertTrue(fog.relativeWidth());
        assertTrue(fog.relativeHeight());
        assertTrue(fog.relative());
        assertEquals(0.5f, fog.width(), 0.0001f);
        assertEquals(0.5f, fog.height(), 0.0001f);
        assertEquals(960, fog.resolveWidth(1920));
        assertEquals(540, fog.resolveHeight(1080));
        assertNull(config.bufferSize(3));
        assertNull(config.bufferSize(99));
        assertEquals(2, config.bufferSizes().size());
    }

    @Test
    void parsesRealRevelationPropertiesFromWrappedZip() throws Exception {
        String realText = null;
        Path realProperties = Path.of("/tmp/rev/Revelation-dev/shaders/shaders.properties");
        if (Files.isRegularFile(realProperties)) {
            realText = Files.readString(realProperties);
        }
        String properties = realText != null ? realText : embeddedRevelationProperties();
        Path zip = temp.resolve("Revelation-dev.zip");
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(zip))) {
            out.putNextEntry(new ZipEntry("Revelation-dev/shaders/shaders.properties"));
            out.write(properties.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            out.closeEntry();
        }
        try (PackSource source = PackSource.zip(zip)) {
            assertTrue(source.exists("shaders/shaders.properties"), "wrapper prefix should be stripped");
            ShaderProperties parsed = ShaderProperties.parse(
                    source.readString("shaders/shaders.properties"));
            RenderTargetConfig config = RenderTargetConfig.parse(source, parsed.values());

            assertEquals(14, config.textures().size());
            RenderTargetConfig.PackTexture scattering = config.texture("scatteringLut");
            assertNotNull(scattering);
            assertEquals("TEXTURE_3D", scattering.type());
            assertEquals("RGBA16F", scattering.format());
            assertEquals(256, scattering.width());
            assertEquals(128, scattering.height());
            assertEquals(32, scattering.depth());
            assertEquals("RGBA", scattering.pixelFormat());
            assertEquals("HALF_FLOAT", scattering.pixelType());

            RenderTargetConfig.PackTexture baseNoise = config.texture("baseNoiseTex");
            assertNotNull(baseNoise);
            assertEquals("R8", baseNoise.format());
            assertEquals(128, baseNoise.width());
            assertEquals(128, baseNoise.height());
            assertEquals(128, baseNoise.depth());
            assertEquals("RED", baseNoise.pixelFormat());
            assertEquals("UNSIGNED_BYTE", baseNoise.pixelType());

            RenderTargetConfig.PackTexture brdf = config.texture("brdfLutTex");
            assertNotNull(brdf);
            assertEquals("TEXTURE_2D", brdf.type());
            assertEquals("RG16F", brdf.format());
            assertEquals(512, brdf.width());
            assertEquals(512, brdf.height());
            assertEquals(1, brdf.depth());
            assertEquals("RG", brdf.pixelFormat());
            assertEquals("HALF_FLOAT", brdf.pixelType());

            RenderTargetConfig.PackTexture cloudMap = config.texture("cloudMapTex");
            assertNotNull(cloudMap);
            assertEquals("texture/atmosphere/cloud/CloudMap.png", cloudMap.path());
            assertEquals("TEXTURE_2D", cloudMap.type());
            assertEquals(0, cloudMap.width());

            assertNotNull(config.texture("cirroLutTex"));
            assertEquals("texture/atmosphere/cloud/CirrusLutRDR2.jpg",
                    config.texture("cirroLutTex").path());
            assertNotNull(config.texture("noise"));
            assertEquals("texture/Noise2D.png", config.texture("noise").path());
            assertEquals("RG8", config.texture("stbnVec2Tex").format());
            assertEquals(64, config.texture("stbnVec2Tex").depth());

            RenderTargetConfig.PackImage origin = config.image("cloudOriginImg");
            assertNotNull(origin);
            assertTrue(origin.relative());
            assertFalse(origin.clear());
            assertEquals(0.25f, origin.width(), 0.0001f);

            RenderTargetConfig.PackImage shadow = config.image("cloudShadowImg");
            assertNotNull(shadow);
            assertFalse(shadow.relative());
            assertEquals(512f, shadow.width(), 0.0001f);
            assertEquals(512f, shadow.height(), 0.0001f);
            assertEquals("R8", shadow.internalFormat());

            assertNotNull(config.bufferSize(5));
            assertFalse(config.bufferSize(5).relative());
            assertEquals(256f, config.bufferSize(5).width(), 0.0001f);
            assertNotNull(config.bufferSize(11));
            assertTrue(config.bufferSize(11).relative());
            assertEquals(0.5f, config.bufferSize(11).width(), 0.0001f);
        }
    }

    @Test
    void decodesGeneratedPngAndRawTexturesFromDirectoryPack() throws Exception {
        Path pack = temp.resolve("pack");
        Files.createDirectories(pack.resolve("shaders/texture"));
        Files.writeString(pack.resolve("shaders/shaders.properties"), """
                customTexture.testPng = texture/test.png
                customTexture.halfBin = texture/half.bin TEXTURE_3D RGBA16F 2 1 2 RGBA HALF_FLOAT
                customTexture.r8Bin = texture/r8.bin TEXTURE_2D R8 2 2 RED UNSIGNED_BYTE
                customTexture.rg8Bin = texture/rg8.dat TEXTURE_3D RG8 2 1 1 RG UNSIGNED_BYTE
                """);

        BufferedImage image = new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0, 0, argb(128, 16, 32, 48));
        image.setRGB(1, 0, argb(255, 255, 128, 0));
        image.setRGB(0, 1, argb(0, 1, 2, 3));
        image.setRGB(1, 1, argb(255, 100, 150, 200));
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(image, "png", png));
        Files.write(pack.resolve("shaders/texture/test.png"), png.toByteArray());

        short[] halves = {
                0x3C00, 0x3800, 0x0000, 0x3C00,
                0x4000, (short) 0xBC00, 0x3400, 0x0000,
                0x0000, 0x0000, 0x3C00, 0x3800,
                0x4400, 0x4800, 0x4C00, 0x3C00
        };
        ByteBuffer halfBuffer = ByteBuffer.allocate(halves.length * 2).order(ByteOrder.LITTLE_ENDIAN);
        for (short half : halves) {
            halfBuffer.putShort(half);
        }
        Files.write(pack.resolve("shaders/texture/half.bin"), halfBuffer.array());
        Files.write(pack.resolve("shaders/texture/r8.bin"),
                new byte[]{0, 51, (byte) 128, (byte) 255});
        Files.write(pack.resolve("shaders/texture/rg8.dat"),
                new byte[]{(byte) 255, 0, 0, (byte) 255});

        try (PackSource source = PackSource.directory(pack)) {
            RenderTargetConfig config = RenderTargetConfig.parse(source,
                    ShaderProperties.parse(source.readString("shaders/shaders.properties")).values());

            PackTextureLoader.DecodedTexture pngDecoded =
                    PackTextureLoader.load(source, config.texture("testPng"));
            assertNotNull(pngDecoded);
            assertEquals(2, pngDecoded.width());
            assertEquals(2, pngDecoded.height());
            assertEquals(1, pngDecoded.depth());
            assertTrue(pngDecoded.sourceIsByte());
            float[] pixels = pngDecoded.pixelsRGBA();
            assertEquals(16, pixels.length);
            assertPixel(pixels, 0, 16 / 255f, 32 / 255f, 48 / 255f, 128 / 255f);
            assertPixel(pixels, 1, 1f, 128 / 255f, 0f, 1f);
            assertPixel(pixels, 2, 1 / 255f, 2 / 255f, 3 / 255f, 0f);
            assertPixel(pixels, 3, 100 / 255f, 150 / 255f, 200 / 255f, 1f);

            PackTextureLoader.DecodedTexture flipped = pngDecoded.flipY();
            float[] flippedPixels = flipped.pixelsRGBA();
            assertPixel(flippedPixels, 0, 1 / 255f, 2 / 255f, 3 / 255f, 0f);
            assertPixel(flippedPixels, 1, 100 / 255f, 150 / 255f, 200 / 255f, 1f);
            assertPixel(flippedPixels, 2, 16 / 255f, 32 / 255f, 48 / 255f, 128 / 255f);

            PackTextureLoader.DecodedTexture half =
                    PackTextureLoader.load(source, config.texture("halfBin"));
            assertNotNull(half);
            assertEquals(2, half.width());
            assertEquals(1, half.height());
            assertEquals(2, half.depth());
            assertEquals(4, half.channels());
            assertFalse(half.sourceIsByte());
            float[] h = half.pixelsRGBA();
            assertEquals(16, h.length);
            assertPixel(h, 0, 1f, 0.5f, 0f, 1f);
            assertPixel(h, 1, 2f, -1f, 0.25f, 0f);
            assertPixel(h, 2, 0f, 0f, 1f, 0.5f);
            assertPixel(h, 3, 4f, 8f, 16f, 1f);

            PackTextureLoader.DecodedTexture r8 =
                    PackTextureLoader.load(source, config.texture("r8Bin"));
            assertNotNull(r8);
            assertEquals(2, r8.width());
            assertEquals(2, r8.height());
            assertEquals(1, r8.channels());
            assertTrue(r8.sourceIsByte());
            float[] r8p = r8.pixelsRGBA();
            assertPixel(r8p, 0, 0f, 0f, 0f, 1f);
            assertPixel(r8p, 1, 51 / 255f, 51 / 255f, 51 / 255f, 1f);
            assertPixel(r8p, 2, 128 / 255f, 128 / 255f, 128 / 255f, 1f);
            assertPixel(r8p, 3, 1f, 1f, 1f, 1f);
            byte[] r8bytes = r8.toRgba8();
            assertArrayEquals(new byte[]{0, 0, 0, (byte) 255, (byte) 51, (byte) 51, (byte) 51, (byte) 255,
                    (byte) 128, (byte) 128, (byte) 128, (byte) 255,
                    (byte) 255, (byte) 255, (byte) 255, (byte) 255},
                    r8bytes);

            PackTextureLoader.DecodedTexture rg8 =
                    PackTextureLoader.load(source, config.texture("rg8Bin"));
            assertNotNull(rg8);
            assertEquals(2, rg8.channels());
            float[] rg = rg8.pixelsRGBA();
            assertPixel(rg, 0, 1f, 0f, 0f, 1f);
            assertPixel(rg, 1, 0f, 1f, 0f, 1f);

            // External resource paths are unsupported on the CPU pack loader.
            RenderTargetConfig externalConfig = RenderTargetConfig.parse(null,
                    Map.of("customTexture.atlas2D",
                            "minecraft:textures/atlas/blocks.png"));
            assertNull(PackTextureLoader.load(source, externalConfig.texture("atlas2D")));
        }
    }

    @Test
    void rejectsUnsupportedPackedFormatAndSizeMismatch() throws Exception {
        Path pack = temp.resolve("badpack");
        Files.createDirectories(pack.resolve("shaders/texture"));
        Files.write(pack.resolve("shaders/texture/bad.bin"), new byte[16]);
        PackSource source = PackSource.directory(pack);
        Map<String, String> properties = new LinkedHashMap<>();
        properties.put("customTexture.packed",
                "texture/bad.bin TEXTURE_2D R11F_G11F_B10F 2 2 RGB UNSIGNED_INT_10F_11F_11F_REV");
        properties.put("customTexture.mismatch",
                "texture/bad.bin TEXTURE_2D R8 2 2 RED UNSIGNED_BYTE");
        RenderTargetConfig config = RenderTargetConfig.parse(null, properties);

        IOException packedError = assertThrows(IOException.class,
                () -> PackTextureLoader.load(source, config.texture("packed")));
        assertTrue(packedError.getMessage().contains("R11F_G11F_B10F"),
                packedError.getMessage());

        IOException mismatch = assertThrows(IOException.class,
                () -> PackTextureLoader.load(source, config.texture("mismatch")));
        assertTrue(mismatch.getMessage().contains("size mismatch"), mismatch.getMessage());
    }

    private static int argb(int a, int r, int g, int b) {
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    private static void assertPixel(float[] pixels, int index,
                                    float r, float g, float b, float a) {
        int base = index * 4;
        assertEquals(r, pixels[base], 0.001f, "pixel " + index + " r");
        assertEquals(g, pixels[base + 1], 0.001f, "pixel " + index + " g");
        assertEquals(b, pixels[base + 2], 0.001f, "pixel " + index + " b");
        assertEquals(a, pixels[base + 3], 0.001f, "pixel " + index + " a");
    }

    private static String embeddedRevelationProperties() {
        return """
                texture.noise = texture/Noise2D.png
                customTexture.scatteringLut = texture/atmosphere/Scattering_lum.bin TEXTURE_3D RGBA16F 256 128 32 RGBA HALF_FLOAT
                customTexture.transmittanceLut = texture/atmosphere/Transmittance.bin TEXTURE_2D RGBA16F 256 64 RGBA HALF_FLOAT
                customTexture.irradianceLut = texture/atmosphere/Irradiance_lum.bin TEXTURE_2D RGBA16F 64 16 RGBA HALF_FLOAT
                customTexture.starmapNASA = texture/Starmap_4k_LogLuvEnc.png
                customTexture.baseNoiseTex = texture/atmosphere/cloud/PerlinWorley_128.bin TEXTURE_3D R8 128 128 128 RED UNSIGNED_BYTE
                customTexture.detailNoiseTex = texture/atmosphere/cloud/WorleyFbm_64.bin TEXTURE_3D R8 64 64 64 RED UNSIGNED_BYTE
                customTexture.cloudMapTex = texture/atmosphere/cloud/CloudMap.png
                customTexture.curlNoiseTex = texture/atmosphere/cloud/CurlNoise.png
                customTexture.cirroLutTex = texture/atmosphere/cloud/CirrusLutRDR2.jpg
                customTexture.brdfLutTex = texture/BRDF_GGX_VNDF_512_16F.dat TEXTURE_2D RG16F 512 512 RG HALF_FLOAT
                customTexture.stbnVec1Tex = texture/stbn_vec1_2Dx1D_128x128x64.dat TEXTURE_3D R8 128 128 64 RED UNSIGNED_BYTE
                customTexture.stbnVec2Tex = texture/stbn_vec2_2Dx1D_128x128x64.dat TEXTURE_3D RG8 128 128 64 RG UNSIGNED_BYTE
                customTexture.stbnUnitvec2Tex = texture/stbn_unitvec2_2Dx1D_128x128x64.dat TEXTURE_3D RG8 128 128 64 RG UNSIGNED_BYTE
                #ifndef CLOUD_TAAU_ENABLED
                image.cloudOriginImg = cloudOriginTex RGBA RGBA16F HALF_FLOAT false true 1.0 1.0
                #elif CLOUD_TAAU_SCALE == 4
                image.cloudOriginImg = cloudOriginTex RGBA RGBA16F HALF_FLOAT false true 0.25 0.25
                #endif
                image.cloudShadowImg = cloudShadowTex RED R8 UNSIGNED_BYTE false false 512 512
                size.buffer.colortex5 = 256 256
                size.buffer.colortex11 = 0.5 0.5
                """;
    }
}
