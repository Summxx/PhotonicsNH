package obs07.photonics.runtime;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.IBlockAccess;
import net.minecraft.world.World;
import net.minecraft.world.biome.BiomeGenBase;
import net.minecraftforge.common.util.ForgeDirection;
import obs07.photonics.rt.Canonical;

// The world as a block renderer should see it while its model is captured: full light everywhere, one
// biome, and when neighbours are hidden nothing but the block itself (so that no face is culled).
final class WorldView implements IBlockAccess {

    World world;
    // where the renderer is told the block is, and the offset from there to its real place
    int x, y, z;
    private int dx, dy, dz;
    boolean neighbours;

    // canonical: the block is drawn at a fixed place instead of its own, see Canonical
    void set(World world, int realX, int realY, int realZ, boolean neighbours, boolean canonical) {
        this.world = world;
        this.x = canonical ? Canonical.X : realX;
        this.y = canonical ? Canonical.Y : realY;
        this.z = canonical ? Canonical.Z : realZ;
        this.dx = Canonical.toWorld(0, x, realX);
        this.dy = Canonical.toWorld(0, y, realY);
        this.dz = Canonical.toWorld(0, z, realZ);
        this.neighbours = neighbours;
    }

    private boolean visible(int bx, int by, int bz) {
        return neighbours || (bx == x && by == y && bz == z);
    }

    @Override
    public Block getBlock(int bx, int by, int bz) {
        return visible(bx, by, bz) ? world.getBlock(bx + dx, by + dy, bz + dz) : Blocks.air;
    }

    @Override
    public TileEntity getTileEntity(int bx, int by, int bz) {
        return visible(bx, by, bz) ? world.getTileEntity(bx + dx, by + dy, bz + dz) : null;
    }

    @Override
    public int getLightBrightnessForSkyBlocks(int bx, int by, int bz, int min) {
        return 15 << 20 | 15 << 4;
    }

    @Override
    public int getBlockMetadata(int bx, int by, int bz) {
        return visible(bx, by, bz) ? world.getBlockMetadata(bx + dx, by + dy, bz + dz) : 0;
    }

    @Override
    public int isBlockProvidingPowerTo(int bx, int by, int bz, int side) {
        return visible(bx, by, bz) ? world.isBlockProvidingPowerTo(bx + dx, by + dy, bz + dz, side) : 0;
    }

    @Override
    public boolean isAirBlock(int bx, int by, int bz) {
        return !visible(bx, by, bz) || world.isAirBlock(bx + dx, by + dy, bz + dz);
    }

    @Override
    // one biome for every capture: the tint of a plant must not make a model per biome
    public BiomeGenBase getBiomeGenForCoords(int bx, int bz) {
        return BiomeGenBase.plains;
    }

    @Override
    public int getHeight() {
        return world.getHeight();
    }

    @Override
    public boolean extendedLevelsInChunkCache() {
        return false;
    }

    @Override
    public boolean isSideSolid(int bx, int by, int bz, ForgeDirection side, boolean _default) {
        return visible(bx, by, bz) && world.isSideSolid(bx + dx, by + dy, bz + dz, side, _default);
    }
}
