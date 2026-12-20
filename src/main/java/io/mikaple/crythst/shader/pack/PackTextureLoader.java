package io.mikaple.crythst.shader.pack;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Locale;

/**
 * CPU-side decoder for shader pack texture declarations produced by
 * {@link RenderTargetConfig}.
 *
 * <p>Images (PNG/JPG) are decoded through {@code javax.imageio.ImageIO} into
 * RGBA floats in the range {@code 0..1}; 8-bit sRGB values are kept as-is
 * without gamma conversion. Raw {@code .bin}/{@code .dat} textures are decoded
 * using the declared pixel format/type and converted to linear float RGBA
 * (integer types normalized to {@code 0..1}, half-floats converted to float,
 * float data copied as-is).</p>
 *
 * <p><b>Row order:</b> pixel row 0 is the first row stored in the source data
 * (the top row for PNG/JPG). GPU upload typically expects bottom-left origin,
 * so callers can use {@link DecodedTexture#flipY()} before uploading. For 3D
 * raw textures the stored layout is slice-major: {@code depth} slices of
 * {@code width * height} pixels each.</p>
 */
public final class PackTextureLoader {
    /**
     * Decoded texture data. {@code pixelsRGBA} is always packed as four floats
     * per pixel in row-major order, with {@code depth} slices of
     * {@code width * height} pixels. {@code channels} describes the number of
     * components in the source representation (1..4). {@code sourceIsByte} is
     * true when the underlying data was 8-bit normalized.
     */
    public record DecodedTexture(int width, int height, int depth, int channels,
                                 float[] pixelsRGBA, boolean sourceIsByte) {
        public DecodedTexture {
            if (width <= 0 || height <= 0 || depth <= 0) {
                throw new IllegalArgumentException("Invalid texture dimensions: "
                        + width + "x" + height + "x" + depth);
            }
            if (pixelsRGBA == null || pixelsRGBA.length != width * height * depth * 4) {
                throw new IllegalArgumentException("pixelsRGBA length does not match dimensions");
            }
        }

        public float[] pixelsRGBA() {
            return pixelsRGBA.clone();
        }

        /** Internal fast path that avoids a defensive copy while uploading. */
        public float[] peekPixelsRGBA() {
            return pixelsRGBA;
        }

        /** Returns a copy with rows flipped vertically inside every depth slice. */
        public DecodedTexture flipY() {
            float[] source = pixelsRGBA;
            float[] flipped = new float[source.length];
            int rowLength = width * 4;
            int sliceLength = rowLength * height;
            for (int z = 0; z < depth; z++) {
                int sliceBase = z * sliceLength;
                for (int y = 0; y < height; y++) {
                    System.arraycopy(source, sliceBase + y * rowLength,
                            flipped, sliceBase + (height - 1 - y) * rowLength, rowLength);
                }
            }
            return new DecodedTexture(width, height, depth, channels, flipped, sourceIsByte);
        }

        /** Converts RGBA floats to packed 8-bit RGBA bytes, clamping to {@code 0..255}. */
        public byte[] toRgba8() {
            float[] source = pixelsRGBA;
            byte[] out = new byte[source.length];
            for (int i = 0; i < source.length; i++) {
                float value = source[i];
                if (Float.isNaN(value) || value <= 0f) {
                    out[i] = 0;
                } else if (value >= 1f) {
                    out[i] = (byte) 0xff;
                } else {
                    out[i] = (byte) Math.round(value * 255f);
                }
            }
            return out;
        }
    }

    /** 8-bit RGBA image decoded directly from PNG/JPG without float expansion. */
    public record DecodedImage8(int width, int height, byte[] pixelsRGBA8) {
        public DecodedImage8 {
            if (width <= 0 || height <= 0) {
                throw new IllegalArgumentException("Invalid image dimensions: " + width + "x" + height);
            }
            if (pixelsRGBA8 == null || pixelsRGBA8.length != width * height * 4) {
                throw new IllegalArgumentException("pixelsRGBA8 length does not match dimensions");
            }
        }
    }

