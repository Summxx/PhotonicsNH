package obs07.photonics.shader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ShaderTextTest {

    // the official jar is not part of this project; these tests run when it sits in refs/
    static final File OFFICIAL = new File("refs/photonics-0.3.4/" + OfficialJar.FILE_NAME);

    static OfficialJar official(Path gameDir) throws Exception {
        assumeTrue(OFFICIAL.isFile(), "official jar not available");
        Path folder = gameDir.resolve(OfficialJar.FOLDER);
        Files.createDirectories(folder);
        Files.copy(OFFICIAL.toPath(), folder.resolve(OfficialJar.FILE_NAME));
        return OfficialJar.load(gameDir.toFile());
    }

    @Test
    void jarIsVerified(@TempDir Path gameDir, @TempDir Path empty, @TempDir Path tampered) throws Exception {
        OfficialJar jar = official(gameDir);
        assertTrue(jar.usable(), jar.problem());
        assertNotNull(jar.shader("photonics.glsl"));
        assertNotNull(jar.shader("common/header.glsl"));
        assertNull(jar.shader("../default_config.json"));

        OfficialJar missing = OfficialJar.load(empty.toFile());
        assertFalse(missing.usable());
        assertTrue(missing.problem().contains("not found"));

        byte[] bytes = Files.readAllBytes(OFFICIAL.toPath());
        bytes[bytes.length - 1] ^= 1;
        Files.createDirectories(tampered.resolve(OfficialJar.FOLDER));
        Files.write(tampered.resolve(OfficialJar.FOLDER).resolve(OfficialJar.FILE_NAME), bytes);
        OfficialJar wrong = OfficialJar.load(tampered.toFile());
        assertFalse(wrong.usable());
        assertNull(wrong.shader("photonics.glsl"));
    }

    @Test
    void includeResolution(@TempDir Path gameDir) throws Exception {
        OfficialJar jar = official(gameDir);
        assertEquals("photonics.glsl", Includes.relative("/photonics/photonics.glsl"));
        assertEquals("common/header.glsl", Includes.relative("/photonics/common/header.glsl"));
        assertNull(Includes.relative("/lib/photonics/photonics.glsl"));
        assertNull(Includes.relative("/photonics/"));

        // the two auto replaced files come from the mod even when the pack ships them
        assertNotNull(Includes.resolve(jar, "photonics.glsl", true));
        assertNotNull(Includes.resolve(jar, "ph_samplers.glsl", true));
        // everything else: the pack's file wins
        assertNull(Includes.resolve(jar, "shader_interface.glsl", true));
        assertNotNull(Includes.resolve(jar, "shader_interface.glsl", false));
        assertNull(Includes.resolve(jar, "modifiers/attenuation_modifier.glsl", true));
        // unknown file: left to the loader, which reports it as missing
        assertNull(Includes.resolve(jar, "nope.glsl", false));
    }

    @Test
    void forwardDeclarations(@TempDir Path gameDir) throws Exception {
        OfficialJar jar = official(gameDir);
        String raw = jar.shader("ph_raytracing.glsl");
        assertTrue(raw.contains("//#forward"));
        String out = Includes.resolve(jar, "ph_raytracing.glsl", false);
        assertFalse(out.contains("//#forward"));
        assertTrue(out.contains("float ph_intersects_world(vec3 direction_inv, vec3 origin);"));
        assertTrue(out.contains("void trace_ray(inout RayJob job, bool transparency);"));
        assertTrue(out.contains("void trace_ray(inout RayJob job);"));
        assertTrue(out.indexOf("bool ph_is_inside(vec3 position);") < out.indexOf("void trace_ray(inout RayJob job, bool transparency) {"));
        String plain = "void f() {\n}\n";
        assertSame(plain, Includes.forward(plain));
        assertEquals("int g(int a);\nint g(int a) {\n return a;\n}\n", Includes.forward("//#forward\nint g(int a) {\n return a;\n}\n"));
    }

    @Test
    void requiredUniforms(@TempDir Path gameDir) throws Exception {
        OfficialJar jar = official(gameDir);
        String header = jar.shader("common/header.glsl");
        String pack = "uniform float viewWidth;\nuniform sampler2D depthtex0;\n"
            + "uniform mat4 gbufferProjectionInverse, gbufferModelViewInverse;\n"
            + "// uniform float rainStrength;\n/* uniform int frameTime; */\n"
            + "uniform layout(r32ui) uimage3D gi_x;\nlayout(std430) buffer thing { int a[]; };\nuniform vec3 cameraPosition = vec3(0.0);\n";
        String out = RequiredUniforms.apply(header + "\n" + pack);
        assertTrue(out.contains("\nuniform float frameTimeCounter, rainStrength, shadowFade, viewHeight;\n"), out);
        assertTrue(out.startsWith("uniform int frameCounter, frameTime;\n"));
        assertTrue(out.contains("\nuniform sampler2D noisetex;\n"));
        assertTrue(out.contains("\nuniform mat4 shadowProjection, shadowModelView;\n"));
        assertTrue(out.contains("\nuniform vec3 eyePosition, relativeEyePosition;\n"));
        assertFalse(out.contains(RequiredUniforms.MARKER));
        // same text in, same text out: nothing depends on whether the preprocessor ran or a cache answered
        assertEquals(out, RequiredUniforms.apply(header + "\n" + pack));
        assertSame(out, RequiredUniforms.apply(out));

        String all = "//ph_required: uniform float near, far;\nuniform float near;\nuniform float far;\n";
        assertSame(all, RequiredUniforms.apply(all));
        String twice = "//ph_required: uniform int a;\n//ph_required: uniform int a, b;\n";
        assertEquals("uniform int a;\nuniform int b;\n", RequiredUniforms.apply(twice));
        assertTrue(RequiredUniforms.declaredUniforms(pack).contains("gi_x"));
        assertFalse(RequiredUniforms.declaredUniforms(pack).contains("thing"));
    }

    static Directives eclipse(String lighting, boolean gi, boolean block) {
        Properties p = new Properties();
        // what the pack's shaders.properties looks like once Angelica has preprocessed it
        p.setProperty("photonics.enabled", "1");
        p.setProperty("photonics.renderScale", "0.75");
        p.setProperty("photonics.enableGi", Boolean.toString(gi));
        p.setProperty("photonics.enableBlockLight", Boolean.toString(block));
        p.setProperty("photonics.enableHandheldLight", "false");
        p.setProperty("photonics.maxLights", "1000");
        p.setProperty("photonics.maxSamples", "20");
        p.setProperty("photonics.alphaMode", "BLOCK");
        p.setProperty("photonics.lightingMode", lighting);
        p.setProperty("sliders", "A B");
        return Directives.parse(p);
    }

    static Map<String, String> map(List<String[]> defines) {
        Map<String, String> map = new LinkedHashMap<>();
        for (String[] d : defines) map.put(d[0], d[1]);
        return map;
    }

    @Test
    void directivesAndDefines() {
        Directives d = eclipse("RESTIR", true, true);
        assertTrue(d.isEnabled());
        assertTrue(d.warnings.isEmpty(), d.warnings.toString());
        Map<String, String> defines = map(d.defines());
        assertEquals("0.75", defines.get("PH_RENDER_SCALE"));
        assertEquals("2", defines.get("PH_LIGHTING_MODE"));
        assertEquals("", defines.get("PH_USE_TRANSPARENCY"));
        assertFalse(defines.containsKey("PH_FULL_TRANSPARENCY"));
        assertTrue(defines.containsKey("PH_ENABLE_GI"));
        assertTrue(defines.containsKey("PH_ENABLE_BLOCKLIGHT"));
        assertFalse(defines.containsKey("PH_ENABLE_HANDHELD_LIGHT"));
        assertFalse(defines.containsKey("PH_ENABLE_LIGHT_BINNING"));
        assertTrue(defines.containsKey("PH_SEPARATE_HANDHELD_RAYS"));
        assertTrue(defines.containsKey("PH_RESTIR_SOFT_SHADOWS"));
        assertEquals("20", defines.get("PH_MAX_SAMPLES"));
        assertEquals("1000", defines.get("PH_MAX_LIGHTS"));

        // structure only
        assertNotNull(d.restrictToStructure());
        defines = map(d.defines());
        assertEquals("0", defines.get("PH_LIGHTING_MODE"));
        assertFalse(defines.containsKey("PH_ENABLE_GI"));
        assertFalse(defines.containsKey("PH_ENABLE_BLOCKLIGHT"));
        assertFalse(defines.containsKey("PH_ENABLE_HANDHELD_LIGHT"));
        assertFalse(defines.containsKey("PH_ENABLE_LIGHT_BINNING"));
        assertNull(eclipse("OFF", false, false).restrictToStructure());

        // defaults of the reference implementation
        defines = map(new Directives().defines());
        assertEquals("1.0", defines.get("PH_RENDER_SCALE"));
        assertEquals("1", defines.get("PH_LIGHTING_MODE"));
        assertTrue(defines.containsKey("PH_ENABLE_LIGHT_BINNING"));
        assertEquals("10.0", defines.get("PH_RESTIR_SPATIAL_REUSE_RADIUS"));
        assertFalse(new Directives().isEnabled());

        Properties p = new Properties();
        p.setProperty("photonics.enabled", "true");
        assertTrue(Directives.parse(p).isEnabled());
        p.setProperty("photonics.enabled", "0");
        assertFalse(Directives.parse(p).isEnabled());
        // an option that is off is left unexpanded by the properties preprocessor
        p.setProperty("photonics.enabled", "PHOTONICS_ACTIVE");
        Directives off = Directives.parse(p);
        assertFalse(off.isEnabled());
        assertEquals(1, off.warnings.size());
        p.setProperty("photonics.maxLights", "0");
        p.setProperty("photonics.lightingMode", "nope");
        Directives bad = Directives.parse(p);
        assertEquals(1000, bad.maxLights);
        assertEquals(Directives.LightingMode.BASIC, bad.lightingMode);
        assertEquals(3, bad.warnings.size());
    }

    @Test
    void paletteMasks() {
        String pointer = "    return (-index & 0xfff) * (PH_BYTE_SIZE / 4);\n";
        String tracer = "block_index = (block_data & 0xfff) * (PH_BYTE_SIZE / 4);\nint sky = block_data >> 13;\n";
        Masks.Result a = Masks.widen(pointer + tracer);
        assertEquals(2, a.widened);
        assertEquals(0, a.unknown);
        assertTrue(a.source.contains("(-index & 0x1fff)"));
        assertTrue(a.source.contains("(block_data & 0x1fff)"));
        assertTrue(a.source.contains("block_data >> 13"));
        // spacing does not matter, other masks do
        assertEquals(1, Masks.widen("x = block_data&0xfff;").widened);
        Masks.Result other = Masks.widen(pointer + "int id = something & 0xfff;\nint big = v & 0xfffff;\n");
        assertEquals(1, other.widened);
        assertEquals(1, other.unknown);
        Masks.Result none = Masks.widen("void main() {}\n");
        assertEquals(0, none.widened + none.unknown);
        assertEquals("void main() {}\n", none.source);
        // a pack none of whose programs reads the structure leaves it to the passes of the mod: 13 bits
        Directives d = new Directives();
        assertTrue(d.widePalette());
        // a program that reads it is trusted only when its masks were widened and none was left
        d.structureReaders.incrementAndGet();
        assertFalse(d.widePalette());
        d.masksWidened.addAndGet(2);
        assertTrue(d.widePalette());
        d.masksUnknown.incrementAndGet();
        assertFalse(d.widePalette());
        // the float literals of the mod's files, wherever they are included
        assertEquals("max(a, 1.0f) + vec3(0.0f)", Literals.normalize("max(a, 1f) + vec3(0f)"));
        assertEquals("x = 0x1F; y = 1.5f; rgba16f R11F_G11F_B10F 1e5f", Literals.normalize("x = 0x1F; y = 1.5f; rgba16f R11F_G11F_B10F 1e5f"));
    }

    @Test
    void floatLiterals() {
        assertEquals("vec3(0.0f) + 1.0f * 16.0f - .5f + 2.f", Literals.normalize("vec3(0f) + 1f * 16.0f - .5f + 2.f"));
        assertEquals("x = 1.0f - 0.7f;", Literals.normalize("x = 1f - 0.7f;"));
        assertEquals("a[10.0f]", Literals.normalize("a[10F]"));
        // hexadecimal, exponents and identifiers are left alone
        String untouched = "0x1f 0xff 1e5f 1.5e3f vec3f v2f f1f abc_1f 127 - (c >> 24)) / 127.0f uint(61)";
        assertSame(untouched, Literals.normalize(untouched));
    }

    @Test
    void everyOfficialFileKeepsItsShape(@TempDir Path gameDir) throws Exception {
        OfficialJar jar = official(gameDir);
        List<String> forwarded = new ArrayList<>();
        for (String name : new String[] { "ph_core.glsl", "ph_raytracing.glsl" }) {
            String out = Includes.resolve(jar, name, false);
            for (String line : out.split("\n")) {
                if (line.endsWith(";") && line.matches("\\w+\\s+\\w+\\(.*\\);")) forwarded.add(line);
            }
        }
        // no control flow statement was mistaken for a function
        for (String line : forwarded) {
            assertFalse(line.startsWith("else ") || line.startsWith("return ") || line.startsWith("if"), line);
        }
        assertTrue(forwarded.size() > 30, "forward declarations: " + forwarded.size());
    }
}
