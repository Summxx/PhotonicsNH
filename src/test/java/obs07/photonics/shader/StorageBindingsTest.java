package obs07.photonics.shader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

// Bindings written into the declarations of the Photonics blocks only.
class StorageBindingsTest {

    static final int[] INDICES = { 15, 14, 13, 12, 11, 10, 9 };

    @Test
    void photonicsBlocksGetTheirBinding() {
        String source = "layout(std430) restrict readonly buffer root_uniform {\n"
            + "layout (std140) restrict readonly buffer ph_light_list {\n"
            + "layout(std430) readonly buffer ph_bake_epoch_block { uint ph_bake_epoch[]; };\n";
        String out = StorageBindings.apply(source, INDICES);
        assertTrue(out.contains("layout(std430, binding = 15) restrict readonly buffer root_uniform {"), out);
        assertTrue(out.contains("layout(std140, binding = 13) restrict readonly buffer ph_light_list {"), out);
        assertTrue(out.contains("layout(std430, binding = 9) readonly buffer ph_bake_epoch_block {"), out);
    }

    @Test
    void otherBlocksAreLeftAlone() {
        String source = "layout(std430) buffer pack_block { uint x[]; };\nlayout(std430, binding = 2) buffer root_uniform {";
        assertSame(source, StorageBindings.apply(source, INDICES));
        String plain = "void main() {}";
        assertEquals(plain, StorageBindings.apply(plain, INDICES));
    }
}