    /** Decodes a PNG/JPG declaration directly into packed RGBA8 bytes. */
    public static DecodedImage8 loadImageRgba8(PackSource source,
                                               RenderTargetConfig.PackTexture decl) throws IOException {
        if (decl == null || decl.external() || isExternalPath(decl.path())) {
            return null;
        }
        if (source == null) {
            throw new IOException("No pack source available for texture " + decl.name());
        }
        byte[] bytes = readPackFile(source, decl.path());
        if (bytes == null) {
            throw new IOException("Texture file not found in pack: " + decl.path());
        }
        return decodeImageRgba8(bytes, decl.path());
    }

    private static DecodedImage8 decodeImageRgba8(byte[] bytes, String path) throws IOException {
        BufferedImage image;
        try (InputStream in = new ByteArrayInputStream(bytes)) {
            image = ImageIO.read(in);
        }
        if (image == null) {
            throw new IOException("Unsupported or corrupt image texture: " + path
                    + " (ImageIO could not decode it)");
        }
        int width = image.getWidth();
        int height = image.getHeight();
        byte[] pixels = new byte[width * height * 4];
        int[] row = new int[width];
        for (int y = 0; y < height; y++) {
            image.getRGB(0, y, width, 1, row, 0, width);
            int base = y * width * 4;
            for (int x = 0; x < width; x++) {
                int argb = row[x];
                int index = base + x * 4;
                pixels[index] = (byte) ((argb >>> 16) & 0xff);
                pixels[index + 1] = (byte) ((argb >>> 8) & 0xff);
                pixels[index + 2] = (byte) (argb & 0xff);
                pixels[index + 3] = (byte) ((argb >>> 24) & 0xff);
            }
        }
        return new DecodedImage8(width, height, pixels);
    }

    private PackTextureLoader() {
    }

    /**
     * Loads and decodes the given declaration from the pack.
     *
     * @return the decoded texture, or {@code null} when {@code decl} is null or
     *         references an external resource such as {@code minecraft:...}
     * @throws IOException if the file is missing or cannot be decoded with the
     *         declared format/pixel type
     */
    public static DecodedTexture load(PackSource source, RenderTargetConfig.PackTexture decl)
            throws IOException {
        if (decl == null) {
            return null;
        }
        if (decl.external() || isExternalPath(decl.path())) {
            return null;
        }
        if (source == null) {
            throw new IOException("No pack source available for texture " + decl.name());
        }
        byte[] bytes = readPackFile(source, decl.path());
        if (bytes == null) {
            throw new IOException("Texture file not found in pack: " + decl.path());
        }
        String lowerPath = decl.path().toLowerCase(Locale.ROOT);
        boolean raw = decl.pixelFormat() != null || decl.pixelType() != null
                || lowerPath.endsWith(".bin") || lowerPath.endsWith(".dat");
        if (raw) {
            return decodeRaw(bytes, decl);
        }
        return decodeImage(bytes, decl.path());
    }

    /** True when the path uses a namespaced (non-pack) resource location. */
    public static boolean isExternalPath(String path) {
        return path == null || path.indexOf(':') > 0;
    }

    private static byte[] readPackFile(PackSource source, String path) throws IOException {
        for (String candidate : new String[]{"shaders/" + path, path, "shaders/tex/" + path}) {
            byte[] bytes = source.readBytes(candidate);
            if (bytes != null) {
                return bytes;
            }
        }
        return null;
    }

    private static DecodedTexture decodeImage(byte[] bytes, String path) throws IOException {
        BufferedImage image;
        try (InputStream in = new ByteArrayInputStream(bytes)) {
            image = ImageIO.read(in);
        }
        if (image == null) {
            throw new IOException("Unsupported or corrupt image texture: " + path
                    + " (ImageIO could not decode it)");
        }
        int width = image.getWidth();
        int height = image.getHeight();
        int channels = Math.max(1, Math.min(4, image.getColorModel().getNumComponents()));
        float[] pixels = new float[width * height * 4];
        int[] row = new int[width];
        for (int y = 0; y < height; y++) {
            image.getRGB(0, y, width, 1, row, 0, width);
            for (int x = 0; x < width; x++) {
                int argb = row[x];
                int index = (y * width + x) * 4;
                pixels[index] = ((argb >>> 16) & 0xff) / 255f;
                pixels[index + 1] = ((argb >>> 8) & 0xff) / 255f;
                pixels[index + 2] = (argb & 0xff) / 255f;
                pixels[index + 3] = ((argb >>> 24) & 0xff) / 255f;
            }
        }
        return new DecodedTexture(width, height, 1, channels, pixels, true);
    }

