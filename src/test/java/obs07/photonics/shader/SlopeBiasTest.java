package obs07.photonics.shader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SlopeBiasTest {

    static final String FUNCTION = "bool is_bad_angle(vec3 world_pos, vec3 normal) {\n"
        + "    float dist = distance(floor(world_pos), floor(world_camera_position));\n"
        + "    float resolution = ceil((dist / 16)) / (4 * 1.0);\n"
        + "    ray_normal_scale = 0.01f + (0.04f * resolution);\n"
        + "    return dot(normal, normalize(world_pos - world_camera_position)) > -0.2f && dist > 16.0f;\n"
        + "}\n";

    @Test
    void raisesTheStartOnSlopes() {
        String out = SlopeBias.apply(FUNCTION, 1f);
        assertTrue(out.contains("ray_normal_scale = 0.01f + (0.04f * resolution); { vec3 ph_slope = abs(normal);"));
        assertTrue(out.contains("ray_normal_scale += 0.06250f * (ph_slope.x + ph_slope.y + ph_slope.z); }"));
        assertTrue(out.endsWith("&& dist > 16.0f;\n}\n"));
        assertEquals(1, out.split("ph_slope = ", -1).length - 1);
        assertTrue(SlopeBias.apply(FUNCTION, 2f).contains("+= 0.12500f *"));
    }

    @Test
    void usesTheNameOfTheNormal() {
        String out = SlopeBias.apply(FUNCTION.replace("vec3 normal)", "vec3 n)").replace("dot(normal,", "dot(n,"), 1f);
        assertTrue(out.contains("abs(n);"));
    }

    @Test
    void leavesOtherSourcesAlone() {
        assertSame(FUNCTION, SlopeBias.apply(FUNCTION, 0f));
        String other = "void main() { ray_normal_scale = 0.01f + (0.04f * resolution); }";
        assertSame(other, SlopeBias.apply(other, 1f));
        assertFalse(SlopeBias.applies(other));
        assertSame(null, SlopeBias.apply(null, 1f));
    }

    @Test
    void findsTheStatementOfTheOfficialShaders(@TempDir Path gameDir) throws Exception {
        OfficialJar jar = ShaderTextTest.official(gameDir);
        String util = Literals.normalize(jar.shader("common/util.glsl"));
        assertTrue(SlopeBias.applies(util));
        assertTrue(SlopeBias.apply(util, 1f).contains("abs(normal);"));
    }
}
