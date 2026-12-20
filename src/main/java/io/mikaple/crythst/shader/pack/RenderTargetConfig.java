package io.mikaple.crythst.shader.pack;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Render-target declarations extracted from shader sources and
 * {@code shaders.properties} (colortex formats, clear colors and clear flags),
 * plus custom pack textures, custom images and buffer size declarations.
 */
public final class RenderTargetConfig {
    public record Target(int index, String format, float[] clearColor, boolean clear) {
        public Target {
            clearColor = clearColor == null || clearColor.length != 4
                    ? new float[]{0f, 0f, 0f, 0f} : clearColor.clone();
        }
    }

    /**
     * A {@code texture.<name> = ...} or {@code customTexture.<name> = ...}
     * declaration from shaders.properties.
     *
     * <p>For simple two-entry declarations such as
     * {@code customTexture.cloudMapTex = texture/cloud.png}, width and height
     * are {@code 0} (unknown until the image is decoded), depth is {@code 1},
     * and pixelFormat/pixelType are {@code null}. Paths using a resource
     * namespace (for example {@code minecraft:textures/...}) are marked
     * {@link #external()}.</p>
     */
    public record PackTexture(String name, String path, String type, String format,
                              int width, int height, int depth,
                              String pixelFormat, String pixelType,
                              boolean mipmap, boolean nearest, boolean external) {
        /** Backwards-compatible constructor for declarations without explicit 3D/pixel details. */
        public PackTexture(String name, String path, String type, String format,
                           int width, int height, boolean mipmap, boolean nearest) {
            this(name, path, type, format, width, height, 1,
                    null, null, mipmap, nearest, isExternalPath(path));
        }

        public boolean is3D() {
            return "TEXTURE_3D".equals(type);
        }

        private static boolean isExternalPath(String path) {
            return path == null || path.indexOf(':') > 0;
        }
    }

    /**
     * An {@code image.<name> = ...} custom storage image declaration.
     * {@link #width()}, {@link #height()} and {@link #depth()} are pixel sizes
     * when {@link #relative()} is false and scale factors otherwise.
     */
    public record PackImage(String name, String samplerName, String pixelFormat,
                            String internalFormat, String pixelType,
                            boolean clear, boolean relative,
                            float width, float height, float depth) {
        public int resolveWidth(int screenWidth) {
            return relative ? Math.max(1, Math.round(screenWidth * width)) : Math.round(width);
        }

        public int resolveHeight(int screenHeight) {
            return relative ? Math.max(1, Math.round(screenHeight * height)) : Math.round(height);
        }

        public int resolveDepth(int baseDepth) {
            if (depth <= 1.0f) {
                return 1;
            }
            return relative ? Math.max(1, Math.round(baseDepth * depth)) : Math.round(depth);
        }

        public boolean is3D() {
            return depth > 1.0f;
        }
    }

    /**
     * A {@code size.buffer.colortexN = <w> <h>} declaration. Each axis is
     * either an absolute pixel count or a relative screen scale factor.
     */
    public record BufferSize(int index, float width, float height,
                             boolean relativeWidth, boolean relativeHeight) {
        public boolean relative() {
            return relativeWidth || relativeHeight;
        }

        public int resolveWidth(int screenWidth) {
            return Math.max(1, Math.round(relativeWidth ? screenWidth * width : width));
        }

        public int resolveHeight(int screenHeight) {
            return Math.max(1, Math.round(relativeHeight ? screenHeight * height : height));
        }
    }

