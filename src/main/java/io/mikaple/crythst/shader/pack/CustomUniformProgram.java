package io.mikaple.crythst.shader.pack;

import org.joml.Matrix2fc;
import org.joml.Matrix3fc;
import org.joml.Matrix4fc;
import org.joml.Vector2dc;
import org.joml.Vector2fc;
import org.joml.Vector2ic;
import org.joml.Vector3dc;
import org.joml.Vector3fc;
import org.joml.Vector3ic;
import org.joml.Vector4dc;
import org.joml.Vector4fc;
import org.joml.Vector4ic;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Self-contained evaluator for OptiFine / Iris custom uniforms declared in
 * {@code shaders.properties}:
 *
 * <pre>
 * variable.&lt;type&gt;.&lt;name&gt; = &lt;expression&gt;
 * uniform.&lt;type&gt;.&lt;name&gt;   = &lt;expression&gt;
 * </pre>
 *
 * <p>Expressions are parsed into a small AST at {@link #parse(Map)} time and
 * evaluated once per {@link #evaluateFrame(Map)} call. Variables and uniforms
 * are evaluated in declaration order (or lazily on demand for forward
 * references), with stateful {@code smooth(...)} calls retaining their state
 * between frames, matching Iris' {@code SmoothFloat} semantics.</p>
 *
 * <p><b>Matrix conventions.</b> Internally matrices are column-major, exactly
 * like JOML / OpenGL / std140: element {@code (column c, row r)} is stored at
 * {@code c * N + r}. In custom uniform expressions {@code m.2.0},
 * {@code m[2][0]} and {@code m[2].x} all mean <em>column 2, component 0</em>
 * (row 0), matching Iris 1.12.4's {@code Matrix4f.getColumn(2).x} behavior.
 * Standard-context matrices may be supplied as:
 * <ul>
 *   <li>JOML {@link Matrix4fc}, {@link Matrix3fc}, {@link Matrix2fc} — used
 *       directly via {@code get(column, row)};</li>
 *   <li>{@code float[]} — column-major (the layout produced by
 *       {@code Matrix4f.get(float[])} / std140); length 9 is mat3, length 16
 *       is mat4;</li>
 *   <li>{@code float[][]} — row-major ({@code rows[row][column]}), for
 *       convenience in callers/tests.</li>
 * </ul>
 * For {@code shadowModelViewInverse.2.0} with a JOML matrix this is
 * {@code matrix.get(2, 0)}; JOML's {@code get(int column, int row)} takes the
 * column first.</p>
 *
 * <p>Vectors may be supplied as JOML vector interfaces or as {@code float[]},
 * {@code int[]}, {@code boolean[]}, {@code double[]}, {@code long[]}. Scalar
 * numbers map integral Java types (byte/short/int/long) to {@code int} and
 * floating types (float/double) to {@code float}.</p>
 */
public final class CustomUniformProgram {
    private static final Map<String, Value> BUILTIN_CONSTANTS;
    private static final Map<String, Integer> BIOME_CATEGORY_IDS;

    static {
        Map<String, Integer> cats = new HashMap<>();
        // Ordinals of net.irisshaders.iris.parsing.BiomeCategories (Iris 1.12.4).
        cats.put("none", 0);
        cats.put("taiga", 1);
        cats.put("extreme_hills", 2);
        cats.put("hills", 2);
        cats.put("extremehills", 2);
        cats.put("jungle", 3);
        cats.put("mesa", 4);
        cats.put("badlands", 4);
        cats.put("eroded_badlands", 4);
        cats.put("wooded_badlands", 4);
        cats.put("plains", 5);
        cats.put("savanna", 6);
        cats.put("savanna_plateau", 6);
        cats.put("windswept_savanna", 6);
        cats.put("icy", 7);
        cats.put("snowy", 7);
        cats.put("snowy_plains", 7);
        cats.put("snowy_taiga", 7);
        cats.put("ice", 7);
        cats.put("frozen", 7);
        cats.put("the_end", 8);
        cats.put("end", 8);
        cats.put("beach", 9);
        cats.put("snowy_beach", 9);
        cats.put("forest", 10);
        cats.put("birch_forest", 10);
        cats.put("dark_forest", 10);
        cats.put("flower_forest", 10);
        cats.put("ocean", 11);
        cats.put("warm_ocean", 11);
        cats.put("lukewarm_ocean", 11);
        cats.put("cold_ocean", 11);
        cats.put("deep_ocean", 11);
        cats.put("frozen_ocean", 11);
        cats.put("desert", 12);
        cats.put("river", 13);
        cats.put("frozen_river", 13);
        cats.put("swamp", 14);
        cats.put("mangrove_swamp", 14);
        cats.put("mushroom", 15);
        cats.put("mushroom_fields", 15);
        cats.put("mushroom_island", 15);
        cats.put("nether", 16);
        cats.put("nether_wastes", 16);
        cats.put("crimson_forest", 16);
        cats.put("warped_forest", 16);
        cats.put("soul_sand_valley", 16);
        cats.put("basalt_deltas", 16);
        cats.put("mountain", 17);
        cats.put("meadow", 17);
        cats.put("grove", 17);
        cats.put("snowy_slopes", 17);
        cats.put("jagged_peaks", 17);
        cats.put("frozen_peaks", 17);
        cats.put("stony_peaks", 17);
        cats.put("underground", 18);
        cats.put("dripstone_caves", 18);
        cats.put("lush_caves", 18);
        cats.put("deep_dark", 18);
        cats.put("rain", 1);
        cats.put("snow", 2);
        BIOME_CATEGORY_IDS = Collections.unmodifiableMap(cats);

        Map<String, Value> builtins = new LinkedHashMap<>();
        builtins.put("CAT_NONE", Value.ofInt(0));
        builtins.put("CAT_TAIGA", Value.ofInt(1));
        builtins.put("CAT_EXTREME_HILLS", Value.ofInt(2));
        builtins.put("CAT_JUNGLE", Value.ofInt(3));
        builtins.put("CAT_MESA", Value.ofInt(4));
        builtins.put("CAT_PLAINS", Value.ofInt(5));
        builtins.put("CAT_SAVANNA", Value.ofInt(6));
        builtins.put("CAT_ICY", Value.ofInt(7));
        builtins.put("CAT_SNOWY", Value.ofInt(7));
        builtins.put("CAT_THE_END", Value.ofInt(8));
        builtins.put("CAT_BEACH", Value.ofInt(9));
        builtins.put("CAT_FOREST", Value.ofInt(10));
        builtins.put("CAT_OCEAN", Value.ofInt(11));
        builtins.put("CAT_DESERT", Value.ofInt(12));
        builtins.put("CAT_RIVER", Value.ofInt(13));
        builtins.put("CAT_SWAMP", Value.ofInt(14));
        builtins.put("CAT_MUSHROOM", Value.ofInt(15));
        builtins.put("CAT_NETHER", Value.ofInt(16));
        builtins.put("CAT_MOUNTAIN", Value.ofInt(17));
        builtins.put("CAT_UNDERGROUND", Value.ofInt(18));
        builtins.put("PPT_NONE", Value.ofInt(0));
        builtins.put("PPT_RAIN", Value.ofInt(1));
        builtins.put("PPT_SNOW", Value.ofInt(2));
        builtins.put("PI", Value.ofFloat((float) Math.PI));
        builtins.put("E", Value.ofFloat((float) Math.E));
        BUILTIN_CONSTANTS = Collections.unmodifiableMap(builtins);
    }

    private final Map<String, Declaration> declarations = new LinkedHashMap<>();
    private final Map<String, Declaration> declarationsByName = new LinkedHashMap<>();
    private final Set<String> warnings = Collections.synchronizedSet(new LinkedHashSet<>());

    private CustomUniformProgram() {
    }

    /**
     * Parses custom variable/uniform declarations from {@code shaders.properties}.
     * Entries are processed in map iteration order (use a {@link LinkedHashMap},
     * as {@link ShaderProperties#values()} does). Malformed entries and
     * unparsable expressions are ignored with a warning rather than throwing.
     */
    public static CustomUniformProgram parse(Map<String, String> propertiesValues) {
        CustomUniformProgram program = new CustomUniformProgram();
        if (propertiesValues == null) {
            return program;
        }
        for (Map.Entry<String, String> entry : propertiesValues.entrySet()) {
            String key = entry.getKey();
            if (key == null) {
                continue;
            }
            boolean isUniform;
            String rest;
            if (key.startsWith("variable.")) {
                isUniform = false;
                rest = key.substring("variable.".length());
            } else if (key.startsWith("uniform.")) {
                isUniform = true;
                rest = key.substring("uniform.".length());
            } else {
                continue;
            }
            int firstDot = rest.indexOf('.');
            if (firstDot <= 0 || firstDot == rest.length() - 1 || rest.indexOf('.', firstDot + 1) >= 0) {
                program.warn("Ignoring malformed custom uniform declaration: " + key);
                continue;
            }
            String typeName = rest.substring(0, firstDot).trim();
            String name = rest.substring(firstDot + 1).trim();
            if (!isValidIdentifier(name)) {
                program.warn("Ignoring custom uniform with invalid name: " + key);
                continue;
            }
            Value.Type type = Value.Type.fromDeclarationName(typeName);
            if (type == null) {
                program.warn("Ignoring custom uniform with unsupported type: " + key);
                continue;
            }
            String expressionText = entry.getValue();
            if (expressionText == null || expressionText.trim().isEmpty()) {
                program.warn("Ignoring custom uniform with empty expression: " + key);
                continue;
            }
            if (program.declarationsByName.containsKey(name)) {
                program.warn("Ignoring duplicated custom uniform name: " + name);
                continue;
            }
            try {
                Expr expression = new Parser(expressionText).parse();
                Declaration declaration = new Declaration(name, type, isUniform, expression);
                program.declarations.put(name, declaration);
                program.declarationsByName.put(name, declaration);
            } catch (RuntimeException ex) {
                program.warn("Failed to parse custom uniform " + name + ": " + ex.getMessage());
            }
        }
        return program;
    }

    private static boolean isValidIdentifier(String name) {
        if (name == null || name.isEmpty()) {
            return false;
        }
        char first = name.charAt(0);
        if (!(Character.isLetter(first) || first == '_')) {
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

    private void warn(String message) {
        warnings.add(message);
    }

    /** Maps a Minecraft biome path (for example {@code "plains"}) to Iris' CAT_* id. */
    public static int biomeCategoryId(String biomeName) {
        if (biomeName == null) {
            return 5;
        }
        String normalized = biomeName.toLowerCase(Locale.ROOT);
        int slash = normalized.lastIndexOf('/');
        if (slash >= 0) {
            normalized = normalized.substring(slash + 1);
        }
        int colon = normalized.lastIndexOf(':');
        if (colon >= 0) {
            normalized = normalized.substring(colon + 1);
        }
        return BIOME_CATEGORY_IDS.getOrDefault(normalized, 5);
    }

    public boolean isEmpty() {
        return declarations.isEmpty();
    }

    public int size() {
        return declarations.size();
    }

    /** Declared names in shaders.properties order. */
    public Set<String> declaredNames() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(declarations.keySet()));
    }

    /** Declared types in shaders.properties order. */
    public Map<String, Value.Type> declaredTypes() {
        Map<String, Value.Type> result = new LinkedHashMap<>();
        for (Declaration declaration : declarations.values()) {
            result.put(declaration.name, declaration.type);
        }
        return Collections.unmodifiableMap(result);
    }

    /** Warnings collected while parsing or evaluating (deduplicated). */
    public Set<String> warnings() {
        synchronized (warnings) {
            return Collections.unmodifiableSet(new LinkedHashSet<>(warnings));
        }
    }

    /**
     * Evaluates one frame using the default frame delta of {@code 1/60} second.
     */
    public Map<String, Value> evaluateFrame(Map<String, Object> standard) {
        return evaluateFrame(standard, 1.0f / 60.0f);
    }

    /**
     * Evaluates every declared variable/uniform for one frame.
     *
     * @param standard      standard uniforms and option constants. Numbers,
     *                      booleans, JOML vectors/matrices, and float/int/boolean
     *                      arrays are accepted; see the class documentation for
     *                      matrix layout conventions. Missing identifiers
     *                      evaluate to zero/false/zero-vector and emit a
     *                      one-time warning.
     * @param deltaSeconds  elapsed frame time in seconds, used by stateful
     *                      {@code smooth(...)} calls.
     * @return unmodifiable map of declared name to typed {@link Value}, in
     *         declaration order.
     */
    public Map<String, Value> evaluateFrame(Map<String, Object> standard, float deltaSeconds) {
        Frame frame = new Frame(standard, deltaSeconds);
        Map<String, Value> result = new LinkedHashMap<>();
        for (Declaration declaration : declarations.values()) {
            result.put(declaration.name, frame.evaluate(declaration));
        }
        return Collections.unmodifiableMap(result);
    }

    private static final class Declaration {
        final String name;
        final Value.Type type;
        final boolean uniform;
        final Expr expr;

        Declaration(String name, Value.Type type, boolean uniform, Expr expr) {
            this.name = name;
            this.type = type;
            this.uniform = uniform;
            this.expr = expr;
        }
    }

    private final class Frame {
        final Map<String, Value> standard = new HashMap<>();
        final Map<String, Value> locals = new HashMap<>();
        final Set<String> evaluating = new HashSet<>();
        final float deltaSeconds;

        void warnOnce(String message) {
            warn(message);
        }

        Frame(Map<String, Object> rawStandard, float deltaSeconds) {
            if (rawStandard != null) {
                for (Map.Entry<String, Object> entry : rawStandard.entrySet()) {
                    if (entry.getKey() == null || entry.getValue() == null) {
                        continue;
                    }
                    Value converted = fromStandard(entry.getValue());
                    if (converted != null) {
                        standard.put(entry.getKey(), converted);
                    }
                }
            }
            this.deltaSeconds = Float.isFinite(deltaSeconds) && deltaSeconds > 0f ? deltaSeconds : 0f;
        }

        Value resolve(String name) {
            Value local = locals.get(name);
            if (local != null) {
                return local;
            }
            Declaration declaration = declarationsByName.get(name);
            if (declaration != null) {
                return evaluate(declaration);
            }
            Value builtIn = standard.get(name);
            if (builtIn != null) {
                return builtIn;
            }
            Value constant = BUILTIN_CONSTANTS.get(name);
            if (constant != null) {
                return constant;
            }
            if (name.equals("true")) {
                return Value.ofBool(true);
            }
            if (name.equals("false")) {
                return Value.ofBool(false);
            }
            warn("Unknown custom uniform identifier: " + name);
            return Value.ofFloat(0f);
        }

        Value evaluate(Declaration declaration) {
            Value existing = locals.get(declaration.name);
            if (existing != null) {
                return existing;
            }
            if (!evaluating.add(declaration.name)) {
                warn("Circular custom uniform reference involving: " + declaration.name);
                return Value.ofFloat(0f);
            }
            Value result;
            try {
                result = convertTo(declaration.expr.eval(this), declaration.type);
            } catch (RuntimeException ex) {
                warn("Failed to evaluate custom uniform " + declaration.name + ": " + ex.getMessage());
                result = convertTo(Value.ofFloat(0f), declaration.type);
            } finally {
                evaluating.remove(declaration.name);
            }
            locals.put(declaration.name, result);
            return result;
        }
    }

    // ------------------------------------------------------------------
    // Standard-context conversion
    // ------------------------------------------------------------------

    private static Value fromStandard(Object obj) {
        if (obj == null) {
            return null;
        }
        if (obj instanceof Value value) {
            return value;
        }
        if (obj instanceof Boolean b) {
            return Value.ofBool(b);
        }
        if (obj instanceof Float f) {
            return Value.ofFloat(f);
        }
        if (obj instanceof Double d) {
            return Value.ofFloat(d.floatValue());
        }
        if (obj instanceof Integer i) {
            return Value.ofInt(i);
        }
        if (obj instanceof Short s) {
            return Value.ofInt(s.intValue());
        }
        if (obj instanceof Byte b) {
            return Value.ofInt(b.intValue());
        }
        if (obj instanceof Long l) {
            return Value.ofInt(l.intValue());
        }
        if (obj instanceof Number n) {
            return Value.ofFloat(n.floatValue());
        }
        if (obj instanceof Character c) {
            return Value.ofInt(c);
        }
        if (obj instanceof Enum<?> e) {
            return Value.ofInt(e.ordinal());
        }
        if (obj instanceof String s) {
            return fromStandardString(s);
        }
        if (obj instanceof float[] a) {
            return floatArrayToValue(a, true);
        }
        if (obj instanceof double[] a) {
            float[] copy = new float[a.length];
            for (int i = 0; i < a.length; i++) {
                copy[i] = (float) a[i];
            }
            return floatArrayToValue(copy, true);
        }
        if (obj instanceof int[] a) {
            return intArrayToValue(a);
        }
        if (obj instanceof long[] a) {
            int[] copy = new int[a.length];
            for (int i = 0; i < a.length; i++) {
                copy[i] = (int) a[i];
            }
            return intArrayToValue(copy);
        }
        if (obj instanceof boolean[] a) {
            return booleanArrayToValue(a);
        }
        if (obj instanceof float[][] rows) {
            return matrixFromFloatRows(rows);
        }
        if (obj instanceof double[][] rows) {
            float[][] copy = new float[rows.length][];
            for (int r = 0; r < rows.length; r++) {
                copy[r] = new float[rows[r].length];
                for (int c = 0; c < rows[r].length; c++) {
                    copy[r][c] = (float) rows[r][c];
                }
            }
            return matrixFromFloatRows(copy);
        }
        if (obj instanceof List<?> list) {
            return listToValue(list);
        }
        if (obj instanceof Matrix4fc m) {
            float[] a = new float[16];
            for (int c = 0; c < 4; c++) {
                for (int r = 0; r < 4; r++) {
                    a[c * 4 + r] = m.get(c, r);
                }
            }
            return Value.ofFloatMatrix(a, 4);
        }
        if (obj instanceof Matrix3fc m) {
            float[] a = new float[9];
            for (int c = 0; c < 3; c++) {
                for (int r = 0; r < 3; r++) {
                    a[c * 3 + r] = m.get(c, r);
                }
            }
            return Value.ofFloatMatrix(a, 3);
        }
        if (obj instanceof Matrix2fc m) {
            float[] a = new float[4];
            for (int c = 0; c < 2; c++) {
                for (int r = 0; r < 2; r++) {
                    a[c * 2 + r] = m.get(c, r);
                }
            }
            return Value.ofFloatMatrix(a, 2);
        }
        if (obj instanceof Vector4fc v) {
            return Value.ofFloatVector(v.x(), v.y(), v.z(), v.w());
        }
        if (obj instanceof Vector3fc v) {
            return Value.ofFloatVector(v.x(), v.y(), v.z());
        }
        if (obj instanceof Vector2fc v) {
            return Value.ofFloatVector(v.x(), v.y());
        }
        if (obj instanceof Vector4dc v) {
            return Value.ofFloatVector((float) v.x(), (float) v.y(), (float) v.z(), (float) v.w());
        }
        if (obj instanceof Vector3dc v) {
            return Value.ofFloatVector((float) v.x(), (float) v.y(), (float) v.z());
        }
        if (obj instanceof Vector2dc v) {
            return Value.ofFloatVector((float) v.x(), (float) v.y());
        }
        if (obj instanceof Vector4ic v) {
            return Value.ofIntVector(v.x(), v.y(), v.z(), v.w());
        }
        if (obj instanceof Vector3ic v) {
            return Value.ofIntVector(v.x(), v.y(), v.z());
        }
        if (obj instanceof Vector2ic v) {
            return Value.ofIntVector(v.x(), v.y());
        }
        return Value.ofString(String.valueOf(obj));
    }

    private static Value fromStandardString(String s) {
        String trimmed = s.trim();
        if (trimmed.isEmpty()) {
            return Value.ofString(s);
        }
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.equals("true")) {
            return Value.ofBool(true);
        }
        if (lower.equals("false")) {
            return Value.ofBool(false);
        }
        // Numeric strings (including float/scientific forms).
        if (trimmed.matches("[+-]?\\d+")) {
            try {
                long value = Long.parseLong(trimmed);
                if (value >= Integer.MIN_VALUE && value <= Integer.MAX_VALUE) {
                    return Value.ofInt((int) value);
                }
                return Value.ofFloat((float) value);
            } catch (NumberFormatException ignored) {
                // fall through
            }
        }
        if (trimmed.matches("[+-]?(?:\\d+\\.\\d*|\\.\\d+|\\d+)(?:[eE][+-]?\\d+)?")) {
            try {
                return Value.ofFloat(Float.parseFloat(trimmed));
            } catch (NumberFormatException ignored) {
                // fall through
            }
        }
        String key = lower;
        int colon = key.indexOf(':');
        if (colon >= 0) {
            key = key.substring(colon + 1);
        }
        int dot = key.lastIndexOf('.');
        if (dot >= 0) {
            key = key.substring(dot + 1);
        }
        if (key.startsWith("cat_")) {
            key = key.substring(4);
        }
        Integer category = BIOME_CATEGORY_IDS.get(key);
        if (category != null) {
            return Value.ofInt(category);
        }
        return Value.ofString(s);
    }

    private static Value floatArrayToValue(float[] a, boolean allowMatrix) {
        if (a == null || a.length == 0) {
            return Value.ofFloat(0f);
        }
        if (a.length == 1) {
            return Value.ofFloat(a[0]);
        }
        if (a.length == 2 || a.length == 3 || a.length == 4) {
            return Value.ofFloatVector(a.clone());
        }
        if (allowMatrix && a.length == 9) {
            return Value.ofFloatMatrix(a, 3);
        }
        if (allowMatrix && a.length == 16) {
            return Value.ofFloatMatrix(a, 4);
        }
        return Value.ofFloat(a[0]);
    }

    private static Value intArrayToValue(int[] a) {
        if (a == null || a.length == 0) {
            return Value.ofInt(0);
        }
        if (a.length == 1) {
            return Value.ofInt(a[0]);
        }
        if (a.length == 2 || a.length == 3 || a.length == 4) {
            return Value.ofIntVector(a.clone());
        }
        if (a.length == 9 || a.length == 16) {
            float[] f = new float[a.length];
            for (int i = 0; i < a.length; i++) {
                f[i] = a[i];
            }
            return Value.ofFloatMatrix(f, (int) Math.sqrt(a.length));
        }
        return Value.ofInt(a[0]);
    }

    private static Value booleanArrayToValue(boolean[] a) {
        if (a == null || a.length == 0) {
            return Value.ofBool(false);
        }
        if (a.length == 1) {
            return Value.ofBool(a[0]);
        }
        if (a.length == 2 || a.length == 3 || a.length == 4) {
            return Value.ofBoolVector(a.clone());
        }
        return Value.ofBool(a[0]);
    }

    private static Value matrixFromFloatRows(float[][] rows) {
        if (rows == null || rows.length == 0) {
            return Value.ofFloat(0f);
        }
        int rowCount = rows.length;
        int colCount = rows[0] == null ? 0 : rows[0].length;
        if (rowCount == colCount && (rowCount == 2 || rowCount == 3 || rowCount == 4)) {
            float[] columnMajor = new float[rowCount * colCount];
            for (int r = 0; r < rowCount; r++) {
                for (int c = 0; c < colCount; c++) {
                    columnMajor[c * rowCount + r] = rows[r][c];
                }
            }
            return Value.ofFloatMatrix(columnMajor, rowCount);
        }
        if (rowCount == 1 && colCount >= 1 && colCount <= 4) {
            return Value.ofFloatVector(rows[0].clone());
        }
        if (colCount == 1 && rowCount >= 1 && rowCount <= 4) {
            float[] v = new float[rowCount];
            for (int r = 0; r < rowCount; r++) {
                v[r] = rows[r][0];
            }
            return Value.ofFloatVector(v);
        }
        return Value.ofFloat(colCount > 0 ? rows[0][0] : 0f);
    }

    private static Value listToValue(List<?> list) {
        if (list.isEmpty()) {
            return Value.ofFloat(0f);
        }
        Value[] converted = new Value[list.size()];
        boolean allBool = true;
        boolean allIntegral = true;
        boolean allScalar = true;
        for (int i = 0; i < converted.length; i++) {
            converted[i] = fromStandard(list.get(i));
            if (converted[i] == null) {
                return Value.ofFloat(0f);
            }
            if (converted[i].type() != Value.Type.BOOL) {
                allBool = false;
            }
            if (!isIntegralScalar(converted[i])) {
                allIntegral = false;
            }
            if (!converted[i].type().isScalar()) {
                allScalar = false;
            }
        }
        if (!allScalar) {
            List<Value> values = Arrays.asList(converted);
            float[] flat = flattenFloat(values);
            return floatArrayToValue(flat, true);
        }
        if (allBool) {
            boolean[] b = new boolean[converted.length];
            for (int i = 0; i < b.length; i++) {
                b[i] = converted[i].booleanValue();
            }
            return booleanArrayToValue(b);
        }
        if (allIntegral && converted.length <= 4) {
            int[] n = new int[converted.length];
            for (int i = 0; i < n.length; i++) {
                n[i] = converted[i].intValue();
            }
            return intArrayToValue(n);
        }
        float[] f = new float[converted.length];
        for (int i = 0; i < f.length; i++) {
            f[i] = converted[i].floatValue();
        }
        return floatArrayToValue(f, true);
    }

    // ------------------------------------------------------------------
    // Value conversion and component helpers
    // ------------------------------------------------------------------

    private static boolean isIntegralScalar(Value v) {
        return v.type().isIntegralScalar();
    }

    private static boolean isIntegralValue(Value v) {
        return v.type().isIntegral();
    }

    private static float asFloat(Value v) {
        return v.floatValue();
    }

    private static int asInt(Value v) {
        return v.intValue();
    }

    private static boolean asBool(Value v) {
        return v.booleanValue();
    }

    private static double asDouble(Value v) {
        if (v.type() == Value.Type.STRING) {
            try {
                return Double.parseDouble(v.stringValue().trim());
            } catch (RuntimeException ignored) {
                return 0.0;
            }
        }
        if (v.type().isScalar()) {
            if (v.type() == Value.Type.INT || v.type() == Value.Type.UINT || v.type() == Value.Type.BOOL) {
                return v.intValue();
            }
            return v.floatValue();
        }
        if (v.type().isMatrix()) {
            float[] a = v.floatArray();
            return a.length == 0 ? 0.0 : a[0];
        }
        if (v.type().isIntVector() || v.type().isUintVector() || v.type().isBoolVector()) {
            return v.componentInt(0);
        }
        return v.componentFloat(0);
    }

    private static Value convertTo(Value value, Value.Type target) {
        if (value == null) {
            value = Value.ofFloat(0f);
        }
        switch (target) {
            case FLOAT -> {
                return Value.ofFloat(asFloat(value));
            }
            case INT -> {
                return Value.ofInt(asInt(value));
            }
            case UINT -> {
                return Value.ofUint(asInt(value));
            }
            case BOOL -> {
                return Value.ofBool(asBool(value));
            }
            case STRING -> {
                return Value.ofString(value.stringValue());
            }
            default -> {
                // vectors / matrices below
            }
        }
        int n = target.vectorSize();
        if (n > 0) {
            if (target.isFloatVector()) {
                if (!value.type().isVector() && !value.type().isMatrix()) {
                    float s = asFloat(value);
                    float[] out = new float[n];
                    Arrays.fill(out, s);
                    return Value.ofFloatVector(out);
                }
                float[] src = value.floatArray();
                float[] out = new float[n];
                for (int i = 0; i < n; i++) {
                    out[i] = i < src.length ? src[i] : 0f;
                }
                return Value.ofFloatVector(out);
            }
            if (target.isIntVector() || target.isUintVector()) {
                if (!value.type().isVector() && !value.type().isMatrix()) {
                    int s = asInt(value);
                    int[] out = new int[n];
                    Arrays.fill(out, s);
                    return target.isUintVector() ? Value.ofUintVector(out) : Value.ofIntVector(out);
                }
                int[] src = value.intArray();
                int[] out = new int[n];
                for (int i = 0; i < n; i++) {
                    out[i] = i < src.length ? src[i] : 0;
                }
                return target.isUintVector() ? Value.ofUintVector(out) : Value.ofIntVector(out);
            }
            // bvecN
            if (!value.type().isVector() && !value.type().isMatrix()) {
                boolean s = asBool(value);
                boolean[] out = new boolean[n];
                Arrays.fill(out, s);
                return Value.ofBoolVector(out);
            }
            boolean[] src = value.booleanArray();
            boolean[] out = new boolean[n];
            for (int i = 0; i < n; i++) {
                out[i] = i < src.length && src[i];
            }
            return Value.ofBoolVector(out);
        }
        int matrixSize = target.matrixSize();
        if (matrixSize > 0) {
            int total = matrixSize * matrixSize;
            float[] out = new float[total];
            if (value.type().isMatrix()) {
                int srcN = value.type().matrixSize();
                float[] src = value.floatArray();
                for (int c = 0; c < matrixSize; c++) {
                    for (int r = 0; r < matrixSize; r++) {
                        if (c < srcN && r < srcN) {
                            out[c * matrixSize + r] = src[c * srcN + r];
                        }
                    }
                }
                return Value.ofFloatMatrix(out, matrixSize);
            }
            if (value.type().isScalar()) {
                float s = asFloat(value);
                for (int i = 0; i < matrixSize; i++) {
                    out[i * matrixSize + i] = s;
                }
                return Value.ofFloatMatrix(out, matrixSize);
            }
            float[] src = value.floatArray();
            for (int i = 0; i < total && i < src.length; i++) {
                out[i] = src[i];
            }
            return Value.ofFloatMatrix(out, matrixSize);
        }
        return Value.ofFloat(asFloat(value));
    }

    private static float[] expandFloatVector(Value v, int size) {
        float[] out = new float[size];
        if (v.type().isVector() || v.type().isMatrix()) {
            float[] src = v.floatArray();
            for (int i = 0; i < size; i++) {
                out[i] = i < src.length ? src[i] : 0f;
            }
        } else {
            Arrays.fill(out, asFloat(v));
        }
        return out;
    }

    private static int[] expandIntVector(Value v, int size) {
        int[] out = new int[size];
        if (v.type().isVector() || v.type().isMatrix()) {
            int[] src = v.intArray();
            for (int i = 0; i < size; i++) {
                out[i] = i < src.length ? src[i] : 0;
            }
        } else {
            Arrays.fill(out, asInt(v));
        }
        return out;
    }

    private static int maxVectorSize(Value... values) {
        int size = 0;
        for (Value v : values) {
            if (v.type().isVector()) {
                size = Math.max(size, v.type().vectorSize());
            }
        }
        return size;
    }

    private static int maxVectorSize(List<Value> values) {
        int size = 0;
        for (Value v : values) {
            if (v.type().isVector()) {
                size = Math.max(size, v.type().vectorSize());
            }
        }
        return size;
    }

    private static float[] flattenFloat(List<Value> values) {
        int total = 0;
        for (Value v : values) {
            total += Math.max(1, v.componentCount());
        }
        float[] out = new float[total];
        int offset = 0;
        for (Value v : values) {
            float[] components = v.floatArray();
            if (components.length == 0) {
                components = new float[]{0f};
            }
            int copy = Math.min(components.length, out.length - offset);
            if (copy > 0) {
                System.arraycopy(components, 0, out, offset, copy);
                offset += copy;
            }
        }
        return offset == out.length ? out : Arrays.copyOf(out, offset);
    }

    private static Value scalarZeroFor(Value.Type type) {
        if (type == Value.Type.BOOL || type.isBoolVector()) {
            return Value.ofBool(false);
        }
        if (type == Value.Type.INT || type == Value.Type.UINT || type.isIntegralVector()) {
            return Value.ofInt(0);
        }
        return Value.ofFloat(0f);
    }

    // ------------------------------------------------------------------
    // Operators and access
    // ------------------------------------------------------------------

    private static Value negate(Value v) {
        if (v.type().isMatrix()) {
            float[] a = v.floatArray();
            for (int i = 0; i < a.length; i++) {
                a[i] = -a[i];
            }
            return Value.ofFloatMatrix(a, v.type().matrixSize());
        }
        if (v.type().isVector()) {
            if (v.type().isIntegralVector()) {
                int[] a = v.intArray();
                for (int i = 0; i < a.length; i++) {
                    a[i] = -a[i];
                }
                return v.type().isUintVector() ? Value.ofUintVector(a) : Value.ofIntVector(a);
            }
            float[] a = v.floatArray();
            for (int i = 0; i < a.length; i++) {
                a[i] = -a[i];
            }
            return Value.ofFloatVector(a);
        }
        if (isIntegralScalar(v)) {
            return Value.ofInt(-v.intValue());
        }
        return Value.ofFloat(-v.floatValue());
    }

    private static Value binaryArithmetic(String op, Value a, Value b) {
        boolean aVec = a.type().isVector();
        boolean bVec = b.type().isVector();
        if (!aVec && !bVec) {
            boolean integral = isIntegralScalar(a) && isIntegralScalar(b);
            if (integral) {
                int x = a.intValue();
                int y = b.intValue();
                int result;
                switch (op) {
                    case "+" -> result = x + y;
                    case "-" -> result = x - y;
                    case "*" -> result = x * y;
                    case "/" -> result = y == 0 ? 0 : x / y;
                    case "%" -> result = y == 0 ? 0 : x % y;
                    default -> result = 0;
                }
                return Value.ofInt(result);
            }
            float x = asFloat(a);
            float y = asFloat(b);
            float result;
            switch (op) {
                case "+" -> result = x + y;
                case "-" -> result = x - y;
                case "*" -> result = x * y;
                case "/" -> result = x / y;
                case "%" -> result = x % y;
                default -> result = 0f;
            }
            return Value.ofFloat(result);
        }
        int size = Math.max(aVec ? a.type().vectorSize() : 0, bVec ? b.type().vectorSize() : 0);
        boolean integral = (aVec ? isIntegralValue(a) : isIntegralScalar(a))
                && (bVec ? isIntegralValue(b) : isIntegralScalar(b));
        if (integral) {
            int[] x = expandIntVector(a, size);
            int[] y = expandIntVector(b, size);
            int[] out = new int[size];
            for (int i = 0; i < size; i++) {
                out[i] = switch (op) {
                    case "+" -> x[i] + y[i];
                    case "-" -> x[i] - y[i];
                    case "*" -> x[i] * y[i];
                    case "/" -> y[i] == 0 ? 0 : x[i] / y[i];
                    case "%" -> y[i] == 0 ? 0 : x[i] % y[i];
                    default -> 0;
                };
            }
            return Value.ofIntVector(out);
        }
        float[] x = expandFloatVector(a, size);
        float[] y = expandFloatVector(b, size);
        float[] out = new float[size];
        for (int i = 0; i < size; i++) {
            out[i] = switch (op) {
                case "+" -> x[i] + y[i];
                case "-" -> x[i] - y[i];
                case "*" -> x[i] * y[i];
                case "/" -> x[i] / y[i];
                case "%" -> x[i] % y[i];
                default -> 0f;
            };
        }
        return Value.ofFloatVector(out);
    }

    private static boolean valuesEqual(Value a, Value b) {
        if (a.type() == Value.Type.STRING || b.type() == Value.Type.STRING) {
            if (a.type() == Value.Type.STRING && b.type() == Value.Type.STRING) {
                return a.stringValue().equals(b.stringValue());
            }
            try {
                return asDouble(a) == asDouble(b);
            } catch (RuntimeException ignored) {
                return false;
            }
        }
        if (a.type().isMatrix() || b.type().isMatrix()) {
            if (a.type() != b.type()) {
                return false;
            }
            return Arrays.equals(a.floatArray(), b.floatArray());
        }
        boolean aVec = a.type().isVector();
        boolean bVec = b.type().isVector();
        if (aVec || bVec) {
            if (!aVec || !bVec) {
                return false;
            }
            int size = a.type().vectorSize();
            if (size != b.type().vectorSize()) {
                return false;
            }
            if (a.type().isIntegral() && b.type().isIntegral()) {
                return Arrays.equals(a.intArray(), b.intArray());
            }
            return Arrays.equals(a.floatArray(), b.floatArray());
        }
        if (a.type() == Value.Type.BOOL && b.type() == Value.Type.BOOL) {
            return a.booleanValue() == b.booleanValue();
        }
        if (isIntegralScalar(a) && isIntegralScalar(b)) {
            return a.intValue() == b.intValue();
        }
        return asDouble(a) == asDouble(b);
    }

    private static Value compareValues(String op, Value a, Value b) {
        if (op.equals("==")) {
            return Value.ofBool(valuesEqual(a, b));
        }
        if (op.equals("!=")) {
            return Value.ofBool(!valuesEqual(a, b));
        }
        double x = asDouble(a);
        double y = asDouble(b);
        boolean result = switch (op) {
            case "<" -> x < y;
            case "<=" -> x <= y;
            case ">" -> x > y;
            case ">=" -> x >= y;
            default -> false;
        };
        return Value.ofBool(result);
    }

    private static Value accessMember(Value base, String member) {
        Value.Type type = base.type();
        if (type.isMatrix()) {
            int size = type.matrixSize();
            int column = matrixColumnIndex(member);
            float[] src = base.floatArray();
            float[] out = new float[size];
            if (column >= 0 && column < size) {
                for (int r = 0; r < size; r++) {
                    out[r] = src[column * size + r];
                }
            }
            return Value.ofFloatVector(out);
        }
        if (type.isVector()) {
            int size = type.vectorSize();
            Integer numeric = parseInteger(member);
            if (numeric != null) {
                return vectorComponent(base, numeric, size);
            }
            if (member.length() == 1) {
                int idx = swizzleIndex(member.charAt(0));
                if (idx >= 0) {
                    return vectorComponent(base, idx, size);
                }
                return scalarZeroFor(type);
            }
            int[] indices = swizzleIndices(member);
            if (indices != null && indices.length >= 1 && indices.length <= 4) {
                if (indices.length == 1) {
                    return vectorComponent(base, indices[0], size);
                }
                if (type.isFloatVector()) {
                    float[] src = base.floatArray();
                    float[] out = new float[indices.length];
                    for (int i = 0; i < indices.length; i++) {
                        int idx = indices[i];
                        out[i] = idx >= 0 && idx < src.length ? src[idx] : 0f;
                    }
                    return Value.ofFloatVector(out);
                }
                if (type.isBoolVector()) {
                    boolean[] src = base.booleanArray();
                    boolean[] out = new boolean[indices.length];
                    for (int i = 0; i < indices.length; i++) {
                        int idx = indices[i];
                        out[i] = idx >= 0 && idx < src.length && src[idx];
                    }
                    return Value.ofBoolVector(out);
                }
                int[] src = base.intArray();
                int[] out = new int[indices.length];
                for (int i = 0; i < indices.length; i++) {
                    int idx = indices[i];
                    out[i] = idx >= 0 && idx < src.length ? src[idx] : 0;
                }
                return type.isUintVector() ? Value.ofUintVector(out) : Value.ofIntVector(out);
            }
            return scalarZeroFor(type);
        }
        // Scalars (including missing zero placeholders): tolerate chained access.
        Integer numeric = parseInteger(member);
        if (numeric != null) {
            return numeric == 0 ? base : scalarZeroFor(type);
        }
        if (!member.isEmpty() && swizzleIndex(member.charAt(0)) == 0) {
            return base;
        }
        return scalarZeroFor(type);
    }

    private static Value vectorComponent(Value base, int index, int size) {
        Value.Type type = base.type();
        if (index < 0 || index >= size) {
            return scalarZeroFor(type);
        }
        if (type.isFloatVector()) {
            float[] a = base.floatArray();
            return Value.ofFloat(a[index]);
        }
        if (type.isBoolVector()) {
            boolean[] a = base.booleanArray();
            return Value.ofBool(a[index]);
        }
        int[] a = base.intArray();
        return Value.ofInt(a[index]);
    }

    private static Integer parseInteger(String text) {
        if (text == null || text.isEmpty()) {
            return null;
        }
        int start = 0;
        if (text.charAt(0) == '-' || text.charAt(0) == '+') {
            start = 1;
            if (text.length() == 1) {
                return null;
            }
        }
        for (int i = start; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < '0' || c > '9') {
                return null;
            }
        }
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static int matrixColumnIndex(String member) {
        Integer numeric = parseInteger(member);
        if (numeric != null) {
            return numeric;
        }
        if (!member.isEmpty()) {
            return swizzleIndex(member.charAt(0));
        }
        return -1;
    }

    private static int swizzleIndex(char c) {
        return switch (Character.toLowerCase(c)) {
            case 'x', 'r', 's', '0' -> 0;
            case 'y', 'g', 't', '1' -> 1;
            case 'z', 'b', 'p', '2' -> 2;
            case 'w', 'a', 'q', '3' -> 3;
            default -> -1;
        };
    }

    private static int[] swizzleIndices(String member) {
        if (member == null || member.isEmpty() || member.length() > 4) {
            return null;
        }
        int[] indices = new int[member.length()];
        for (int i = 0; i < member.length(); i++) {
            int idx = swizzleIndex(member.charAt(i));
            if (idx < 0) {
                return null;
            }
            indices[i] = idx;
        }
        return indices;
    }

    // ------------------------------------------------------------------
    // Function helpers
    // ------------------------------------------------------------------

    private interface FloatUnary {
        float apply(float value);
    }

    private interface IntUnary {
        int apply(int value);
    }

    private interface FloatBinary {
        float apply(float a, float b);
    }

    private interface FloatTernary {
        float apply(float a, float b, float c);
    }

    private static Value mapUnaryFloat(Value v, FloatUnary fn) {
        if (v.type().isMatrix()) {
            float[] a = v.floatArray();
            for (int i = 0; i < a.length; i++) {
                a[i] = fn.apply(a[i]);
            }
            return Value.ofFloatMatrix(a, v.type().matrixSize());
        }
        if (v.type().isVector()) {
            float[] a = v.floatArray();
            for (int i = 0; i < a.length; i++) {
                a[i] = fn.apply(a[i]);
            }
            return Value.ofFloatVector(a);
        }
        return Value.ofFloat(fn.apply(asFloat(v)));
    }

    private static Value mapUnaryPreserveIntegral(Value v, IntUnary intFn, FloatUnary floatFn) {
        if (v.type().isVector()) {
            if (isIntegralValue(v)) {
                int[] a = v.intArray();
                for (int i = 0; i < a.length; i++) {
                    a[i] = intFn.apply(a[i]);
                }
                return v.type().isUintVector() ? Value.ofUintVector(a) : Value.ofIntVector(a);
            }
            float[] a = v.floatArray();
            for (int i = 0; i < a.length; i++) {
                a[i] = floatFn.apply(a[i]);
            }
            return Value.ofFloatVector(a);
        }
        if (isIntegralScalar(v)) {
            return Value.ofInt(intFn.apply(v.intValue()));
        }
        return Value.ofFloat(floatFn.apply(asFloat(v)));
    }

    private static Value mapBinaryFloat(Value a, Value b, FloatBinary fn) {
        int size = maxVectorSize(a, b);
        if (size == 0) {
            if (a.type().isMatrix() || b.type().isMatrix()) {
                float[] x = a.floatArray();
                float[] y = b.floatArray();
                int length = Math.max(x.length, y.length);
                float[] out = new float[length];
                for (int i = 0; i < length; i++) {
                    out[i] = fn.apply(i < x.length ? x[i] : asFloat(a), i < y.length ? y[i] : asFloat(b));
                }
                return floatArrayToValue(out, true);
            }
            return Value.ofFloat(fn.apply(asFloat(a), asFloat(b)));
        }
        float[] x = expandFloatVector(a, size);
        float[] y = expandFloatVector(b, size);
        float[] out = new float[size];
        for (int i = 0; i < size; i++) {
            out[i] = fn.apply(x[i], y[i]);
        }
        return Value.ofFloatVector(out);
    }

    private static Value mapTernaryFloat(Value a, Value b, Value c, FloatTernary fn) {
        int size = maxVectorSize(a, b, c);
        if (size == 0) {
            return Value.ofFloat(fn.apply(asFloat(a), asFloat(b), asFloat(c)));
        }
        float[] x = expandFloatVector(a, size);
        float[] y = expandFloatVector(b, size);
        float[] z = expandFloatVector(c, size);
        float[] out = new float[size];
        for (int i = 0; i < size; i++) {
            out[i] = fn.apply(x[i], y[i], z[i]);
        }
        return Value.ofFloatVector(out);
    }

    private static Value minMax(List<Value> values, boolean max) {
        if (values.isEmpty()) {
            return Value.ofFloat(0f);
        }
        int size = maxVectorSize(values);
        boolean integral = true;
        for (Value v : values) {
            if (!isIntegralValue(v)) {
                integral = false;
                break;
            }
        }
        if (size == 0) {
            if (integral) {
                int best = values.get(0).intValue();
                for (int i = 1; i < values.size(); i++) {
                    int v = values.get(i).intValue();
                    best = max ? Math.max(best, v) : Math.min(best, v);
                }
                return Value.ofInt(best);
            }
            float best = asFloat(values.get(0));
            for (int i = 1; i < values.size(); i++) {
                float v = asFloat(values.get(i));
                best = max ? Math.max(best, v) : Math.min(best, v);
            }
            return Value.ofFloat(best);
        }
        if (integral) {
            int[] best = expandIntVector(values.get(0), size);
            for (int k = 1; k < values.size(); k++) {
                int[] v = expandIntVector(values.get(k), size);
                for (int i = 0; i < size; i++) {
                    best[i] = max ? Math.max(best[i], v[i]) : Math.min(best[i], v[i]);
                }
            }
            return Value.ofIntVector(best);
        }
        float[] best = expandFloatVector(values.get(0), size);
        for (int k = 1; k < values.size(); k++) {
            float[] v = expandFloatVector(values.get(k), size);
            for (int i = 0; i < size; i++) {
                best[i] = max ? Math.max(best[i], v[i]) : Math.min(best[i], v[i]);
            }
        }
        return Value.ofFloatVector(best);
    }

    private static Value clampValue(Value value, Value min, Value max) {
        int size = maxVectorSize(value, min, max);
        boolean integral = isIntegralValue(value) && isIntegralValue(min) && isIntegralValue(max);
        if (size == 0) {
            if (integral) {
                int v = value.intValue();
                int lo = min.intValue();
                int hi = max.intValue();
                return Value.ofInt(Math.max(lo, Math.min(hi, v)));
            }
            float v = asFloat(value);
            float lo = asFloat(min);
            float hi = asFloat(max);
            return Value.ofFloat(Math.max(lo, Math.min(hi, v)));
        }
        if (integral) {
            int[] v = expandIntVector(value, size);
            int[] lo = expandIntVector(min, size);
            int[] hi = expandIntVector(max, size);
            int[] out = new int[size];
            for (int i = 0; i < size; i++) {
                out[i] = Math.max(lo[i], Math.min(hi[i], v[i]));
            }
            return Value.ofIntVector(out);
        }
        float[] v = expandFloatVector(value, size);
        float[] lo = expandFloatVector(min, size);
        float[] hi = expandFloatVector(max, size);
        float[] out = new float[size];
        for (int i = 0; i < size; i++) {
            out[i] = Math.max(lo[i], Math.min(hi[i], v[i]));
        }
        return Value.ofFloatVector(out);
    }

    private static Value constructVector(String name, List<Value> vals) {
        Value.Type target;
        switch (name) {
            case "vec2" -> target = Value.Type.VEC2;
            case "vec3" -> target = Value.Type.VEC3;
            case "vec4" -> target = Value.Type.VEC4;
            case "ivec2" -> target = Value.Type.IVEC2;
            case "ivec3" -> target = Value.Type.IVEC3;
            case "ivec4" -> target = Value.Type.IVEC4;
            case "uvec2" -> target = Value.Type.UVEC2;
            case "uvec3" -> target = Value.Type.UVEC3;
            case "uvec4" -> target = Value.Type.UVEC4;
            case "bvec2" -> target = Value.Type.BVEC2;
            case "bvec3" -> target = Value.Type.BVEC3;
            case "bvec4" -> target = Value.Type.BVEC4;
            default -> {
                return null;
            }
        }
        int n = target.vectorSize();
        if (target.isFloatVector()) {
            if (vals.size() == 1 && vals.get(0).type().isScalar()) {
                float s = asFloat(vals.get(0));
                float[] out = new float[n];
                Arrays.fill(out, s);
                return Value.ofFloatVector(out);
            }
            float[] flat = flattenFloat(vals);
            float[] out = new float[n];
            for (int i = 0; i < n; i++) {
                out[i] = i < flat.length ? flat[i] : 0f;
            }
            return Value.ofFloatVector(out);
        }
        if (target.isBoolVector()) {
            if (vals.size() == 1 && vals.get(0).type().isScalar()) {
                boolean s = asBool(vals.get(0));
                boolean[] out = new boolean[n];
                Arrays.fill(out, s);
                return Value.ofBoolVector(out);
            }
            boolean[] flat = flattenBool(vals);
            boolean[] out = new boolean[n];
            for (int i = 0; i < n; i++) {
                out[i] = i < flat.length && flat[i];
            }
            return Value.ofBoolVector(out);
        }
        if (vals.size() == 1 && vals.get(0).type().isScalar()) {
            int s = asInt(vals.get(0));
            int[] out = new int[n];
            Arrays.fill(out, s);
            return target.isUintVector() ? Value.ofUintVector(out) : Value.ofIntVector(out);
        }
        int[] flat = flattenInt(vals);
        int[] out = new int[n];
        for (int i = 0; i < n; i++) {
            out[i] = i < flat.length ? flat[i] : 0;
        }
        return target.isUintVector() ? Value.ofUintVector(out) : Value.ofIntVector(out);
    }

    private static boolean[] flattenBool(List<Value> vals) {
        List<Boolean> list = new ArrayList<>();
        for (Value v : vals) {
            boolean[] a = v.booleanArray();
            for (boolean b : a) {
                list.add(b);
            }
        }
        boolean[] out = new boolean[list.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = list.get(i);
        }
        return out;
    }

    private static int[] flattenInt(List<Value> vals) {
        List<Integer> list = new ArrayList<>();
        for (Value v : vals) {
            int[] a = v.intArray();
            for (int x : a) {
                list.add(x);
            }
        }
        int[] out = new int[list.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = list.get(i);
        }
        return out;
    }

    private static Value constructMatrix(String name, List<Value> vals) {
        int n;
        switch (name) {
            case "mat2" -> n = 2;
            case "mat3" -> n = 3;
            case "mat4" -> n = 4;
            default -> {
                return null;
            }
        }
        float[] out = new float[n * n];
        if (vals.size() == 1) {
            Value only = vals.get(0);
            if (only.type().isScalar()) {
                float s = asFloat(only);
                for (int i = 0; i < n; i++) {
                    out[i * n + i] = s;
                }
                return Value.ofFloatMatrix(out, n);
            }
            if (only.type().isMatrix()) {
                int srcN = only.type().matrixSize();
                float[] src = only.floatArray();
                for (int c = 0; c < Math.min(n, srcN); c++) {
                    for (int r = 0; r < Math.min(n, srcN); r++) {
                        out[c * n + r] = src[c * srcN + r];
                    }
                }
                return Value.ofFloatMatrix(out, n);
            }
        }
        float[] flat = flattenFloat(vals);
        for (int i = 0; i < out.length && i < flat.length; i++) {
            out[i] = flat[i];
        }
        return Value.ofFloatMatrix(out, n);
    }

    private static Value callFunction(CallExpr call, Frame frame) {
        String name = call.name;
        List<Expr> args = call.args;
        if (name.equals("if")) {
            if (args.isEmpty()) {
                return Value.ofFloat(0f);
            }
            int i = 0;
            while (i + 1 < args.size()) {
                if (asBool(args.get(i).eval(frame))) {
                    return args.get(i + 1).eval(frame);
                }
                i += 2;
            }
            if (i < args.size()) {
                return args.get(i).eval(frame);
            }
            return Value.ofFloat(0f);
        }
        if (name.equals("smooth")) {
            float target;
            float fadeUp;
            float fadeDown;
            if (args.size() == 1) {
                target = asFloat(args.get(0).eval(frame));
                fadeUp = 1f;
                fadeDown = 1f;
            } else if (args.size() == 2) {
                target = asFloat(args.get(0).eval(frame));
                fadeUp = asFloat(args.get(1).eval(frame));
                fadeDown = fadeUp;
            } else if (args.size() == 3) {
                target = asFloat(args.get(0).eval(frame));
                fadeUp = asFloat(args.get(1).eval(frame));
                fadeDown = asFloat(args.get(2).eval(frame));
            } else {
                // smooth(id, value, fadeUp, fadeDown): Iris ignores the first
                // constant id argument.
                target = asFloat(args.get(1).eval(frame));
                fadeUp = asFloat(args.get(2).eval(frame));
                fadeDown = asFloat(args.get(3).eval(frame));
            }
            if (call.smoothState == null) {
                call.smoothState = new SmoothState();
            }
            return Value.ofFloat(call.smoothState.update(target, fadeUp, fadeDown, frame.deltaSeconds));
        }

        List<Value> vals = new ArrayList<>(args.size());
        for (Expr arg : args) {
            vals.add(arg.eval(frame));
        }
        Value constructed = constructVector(name, vals);
        if (constructed != null) {
            return constructed;
        }
        constructed = constructMatrix(name, vals);
        if (constructed != null) {
            return constructed;
        }
        switch (name) {
            case "float" -> {
                return Value.ofFloat(asFloat(arg(vals, 0)));
            }
            case "int", "uint" -> {
                return Value.ofInt(asInt(arg(vals, 0)));
            }
            case "bool" -> {
                if (vals.size() == 1 && vals.get(0).type().isVector()) {
                    boolean[] a = vals.get(0).booleanArray();
                    boolean any = false;
                    for (boolean b : a) {
                        any |= b;
                    }
                    return Value.ofBool(any);
                }
                return Value.ofBool(asBool(arg(vals, 0)));
            }
            case "abs" -> {
                Value v = arg(vals, 0);
                return mapUnaryPreserveIntegral(v, Math::abs, Math::abs);
            }
            case "sign", "signum" -> {
                Value v = arg(vals, 0);
                return mapUnaryPreserveIntegral(v, Integer::signum, x -> (float) Math.signum(x));
            }
            case "frac", "fract" -> {
                return mapUnaryFloat(arg(vals, 0), x -> (float) (x - Math.floor(x)));
            }
            case "sqrt" -> {
                return mapUnaryFloat(arg(vals, 0), x -> (float) Math.sqrt(x));
            }
            case "floor" -> {
                Value v = arg(vals, 0);
                return mapUnaryPreserveIntegral(v, x -> x, x -> (float) Math.floor(x));
            }
            case "ceil" -> {
                Value v = arg(vals, 0);
                return mapUnaryPreserveIntegral(v, x -> x, x -> (float) Math.ceil(x));
            }
            case "round" -> {
                Value v = arg(vals, 0);
                return mapUnaryPreserveIntegral(v, x -> x, x -> (float) Math.rint(x));
            }
            case "sin" -> {
                return mapUnaryFloat(arg(vals, 0), x -> (float) Math.sin(x));
            }
            case "cos" -> {
                return mapUnaryFloat(arg(vals, 0), x -> (float) Math.cos(x));
            }
            case "tan" -> {
                return mapUnaryFloat(arg(vals, 0), x -> (float) Math.tan(x));
            }
            case "asin" -> {
                return mapUnaryFloat(arg(vals, 0), x -> (float) Math.asin(x));
            }
            case "acos" -> {
                return mapUnaryFloat(arg(vals, 0), x -> (float) Math.acos(x));
            }
            case "atan" -> {
                if (vals.size() >= 2) {
                    return mapBinaryFloat(arg(vals, 0), arg(vals, 1),
                            (y, x) -> (float) Math.atan2(y, x));
                }
                return mapUnaryFloat(arg(vals, 0), x -> (float) Math.atan(x));
            }
            case "atan2" -> {
                return mapBinaryFloat(arg(vals, 0), arg(vals, 1),
                        (y, x) -> (float) Math.atan2(y, x));
            }
            case "exp" -> {
                return mapUnaryFloat(arg(vals, 0), x -> (float) Math.exp(x));
            }
            case "exp2" -> {
                return mapUnaryFloat(arg(vals, 0), x -> (float) Math.pow(2.0, x));
            }
            case "exp10" -> {
                return mapUnaryFloat(arg(vals, 0), x -> (float) Math.pow(10.0, x));
            }
            case "log" -> {
                if (vals.size() >= 2) {
                    return mapBinaryFloat(arg(vals, 0), arg(vals, 1),
                            (base, value) -> (float) (Math.log(value) / Math.log(base)));
                }
                return mapUnaryFloat(arg(vals, 0), x -> (float) Math.log(x));
            }
            case "log2" -> {
                return mapUnaryFloat(arg(vals, 0), x -> (float) (Math.log(x) / Math.log(2.0)));
            }
            case "log10" -> {
                return mapUnaryFloat(arg(vals, 0), x -> (float) Math.log10(x));
            }
            case "radians", "torad" -> {
                return mapUnaryFloat(arg(vals, 0), x -> (float) Math.toRadians(x));
            }
            case "degrees", "todeg" -> {
                return mapUnaryFloat(arg(vals, 0), x -> (float) Math.toDegrees(x));
            }
            case "pow" -> {
                return mapBinaryFloat(arg(vals, 0), arg(vals, 1),
                        (a, b) -> (float) Math.pow(a, b));
            }
            case "min" -> {
                return minMax(vals, false);
            }
            case "max" -> {
                return minMax(vals, true);
            }
            case "clamp" -> {
                return clampValue(arg(vals, 0), arg(vals, 1), arg(vals, 2));
            }
            case "mix" -> {
                return mapTernaryFloat(arg(vals, 0), arg(vals, 1), arg(vals, 2),
                        (x, y, a) -> x + (y - x) * a);
            }
            case "step", "edge" -> {
                return mapBinaryFloat(arg(vals, 0), arg(vals, 1),
                        (edge, x) -> x < edge ? 0f : 1f);
            }
            case "smoothstep" -> {
                return mapTernaryFloat(arg(vals, 0), arg(vals, 1), arg(vals, 2),
                        (edge0, edge1, x) -> {
                            float denom = edge1 - edge0;
                            float t;
                            if (denom == 0f) {
                                t = x < edge0 ? 0f : 1f;
                            } else {
                                t = (x - edge0) / denom;
                                t = Math.max(0f, Math.min(1f, t));
                            }
                            return t * t * (3f - 2f * t);
                        });
            }
            case "fmod", "mod" -> {
                if (vals.size() >= 2 && isIntegralValue(arg(vals, 0)) && isIntegralValue(arg(vals, 1))) {
                    return mapBinaryIntegral(arg(vals, 0), arg(vals, 1), Math::floorMod);
                }
                return mapBinaryFloat(arg(vals, 0), arg(vals, 1),
                        (a, b) -> b == 0f ? 0f : (a % b + b) % b);
            }
            case "length" -> {
                Value v = arg(vals, 0);
                if (v.type().isVector() || v.type().isMatrix()) {
                    float[] a = v.floatArray();
                    double sum = 0.0;
                    for (float x : a) {
                        sum += x * x;
                    }
                    return Value.ofFloat((float) Math.sqrt(sum));
                }
                return Value.ofFloat(Math.abs(asFloat(v)));
            }
            case "distance" -> {
                Value diff = binaryArithmetic("-", arg(vals, 0), arg(vals, 1));
                float[] a = diff.floatArray();
                double sum = 0.0;
                for (float x : a) {
                    sum += x * x;
                }
                return Value.ofFloat((float) Math.sqrt(sum));
            }
            case "dot" -> {
                Value a = arg(vals, 0);
                Value b = arg(vals, 1);
                int size = maxVectorSize(a, b);
                if (size == 0) {
                    return Value.ofFloat(asFloat(a) * asFloat(b));
                }
                float[] x = expandFloatVector(a, size);
                float[] y = expandFloatVector(b, size);
                double sum = 0.0;
                for (int i = 0; i < size; i++) {
                    sum += x[i] * y[i];
                }
                return Value.ofFloat((float) sum);
            }
            case "cross" -> {
                Value a = arg(vals, 0);
                Value b = arg(vals, 1);
                float[] x = expandFloatVector(a, 3);
                float[] y = expandFloatVector(b, 3);
                return Value.ofFloatVector(
                        x[1] * y[2] - x[2] * y[1],
                        x[2] * y[0] - x[0] * y[2],
                        x[0] * y[1] - x[1] * y[0]);
            }
            case "normalize" -> {
                Value v = arg(vals, 0);
                if (!v.type().isVector()) {
                    float s = asFloat(v);
                    return Value.ofFloat(s == 0f ? 0f : Math.signum(s));
                }
                float[] a = v.floatArray();
                double sum = 0.0;
                for (float x : a) {
                    sum += x * x;
                }
                float len = (float) Math.sqrt(sum);
                if (len == 0f) {
                    return Value.ofFloatVector(new float[a.length]);
                }
                float[] out = new float[a.length];
                for (int i = 0; i < a.length; i++) {
                    out[i] = a[i] / len;
                }
                return Value.ofFloatVector(out);
            }
            case "equals" -> {
                Value a = arg(vals, 0);
                Value b = arg(vals, 1);
                if (vals.size() >= 3) {
                    float epsilon = asFloat(vals.get(2));
                    int size = maxVectorSize(a, b);
                    if (size == 0) {
                        return Value.ofBool(Math.abs(asDouble(a) - asDouble(b)) <= epsilon);
                    }
                    float[] x = expandFloatVector(a, size);
                    float[] y = expandFloatVector(b, size);
                    for (int i = 0; i < size; i++) {
                        if (Math.abs(x[i] - y[i]) > epsilon) {
                            return Value.ofBool(false);
                        }
                    }
                    return Value.ofBool(true);
                }
                return Value.ofBool(valuesEqual(a, b));
            }
            case "between" -> {
                double v = asDouble(arg(vals, 0));
                double lo = asDouble(arg(vals, 1));
                double hi = asDouble(arg(vals, 2));
                return Value.ofBool(v >= lo && v <= hi);
            }
            case "in" -> {
                Value first = arg(vals, 0);
                for (int i = 1; i < vals.size(); i++) {
                    if (valuesEqual(first, vals.get(i))) {
                        return Value.ofBool(true);
                    }
                }
                return Value.ofBool(false);
            }
            default -> {
                // Unknown function: return zero and warn once.
                frame.warnOnce("Unknown custom uniform function: " + name);
                return Value.ofFloat(0f);
            }
        }
    }

    private static Value mapBinaryIntegral(Value a, Value b, java.util.function.IntBinaryOperator fn) {
        int size = maxVectorSize(a, b);
        if (size == 0) {
            return Value.ofInt(fn.applyAsInt(asInt(a), asInt(b)));
        }
        int[] x = expandIntVector(a, size);
        int[] y = expandIntVector(b, size);
        int[] out = new int[size];
        for (int i = 0; i < size; i++) {
            out[i] = fn.applyAsInt(x[i], y[i]);
        }
        return Value.ofIntVector(out);
    }

    private static Value arg(List<Value> vals, int index) {
        return index >= 0 && index < vals.size() ? vals.get(index) : Value.ofFloat(0f);
    }

    private static final class SmoothState {
        private static final double LN_OF_2 = Math.log(2.0);
        private float accumulator;
        private boolean hasInitialValue;
        private float cachedHalfLifeUp = Float.NaN;
        private float cachedDecayUp;
        private float cachedHalfLifeDown = Float.NaN;
        private float cachedDecayDown;

        float update(float value, float halfLifeUp, float halfLifeDown, float deltaSeconds) {
            if (Float.compare(halfLifeUp, cachedHalfLifeUp) != 0) {
                cachedHalfLifeUp = halfLifeUp;
                cachedDecayUp = halfLifeUp == 0f ? 0f : computeDecay(halfLifeUp * 0.1f);
            }
            if (Float.compare(halfLifeDown, cachedHalfLifeDown) != 0) {
                cachedHalfLifeDown = halfLifeDown;
                cachedDecayDown = halfLifeDown == 0f ? 0f : computeDecay(halfLifeDown * 0.1f);
            }
            if (!hasInitialValue) {
                accumulator = value;
                hasInitialValue = true;
                return accumulator;
            }
            float decay = value > accumulator ? cachedDecayUp : cachedDecayDown;
            if (decay == 0f) {
                accumulator = value;
                return accumulator;
            }
            float smoothingFactor = 1f - (float) Math.exp(-decay * deltaSeconds);
            // Matches Iris SmoothFloat.lerp(accumulator, value, smoothingFactor).
            accumulator = (1f - smoothingFactor) * accumulator + smoothingFactor * value;
            return accumulator;
        }

        private static float computeDecay(float halfLife) {
            return (float) (1.0 / (halfLife / LN_OF_2));
        }
    }

    // ------------------------------------------------------------------
    // AST
    // ------------------------------------------------------------------

    private interface Expr {
        Value eval(Frame frame);
    }

    private static final class LiteralExpr implements Expr {
        final Value value;

        LiteralExpr(Value value) {
            this.value = value;
        }

        @Override
        public Value eval(Frame frame) {
            return value;
        }
    }

    private static final class VariableExpr implements Expr {
        final String name;

        VariableExpr(String name) {
            this.name = name;
        }

        @Override
        public Value eval(Frame frame) {
            return frame.resolve(name);
        }
    }

    private static final class UnaryExpr implements Expr {
        final String op;
        final Expr operand;

        UnaryExpr(String op, Expr operand) {
            this.op = op;
            this.operand = operand;
        }

        @Override
        public Value eval(Frame frame) {
            Value v = operand.eval(frame);
            return switch (op) {
                case "-" -> negate(v);
                case "+" -> v;
                case "!" -> Value.ofBool(!asBool(v));
                default -> v;
            };
        }
    }

    private static final class BinaryExpr implements Expr {
        final String op;
        final Expr left;
        final Expr right;

        BinaryExpr(String op, Expr left, Expr right) {
            this.op = op;
            this.left = left;
            this.right = right;
        }

        @Override
        public Value eval(Frame frame) {
            if (op.equals("&&")) {
                Value l = left.eval(frame);
                if (!asBool(l)) {
                    return Value.ofBool(false);
                }
                return Value.ofBool(asBool(right.eval(frame)));
            }
            if (op.equals("||")) {
                Value l = left.eval(frame);
                if (asBool(l)) {
                    return Value.ofBool(true);
                }
                return Value.ofBool(asBool(right.eval(frame)));
            }
            Value l = left.eval(frame);
            Value r = right.eval(frame);
            return switch (op) {
                case "+", "-", "*", "/", "%" -> binaryArithmetic(op, l, r);
                case "==", "!=", "<", "<=", ">", ">=" -> compareValues(op, l, r);
                default -> Value.ofFloat(0f);
            };
        }
    }

    private static final class ConditionalExpr implements Expr {
        final Expr condition;
        final Expr whenTrue;
        final Expr whenFalse;

        ConditionalExpr(Expr condition, Expr whenTrue, Expr whenFalse) {
            this.condition = condition;
            this.whenTrue = whenTrue;
            this.whenFalse = whenFalse;
        }

        @Override
        public Value eval(Frame frame) {
            if (asBool(condition.eval(frame))) {
                return whenTrue.eval(frame);
            }
            return whenFalse.eval(frame);
        }
    }

    private static final class MemberExpr implements Expr {
        final Expr base;
        final String member;

        MemberExpr(Expr base, String member) {
            this.base = base;
            this.member = member;
        }

        @Override
        public Value eval(Frame frame) {
            return accessMember(base.eval(frame), member);
        }
    }

    private static final class IndexExpr implements Expr {
        final Expr base;
        final Expr index;

        IndexExpr(Expr base, Expr index) {
            this.base = base;
            this.index = index;
        }

        @Override
        public Value eval(Frame frame) {
            Value baseValue = base.eval(frame);
            int idx = asInt(index.eval(frame));
            return accessMember(baseValue, Integer.toString(idx));
        }
    }

    private static final class CallExpr implements Expr {
        final String name;
        final List<Expr> args;
        SmoothState smoothState;

        CallExpr(String name, List<Expr> args) {
            this.name = name;
            this.args = args;
        }

        @Override
        public Value eval(Frame frame) {
            return callFunction(this, frame);
        }
    }

    // ------------------------------------------------------------------
    // Lexer and parser
    // ------------------------------------------------------------------

    private enum Tok {
        NUM, IDENT, OP, LPAREN, RPAREN, COMMA, DOT,
        LBRACKET, RBRACKET, QUESTION, COLON, EOF
    }

    private static final class Token {
        final Tok kind;
        final String text;
        final boolean floatLiteral;

        Token(Tok kind, String text, boolean floatLiteral) {
            this.kind = kind;
            this.text = text;
            this.floatLiteral = floatLiteral;
        }

        @Override
        public String toString() {
            return kind + "(" + text + ")";
        }
    }

    private static final class ParseException extends RuntimeException {
        ParseException(String message) {
            super(message);
        }
    }

    private static List<Token> tokenize(String source) {
        List<Token> tokens = new ArrayList<>();
        int pos = 0;
        int length = source.length();
        while (pos < length) {
            char c = source.charAt(pos);
            if (Character.isWhitespace(c)) {
                pos++;
                continue;
            }
            Token previous = tokens.isEmpty() ? null : tokens.get(tokens.size() - 1);
            boolean afterDot = previous != null && previous.kind == Tok.DOT;
            boolean canEndValue = previous != null
                    && (previous.kind == Tok.IDENT || previous.kind == Tok.NUM
                    || previous.kind == Tok.RPAREN || previous.kind == Tok.RBRACKET);
            if (c == '.') {
                if (!canEndValue && pos + 1 < length && isDigit(source.charAt(pos + 1))) {
                    int start = pos;
                    pos++;
                    while (pos < length && isDigit(source.charAt(pos))) {
                        pos++;
                    }
                    if (pos < length && (source.charAt(pos) == 'e' || source.charAt(pos) == 'E')) {
                        int exponent = scanExponent(source, pos);
                        if (exponent > pos) {
                            pos = exponent;
                        }
                    }
                    tokens.add(new Token(Tok.NUM, source.substring(start, pos), true));
                } else {
                    tokens.add(new Token(Tok.DOT, ".", false));
                    pos++;
                }
                continue;
            }
            if (isDigit(c)) {
                int start = pos;
                if (afterDot) {
                    while (pos < length && isDigit(source.charAt(pos))) {
                        pos++;
                    }
                    tokens.add(new Token(Tok.NUM, source.substring(start, pos), false));
                    continue;
                }
                boolean floatLiteral = false;
                while (pos < length && isDigit(source.charAt(pos))) {
                    pos++;
                }
                if (pos < length && source.charAt(pos) == '.') {
                    // A decimal point belongs to the number if it is not an
                    // access operator; since the previous token here is never
                    // DOT, this is a normal fractional part.
                    pos++;
                    floatLiteral = true;
                    while (pos < length && isDigit(source.charAt(pos))) {
                        pos++;
                    }
                }
                if (pos < length && (source.charAt(pos) == 'e' || source.charAt(pos) == 'E')) {
                    int exponent = scanExponent(source, pos);
                    if (exponent > pos) {
                        pos = exponent;
                        floatLiteral = true;
                    }
                }
                tokens.add(new Token(Tok.NUM, source.substring(start, pos), floatLiteral));
                continue;
            }
            if (Character.isLetter(c) || c == '_') {
                int start = pos;
                pos++;
                while (pos < length) {
                    char d = source.charAt(pos);
                    if (Character.isLetterOrDigit(d) || d == '_') {
                        pos++;
                    } else {
                        break;
                    }
                }
                tokens.add(new Token(Tok.IDENT, source.substring(start, pos), false));
                continue;
            }
            // Two-character operators.
            if (pos + 1 < length) {
                String two = source.substring(pos, pos + 2);
                if (two.equals("&&") || two.equals("||") || two.equals("==")
                        || two.equals("!=") || two.equals("<=") || two.equals(">=")) {
                    tokens.add(new Token(Tok.OP, two, false));
                    pos += 2;
                    continue;
                }
            }
            switch (c) {
                case '(' -> tokens.add(new Token(Tok.LPAREN, "(", false));
                case ')' -> tokens.add(new Token(Tok.RPAREN, ")", false));
                case ',' -> tokens.add(new Token(Tok.COMMA, ",", false));
                case '[' -> tokens.add(new Token(Tok.LBRACKET, "[", false));
                case ']' -> tokens.add(new Token(Tok.RBRACKET, "]", false));
                case '?' -> tokens.add(new Token(Tok.QUESTION, "?", false));
                case ':' -> tokens.add(new Token(Tok.COLON, ":", false));
                case '+', '-', '*', '/', '%', '!', '<', '>' ->
                        tokens.add(new Token(Tok.OP, String.valueOf(c), false));
                default -> throw new ParseException("Unexpected character '" + c + "' at " + pos);
            }
            pos++;
        }
        tokens.add(new Token(Tok.EOF, "", false));
        return tokens;
    }

    private static boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }

    private static int scanExponent(String source, int pos) {
        int i = pos + 1;
        int length = source.length();
        if (i < length && (source.charAt(i) == '+' || source.charAt(i) == '-')) {
            i++;
        }
        if (i >= length || !isDigit(source.charAt(i))) {
            return pos;
        }
        while (i < length && isDigit(source.charAt(i))) {
            i++;
        }
        return i;
    }

    private static final class Parser {
        private final List<Token> tokens;
        private int index;

        Parser(String source) {
            this.tokens = tokenize(source);
        }

        Expr parse() {
            if (peek().kind == Tok.EOF) {
                throw new ParseException("Empty expression");
            }
            Expr result = parseTernary();
            if (peek().kind != Tok.EOF) {
                throw new ParseException("Unexpected token " + peek() + " at end of expression");
            }
            return result;
        }

        private Token peek() {
            return tokens.get(index);
        }

        private Token advance() {
            return tokens.get(index++);
        }

        private boolean check(Tok kind) {
            return peek().kind == kind;
        }

        private boolean match(Tok kind) {
            if (check(kind)) {
                index++;
                return true;
            }
            return false;
        }

        private boolean matchOp(String op) {
            if (peek().kind == Tok.OP && peek().text.equals(op)) {
                index++;
                return true;
            }
            return false;
        }

        private void expect(Tok kind, String message) {
            if (!match(kind)) {
                throw new ParseException("Expected " + message + " but found " + peek());
            }
        }

        private Expr parseTernary() {
            Expr condition = parseOr();
            if (match(Tok.QUESTION)) {
                Expr whenTrue = parseTernary();
                expect(Tok.COLON, "':'");
                Expr whenFalse = parseTernary();
                return new ConditionalExpr(condition, whenTrue, whenFalse);
            }
            return condition;
        }

        private Expr parseOr() {
            Expr left = parseAnd();
            while (matchOp("||")) {
                left = new BinaryExpr("||", left, parseAnd());
            }
            return left;
        }

        private Expr parseAnd() {
            Expr left = parseEquality();
            while (matchOp("&&")) {
                left = new BinaryExpr("&&", left, parseEquality());
            }
            return left;
        }

        private Expr parseEquality() {
            Expr left = parseRelational();
            while (true) {
                if (matchOp("==")) {
                    left = new BinaryExpr("==", left, parseRelational());
                } else if (matchOp("!=")) {
                    left = new BinaryExpr("!=", left, parseRelational());
                } else {
                    break;
                }
            }
            return left;
        }

        private Expr parseRelational() {
            Expr left = parseAdditive();
            while (true) {
                if (matchOp("<")) {
                    left = new BinaryExpr("<", left, parseAdditive());
                } else if (matchOp("<=")) {
                    left = new BinaryExpr("<=", left, parseAdditive());
                } else if (matchOp(">")) {
                    left = new BinaryExpr(">", left, parseAdditive());
                } else if (matchOp(">=")) {
                    left = new BinaryExpr(">=", left, parseAdditive());
                } else {
                    break;
                }
            }
            return left;
        }

        private Expr parseAdditive() {
            Expr left = parseMultiplicative();
            while (true) {
                if (matchOp("+")) {
                    left = new BinaryExpr("+", left, parseMultiplicative());
                } else if (matchOp("-")) {
                    left = new BinaryExpr("-", left, parseMultiplicative());
                } else {
                    break;
                }
            }
            return left;
        }

        private Expr parseMultiplicative() {
            Expr left = parseUnary();
            while (true) {
                if (matchOp("*")) {
                    left = new BinaryExpr("*", left, parseUnary());
                } else if (matchOp("/")) {
                    left = new BinaryExpr("/", left, parseUnary());
                } else if (matchOp("%")) {
                    left = new BinaryExpr("%", left, parseUnary());
                } else {
                    break;
                }
            }
            return left;
        }

        private Expr parseUnary() {
            if (peek().kind == Tok.OP
                    && (peek().text.equals("-") || peek().text.equals("+") || peek().text.equals("!"))) {
                String op = advance().text;
                return new UnaryExpr(op, parseUnary());
            }
            return parsePostfix();
        }

        private Expr parsePostfix() {
            Expr node = parsePrimary();
            while (true) {
                if (match(Tok.DOT)) {
                    Token member = advance();
                    if (member.kind == Tok.IDENT || member.kind == Tok.NUM) {
                        node = new MemberExpr(node, member.text);
                    } else {
                        throw new ParseException("Expected member name after '.' but found " + member);
                    }
                } else if (match(Tok.LBRACKET)) {
                    Expr indexExpr = parseTernary();
                    expect(Tok.RBRACKET, "']'");
                    node = new IndexExpr(node, indexExpr);
                } else {
                    break;
                }
            }
            return node;
        }

        private Expr parsePrimary() {
            Token token = advance();
            switch (token.kind) {
                case NUM -> {
                    Value value;
                    if (token.floatLiteral) {
                        value = Value.ofFloat(Float.parseFloat(token.text));
                    } else {
                        try {
                            long parsed = Long.parseLong(token.text);
                            if (parsed >= Integer.MIN_VALUE && parsed <= Integer.MAX_VALUE) {
                                value = Value.ofInt((int) parsed);
                            } else {
                                value = Value.ofFloat((float) parsed);
                            }
                        } catch (NumberFormatException ex) {
                            value = Value.ofFloat(Float.parseFloat(token.text));
                        }
                    }
                    return new LiteralExpr(value);
                }
                case IDENT -> {
                    if (match(Tok.LPAREN)) {
                        List<Expr> args = new ArrayList<>();
                        if (!check(Tok.RPAREN)) {
                            while (true) {
                                args.add(parseTernary());
                                if (!match(Tok.COMMA)) {
                                    break;
                                }
                            }
                        }
                        expect(Tok.RPAREN, "')'");
                        return new CallExpr(token.text, args);
                    }
                    if (token.text.equals("true")) {
                        return new LiteralExpr(Value.ofBool(true));
                    }
                    if (token.text.equals("false")) {
                        return new LiteralExpr(Value.ofBool(false));
                    }
                    return new VariableExpr(token.text);
                }
                case LPAREN -> {
                    Expr inner = parseTernary();
                    expect(Tok.RPAREN, "')'");
                    return inner;
                }
                default -> throw new ParseException("Unexpected token " + token);
            }
        }
    }
}
