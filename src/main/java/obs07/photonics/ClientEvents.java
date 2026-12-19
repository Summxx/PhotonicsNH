package obs07.photonics;

import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import net.minecraft.client.Minecraft;
import net.minecraftforge.client.event.RenderGameOverlayEvent;
import net.minecraftforge.client.event.TextureStitchEvent;
import net.minecraftforge.event.world.WorldEvent;
import obs07.photonics.core.GlSupport;
import obs07.photonics.runtime.Engine;
import obs07.photonics.runtime.WorldWatcher;

public class ClientEvents {

    private final WorldWatcher watcher = new WorldWatcher();

    @SubscribeEvent
    public void onDebugText(RenderGameOverlayEvent.Text event) {
        if (!Minecraft.getMinecraft().gameSettings.showDebugInfo) return;
        if (!Engine.INSTANCE.active()) return;
        event.left.add(Engine.INSTANCE.status());
        // the debug screen does not wrap: the frame line is cut at spaces
        String line = Engine.INSTANCE.frameLine();
        while (line.length() > 110) {
            int cut = line.lastIndexOf(' ', 110);
            if (cut <= 0) break;
            event.left.add(line.substring(0, cut));
            line = "  " + line.substring(cut + 1);
        }
        event.left.add(line);
    }

    @SubscribeEvent
    public void onTextureStitch(TextureStitchEvent.Post event) {
        if (event.map.getTextureType() == 0) Engine.INSTANCE.resourcesReloaded(event.map);
    }

    // registered on the FML bus
    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        Engine.INSTANCE.clientTick();
        GlSupport.notice();
    }

    @SubscribeEvent
    public void onWorldLoad(WorldEvent.Load event) {
        if (event.world.isRemote) event.world.addWorldAccess(watcher);
    }

    @SubscribeEvent
    public void onWorldUnload(WorldEvent.Unload event) {
        if (!event.world.isRemote) return;
        event.world.removeWorldAccess(watcher);
        Engine.INSTANCE.worldUnloaded();
    }
}
