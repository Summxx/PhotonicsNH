package obs07.photonics.runtime;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.IBlockAccess;
import net.minecraft.world.biome.BiomeGenBase;
import net.minecraftforge.common.util.ForgeDirection;
import obs07.photonics.rt.Canonical;

// One block at the canonical place, air and full light everywhere else.
final class FakeAccess implements IBlockAccess {

    Block block = Blocks.air;
    int meta;

    private boolean origin(int x, int y, int z) {
        return x == Canonical.X && y == Canonical.Y && z == Canonical.Z;
    }

    @Override
    public Block getBlock(int x, int y, int z) {
        return origin(x, y, z) ? block : Blocks.air;
    }

    @Override
    public TileEntity getTileEntity(int x, int y, int z) {
        return null;
    }

    @Override
    public int getLightBrightnessForSkyBlocks(int x, int y, int z, int min) {
        return 15 << 20 | 15 << 4;
    }

    @Override
    public int getBlockMetadata(int x, int y, int z) {
        return origin(x, y, z) ? meta : 0;
    }

    @Override
    public int isBlockProvidingPowerTo(int x, int y, int z, int side) {
        return 0;
    }

    @Override
    public boolean isAirBlock(int x, int y, int z) {
        return !origin(x, y, z);
    }

    @Override
    public BiomeGenBase getBiomeGenForCoords(int x, int z) {
        return BiomeGenBase.plains;
    }

    @Override
    public int getHeight() {
        return 256;
    }

    @Override
    public boolean extendedLevelsInChunkCache() {
        return false;
    }

    @Override
    public boolean isSideSolid(int x, int y, int z, ForgeDirection side, boolean _default) {
        return origin(x, y, z) ? block.isSideSolid(this, x, y, z, side) : false;
    }
}
