package obs07.photonics.shader;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class SdlFetchTest {

    @Test
    void readsTheTargetsByPixel() {
        assertEquals("vec4 a = texelFetch(radiosity_direct_soft, ivec2((tex_coord) * vec2(textureSize(radiosity_direct_soft, 0))), 0);",
            SdlFetch.apply("vec4 a = texture(radiosity_direct_soft, tex_coord);"));
        assertEquals("x = texelFetch(radiosity_direct, ivec2((uv * vec2(1.0, f(2))) * vec2(textureSize(radiosity_direct, 0))), 0).rgb;",
            SdlFetch.apply("x = texture(radiosity_direct, uv * vec2(1.0, f(2))).rgb;"));
    }

    @Test
    void leavesOtherReadsAlone() {
        String source = "texture(prev_radiosity_direct, uv); texture(colortex0, uv); mytexture(radiosity_direct, uv); texture(radiosity_direct, uv, 1.0);";
        assertEquals(source, SdlFetch.apply(source));
    }
}