    private static DecodedTexture decodeRaw(byte[] bytes, RenderTargetConfig.PackTexture decl)
            throws IOException {
        String format = decl.format() == null ? "" : decl.format().toUpperCase(Locale.ROOT);
        if (format.equals("R11F_G11F_B10F")
                || (decl.pixelType() != null
                && decl.pixelType().toUpperCase(Locale.ROOT).equals("R11F_G11F_B10F"))) {
            throw new IOException("Unsupported packed pixel format R11F_G11F_B10F for texture "
                    + decl.name() + " (" + decl.path() + ")");
        }
        String pixelFormat = normalizePixelFormat(decl.pixelFormat(), format);
        int components = componentCount(pixelFormat);
        if (components <= 0) {
            throw new IOException("Unsupported pixel format " + decl.pixelFormat()
                    + " for raw texture " + decl.name());
        }
        String pixelType = normalizePixelType(decl.pixelType(), format);
        int bytesPerComponent = bytesPerComponent(pixelType);
        if (bytesPerComponent <= 0) {
            throw new IOException("Unsupported pixel type " + pixelType
                    + " for raw texture " + decl.name());
        }
        int width = decl.width();
        int height = decl.height();
        int depth = decl.is3D() ? decl.depth() : 1;
        if (width <= 0 || height <= 0 || depth <= 0) {
            throw new IOException("Raw texture " + decl.name()
                    + " requires explicit width/height/depth");
        }
        long expected = (long) width * height * depth * components * bytesPerComponent;
        if (expected != bytes.length) {
            throw new IOException("Raw texture size mismatch for " + decl.name() + " ("
                    + decl.path() + "): expected " + expected + " bytes ("
                    + width + "x" + height + "x" + depth + " " + pixelFormat + " "
                    + pixelType + "), got " + bytes.length);
        }
        int pixelCount = width * height * depth;
        float[] pixels = new float[pixelCount * 4];
        ByteBuffer buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        float[] componentsScratch = new float[Math.max(1, components)];
        for (int p = 0; p < pixelCount; p++) {
            for (int c = 0; c < components; c++) {
                componentsScratch[c] = readComponent(buffer, pixelType);
            }
            int dest = p * 4;
            switch (pixelFormat) {
                case "RED", "LUMINANCE" -> {
                    float value = componentsScratch[0];
                    pixels[dest] = value;
                    pixels[dest + 1] = value;
                    pixels[dest + 2] = value;
                    pixels[dest + 3] = 1f;
                }
                case "RED_INTEGER", "LUMINANCE_ALPHA" -> {
                    float value = componentsScratch[0];
                    pixels[dest] = value;
                    pixels[dest + 1] = value;
                    pixels[dest + 2] = value;
                    pixels[dest + 3] = components > 1 ? componentsScratch[1] : 1f;
                }
                case "RG", "RG_INTEGER" -> {
                    pixels[dest] = componentsScratch[0];
                    pixels[dest + 1] = componentsScratch[1];
                    pixels[dest + 2] = 0f;
                    pixels[dest + 3] = 1f;
                }
                case "RGB", "RGB_INTEGER" -> {
                    pixels[dest] = componentsScratch[0];
                    pixels[dest + 1] = componentsScratch[1];
                    pixels[dest + 2] = componentsScratch[2];
                    pixels[dest + 3] = 1f;
                }
                case "BGR", "BGR_INTEGER" -> {
                    pixels[dest] = componentsScratch[2];
                    pixels[dest + 1] = componentsScratch[1];
                    pixels[dest + 2] = componentsScratch[0];
                    pixels[dest + 3] = 1f;
                }
                case "RGBA", "RGBA_INTEGER" -> {
                    pixels[dest] = componentsScratch[0];
                    pixels[dest + 1] = componentsScratch[1];
                    pixels[dest + 2] = componentsScratch[2];
                    pixels[dest + 3] = componentsScratch[3];
                }
                case "BGRA", "BGRA_INTEGER" -> {
                    pixels[dest] = componentsScratch[2];
                    pixels[dest + 1] = componentsScratch[1];
                    pixels[dest + 2] = componentsScratch[0];
                    pixels[dest + 3] = componentsScratch[3];
                }
                default -> throw new IOException("Unsupported pixel format " + pixelFormat
                        + " for raw texture " + decl.name());
            }
        }
        boolean sourceIsByte = pixelType.equals("UNSIGNED_BYTE") || pixelType.equals("BYTE");
        return new DecodedTexture(width, height, depth, components, pixels, sourceIsByte);
    }

