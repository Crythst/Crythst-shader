package io.mikaple.crythst.shader;

import io.mikaple.crythst.shader.pack.CustomUniformProgram;
import io.mikaple.crythst.shader.pack.PackSource;
import io.mikaple.crythst.shader.pack.ShaderProperties;
import io.mikaple.crythst.shader.pack.Value;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CustomUniformProgramTest {

    private static final float EPS = 1e-5f;

    private static Map<String, String> props(String... keyValues) {
        if (keyValues.length % 2 != 0) {
            throw new IllegalArgumentException("key/value pairs expected");
        }
        Map<String, String> map = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            map.put(keyValues[i], keyValues[i + 1]);
        }
        return map;
    }

    private static Map<String, Object> std(Object... keyValues) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            map.put((String) keyValues[i], keyValues[i + 1]);
        }
        return map;
    }

    private static void assertVec(Value value, float... expected) {
        assertNotNull(value);
        assertEquals(expected.length, value.floatArray().length, "component count for " + value);
        assertArrayEquals(expected, value.floatArray(), EPS, "components for " + value);
    }

    private static void assertIntVec(Value value, int... expected) {
        assertNotNull(value);
        assertArrayEquals(expected, value.intArray(), "int components for " + value);
    }

    @Test
    void parsesEvaluatesAndPreservesDeclarationOrder() {
        Map<String, String> declarations = props(
                "variable.float.v1", "a + b * 2.0 - 1.0",
                "uniform.int.iv", "7 % 3 + 2 * 3",
                "uniform.float.ternary", "a > b ? a : b",
                "uniform.bool.logical", "flag && !(b < 0) || false",
                "variable.vec3.vv", "vec3(a, vec3(1.0).y, b)",
                "uniform.vec3.scaled", "vec3(1.0, 2.0, 3.0) * 2.0 + 1.0",
                "uniform.vec2.swz", "vec3(1.0, 2.0, 3.0).zy",
                "uniform.vec4.v4", "vec4(vec2(1.0, 2.0), 3.0, 4.0)",
                "uniform.ivec2.ivec", "ivec2(b, a)",
                "uniform.bool.b1", "bool(1.0) && !bool(0.0)",
                "uniform.bvec2.bv2", "bvec2(flag, 0)",
                "uniform.uint.uv", "uint(7)",
                "uniform.uvec2.uv2", "uvec2(1, 2)",
                "uniform.float.ifmulti", "if(a > 10.0, 1.0, a == 2.0, 2.5, 3.0)",
                "uniform.float.ifshort", "if(false, 1.0 / 0.0, 2.0)",
                "uniform.float.frac", "frac(-1.25)",
                "uniform.float.sqrtv", "sqrt(abs(-9.0))",
                "uniform.float.powv", "pow(2.0, 3.0)",
                "uniform.float.clampv", "clamp(1.5, -2.0, 1.0)",
                "uniform.float.maxmin", "max(min(5.0, 2.0), 1.0)",
                "uniform.float.stepv", "step(0.5, 0.6) + step(0.5, 0.4)",
                "uniform.float.mixv", "mix(2.0, 4.0, 0.25)",
                "uniform.float.smoothstepv", "smoothstep(0.0, 1.0, 0.5)",
                "uniform.float.floorceil", "floor(-1.2) + ceil(1.2)",
                "uniform.float.trig", "sin(0.0) + cos(0.0)",
                "uniform.float.len", "length(vec3(3.0, 4.0, 0.0))",
                "uniform.float.dotp", "dot(vec2(1.0, 2.0), vec2(3.0, 4.0))",
                "uniform.vec2.norm", "normalize(vec2(3.0, 4.0))",
                "uniform.float.modfloat", "7.5 % 2.0",
                "uniform.float.unary", "-(-3.0) + +2.0",
                "uniform.float.varm", "vv.x + scaled.y",
                "uniform.mat2.m2", "mat2(1.0, 2.0, 3.0, 4.0)",
                "uniform.float.m2e", "m2.1.0 + m2[0][1]",
                "uniform.float.fwd", "later * 2.0",
                "variable.float.later", "3.0");

        CustomUniformProgram program = CustomUniformProgram.parse(declarations);
        assertFalse(program.isEmpty());
        assertEquals(declarations.size(), program.size());
        List<String> expectedNames = new ArrayList<>();
        for (String key : declarations.keySet()) {
            expectedNames.add(key.substring(key.lastIndexOf('.') + 1));
        }
        assertEquals(expectedNames, new ArrayList<>(program.declaredNames()));
        assertTrue(program.warnings().isEmpty(), () -> "unexpected warnings: " + program.warnings());

        Map<String, Object> standard = std(
                "a", 2.0f,
                "b", 3,
                "flag", true);
        Map<String, Value> result = program.evaluateFrame(standard);

        assertEquals(expectedNames, new ArrayList<>(result.keySet()));
        assertEquals(Value.Type.FLOAT, result.get("v1").type());
        assertEquals(7.0f, result.get("v1").floatValue(), EPS);
        assertEquals(7, result.get("iv").intValue());
        assertEquals(Value.Type.FLOAT, result.get("ternary").type());
        assertEquals(3.0f, result.get("ternary").floatValue(), EPS);
        assertTrue(result.get("logical").booleanValue());
        assertVec(result.get("vv"), 2.0f, 1.0f, 3.0f);
        assertVec(result.get("scaled"), 3.0f, 5.0f, 7.0f);
        assertVec(result.get("swz"), 3.0f, 2.0f);
        assertVec(result.get("v4"), 1.0f, 2.0f, 3.0f, 4.0f);
        assertEquals(Value.Type.IVEC2, result.get("ivec").type());
        assertIntVec(result.get("ivec"), 3, 2);
        assertTrue(result.get("b1").booleanValue());
        assertEquals(Value.Type.BVEC2, result.get("bv2").type());
        assertArrayEquals(new boolean[]{true, false}, result.get("bv2").booleanArray());
        assertEquals(Value.Type.UINT, result.get("uv").type());
        assertEquals(7, result.get("uv").intValue());
        assertEquals(Value.Type.UVEC2, result.get("uv2").type());
        assertIntVec(result.get("uv2"), 1, 2);
        assertEquals(2.5f, result.get("ifmulti").floatValue(), EPS);
        assertEquals(2.0f, result.get("ifshort").floatValue(), EPS);
        assertEquals(0.75f, result.get("frac").floatValue(), EPS);
        assertEquals(3.0f, result.get("sqrtv").floatValue(), EPS);
        assertEquals(8.0f, result.get("powv").floatValue(), EPS);
        assertEquals(1.0f, result.get("clampv").floatValue(), EPS);
        assertEquals(2.0f, result.get("maxmin").floatValue(), EPS);
        assertEquals(1.0f, result.get("stepv").floatValue(), EPS);
        assertEquals(2.5f, result.get("mixv").floatValue(), EPS);
        assertEquals(0.5f, result.get("smoothstepv").floatValue(), EPS);
        assertEquals(0.0f, result.get("floorceil").floatValue(), EPS);
        assertEquals(1.0f, result.get("trig").floatValue(), EPS);
        assertEquals(5.0f, result.get("len").floatValue(), EPS);
        assertEquals(11.0f, result.get("dotp").floatValue(), EPS);
        assertVec(result.get("norm"), 0.6f, 0.8f);
        assertEquals(1.5f, result.get("modfloat").floatValue(), EPS);
        assertEquals(5.0f, result.get("unary").floatValue(), EPS);
        assertEquals(7.0f, result.get("varm").floatValue(), EPS);
        assertEquals(Value.Type.MAT2, result.get("m2").type());
        assertEquals(5.0f, result.get("m2e").floatValue(), EPS);
        assertEquals(6.0f, result.get("fwd").floatValue(), EPS);
        assertEquals(3.0f, result.get("later").floatValue(), EPS);

        // Evaluate again: non-smooth expressions stay deterministic.
        Map<String, Value> again = program.evaluateFrame(standard);
        assertEquals(7.0f, again.get("v1").floatValue(), EPS);
        assertEquals(6.0f, again.get("fwd").floatValue(), EPS);
    }

    @Test
    void matrixComponentAccessMatchesIrisColumnMajorSemantics() {
        // Column-major float[] (JOML / std140 layout): element(c, r) = c * 4 + r.
        float[] columnMajor = new float[16];
        columnMajor[2 * 4 + 0] = 11f;  // m.2.0
        columnMajor[2 * 4 + 1] = 12f;  // m.2.1
        columnMajor[2 * 4 + 2] = 13f;  // m.2.2
        columnMajor[0 * 4 + 2] = -7f;  // m.0.2

        Map<String, String> declarations = props(
                "uniform.float.a", "m.2.0",
                "uniform.float.b", "m[2][0]",
                "uniform.float.c", "m[2].x",
                "uniform.vec3.d", "m[2].xyz",
                "uniform.float.e", "m.0.2",
                "uniform.vec3.swz", "vec3(1.0, 2.0, 3.0).zyx",
                "uniform.float.vz", "v.z");

        CustomUniformProgram program = CustomUniformProgram.parse(declarations);
        // Mix a JOML Vector3f into the context to verify JOML interop.
        Map<String, Value> result = program.evaluateFrame(std(
                "m", columnMajor,
                "v", new Vector3f(4f, 5f, 6f)));
        assertEquals(11f, result.get("a").floatValue(), EPS);
        assertEquals(11f, result.get("b").floatValue(), EPS);
        assertEquals(11f, result.get("c").floatValue(), EPS);
        assertVec(result.get("d"), 11f, 12f, 13f);
        assertEquals(-7f, result.get("e").floatValue(), EPS);
        assertVec(result.get("swz"), 3f, 2f, 1f);
        assertEquals(6f, result.get("vz").floatValue(), EPS);

        // Row-major float[][] input: rows[row][column].
        float[][] rowMajor = new float[4][4];
        rowMajor[0][2] = 9f;  // m.2.0
        rowMajor[1][2] = 8f;  // m.2.1
        Map<String, Value> fromRows = program.evaluateFrame(std("m", rowMajor));
        assertEquals(9f, fromRows.get("a").floatValue(), EPS);
        assertEquals(9f, fromRows.get("b").floatValue(), EPS);
        assertVec(fromRows.get("d"), 9f, 8f, 0f);

        // JOML Matrix4f: JOML get/set take (column, row).
        Matrix4f joml = new Matrix4f();
        joml.set(2, 0, 21f); // column 2, row 0
        joml.set(2, 1, 22f);
        joml.set(2, 2, 0f);
        Map<String, Value> fromJoml = program.evaluateFrame(std("m", joml));
        assertEquals(21f, fromJoml.get("a").floatValue(), EPS);
        assertEquals(21f, fromJoml.get("b").floatValue(), EPS);
        assertVec(fromJoml.get("d"), 21f, 22f, 0f);
    }

    @Test
    void smoothMatchesIrisSemanticsAndConverges() {
        Map<String, String> declarations = props(
                "uniform.float.s", "smooth(x, 0.1, 0.1)",
                "uniform.float.updown", "smooth(y, 0.1, 1.0)",
                "uniform.float.two", "smooth(z, 0.5)");
        CustomUniformProgram program = CustomUniformProgram.parse(declarations);
        float dt = 1.0f / 60.0f;

        Map<String, Value> first = program.evaluateFrame(std("x", 0f, "y", 1f, "z", 2f), dt);
        assertEquals(0f, first.get("s").floatValue(), EPS);
        assertEquals(1f, first.get("updown").floatValue(), EPS);
        assertEquals(2f, first.get("two").floatValue(), EPS);

        Map<String, Value> second = program.evaluateFrame(std("x", 1f, "y", 0f, "z", 3f), dt);
        double decay01 = Math.log(2.0) / (0.1 * 0.1);
        double expectedStep = 1.0 - Math.exp(-decay01 * dt);
        assertEquals((float) expectedStep, second.get("s").floatValue(), 1e-4f);

        double decayDown = Math.log(2.0) / (1.0 * 0.1);
        float expectedDown = 1f - (float) (1.0 - Math.exp(-decayDown * dt));
        assertEquals(expectedDown, second.get("updown").floatValue(), 1e-4f);

        double decayHalf = Math.log(2.0) / (0.5 * 0.1);
        float expectedTwo = 2f + (float) (1.0 - Math.exp(-decayHalf * dt));
        assertEquals(expectedTwo, second.get("two").floatValue(), 1e-4f);

        float previous = second.get("s").floatValue();
        float current = previous;
        for (int i = 0; i < 120; i++) {
            current = program.evaluateFrame(std("x", 1f, "y", 0f, "z", 3f), dt)
                    .get("s").floatValue();
            assertTrue(current >= previous - EPS, "smooth should rise monotonically");
            assertTrue(current <= 1f + EPS, "smooth should not overshoot");
            previous = current;
        }
        assertTrue(current > 0.9999f, "smooth should converge to target, got " + current);

        // Explicit delta overload: with halfLife 1.0 and dt=1s the state should
        // have moved ~1-exp(-ln2/0.1) of the way toward the target.
        CustomUniformProgram deltaProgram = CustomUniformProgram.parse(
                props("uniform.float.q", "smooth(x, 1.0, 1.0)"));
        deltaProgram.evaluateFrame(std("x", 0f), 1f);
        float q = deltaProgram.evaluateFrame(std("x", 1f), 1f).get("q").floatValue();
        float expectedQ = (float) (1.0 - Math.exp(-(Math.log(2.0) / (1.0 * 0.1)) * 1.0));
        assertEquals(expectedQ, q, 1e-4f);

        // halfLife == 0 snaps immediately (Iris decay == 0 path).
        CustomUniformProgram snap = CustomUniformProgram.parse(
                props("uniform.float.q", "smooth(x, 0.0, 0.0)"));
        snap.evaluateFrame(std("x", 5f), dt);
        assertEquals(9f, snap.evaluateFrame(std("x", 9f), dt).get("q").floatValue(), EPS);
    }

    @Test
    void malformedEntriesMissingIdentifiersAndCyclesAreSafe() {
        Map<String, String> declarations = props(
                "variable.float.missingUse", "notDefined + 1.0",
                "uniform.vec3.missingVec", "vec3(missingX, missingM.2.0, missingV.x)",
                "uniform.float.bad1", "foo +",
                "uniform.float.", "1.0",
                "variable.unknown.x", "1.0",
                "uniform.vec2.dup", "vec2(1.0, 2.0)",
                "variable.vec2.dup", "vec2(9.0, 9.0)",
                "uniform.float.circA", "circB + 1.0",
                "uniform.float.circB", "circA + 1.0",
                "uniform.float.lazy", "if(true, 2.0, lazyMissing)");
        CustomUniformProgram program = CustomUniformProgram.parse(declarations);
        assertFalse(program.isEmpty());
        assertEquals(6, program.size(), "only valid declarations should be kept");
        assertFalse(program.warnings().isEmpty(), "malformed declarations should warn");

        Map<String, Value> result = program.evaluateFrame(std());
        assertEquals(1.0f, result.get("missingUse").floatValue(), EPS);
        assertVec(result.get("missingVec"), 0f, 0f, 0f);
        assertVec(result.get("dup"), 1f, 2f);
        assertEquals(2.0f, result.get("lazy").floatValue(), EPS);
        assertNotNull(result.get("circA"));
        assertNotNull(result.get("circB"));
        assertTrue(result.get("circA").floatArray().length == 1);

        String warnings = String.join("\n", program.warnings());
        assertTrue(warnings.contains("Unknown custom uniform identifier: notDefined"), warnings);
        assertTrue(warnings.contains("Unknown custom uniform identifier: missingM"), warnings);
        assertTrue(warnings.contains("Circular custom uniform reference"), warnings);
        assertFalse(warnings.contains("lazyMissing"), "if() must be lazy: " + warnings);

        assertTrue(CustomUniformProgram.parse(Map.of()).isEmpty());
        assertTrue(CustomUniformProgram.parse(null).isEmpty());
    }

    @Test
    void evaluatesRealRevelationCustomUniforms() throws Exception {
        String propertiesText = loadRevelationProperties();
        Assumptions.assumeTrue(propertiesText != null,
                "Revelation shaders.properties not available on this machine");

        ShaderProperties properties = ShaderProperties.parse(propertiesText);
        CustomUniformProgram program = CustomUniformProgram.parse(properties.values());
        assertFalse(program.isEmpty());
        assertEquals(44, program.size(), "Revelation should expose all 44 custom variables/uniforms");
        assertTrue(program.warnings().isEmpty(),
                () -> "Revelation custom uniforms should parse cleanly: " + program.warnings());
        assertTrue(program.declaredNames().contains("viewSize"));
        assertTrue(program.declaredNames().contains("worldSunVector"));
        assertTrue(program.declaredNames().contains("worldTimeChanged"));
        assertTrue(program.declaredNames().contains("cameraMovement"));
        assertTrue(program.declaredNames().contains("taaOffset"));

        Matrix4f shadowInverse = new Matrix4f();
        shadowInverse.set(2, 0, 0.3f); // JOML (column, row)
        shadowInverse.set(2, 1, 0.4f);
        shadowInverse.set(2, 2, 0.5f);

        Map<String, Object> standard = new HashMap<>();
        standard.put("viewWidth", 1920);
        standard.put("viewHeight", 1080);
        standard.put("shadowLightPosition", new float[]{0f, 3f, 4f});
        standard.put("shadowModelViewInverse", shadowInverse);
        standard.put("sunAngle", 0.75f);
        standard.put("frameCounter", 0);
        standard.put("worldDay", 1);
        standard.put("worldTime", 6000);
        standard.put("biome_precipitation", 2);
        standard.put("biome_category", "desert");
        standard.put("wetness", 0.5f);
        standard.put("eyeBrightness", new int[]{0, 240});
        standard.put("moonPhase", 4.0f);
        standard.put("NIGHT_BRIGHTNESS", 0.5f);
        standard.put("cameraPosition", new float[]{10f, 64f, -5f});
        standard.put("previousCameraPosition", new float[]{9f, 63f, -3f});

        float dt = 1.0f / 60.0f;
        Map<String, Value> frame = program.evaluateFrame(standard, dt);
        assertEquals(44, frame.size());
        assertTrue(program.warnings().isEmpty(),
                () -> "unexpected evaluation warnings: " + program.warnings());

        assertVec(frame.get("viewSize"), 1920f, 1080f);
        assertVec(frame.get("viewPixelSize"), 1f / 1920f, 1f / 1080f);
        assertVec(frame.get("halfViewSize"), 960f, 540f);
        assertVec(frame.get("halfViewEnd"), 959f, 539f);

        assertVec(frame.get("viewLightVector"), 0f, 0.6f, 0.8f);
        assertVec(frame.get("worldLightVector"), 0.3f, 0.4f, 0.5f);
        assertEquals(1.0f / 5.0f, frame.get("viewLightVectorNorm").floatValue(), EPS);
        assertEquals(-1.0f, frame.get("sunlightSign").floatValue(), EPS);
        assertVec(frame.get("worldSunVector"), -0.3f, -0.4f, -0.5f);

        // frameCounter == 0 => frac(0.5) * 2 - 1 == 0 for both R2 sequence axes.
        assertVec(frame.get("taaOffset"), 0f, 0f);

        assertEquals(1500.0f, frame.get("worldTimeCounter").floatValue(), EPS);
        assertFalse(frame.get("worldTimeChanged").booleanValue(),
                "smooth initializes to the current value on the first frame");
        assertEquals(0.0f, frame.get("timeNoon").floatValue(), EPS);
        assertEquals(0.85f, frame.get("meFade").floatValue(), 1e-4f);
        assertTrue(frame.get("timeMidnight").floatValue() > 0.7f);
        assertEquals(0.0f, frame.get("timeSunrise").floatValue(), EPS);
        assertTrue(frame.get("timeSunset").floatValue() > 0.2f);

        assertEquals(1.0f, frame.get("biomeSnowy").floatValue(), EPS);
        assertEquals(1.0f, frame.get("biomeSnowySmooth").floatValue(), EPS);
        assertEquals(1.0f, frame.get("biomeAridSmooth").floatValue(), EPS);
        assertEquals(0.0f, frame.get("biomeHumidSmooth").floatValue(), EPS);
        assertEquals(0.5f, frame.get("biomeSandstorm").floatValue(), EPS);
        assertEquals(0.5f, frame.get("biomeSnowstorm").floatValue(), EPS);
        assertEquals(0.0f, frame.get("biomeGreenVapor").floatValue(), EPS);
        assertEquals(1.0f, frame.get("eyeSkylightSmooth").floatValue(), EPS);
        assertEquals(0.0f, frame.get("wetnessCustom").floatValue(), EPS);
        assertEquals(0.0002f, frame.get("moonlightMult").floatValue(), 1e-7f);
        assertVec(frame.get("cameraMovement"), 1f, 1f, -2f);
        assertEquals((float) Math.sqrt(6.0), frame.get("cameraVelocity").floatValue(), 1e-4f);

        // Jump worldTime: stateful smooth lags behind => worldTimeChanged true.
        standard.put("worldTime", 12000);
        Map<String, Value> jumped = program.evaluateFrame(standard, dt);
        assertEquals(1800.0f, jumped.get("worldTimeCounter").floatValue(), EPS);
        assertTrue(jumped.get("worldTimeChanged").booleanValue(),
                "worldTimeChanged should become true when worldTime jumps");
    }

    private static String loadRevelationProperties() throws Exception {
        String override = System.getProperty("crythst.revelation.properties");
        if (override != null && !override.isBlank()) {
            Path path = Path.of(override);
            if (Files.isRegularFile(path)) {
                return Files.readString(path);
            }
        }
        Path extracted = Path.of("/tmp/rev/Revelation-dev/shaders/shaders.properties");
        if (Files.isRegularFile(extracted)) {
            return Files.readString(extracted);
        }
        List<Path> zips = List.of(
                Path.of("/home/mikaple/.minecraft/versions/26.4.1-Fabric/shaderpacks/Revelation-dev (3).zip"));
        for (Path zip : zips) {
            if (Files.isRegularFile(zip)) {
                try (PackSource source = PackSource.zip(zip)) {
                    String text = source.readString("shaders/shaders.properties");
                    if (text != null) {
                        return text;
                    }
                }
            }
        }
        return null;
    }
}
