package obs07.photonics.runtime;

import net.minecraft.client.Minecraft;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.world.IWorldAccess;
import net.minecraft.world.World;

// Tells block changes from light changes. Both make the renderer rebuild a section, but only a block
// change can alter a model: a machine switching on, a cover, a cable connecting. Light changes come by
// the thousand around working machines and must not make every captured block be captured again.
public final class WorldWatcher implements IWorldAccess {

    @Override
    public void markBlockForUpdate(int x, int y, int z) {
        // the neighbours too: what is next to a block can depend on it
        Engine.INSTANCE.blocksChanged(x - 1, y - 1, z - 1, x + 1, y + 1, z + 1);
    }

    @Override
    public void markBlockRangeForRenderUpdate(int x1, int y1, int z1, int x2, int y2, int z2) {
        // a chunk that goes away announces itself like a change of all its blocks: nothing changed in it
        if (x2 - x1 == 15 && z2 - z1 == 15 && (x1 & 15) == 0 && (z1 & 15) == 0 && y1 <= 0 && y2 >= 255) {
            World world = Minecraft.getMinecraft().theWorld;
            if (world != null && world.getChunkFromChunkCoords(x1 >> 4, z1 >> 4).isEmpty()) return;
        }
        Engine.INSTANCE.blocksChanged(
            Math.min(x1, x2) - 1,
            Math.min(y1, y2) - 1,
            Math.min(z1, z2) - 1,
            Math.max(x1, x2) + 1,
            Math.max(y1, y2) + 1,
            Math.max(z1, z2) + 1);
    }

    @Override
    public void markBlockForRenderUpdate(int x, int y, int z) {
        Engine.INSTANCE.lightChanged();
    }

    @Override
    public void playSound(String name, double x, double y, double z, float volume, float pitch) {}

    @Override
    public void playSoundToNearExcept(EntityPlayer player, String name, double x, double y, double z, float volume, float pitch) {}

    @Override
    public void spawnParticle(String name, double x, double y, double z, double dx, double dy, double dz) {}

    @Override
    public void onEntityCreate(Entity entity) {}

    @Override
    public void onEntityDestroy(Entity entity) {}

    @Override
    public void playRecord(String name, int x, int y, int z) {}

    @Override
    public void broadcastSound(int id, int x, int y, int z, int data) {}

    @Override
    public void playAuxSFX(EntityPlayer player, int id, int x, int y, int z, int data) {}

    @Override
    public void destroyBlockPartially(int breaker, int x, int y, int z, int progress) {}

    @Override
    public void onStaticEntitiesChanged() {}
}
