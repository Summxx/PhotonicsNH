package obs07.photonics.core;

import java.io.File;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import net.minecraft.launchwrapper.Launch;
import obs07.photonics.shader.OfficialJar;

// State needed before Minecraft classes may be loaded.
public final class Boot {

    public static final Logger LOG = LogManager.getLogger("PhotonicsNH");
    private static OfficialJar jar;

    private Boot() {}

    public static synchronized OfficialJar jar() {
        if (jar == null) {
            File home = Launch.minecraftHome != null ? Launch.minecraftHome : new File(".");
            jar = OfficialJar.load(home);
            if (jar.usable()) {
                LOG.info("Official Photonics jar verified, {} shader files available", jar.shaderCount());
            } else {
                LOG.warn(
                    "Photonics is inactive: official jar {}. Put {} in {}",
                    jar.problem(),
                    OfficialJar.FILE_NAME,
                    new File(home, OfficialJar.FOLDER).getAbsolutePath());
            }
        }
        return jar;
    }

    public static boolean ready() {
        return jar().usable();
    }
}
