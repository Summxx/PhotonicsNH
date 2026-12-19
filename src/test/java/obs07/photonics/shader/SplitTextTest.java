package obs07.photonics.shader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

import org.junit.jupiter.api.Test;

// The text around the split of a pass that writes images (SDL GPU).
class SplitTextTest {

    @Test
    void unusedAtomicsGetParentheses() {
        String source = "void f() {\n"
            + "    uint w = imageAtomicAdd(gi_w, write, uint(1));\n"
            + "    result *= 0.975f; // decay\n"
            + "    imageAtomicAdd(gi_x, write, uint(result.x * 255.0f));\n"
            + "    if (w == 0) imageAtomicAdd(gi_y, write, 1u); else imageAtomicAdd(gi_z, write, 2u);\n"
            + "    for (uint i = 0, d = 0; i < 5 && (d = imageAtomicCompSwap(gi_d, key, 0, pos_i).x) != 0; i++) {}\n"
            + "}\n";
        String out = SplitText.keepAtomics(source);
        assertTrue(out.contains("uint w = imageAtomicAdd(gi_w, write, uint(1));"), out);
        assertTrue(out.contains("// decay\n    (imageAtomicAdd(gi_x, write, uint(result.x * 255.0f)));"), out);
        assertTrue(out.contains("if (w == 0) (imageAtomicAdd(gi_y, write, 1u)); else (imageAtomicAdd(gi_z, write, 2u));"), out);
        assertTrue(out.contains("(d = imageAtomicCompSwap(gi_d, key, 0, pos_i).x) != 0"), out);
    }

    @Test
    void sourceWithoutAtomicsIsLeftAlone() {
        String source = "void main() { imageStore(img, ivec2(0), vec4(1.0)); }";
        assertSame(source, SplitText.keepAtomics(source));
    }

    @Test
    void outputsBecomeGlobalsOfTheComputeProgram() {
        String fragment = "#version 430\nlayout(location = 0) out vec4 position_frag_out;\nlayout (location = 1) out vec4 normal_frag_out;\n"
            + "void main() {}\n";
        String compute = "#version 430 core\nlayout(local_size_x = 8, local_size_y = 8, local_size_z = 1) in;\nvec4 normal_frag_out;\n"
            + "void _vg_body() { position_frag_out = vec4(0.0); }\n";
        String out = SplitText.declareOutputs(fragment, compute);
        assertTrue(out.startsWith("#version 430 core\nlayout(local_size_x = 8, local_size_y = 8, local_size_z = 1) in;\nvec4 position_frag_out;\n"
            + "vec4 normal_frag_out;\nvoid _vg_body()"), out);
        assertSame(compute, SplitText.declareOutputs("void main() {}", compute));
    }

    @Test
    void computeProgramGetsTheExtensionsOfTheHeader() {
        String fragment = "#version 430\n#extension GL_NV_gpu_shader5 : enable\n/*\n#extension GL_ARB_bindless_texture : enable\n*/\nvoid main() {}\n";
        String compute = "// _vg_mode: composite-fsh\n#version 430 core\nlayout(local_size_x = 8) in;\n";
        assertEquals("// _vg_mode: composite-fsh\n#version 430 core\n#extension GL_NV_gpu_shader5 : enable\nlayout(local_size_x = 8) in;\n",
            SplitText.copyExtensions(fragment, compute));
        assertSame(compute, SplitText.copyExtensions("void main() {}\n", compute));
    }

    @Test
    void imagesOfTheDrawnProgramAreReadOnly() {
        String fragment = "#version 430\n#extension GL_NV_gpu_shader5 : enable\nuniform layout(r32ui) uimage3D gi_x;\n"
            + "uniform layout(r32ui) uimage3D gi_y;\nlayout(rgba32ui) uniform readonly uimage2D kept;\n"
            + "ivec2 indirect_res = imageSize(gi_x).xy;\nvoid main() { imageAtomicAdd(gi_x, ivec3(0), 1u); }\n";
        // as the extractor leaves it: the written image gone, its size still asked for
        String raster = "#version 430\n#extension GL_NV_gpu_shader5 : enable\n\nuniform layout(r32ui) uimage3D gi_y;\n"
            + "layout(rgba32ui) uniform readonly uimage2D kept;\nivec2 indirect_res = imageSize(gi_x).xy;\nvoid main() { ; }\n";
        Set<String> written = new LinkedHashSet<>(Collections.singletonList("gi_x"));
        String out = SplitText.readonlyImages(fragment, raster, written);
        assertEquals("#version 430\n#extension GL_NV_gpu_shader5 : enable\nuniform layout(r32ui) readonly uimage3D gi_x;\n\n"
            + "uniform layout(r32ui) readonly uimage3D gi_y;\nlayout(rgba32ui) uniform readonly uimage2D kept;\n"
            + "ivec2 indirect_res = imageSize(gi_x).xy;\nvoid main() { ; }\n", out);
    }

    @Test
    void writtenImagesTheDrawnProgramNoLongerNamesAreNotDeclaredAgain() {
        String fragment = "uniform layout(r32ui) uimage3D gi_x; // uniform layout(r32ui) uimage3D gi_y;\n"
            + "void main() { imageAtomicAdd(gi_x, ivec3(0), 1u); }\n";
        String raster = "void main() { ; }\n";
        String out = SplitText.readonlyImages(fragment, raster, new LinkedHashSet<>(Collections.singletonList("gi_x")));
        assertEquals(raster, out);
        assertFalse(SplitText.readonlyImages(raster, "// uniform uimage3D gi_y;\n", Collections.emptySet()).contains("readonly"));
    }
}
