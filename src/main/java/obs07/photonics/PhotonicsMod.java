package obs07.photonics;

import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.Mod;
import cpw.mods.fml.common.event.FMLPreInitializationEvent;
import net.minecraftforge.common.MinecraftForge;
import obs07.photonics.core.Boot;
import obs07.photonics.core.GlSupport;
import obs07.photonics.shader.Tuning;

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
        // every setting with its default, for the player to find; a file that is there is left alone
        if (Tuning.writeDefaults(event.getModConfigurationDirectory().getAbsoluteFile().getParentFile())) {
            Boot.LOG.info("photonics/photonics.properties written with the default settings");
        }
        if (!Boot.ready()) return;
        // the context is there: the OpenGL check is logged at start
        GlSupport.ok();
        ClientEvents events = new ClientEvents();
        MinecraftForge.EVENT_BUS.register(events);
        FMLCommonHandler.instance().bus().register(events);
    }
}
