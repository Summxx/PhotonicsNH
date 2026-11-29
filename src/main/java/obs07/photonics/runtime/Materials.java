package obs07.photonics.runtime;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;

import net.minecraft.block.Block;
import net.minecraft.tileentity.TileEntity;
import obs07.photonics.core.Boot;

// The blocks a tile entity borrows its look from: the materials of ForgeMultipart microblocks and of
// ArchitectureCraft shapes. Both mods are reached by reflection; one that is absent or differs is skipped.
final class Materials {

    interface Sink {

        void material(Block block, int meta);
    }

    private static Class<?> multipart, microblock, blockMaterial, shape;
    private static Method parts, material, materialBlock, materialMeta, stateBlock, stateMeta;
    private static Field base, secondary;

    static {
        try {
            multipart = Class.forName("codechicken.multipart.TileMultipart");
            microblock = Class.forName("codechicken.microblock.Microblock");
            blockMaterial = Class.forName("codechicken.microblock.BlockMicroMaterial");
            parts = multipart.getMethod("jPartList");
            material = microblock.getMethod("getIMaterial");
            materialBlock = blockMaterial.getMethod("block");
            materialMeta = blockMaterial.getMethod("meta");
        } catch (Throwable t) {
            multipart = null;
        }
        try {
            shape = Class.forName("gcewing.architecture.common.tile.TileShape");
            Class<?> state = Class.forName("gcewing.architecture.compat.IBlockState");
            base = shape.getField("baseBlockState");
            secondary = shape.getField("secondaryBlockState");
            stateBlock = state.getMethod("getBlock");
            stateMeta = Class.forName("gcewing.architecture.compat.BlockCompatUtils").getMethod("getMetaFromBlockState", state);
        } catch (Throwable t) {
            shape = null;
        }
    }

    private Materials() {}

    static String found() {
        return (multipart != null ? "ForgeMultipart microblocks" : "no ForgeMultipart") + ", "
            + (shape != null ? "ArchitectureCraft shapes" : "no ArchitectureCraft");
    }

    static void each(TileEntity tile, Sink sink) {
        if (tile == null) return;
        if (multipart != null && multipart.isInstance(tile)) {
            try {
                for (Object part : (List<?>) parts.invoke(tile)) {
                    if (!microblock.isInstance(part)) continue;
                    Object of = material.invoke(part);
                    if (!blockMaterial.isInstance(of)) continue;
                    sink.material((Block) materialBlock.invoke(of), (Integer) materialMeta.invoke(of));
                }
            } catch (Throwable t) {
                multipart = null;
                Boot.LOG.warn("Microblock materials cannot be read, they give no light of their own: {}", t.toString());
            }
        } else if (shape != null && shape.isInstance(tile)) {
            try {
                for (Field field : new Field[] { base, secondary }) {
                    Object state = field.get(tile);
                    if (state == null) continue;
                    sink.material((Block) stateBlock.invoke(state), (Integer) stateMeta.invoke(null, state));
                }
            } catch (Throwable t) {
                shape = null;
                Boot.LOG.warn("Shape materials cannot be read, they give no light of their own: {}", t.toString());
            }
        }
    }
}
