package obs07.photonics.core;

import org.lwjgl.opengl.ContextCapabilities;

import com.gtnewhorizons.angelica.glsm.GLStateManager;
import com.gtnewhorizons.angelica.glsm.backend.BackendManager;

import net.coderbot.iris.Iris;
import net.minecraft.client.Minecraft;
import net.minecraft.util.ChatComponentText;

// What the OpenGL context offers. Photonics needs OpenGL 4.3: GLSL 430, storage buffers, image load/store.
// Reads Angelica's capabilities, so it may be asked from any thread.
public final class GlSupport {

    private static volatile Boolean ok;
    private static volatile boolean subImage;
    private static volatile String version = "";
    private static boolean noticed;

    private GlSupport() {}

    public static boolean ok() {
        Boolean known = ok;
        return known != null ? known : check();
    }

    // glGetTextureSubImage: OpenGL 4.5 (lwjgl3ify has no field for ARB_get_texture_sub_image)
    public static boolean textureSubImage() {
        return ok() && subImage;
    }

    private static synchronized boolean check() {
        if (ok != null) return ok;
        // SDL GPU has its own requirements, checked by Angelica
        if (BackendManager.RENDER_BACKEND.isSDLGPU()) {
            ok = true;
            return true;
        }
        ContextCapabilities caps = GLStateManager.capabilities;
        // no context yet: nothing can be drawn, asked again later
        if (caps == null) return false;
        try {
            return ok = check(caps);
        } catch (LinkageError e) {
            // a lwjgl3ify without these fields: as before, but atlas read through a framebuffer
            Boot.LOG.warn("Cannot read the OpenGL version: {}", e.toString());
            return ok = true;
        }
    }

    private static boolean check(ContextCapabilities caps) {
        version = caps.OpenGL45 ? "4.5" : caps.OpenGL44 ? "4.4" : caps.OpenGL43 ? "4.3" : caps.OpenGL42 ? "4.2"
            : caps.OpenGL41 ? "4.1" : caps.OpenGL40 ? "4.0" : caps.OpenGL33 ? "3.3" : caps.OpenGL32 ? "3.2"
                : caps.OpenGL31 ? "3.1" : caps.OpenGL30 ? "3.0" : "2.1 or older";
        subImage = caps.OpenGL45;
        if (!caps.OpenGL43) {
            Boot.LOG.error(
                "Photonics is off: it needs OpenGL 4.3 and the game runs OpenGL {} (glVersion in angelica-modules.cfg, or the driver). Shader packs run without it",
                version);
        } else if (!subImage) {
            Boot.LOG.info("OpenGL {} without glGetTextureSubImage: block textures are read through a framebuffer", version);
        }
        return caps.OpenGL43;
    }

    // once per session, in game with a shader pack, when Photonics is off for want of OpenGL 4.3
    public static void notice() {
        if (noticed || ok == null || ok) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.thePlayer == null || !Iris.getCurrentPack().isPresent()) return;
        noticed = true;
        mc.thePlayer.addChatMessage(new ChatComponentText("Photonics is off: it needs OpenGL 4.3, the game runs OpenGL " + version + "."));
    }
}