    private static final int MAX_TARGETS = 16;
    private static final Pattern INTERNAL_FORMAT = Pattern.compile(
            "(?:R|RG|RGB|RGBA)(?:8|16|32)(?:F|UI|I)?|R11F_G11F_B10F|RGB10_A2(?:UI|I)?|RGB5_A1|RGBA2|SRGB8_ALPHA8");
    private static final Set<String> PIXEL_FORMATS = Set.of(
            "RED", "RG", "RGB", "BGR", "RGBA", "BGRA",
            "RED_INTEGER", "RG_INTEGER", "RGB_INTEGER", "BGR_INTEGER",
            "RGBA_INTEGER", "BGRA_INTEGER", "LUMINANCE", "LUMINANCE_ALPHA");
    private static final Set<String> PIXEL_TYPES = Set.of(
            "UNSIGNED_BYTE", "BYTE", "UNSIGNED_SHORT", "SHORT", "UNSIGNED_INT", "INT",
            "HALF_FLOAT", "FLOAT", "UNSIGNED_BYTE_2_3_3_REV", "UNSIGNED_BYTE_3_3_2",
            "UNSIGNED_SHORT_5_6_5", "UNSIGNED_SHORT_5_6_5_REV",
            "UNSIGNED_SHORT_4_4_4_4", "UNSIGNED_SHORT_4_4_4_4_REV",
            "UNSIGNED_SHORT_5_5_5_1", "UNSIGNED_SHORT_1_5_5_5_REV",
            "UNSIGNED_INT_8_8_8_8", "UNSIGNED_INT_8_8_8_8_REV",
            "UNSIGNED_INT_10_10_10_2", "UNSIGNED_INT_2_10_10_10_REV",
            "UNSIGNED_INT_10F_11F_11F_REV", "INT_2_10_10_10_REV");
    private static final Pattern IMAGE_KEY = Pattern.compile("image\\.(.+)");
    private static final Pattern BUFFER_SIZE_KEY = Pattern.compile("size\\.buffer\\.colortex(\\d+)");

    private final Map<Integer, String> formats = new LinkedHashMap<>();
    private final Map<Integer, float[]> clearColors = new LinkedHashMap<>();
    private final Map<Integer, Boolean> clearFlags = new LinkedHashMap<>();
    private final Map<String, PackTexture> textures = new LinkedHashMap<>();
    private final Map<String, PackImage> images = new LinkedHashMap<>();
    private final Map<Integer, BufferSize> bufferSizes = new LinkedHashMap<>();

    private RenderTargetConfig() {
    }

    public static RenderTargetConfig empty() {
        return new RenderTargetConfig();
    }

    public static RenderTargetConfig parse(PackSource source) {
        return parse(source, Map.of());
    }

    public static RenderTargetConfig parse(PackSource source, Map<String, String> propertyValues) {
        RenderTargetConfig config = new RenderTargetConfig();
        if (propertyValues != null) {
            for (Map.Entry<String, String> entry : propertyValues.entrySet()) {
                String key = entry.getKey();
                if (key == null) {
                    continue;
                }
                String value = entry.getValue() == null ? "" : entry.getValue().trim();
                if (value.isEmpty()) {
                    continue;
                }
                if (key.startsWith("texture.")) {
                    String name = key.substring("texture.".length()).trim();
                    if (!name.isEmpty()) {
                        PackTexture texture = parseTexture(name, value);
                        if (texture != null) {
                            config.textures.put(name, texture);
                        }
                    }
                } else if (key.startsWith("customTexture.")) {
                    String name = key.substring("customTexture.".length()).trim();
                    if (!name.isEmpty()) {
                        PackTexture texture = parseTexture(name, value);
                        if (texture != null) {
                            config.textures.put(name, texture);
                        }
                    }
                } else if (key.startsWith("image.")) {
                    Matcher matcher = IMAGE_KEY.matcher(key);
                    if (matcher.matches()) {
                        String name = matcher.group(1).trim();
                        PackImage image = parseImage(name, value, propertyValues);
                        if (!name.isEmpty() && image != null) {
                            config.images.put(name, image);
                        }
                    }
                } else {
                    Matcher matcher = BUFFER_SIZE_KEY.matcher(key);
                    if (matcher.matches()) {
                        int index = parseIndex(matcher.group(1));
                        BufferSize size = parseBufferSize(index, value);
                        if (index >= 0 && size != null) {
                            config.bufferSizes.put(index, size);
                        }
                    }
                }
            }
        }
        if (source == null) {
            return config;
        }
        Pattern formatPattern = Pattern.compile(
                "\\bcolortex(\\d+)Format\\s*=\\s*(RGBA\\d+(?:F|UI|I)?|RGB\\d+(?:F|UI|I)?|R\\d+(?:F|UI|I)?|RGB10_A2(?:UI)?|R11F_G11F_B10F|[A-Za-z0-9_]+)");
        Pattern clearColorPattern = Pattern.compile(
                "\\bcolortex(\\d+)ClearColor\\s*=\\s*vec4\\s*\\(([^)]*)\\)");
        Pattern clearPattern = Pattern.compile(
                "\\bcolortex(\\d+)Clear\\s*=\\s*(true|false)");
        for (String file : source.files()) {
            String lower = file.toLowerCase(Locale.ROOT);
            if (!lower.startsWith("shaders/") || lower.contains("/lang/")
                    || !(lower.endsWith(".glsl") || lower.endsWith(".vsh")
                    || lower.endsWith(".fsh") || lower.endsWith(".frag")
                    || lower.endsWith(".vert") || lower.endsWith(".inc"))) {
                continue;
            }
            String text;
            try {
                text = source.readString(file);
            } catch (IOException ignored) {
                continue;
            }
            if (text == null || !text.contains("colortex")) {
                continue;
            }
            Matcher fm = formatPattern.matcher(text);
            while (fm.find()) {
                int index = parseIndex(fm.group(1));
                if (index >= 0) {
                    config.formats.put(index, fm.group(2));
                }
            }
            Matcher cm = clearColorPattern.matcher(text);
            while (cm.find()) {
                int index = parseIndex(cm.group(1));
                float[] color = parseFloats(cm.group(2));
                if (index >= 0 && color != null) {
                    config.clearColors.put(index, color);
                }
            }
            Matcher bm = clearPattern.matcher(text);
            while (bm.find()) {
                int index = parseIndex(bm.group(1));
                if (index >= 0) {
                    config.clearFlags.put(index, Boolean.parseBoolean(bm.group(2)));
                }
            }
        }
        return config;
    }

