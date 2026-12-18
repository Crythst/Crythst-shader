package io.mikaple.crythst.shader.pack;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Render-target declarations extracted from shader sources and
 * {@code shaders.properties} (colortex formats, clear colors and clear flags).
 */
public final class RenderTargetConfig {
    public record Target(int index, String format, float[] clearColor, boolean clear) {
        public Target {
            clearColor = clearColor == null || clearColor.length != 4
                    ? new float[]{0f, 0f, 0f, 0f} : clearColor.clone();
        }
    }

    /** A {@code texture.<name> = ...} declaration from shaders.properties. */
    public record PackTexture(String name, String path, String type, String format,
                              int width, int height, boolean mipmap, boolean nearest) {
    }

    private static final int MAX_TARGETS = 16;
    private final Map<Integer, String> formats = new LinkedHashMap<>();
    private final Map<Integer, float[]> clearColors = new LinkedHashMap<>();
    private final Map<Integer, Boolean> clearFlags = new LinkedHashMap<>();
    private final Map<String, PackTexture> textures = new LinkedHashMap<>();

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
                if (!key.startsWith("texture.")) {
                    continue;
                }
                String name = key.substring("texture.".length()).trim();
                String value = entry.getValue() == null ? "" : entry.getValue().trim();
                if (name.isEmpty() || value.isEmpty()) {
                    continue;
                }
                String[] parts = value.split("\\s+");
                String path = parts[0];
                String type = "TEXTURE_2D";
                String format = "RGBA8";
                int width = 0;
                int height = 0;
                boolean mipmap = true;
                boolean nearest = false;
                for (int i = 1; i < parts.length; i++) {
                    String token = parts[i];
                    String upper = token.toUpperCase(Locale.ROOT);
                    if (upper.startsWith("TEXTURE_")) {
                        type = upper;
                    } else if (upper.matches("(R|RG|RGB|RGBA)\\d+(F|UI|I)?|R11F_G11F_B10F|RGB10_A2")) {
                        format = upper;
                    } else if (token.matches("\\d+")) {
                        int num = Integer.parseInt(token);
                        if (width == 0) {
                            width = num;
                        } else if (height == 0) {
                            height = num;
                        }
                    }
                }
                config.textures.put(name, new PackTexture(name, path, type, format,
                        width, height, mipmap, nearest));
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
}
