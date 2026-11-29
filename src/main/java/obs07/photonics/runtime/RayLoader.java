package obs07.photonics.runtime;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.zip.CRC32;

// The Vulkan bindings are not part of the game, and its class loader hands every org.lwjgl class to a
// parent that does not have them. They come in a jar inside the jar of the mod, next to the classes that
// use them: both are written out and loaded by a class loader below the one of the game.
public final class RayLoader {

    public static final String[] JARS = { "photonics-vk.jar", "lwjgl-vulkan.jar" };
    public static final String FOLDER = "/META-INF/photonics/";
    private static final String TRACER = "obs07.photonics.vk.Tracer";
    // written in pieces: lwjgl3ify renames what a mod class says of LWJGL to its LWJGL 2 stand-ins
    private static final String LWJGL = String.join(".", "org", "lwjgl");

    private RayLoader() {}

    public static final class Refused extends Exception {

        public Refused(String why, Throwable cause) {
            super(why, cause);
        }
    }

    // folder: where the jars are written; the tracer is not opened yet
    public static RayTracer load(Path folder, ClassLoader game) throws Refused {
        try {
            Class.forName(LWJGL + ".system.MemoryStack", false, game);
        } catch (Throwable t) {
            throw new Refused("the game does not run on LWJGL 3", t);
        }
        URL[] urls = new URL[JARS.length];
        try {
            Files.createDirectories(folder);
            for (int i = 0; i < JARS.length; i++) urls[i] = extract(JARS[i], folder).toUri().toURL();
        } catch (IOException e) {
            throw new Refused("the Vulkan jars could not be written to " + folder + " (" + e + ")", e);
        }
        try {
            ClassLoader loader = new URLClassLoader(urls, game);
            Class.forName(LWJGL + ".vulkan.VK10", false, loader);
            return (RayTracer) Class.forName(TRACER, true, loader).getDeclaredConstructor().newInstance();
        } catch (Throwable t) {
            throw new Refused("the Vulkan classes could not be loaded (" + t + ")", t);
        }
    }

    private static Path extract(String name, Path folder) throws IOException {
        byte[] data;
        try (InputStream in = RayLoader.class.getResourceAsStream(FOLDER + name)) {
            if (in == null) throw new IOException(name + " is not in the jar of the mod");
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(1 << 20);
            byte[] chunk = new byte[1 << 16];
            for (int n; (n = in.read(chunk)) > 0;) out.write(chunk, 0, n);
            data = out.toByteArray();
        }
        CRC32 crc = new CRC32();
        crc.update(data);
        String stem = name.substring(0, name.length() - 4);
        Path file = folder.resolve(stem + "-" + Long.toHexString(crc.getValue()) + ".jar");
        if (Files.isRegularFile(file) && Files.size(file) == data.length) return file;
        Path temp = folder.resolve(file.getFileName() + "." + System.nanoTime() + ".tmp");
        Files.write(temp, data);
        try {
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
        }
        // jars of earlier builds
        try (java.util.stream.Stream<Path> old = Files.list(folder)) {
            old.filter(p -> p.getFileName().toString().startsWith(stem + "-") && !p.equals(file)).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // still in use by another game
                }
            });
        }
        return file;
    }
}
