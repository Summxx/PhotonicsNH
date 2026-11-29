package obs07.photonics.shader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LampSizeTest {

    static final String SOURCE = "const float ph_light_jitter_radius = 1.0f / 16.0f;\n"
        + "void sample_direct() {\n    int soft_light_count = min(3, light_count);\n}\n";

    @Test
    void setsTheDiskAndTheCount() {
        String out = LampSize.apply(SOURCE, 0.4f, 6);
        assertTrue(out.contains("const float ph_light_jitter_radius = 0.4000f;"));
        assertTrue(out.contains("int soft_light_count = min(6, light_count);"));
        assertEquals(SOURCE.length() - "1.0f / 16.0f".length() + "0.4000f".length(), out.length());
    }

    @Test
    void keepsTheDiskInsideTheBlock() {
        assertTrue(LampSize.apply(SOURCE, 3f, 40).contains("= 0.5000f;"));
        assertTrue(LampSize.apply(SOURCE, 3f, 40).contains("min(16, light_count)"));
    }

    @Test
    void leavesThePhotonicsValuesAlone() {
        assertSame(SOURCE, LampSize.apply(SOURCE, LampSize.PHOTONICS_RADIUS, LampSize.PHOTONICS_SOFT));
        String other = "void main() {}";
        assertSame(other, LampSize.apply(other, 0.4f, 6));
    }

    @Test
    void findsBothStatementsInTheOfficialShaders(@TempDir Path gameDir) throws Exception {
        OfficialJar jar = ShaderTextTest.official(gameDir);
        String util = Literals.normalize(jar.shader("common/util.glsl"));
        String lighting = Literals.normalize(jar.shader("basic/lighting.fsh"));
        assertTrue(LampSize.apply(util, 0.4f, 3).contains("ph_light_jitter_radius = 0.4000f;"));
        assertTrue(LampSize.apply(lighting, LampSize.PHOTONICS_RADIUS, 6).contains("min(6, light_count)"));
    }
}
