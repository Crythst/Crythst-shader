package io.mikaple.crythst.shader.pack;

import io.mikaple.crythst.shader.lang.Preprocessor;
import io.mikaple.crythst.shader.compile.ShaderCompiler;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.io.IOException;

/**
 * Parser for OptiFine / Iris {@code shaders.properties}.
 *
 * <p>Supports {@code key=value} lines, {@code #} comments and backslash line
 * continuations. The parsed option declarations are converted into
 * {@link ShaderOption} instances so the UI and preprocessor agree on names,
 * defaults and value ranges.</p>
 */
public final class ShaderProperties {
    private final Map<String, String> values;
    private final Map<String, String> constants;
    private final List<ShaderOption> options;
    private final Map<String, ShaderProfile> profiles;
    private final String defaultProfile;

    private ShaderProperties(Map<String, String> values) {
        this(values, Map.of());
    }

    private ShaderProperties(Map<String, String> values, Map<String, String> constants) {
        this.values = Collections.unmodifiableMap(values);
        this.constants = Collections.unmodifiableMap(new LinkedHashMap<>(
                constants == null ? Map.of() : constants));
        Set<String> columnNames = new LinkedHashSet<>();
        for (Map.Entry<String, String> entry : values.entrySet()) {
            String key = entry.getKey();
            if (!key.startsWith("screen")) {
                continue;
            }
            Matcher matcher = Pattern.compile("\\[([A-Za-z_][A-Za-z0-9_]*)\\]")
                    .matcher(entry.getValue());
            while (matcher.find()) {
                columnNames.add(matcher.group(1));
            }
        }
        this.options = new ArrayList<>(parseOptions(values, columnNames));
        Map<String, ShaderProfile> parsedProfiles = new LinkedHashMap<>();
        String profileDefault = "";
        for (Map.Entry<String, String> entry : values.entrySet()) {
            String key = entry.getKey();
            if (!key.startsWith("profile.")) {
                continue;
            }
            String rest = key.substring("profile.".length());
            int dot = rest.indexOf('.');
            String name = dot < 0 ? rest : rest.substring(0, dot);
            String suffix = dot < 0 ? "" : rest.substring(dot + 1);
            if (name.isEmpty() || suffix.equals("label")) {
                continue;
            }
            ShaderProfile profile = parsedProfiles.computeIfAbsent(name, ShaderProfile::new);
            if (suffix.isEmpty()) {
                Map<String, String> overrides = new LinkedHashMap<>();
                parseAssignments(entry.getValue(), overrides);
                profile.values.putAll(overrides);
            } else if (suffix.equals("label")) {
                profile.label = entry.getValue().trim();
            }
        }
        this.profiles = Collections.unmodifiableMap(parsedProfiles);
        // Resolve defaults from the first profile when no explicit default exists.
        if (!parsedProfiles.isEmpty()) {
            ShaderProfile first = parsedProfiles.values().iterator().next();
            profileDefault = first.name;
            for (ShaderOption option : this.options) {
                if (!option.explicitDefault() && first.values.containsKey(option.name())) {
                    option.defaultValue = first.values.get(option.name());
                }
            }
        }
        this.defaultProfile = profileDefault;
    }

    public static ShaderProperties empty() {
        return new ShaderProperties(new LinkedHashMap<>());
    }

    public static ShaderProperties parse(String text) {
        return new ShaderProperties(parseRawValues(text));
    }

    private static List<String> logicalLines(String text) {
        List<String> logicalLines = new ArrayList<>();
        if (text == null) {
            return logicalLines;
        }
        StringBuilder current = new StringBuilder();
        for (String raw : text.split("\\R", -1)) {
            String line = raw;
            if (line.endsWith("\\")) {
                current.append(line, 0, line.length() - 1);
                continue;
            }
            current.append(line);
            logicalLines.add(current.toString());
            current.setLength(0);
        }
        if (current.length() > 0) {
            logicalLines.add(current.toString());
        }
        return logicalLines;
    }