    private static PackTexture parseTexture(String name, String value) {
        String[] parts = value.trim().split("\\s+");
        if (parts.length == 0 || parts[0].isEmpty()) {
            return null;
        }
        String path = parts[0];
        String type = "TEXTURE_2D";
        String format = "RGBA8";
        String pixelFormat = null;
        String pixelType = null;
        boolean mipmap = true;
        boolean nearest = false;
        int booleanIndex = 0;
        List<Integer> dimensions = new ArrayList<>();
        for (int i = 1; i < parts.length; i++) {
            String token = parts[i];
            String upper = token.toUpperCase(Locale.ROOT);
            if (upper.equals("TEXTURE_2D") || upper.equals("TEXTURE_3D")) {
                type = upper;
            } else if (INTERNAL_FORMAT.matcher(upper).matches()) {
                format = upper;
            } else if (PIXEL_FORMATS.contains(upper)) {
                pixelFormat = upper;
            } else if (PIXEL_TYPES.contains(upper)) {
                pixelType = upper;
            } else if (token.matches("\\d+")) {
                try {
                    dimensions.add(Integer.parseInt(token));
                } catch (NumberFormatException ignored) {
                }
            } else if (upper.equals("TRUE") || upper.equals("FALSE")) {
                boolean flag = upper.equals("TRUE");
                if (booleanIndex == 0) {
                    mipmap = flag;
                } else if (booleanIndex == 1) {
                    nearest = flag;
                }
                booleanIndex++;
            } else if (upper.equals("MIPMAP") || upper.equals("MIPMAPS")) {
                mipmap = true;
            } else if (upper.equals("NEAREST")) {
                nearest = true;
            } else if (upper.equals("LINEAR") || upper.equals("CLAMP") || upper.equals("REPEAT")) {
                // Accepted for readability, no extra state stored.
            }
        }
        boolean is3d = type.equals("TEXTURE_3D");
        int width = dimensions.size() > 0 ? dimensions.get(0) : 0;
        int height = dimensions.size() > 1 ? dimensions.get(1) : 0;
        int depth;
        if (is3d) {
            depth = dimensions.size() > 2 ? dimensions.get(2) : 0;
        } else {
            depth = 1;
        }
        return new PackTexture(name, path, type, format, width, height, depth,
                pixelFormat, pixelType, mipmap, nearest, PackTexture.isExternalPath(path));
    }