    private static String normalizePixelFormat(String declared, String internalFormat) {
        if (declared != null && !declared.isBlank()) {
            return declared.trim().toUpperCase(Locale.ROOT);
        }
        if (internalFormat.startsWith("RGBA")) {
            return "RGBA";
        }
        if (internalFormat.startsWith("RGB")) {
            return "RGB";
        }
        if (internalFormat.startsWith("RG")) {
            return "RG";
        }
        if (internalFormat.startsWith("R")) {
            return "RED";
        }
        return "";
    }

    private static String normalizePixelType(String declared, String internalFormat) {
        if (declared != null && !declared.isBlank()) {
            return declared.trim().toUpperCase(Locale.ROOT);
        }
        if (internalFormat.endsWith("32F")) {
            return "FLOAT";
        }
        if (internalFormat.endsWith("16F") || internalFormat.equals("R11F_G11F_B10F")) {
            return "HALF_FLOAT";
        }
        return "UNSIGNED_BYTE";
    }

    private static int componentCount(String pixelFormat) {
        return switch (pixelFormat) {
            case "RED", "RED_INTEGER" -> 1;
            case "RG", "RG_INTEGER", "LUMINANCE_ALPHA" -> 2;
            case "RGB", "RGB_INTEGER", "BGR", "BGR_INTEGER" -> 3;
            case "RGBA", "RGBA_INTEGER", "BGRA", "BGRA_INTEGER" -> 4;
            default -> -1;
        };
    }

    private static int bytesPerComponent(String pixelType) {
        return switch (pixelType) {
            case "UNSIGNED_BYTE", "BYTE" -> 1;
            case "UNSIGNED_SHORT", "SHORT", "HALF_FLOAT" -> 2;
            case "UNSIGNED_INT", "INT", "FLOAT" -> 4;
            default -> -1;
        };
    }

    private static float readComponent(ByteBuffer buffer, String pixelType) {
        return switch (pixelType) {
            case "UNSIGNED_BYTE" -> (buffer.get() & 0xff) / 255f;
            case "BYTE" -> Math.max(-1f, Math.min(1f, buffer.get() / 127f));
            case "UNSIGNED_SHORT" -> (buffer.getShort() & 0xffff) / 65535f;
            case "SHORT" -> Math.max(-1f, Math.min(1f, buffer.getShort() / 32767f));
            case "UNSIGNED_INT" -> (float) (Integer.toUnsignedLong(buffer.getInt()) / 4294967295.0);
            case "INT" -> Math.max(-1f, Math.min(1f, buffer.getInt() / 2147483647f));
            case "HALF_FLOAT" -> halfToFloat(buffer.getShort() & 0xffff);
            case "FLOAT" -> buffer.getFloat();
            default -> Float.NaN;
        };
    }

    /** Converts an IEEE 754 binary16 bit pattern to a Java float. */
    static float halfToFloat(int half) {
        int sign = (half >>> 15) & 1;
        int exponent = (half >>> 10) & 0x1f;
        int mantissa = half & 0x3ff;
        int bits;
        if (exponent == 0) {
            if (mantissa == 0) {
                bits = sign << 31;
            } else {
                int exp = -14;
                while ((mantissa & 0x400) == 0) {
                    mantissa <<= 1;
                    exp--;
                }
                mantissa &= 0x3ff;
                bits = (sign << 31) | ((exp + 127) << 23) | (mantissa << 13);
            }
        } else if (exponent == 31) {
            bits = (sign << 31) | 0x7f800000 | (mantissa << 13);
        } else {
            bits = (sign << 31) | ((exponent - 15 + 127) << 23) | (mantissa << 13);
        }
        return Float.intBitsToFloat(bits);
    }
}