    private static void putPropertyLine(Map<String, String> values, String line) {
        String trimmed = line.trim();
        if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("!")) {
            return;
        }
        int equals = trimmed.indexOf('=');
        if (equals < 0) {
            values.put(trimmed, "");
        } else {
            String key = trimmed.substring(0, equals).trim();
            String value = trimmed.substring(equals + 1).trim();
            if (!key.isEmpty()) {
                values.put(key, value);
            }
        }
    }

    private static Map<String, String> parseRawValues(String text) {
        Map<String, String> values = new LinkedHashMap<>();
        for (String line : logicalLines(text)) {
            putPropertyLine(values, line);
        }
        return values;
    }

    private static String firstWord(String text) {
        if (text == null) {
            return "";
        }
        String trimmed = text.trim();
        int i = 0;
        while (i < trimmed.length()
                && (Character.isLetterOrDigit(trimmed.charAt(i)) || trimmed.charAt(i) == '_')) {
            i++;
        }
        return trimmed.substring(0, i);
    }

    private static Map<String, String> parseConditionalValues(String text, Map<String, String> defines,
                                                              Map<String, String> outDefines) {
        Map<String, String> values = new LinkedHashMap<>();
        final class Cond {
            boolean parentActive = true;
            boolean thisBranch;
            boolean anyTaken;
        }
        java.util.Deque<Cond> stack = new java.util.ArrayDeque<>();
        for (String line : logicalLines(text)) {
            String trimmed = line.trim();
            boolean active = stack.isEmpty()
                    ? true : (stack.peek().parentActive && stack.peek().thisBranch);
            if (trimmed.startsWith("#")) {
                String body = trimmed.substring(1).strip();
                int space = body.indexOf(' ');
                int tab = body.indexOf('\t');
                if (space < 0 || (tab >= 0 && tab < space)) {
                    space = tab;
                }
                String command = (space < 0 ? body : body.substring(0, space)).toLowerCase(Locale.ROOT);
                String rest = space < 0 ? "" : body.substring(space + 1).strip();
                switch (command) {
                    case "if", "ifdef", "ifndef" -> {
                        Cond cond = new Cond();
                        if (!active) {
                            cond.parentActive = false;
                        } else {
                            boolean condition = switch (command) {
                                case "ifdef" -> defines.containsKey(firstWord(rest));
                                case "ifndef" -> !defines.containsKey(firstWord(rest));
                                default -> {
                                    try {
                                        yield Preprocessor.evaluateStatic(rest, defines);
                                    } catch (RuntimeException ignored) {
                                        yield false;
                                    }
                                }
                            };
                            cond.parentActive = true;
                            cond.thisBranch = condition;
                            cond.anyTaken = condition;
                        }
                        stack.push(cond);
                    }
                    case "elif" -> {
                        if (!stack.isEmpty()) {
                            Cond cond = stack.peek();
                            if (cond.parentActive && !cond.anyTaken) {
                                boolean condition;
                                try {
                                    condition = Preprocessor.evaluateStatic(rest, defines);
                                } catch (RuntimeException ignored) {
                                    condition = false;
                                }
                                if (condition) {
                                    cond.thisBranch = true;
                                    cond.anyTaken = true;
                                } else {
                                    cond.thisBranch = false;
                                }
                            } else {
                                cond.thisBranch = false;
                            }
                        }
                    }
                    case "else" -> {
                        if (!stack.isEmpty()) {
                            Cond cond = stack.peek();
                            cond.thisBranch = cond.parentActive && !cond.anyTaken;
                            cond.anyTaken = true;
                        }
                    }
                    case "endif" -> {
                        if (!stack.isEmpty()) {
                            stack.pop();
                        }
                    }
                    case "define" -> {
                        if (active && !rest.isEmpty()) {
                            int sp = -1;
                            for (int i = 0; i < rest.length(); i++) {
                                if (Character.isWhitespace(rest.charAt(i))) {
                                    sp = i;
                                    break;
                                }
                            }
                            String name = sp < 0 ? rest : rest.substring(0, sp);
                            String value = sp < 0 ? "1" : rest.substring(sp + 1).strip();
                            int comment = value.indexOf("//");
                            if (comment >= 0) {
                                value = value.substring(0, comment).strip();
                            }
                            if (!name.isEmpty() && !name.contains("(")) {
                                defines.put(name, value);
                                outDefines.put(name, value);
                            }
                        }
                    }
                    default -> {
                    }
                }
                continue;
            }
            if (active) {
                putPropertyLine(values, line);
            }
        }
        return values;
    }

    private static String readSettingsText(PackSource source) {
        StringBuilder settingsBuilder = new StringBuilder();
        for (String file : source.files()) {
            String lower = file.toLowerCase(Locale.ROOT);
            if (!lower.startsWith("shaders/") || !(lower.endsWith(".glsl")
                    || lower.endsWith(".vsh") || lower.endsWith(".fsh")
                    || lower.endsWith(".frag") || lower.endsWith(".vert")
                    || lower.endsWith(".geom") || lower.endsWith(".comp")
                    || lower.endsWith(".csh") || lower.endsWith(".inc"))) {
                continue;
            }
            if (lower.contains("/lang/") || lower.contains("/include/")) {
                continue;
            }
            try {
                String content = source.readString(file);
                if (content != null && (content.contains("#define") || content.contains("const "))) {
                    settingsBuilder.append(content).append('\n');
                }
            } catch (IOException ignored) {
            }
        }
        return settingsBuilder.length() == 0 ? null : settingsBuilder.toString();
    }

    public static ShaderProperties parse(String text, PackSource source) {
        if (source == null) {
            return parse(text);
        }
        Map<String, String> rawValues = parseRawValues(text);
        Map<String, SettingDef> defs = parseSettings(readSettingsText(source));
        Map<String, String> defines = new LinkedHashMap<>();
        for (Map.Entry<String, SettingDef> entry : defs.entrySet()) {
            SettingDef def = entry.getValue();
            if (def.defineStyle) {
                if (def.defaultValue == null || ShaderCompiler.isFalseValue(def.defaultValue)) {
                    continue;
                }
                defines.put(entry.getKey(),
                        "true".equalsIgnoreCase(def.defaultValue) ? "1" : def.defaultValue);
            } else {
                defines.put(entry.getKey(), def.defaultValue);
            }
        }
        for (Map.Entry<String, String> entry : rawValues.entrySet()) {
            String key = entry.getKey();
            if (!key.startsWith("option.") || !key.endsWith(".default")) {
                continue;
            }
            String name = key.substring("option.".length(), key.length() - ".default".length());
            String value = entry.getValue();
            SettingDef def = defs.get(name);
            boolean defineStyle = def == null || def.defineStyle;
            if (defineStyle) {
                if (value == null || ShaderCompiler.isFalseValue(value)) {
                    defines.remove(name);
                } else {
                    defines.put(name, "true".equalsIgnoreCase(value) ? "1" : value);
                }
            } else {
                defines.put(name, value);
            }
        }
        Map<String, String> propertyDefines = new LinkedHashMap<>();
        Map<String, String> filtered = parseConditionalValues(text, defines, propertyDefines);
        for (Map.Entry<String, String> entry : propertyDefines.entrySet()) {
            filtered.putIfAbsent(entry.getKey(), entry.getValue());
        }
        Map<String, String> constants = new LinkedHashMap<>(defines);
        constants.putAll(propertyDefines);
        ShaderProperties properties = new ShaderProperties(filtered, constants);
        properties.augmentOptifineOptions(source);
        return properties;
    }

    private void augmentOptifineOptions(PackSource source) {
        Map<String, String> labels = new LinkedHashMap<>();
        Map<String, String> comments = new LinkedHashMap<>();
        String lang = null;
        for (String langPath : List.of("shaders/lang/en_US.lang", "shaders/lang/en_us.lang",
                "shaders/lang/en_gb.lang")) {
            try {
                lang = source.readString(langPath);
            } catch (IOException ignored) {
            }
            if (lang != null) {
                break;
            }
        }
        StringBuilder settingsBuilder = new StringBuilder();
        for (String file : source.files()) {
            String lower = file.toLowerCase(Locale.ROOT);
            if (!lower.startsWith("shaders/") || !(lower.endsWith(".glsl")
                    || lower.endsWith(".vsh") || lower.endsWith(".fsh")
                    || lower.endsWith(".frag") || lower.endsWith(".vert")
                    || lower.endsWith(".geom") || lower.endsWith(".comp")
                    || lower.endsWith(".csh") || lower.endsWith(".inc"))) {
                continue;
            }
            if (lower.contains("/lang/") || lower.contains("/include/")) {
                continue;
            }
            try {
                String content = source.readString(file);
                if (content != null && (content.contains("#define") || content.contains("const "))) {
                    settingsBuilder.append(content).append('\n');
                }
            } catch (IOException ignored) {
            }
        }
        String settings = settingsBuilder.length() == 0 ? null : settingsBuilder.toString();
        if (lang != null) {
            for (String line : lang.split("\\R")) {
                int eq = line.indexOf('=');
                if (eq <= 0) {
                    continue;
                }
                String key = line.substring(0, eq).trim();
                String value = line.substring(eq + 1).trim();
                if (key.startsWith("option.")) {
                    String rest = key.substring("option.".length());
                    if (rest.endsWith(".comment")) {
                        comments.put(rest.substring(0, rest.length() - ".comment".length()),
                                value.replace("\\n", "\n"));
                    } else if (rest.indexOf('.') < 0) {
                        labels.put(rest, value);
                    }
                }
            }
        }
        Set<String> sliderNames = new LinkedHashSet<>(getList("sliders"));
        for (String key : values.keySet()) {
            if (key.startsWith("screen.")) {
                String rest = key.substring("screen.".length());
                String value = values.get(key);
                if (value != null && value.trim().startsWith("slider.")) {
                    // handled below
                }
            }
        }
        // Collect option identifiers referenced by screen column lists.
        Set<String> bracketColumns = new LinkedHashSet<>();
        for (Map.Entry<String, String> entry : values.entrySet()) {
            if (entry.getKey().startsWith("screen")) {
                Matcher matcher = Pattern.compile("\\[([A-Za-z_][A-Za-z0-9_]*)\\]")
                        .matcher(entry.getValue());
                while (matcher.find()) {
                    bracketColumns.add(matcher.group(1));
                }
            }
        }
        Set<String> screenTokens = new LinkedHashSet<>();
        for (Map.Entry<String, String> entry : values.entrySet()) {
            String key = entry.getKey();
            if (!key.startsWith("screen.") || key.equals("screen.columns")) {
                continue;
            }
            String rest = key.substring("screen.".length());
            if (rest.indexOf('.') >= 0) {
                continue;
            }
            String[] parts = entry.getValue().trim().split("\\s+");
            if (parts.length == 0) {
                continue;
            }
            String first = parts[0].toLowerCase(Locale.ROOT);
            boolean isColumn = bracketColumns.contains(rest) || rest.equals("columns");
            if (!isColumn && (first.equals("<empty>") || first.equals("button")
                    || first.equals("slider") || first.equals("cycle")
                    || first.equals("profile") || first.equals("<profile>"))) {
                continue; // Iris-style option declaration
            }
            if (!isColumn && (first.equals("<empty>") || first.equals("button")
                    || first.equals("slider") || first.equals("cycle")
                    || first.equals("profile") || first.equals("<profile>"))) {
                continue;
            }
            for (String token : parts) {
                String cleaned = token.trim();
                if (cleaned.isEmpty() || cleaned.startsWith("[") || cleaned.startsWith("<")
                        || cleaned.equals("]")) {
                    continue;
                }
                if (isIdentifier(cleaned)) {
                    screenTokens.add(cleaned);
                }
            }
        }

        // Parse settings.glsl for #define / const option definitions.
        Map<String, SettingDef> settingsDefs = parseSettings(settings);
        Set<String> candidates = new LinkedHashSet<>();
        for (String name : labels.keySet()) {
            if (isIdentifier(name)) {
                candidates.add(name);
            }
        }
        for (String name : sliderNames) {
            if (isIdentifier(name)) {
                candidates.add(name);
            }
        }
        for (String name : screenTokens) {
            if (settingsDefs.containsKey(name) || labels.containsKey(name) || sliderNames.contains(name)) {
                candidates.add(name);
            }
        }
        for (Map.Entry<String, SettingDef> entry : settingsDefs.entrySet()) {
            String name = entry.getKey();
            if (labels.containsKey(name) || sliderNames.contains(name)
                    || screenTokens.contains(name) || entry.getValue().values.size() > 1) {
                candidates.add(name);
            }
        }
        Set<String> existing = new LinkedHashSet<>();
        for (ShaderOption option : options) {
            existing.add(option.name());
        }
        for (String name : candidates) {
            if (existing.contains(name)) {
                ShaderOption option = option(name);
                if (option != null) {
                    option.comment = comments.getOrDefault(name, option.comment);
                }
                continue;
            }
            SettingDef def = settingsDefs.get(name);
            String label = labels.getOrDefault(name, name);
            ShaderOption option = new ShaderOption(name, label, ShaderOption.Kind.BOOLEAN);
            option.comment = comments.getOrDefault(name, "");
            String defaultValue = "false";
            List<String> valueList = List.of();
            boolean defineStyle = true;
            if (def != null) {
                defineStyle = def.defineStyle;
                defaultValue = def.defaultValue;
                valueList = def.values;
            }
            String configuredValues = values.get("option." + name + ".values");
            if (configuredValues != null && !configuredValues.isBlank()) {
                valueList = List.of(configuredValues.trim().split("\\s+"));
            }
            String configuredDefault = values.get("option." + name + ".default");
            if (configuredDefault != null) {
                defaultValue = configuredDefault.trim();
                option.explicitDefault = true;
            }
            String sliderSpec = values.get("slider." + name);
            boolean slider = sliderNames.contains(name);
            if (sliderSpec != null && !sliderSpec.isBlank()) {
                String[] parts = sliderSpec.trim().split("\\s+");
                if (parts.length >= 2) {
                    try {
                        option.min = Double.parseDouble(parts[0]);
                        option.max = Double.parseDouble(parts[1]);
                        option.step = parts.length >= 3 ? Double.parseDouble(parts[2]) : 1.0;
                        slider = true;
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
            List<Double> numericValues = new ArrayList<>();
            if (!valueList.isEmpty()) {
                for (String token : valueList) {
                    try {
                        numericValues.add(Double.parseDouble(token.replaceAll("[fF]$", "")));
                    } catch (NumberFormatException ignored) {
                    }
                }
                if (numericValues.size() != valueList.size()) {
                    slider = false;
                }
            }
            if (slider) {
                option.kind = ShaderOption.Kind.SLIDER;
                if (!valueList.isEmpty()) {
                    List<Double> numbers = numericValues;
                    if (!numbers.isEmpty()) {
                        double min = Double.POSITIVE_INFINITY;
                        double max = Double.NEGATIVE_INFINITY;
                        for (double v : numbers) {
                            min = Math.min(min, v);
                            max = Math.max(max, v);
                        }
                        option.min = min;
                        option.max = max;
                        List<Double> sorted = new ArrayList<>(numbers);
                        Collections.sort(sorted);
                        double step = 0.0;
                        for (int i = 1; i < sorted.size(); i++) {
                            double diff = sorted.get(i) - sorted.get(i - 1);
                            if (diff > 1e-9 && (step == 0.0 || diff < step)) {
                                step = diff;
                            }
                        }
                        option.step = step > 0.0 ? step : 1.0;
                    }
                }
                if (configuredDefault == null && defaultValue != null && !defaultValue.trim().isEmpty()) {
                    try {
                        double parsed = Double.parseDouble(defaultValue.trim().replaceAll("f$", ""));
                        option.defaultValue = formatNumber(parsed);
                    } catch (NumberFormatException ignored) {
                    }
                } else if (option.defaultValue == null) {
                    option.defaultValue = formatNumber(option.min);
                }
            } else if (!valueList.isEmpty()) {
                if (valueList.size() == 1) {
                    option.kind = ShaderOption.Kind.BOOLEAN;
                    option.values = List.of("true", "false");
                } else {
                    option.kind = ShaderOption.Kind.CYCLE;
                    option.values = Collections.unmodifiableList(new ArrayList<>(valueList));
                }
            } else {
                option.kind = ShaderOption.Kind.BOOLEAN;
                option.values = List.of("true", "false");
            }
            if (option.kind == ShaderOption.Kind.BOOLEAN) {
                String normalized = normalizeBooleanDefault(defaultValue);
                if (configuredDefault == null) {
                    option.defaultValue = normalized;
                }
            } else if (option.kind == ShaderOption.Kind.CYCLE) {
                String trimmed = defaultValue == null ? "" : defaultValue.trim();
                if (option.values.contains(trimmed)) {
                    option.defaultValue = trimmed;
                } else if (option.values.size() > 1) {
                    try {
                        int index = Integer.parseInt(trimmed);
                        option.defaultValue = option.values.get(Math.max(0, Math.min(option.values.size() - 1, index)));
                    } catch (NumberFormatException ignored) {
                        option.defaultValue = option.defaultValue == null ? option.values.getFirst() : option.defaultValue;
                    }
                }
            }
            if (option.defaultValue == null || option.defaultValue.isEmpty()) {
                option.defaultValue = option.kind == ShaderOption.Kind.SLIDER
                        ? formatNumber(option.min) : "false";
            }
            option.defineStyle = defineStyle;
            options.add(option);
            existing.add(name);
        }
    }

    private static String normalizeBooleanDefault(String value) {
        if (value == null) {
            return "false";
        }
        String trimmed = value.trim().toLowerCase(Locale.ROOT);
        if (trimmed.isEmpty() || trimmed.equals("false") || trimmed.equals("off") || trimmed.equals("0")
                || trimmed.equals("0.0")) {
            return "false";
        }
        return "true";
    }

    private static boolean isIdentifier(String name) {
        if (name == null || name.isEmpty()) {
            return false;
        }
        if (!(Character.isLetter(name.charAt(0)) || name.charAt(0) == '_')) {
            return false;
        }
        for (int i = 1; i < name.length(); i++) {
            char c = name.charAt(i);
            if (!(Character.isLetterOrDigit(c) || c == '_')) {
                return false;
            }
        }
        return true;
    }

    private static final class SettingDef {
        String defaultValue = "false";
        List<String> values = List.of();
        boolean defineStyle = true;
    }

    private static final Pattern SETTING_DEFINE_PATTERN = Pattern.compile(
            "^#define\\s+([A-Za-z_]\\w*)(?:\\s+(.*))?$");
    private static final Pattern SETTING_CONST_PATTERN = Pattern.compile(
            "^const\\s+(?:bool|int|uint|float|double|[iub]?vec[234]|mat[234](?:x[234])?)\\s+([A-Za-z_]\\w*)\\s*=\\s*([^;]+);.*$");
    private static final Pattern SETTING_VALUES_PATTERN = Pattern.compile("\\[([^\\]]*)\\]");

    private static Map<String, SettingDef> parseSettings(String settings) {
        Map<String, SettingDef> result = new LinkedHashMap<>();
        if (settings == null) {
            return result;
        }
        String uncommented = stripBlockComments(settings);
        for (String line : uncommented.split("\\R")) {
            String content = line;
            boolean commented = false;
            int firstNonWs = 0;
            while (firstNonWs < content.length()
                    && Character.isWhitespace(content.charAt(firstNonWs))) {
                firstNonWs++;
            }
            if (content.startsWith("//", firstNonWs)) {
                commented = true;
                content = content.substring(firstNonWs + 2);
            }
            int lineComment = content.indexOf("//");
            String code;
            String comment;
            if (lineComment >= 0) {
                code = content.substring(0, lineComment);
                comment = content.substring(lineComment + 2);
            } else {
                code = content;
                comment = "";
            }
            String trimmed = code.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            List<String> values = firstBracketValues(comment);
            Matcher dm = SETTING_DEFINE_PATTERN.matcher(trimmed);
            if (dm.matches()) {
                String name = dm.group(1);
                SettingDef def = new SettingDef();
                def.defineStyle = true;
                if (!values.isEmpty()) {
                    def.values = values;
                }
                if (commented) {
                    def.defaultValue = "false";
                } else {
                    String value = dm.group(2) == null ? "" : dm.group(2).trim();
                    def.defaultValue = value.isEmpty() ? "true" : value;
                }
                result.put(name, def);
                continue;
            }
            Matcher cm = SETTING_CONST_PATTERN.matcher(trimmed);
            if (cm.matches() && !commented) {
                String name = cm.group(1);
                String value = cm.group(2).trim().replaceAll("f$", "");
                SettingDef def = new SettingDef();
                def.defineStyle = false;
                def.defaultValue = value;
                if (!values.isEmpty()) {
                    def.values = values;
                }
                result.put(name, def);
            }
        }
        return result;
    }

    /** Removes block comments while preserving line breaks, including multi-line comments. */
    private static String stripBlockComments(String text) {
        StringBuilder out = new StringBuilder(text.length());
        int i = 0;
        int length = text.length();
        while (i < length) {
            if (i + 1 < length && text.charAt(i) == '/' && text.charAt(i + 1) == '*') {
                out.append(' ');
                out.append(' ');
                i += 2;
                while (i < length) {
                    if (i + 1 < length && text.charAt(i) == '*' && text.charAt(i + 1) == '/') {
                        out.append(' ');
                        out.append(' ');
                        i += 2;
                        break;
                    }
                    char c = text.charAt(i);
                    if (c == '\n' || c == '\r') {
                        out.append(c);
                    } else {
                        out.append(' ');
                    }
                    i++;
                }
            } else {
                out.append(text.charAt(i));
                i++;
            }
        }
        return out.toString();
    }

    /** Extracts whitespace-separated tokens from the first {@code [...]} list only. */
    private static List<String> firstBracketValues(String text) {
        if (text == null || text.isEmpty()) {
            return List.of();
        }
        Matcher matcher = SETTING_VALUES_PATTERN.matcher(text);
        if (!matcher.find()) {
            return List.of();
        }
        String valuesText = matcher.group(1);
        if (valuesText == null || valuesText.isBlank()) {
            return List.of();
        }
        return List.of(valuesText.trim().split("\\s+"));
    }

    /** Macro/option constants active while parsing shaders.properties. */
    public Map<String, String> constants() {
        return constants;
    }

    public Map<String, String> values() {
        return values;
    }

    public String get(String key) {
        return values.get(key);
    }

    public String get(String key, String fallback) {
        return values.getOrDefault(key, fallback);
    }

    public boolean getBoolean(String key, boolean fallback) {
        String value = values.get(key);
        if (value == null) {
            return fallback;
        }
        value = value.trim().toLowerCase(Locale.ROOT);
        return value.equals("true") || value.equals("on") || value.equals("1") || value.equals("yes");
    }

    public int getInt(String key, int fallback) {
        String value = values.get(key);
        if (value == null) {
            return fallback;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    public List<String> getList(String key) {
        String value = values.get(key);
        if (value == null || value.isBlank()) {
            return List.of();
        }
        return List.of(value.trim().split("\\s+"));
    }

    public List<ShaderOption> options() {
        return options;
    }

    public Map<String, ShaderProfile> profiles() {
        return profiles;
    }

    public String defaultProfile() {
        return defaultProfile;
    }

    public ShaderOption option(String name) {
        for (ShaderOption option : options) {
            if (option.name().equals(name)) {
                return option;
            }
        }
        return null;
    }

    /** True when the properties describe an Iris-native pack. */
    public boolean looksLikeIris() {
        for (String key : values.keySet()) {
            if (key.startsWith("iris.") || key.contains(".iris.") || key.equals("iris")) {
                return true;
            }
        }
        return false;
    }

    private static List<ShaderOption> parseOptions(Map<String, String> values, Set<String> columnNames) {
        Map<String, ShaderOption> options = new LinkedHashMap<>();
        Set<String> columns = new LinkedHashSet<>();
        for (Map.Entry<String, String> entry : values.entrySet()) {
            String key = entry.getKey();
            if (!key.startsWith("screen.")) {
                continue;
            }
            String rest = key.substring("screen.".length());
            if (rest.equals("columns")) {
                continue;
            }
            if (rest.endsWith(".columns")) {
                continue;
            }
            int dot = rest.indexOf('.');
            if (dot >= 0) {
                continue;
            }
            String name = rest;
            if (columnNames.contains(name)) {
                continue;
            }
            String[] parts = entry.getValue().trim().split("\\s+", 2);
            String type = parts.length > 0 ? parts[0].toLowerCase(Locale.ROOT) : "";
            if (!Set.of("<empty>", "button", "slider", "cycle", "profile", "<profile>").contains(type)) {
                // Column layout definition, not an option declaration.
                continue;
            }
            String label = parts.length > 1 ? parts[1] : name;
            ShaderOption.Kind kind = switch (type) {
                case "slider" -> ShaderOption.Kind.SLIDER;
                case "button" -> ShaderOption.Kind.BUTTON;
                case "profile", "<profile>" -> ShaderOption.Kind.PROFILE;
                case "<empty>" -> ShaderOption.Kind.BOOLEAN;
                default -> ShaderOption.Kind.CYCLE;
            };
            ShaderOption option = new ShaderOption(name, label, kind);
            option.screenColumn = 0;
            options.put(name, option);
        }
        // Parse per-option metadata.
        for (ShaderOption option : options.values()) {
            String name = option.name();
            String slider = values.get("slider." + name);
            if (slider != null) {
                String[] parts = slider.trim().split("\\s+");
                if (parts.length >= 2) {
                    try {
                        option.min = Double.parseDouble(parts[0]);
                        option.max = Double.parseDouble(parts[1]);
                        option.step = parts.length >= 3 ? Double.parseDouble(parts[2]) : 1.0;
                        option.kind = ShaderOption.Kind.SLIDER;
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
            String optionsList = values.get("option." + name + ".values");
            if (optionsList != null) {
                List<String> parsed = new ArrayList<>();
                for (String token : optionsList.trim().split("\\s+")) {
                    if (!token.isEmpty()) {
                        parsed.add(token);
                    }
                }
                option.values = Collections.unmodifiableList(parsed);
            }
            String def = values.get("option." + name + ".default");
            if (def != null) {
                option.defaultValue = def.trim();
                option.explicitDefault = true;
            }
            String comment = values.get("option." + name + ".comment");
            if (comment != null) {
                option.comment = comment.trim();
            }
        }
        for (ShaderOption option : options.values()) {
            if (option.defaultValue == null) {
                if (option.kind == ShaderOption.Kind.SLIDER) {
                    option.defaultValue = formatNumber(option.min);
                } else if (!option.values.isEmpty()) {
                    option.defaultValue = option.values.getFirst();
                } else if (option.kind == ShaderOption.Kind.BUTTON) {
                    option.defaultValue = "false";
                } else {
                    option.defaultValue = "false";
                }
            }
            if (option.values.isEmpty()) {
                if (option.kind == ShaderOption.Kind.BUTTON) {
                    option.values = List.of("true", "false");
                } else if (option.kind != ShaderOption.Kind.SLIDER
                        && option.kind != ShaderOption.Kind.PROFILE) {
                    option.values = List.of("true", "false");
                }
            }
            if (option.values.isEmpty() && option.kind != ShaderOption.Kind.SLIDER) {
                option.values = List.of("true", "false");
            }
        }
        return new ArrayList<>(options.values());
    }

    private static String formatNumber(double value) {
        if (value == Math.rint(value)) {
            return Long.toString((long) value);
        }
        return Double.toString(value);
    }

    private static void parseAssignments(String text, Map<String, String> target) {
        if (text == null) {
            return;
        }
        String[] tokens = text.trim().split("\\s+");
        int i = 0;
        while (i < tokens.length) {
            String token = tokens[i];
            int eq = token.indexOf('=');
            if (eq > 0) {
                target.put(token.substring(0, eq), token.substring(eq + 1));
                i++;
            } else if (i + 1 < tokens.length) {
                target.put(token, tokens[i + 1]);
                i += 2;
            } else {
                target.put(token, "true");
                i++;
            }
        }
    }

    /** One parsed {@code shaders.properties} screen option. */
    public static final class ShaderOption {
        public enum Kind { BOOLEAN, CYCLE, SLIDER, BUTTON, PROFILE }

        private final String name;
        private final String label;
        private Kind kind;
        private List<String> values = List.of();
        private double min;
        private double max = 1.0;
        private double step = 1.0;
        private String defaultValue;
        private boolean explicitDefault;
        private String comment = "";
        private int screenColumn;
        /** True when the option is a preprocessor macro; false for const overrides. */
        boolean defineStyle = true;

        public boolean defineStyle() {
            return defineStyle;
        }

        ShaderOption(String name, String label, Kind kind) {
            this.name = name;
            this.label = label;
            this.kind = kind;
        }

        public String name() {
            return name;
        }

        public String label() {
            return label;
        }

        public Kind kind() {
            return kind;
        }

        public List<String> values() {
            return values;
        }

        public double min() {
            return min;
        }

        public double max() {
            return max;
        }

        public double step() {
            return step;
        }

        public String defaultValue() {
            return defaultValue;
        }

        boolean explicitDefault() {
            return explicitDefault;
        }

        public String comment() {
            return comment;
        }

        public int screenColumn() {
            return screenColumn;
        }

        public void resetDefault() {
            defaultValue = null;
            explicitDefault = false;
        }
    }

    /** A named preset mapping option names to values. */
    public static final class ShaderProfile {
        private final String name;
        private String label;
        private final Map<String, String> values = new LinkedHashMap<>();

        ShaderProfile(String name) {
            this.name = name;
            this.label = name;
        }

        public String name() {
            return name;
        }

        public String label() {
            return label;
        }

        public Map<String, String> values() {
            return values;
        }
    }
}