    private static PackImage parseImage(String name, String value, Map<String, String> propertyValues) {
        String[] parts = value.trim().split("\\s+");
        if (parts.length < 8) {
            return null;
        }
        String samplerName = parts[0];
        String pixelFormat = parts[1].toUpperCase(Locale.ROOT);
        String internalFormat = parts[2].toUpperCase(Locale.ROOT);
        String pixelType = parts[3].toUpperCase(Locale.ROOT);
        boolean clear = Boolean.parseBoolean(parts[4]);
        boolean relative = Boolean.parseBoolean(parts[5]);
        Float width = resolveImageFloat(parts[6], propertyValues);
        Float height = resolveImageFloat(parts[7], propertyValues);
        if (width == null || height == null) {
            return null;
        }
        float depth = 1f;
        if (parts.length > 8) {
            Float parsedDepth = resolveImageFloat(parts[8], propertyValues);
            if (parsedDepth != null) {
                depth = parsedDepth;
            }
        }
        return new PackImage(name, samplerName, pixelFormat, internalFormat, pixelType,
                clear, relative, width, height, depth);
    }

    private static Float resolveImageFloat(String token, Map<String, String> values) {
        Float direct = parseOptionalFloat(token);
        if (direct != null) {
            return direct;
        }
        if (values != null) {
            String resolved = values.get(token.trim());
            if (resolved != null) {
                String first = resolved.trim().split("\\s+")[0];
                return parseOptionalFloat(first);
            }
        }
        return null;
    }

    private static BufferSize parseBufferSize(int index, String value) {
        String[] parts = value.trim().split("\\s+");
        if (parts.length == 0) {
            return null;
        }
        ParsedSize width = parseSize(parts[0]);
        if (width == null) {
            return null;
        }
        ParsedSize height = parts.length > 1 ? parseSize(parts[1]) : width;
        if (height == null) {
            return null;
        }
        return new BufferSize(index, width.value, height.value, width.relative, height.relative);
    }

    private record ParsedSize(float value, boolean relative) {
    }

    private static ParsedSize parseSize(String token) {
        try {
            String trimmed = token.trim();
            boolean relative = trimmed.indexOf('.') >= 0 || trimmed.indexOf('e') >= 0
                    || trimmed.indexOf('E') >= 0 || trimmed.endsWith("f") || trimmed.endsWith("F");
            float value = Float.parseFloat(trimmed.replaceAll("[fF]$", ""));
            return new ParsedSize(value, relative);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static Float parseOptionalFloat(String token) {
        try {
            return Float.parseFloat(token.trim().replaceAll("[fF]$", ""));
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static int parseIndex(String text) {
        try {
            int index = Integer.parseInt(text);
            return index >= 0 && index < MAX_TARGETS ? index : -1;
        } catch (NumberFormatException ignored) {
            return -1;
        }
    }

    private static float[] parseFloats(String text) {
        String[] parts = text.split(",");
        if (parts.length != 4) {
            return null;
        }
        try {
            float[] result = new float[4];
            for (int i = 0; i < 4; i++) {
                String value = parts[i].trim().replaceAll("[fF]$", "");
                result[i] = Float.parseFloat(value);
            }
            return result;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    public boolean isDeclared(int index) {
        return formats.containsKey(index) || clearColors.containsKey(index)
                || clearFlags.containsKey(index);
    }

    public Target target(int index) {
        String format = formats.getOrDefault(index, "RGBA16F");
        float[] color = clearColors.get(index);
        if (color == null) {
            color = new float[]{0f, 0f, 0f, 1f};
        }
        boolean clear = clearFlags.getOrDefault(index, true);
        return new Target(index, format, color, clear);
    }

    public Map<Integer, String> formats() {
        return Map.copyOf(formats);
    }

    public Map<String, PackTexture> textures() {
        return Map.copyOf(textures);
    }

    public PackTexture texture(String name) {
        return textures.get(name);
    }

    public Map<String, PackImage> images() {
        return Map.copyOf(images);
    }

    public PackImage image(String name) {
        return images.get(name);
    }

    public Map<Integer, BufferSize> bufferSizes() {
        return Map.copyOf(bufferSizes);
    }

    public BufferSize bufferSize(int index) {
        return bufferSizes.get(index);
    }
}
