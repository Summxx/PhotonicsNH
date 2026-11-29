package obs07.photonics;

import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.Mod;
import cpw.mods.fml.common.event.FMLPreInitializationEvent;
import net.minecraftforge.common.MinecraftForge;
import obs07.photonics.core.Boot;

@Mod(
    modid = PhotonicsMod.MODID,
    name = "Photonics NH",
    version = PhotonicsMod.VERSION,
    acceptableRemoteVersions = "*",
    dependencies = "after:angelica;after:gtnhlib")
public class PhotonicsMod {

    public static final String MODID = "photonicsgtnh";
    public static final String VERSION = "0.1.0";

    @Mod.EventHandler
    public void preInit(FMLPreInitializationEvent event) {
        if (!event.getSide().isClient()) return;
        if (!Boot.ready()) return;
        ClientEvents events = new ClientEvents();
        MinecraftForge.EVENT_BUS.register(events);
        FMLCommonHandler.instance().bus().register(events);
    }
}
