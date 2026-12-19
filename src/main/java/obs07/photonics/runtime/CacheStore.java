package obs07.photonics.runtime;

import java.io.File;
import java.lang.reflect.Field;
import java.net.SocketAddress;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import cpw.mods.fml.common.Loader;
import cpw.mods.fml.common.ModContainer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureMap;
import net.minecraft.world.World;
import obs07.photonics.core.Boot;
import obs07.photonics.rt.CacheFile;
import obs07.photonics.rt.Layout;
import obs07.photonics.rt.LookCache;

// Keeps the look cache of the current world and dimension on disk, under <game dir>/photonics/cache.
// A world is named by its save folder in single player and by the server address in multiplayer.
// Files are read and written on a thread of their own.
final class CacheStore {

    private static final boolean ENABLED = !"false".equals(System.getProperty("photonics.cache"));
    private static final long SAVE_INTERVAL = 300_000L;

    // hash of the sprites of the block atlas and their places, 0 when it could not be read
    static volatile long atlasSignature;
    // number of the last stitch of the block atlas: what captures measured of the textures holds until the next one
    static volatile int stitch;

    private final LookCache cache;
    private final ExecutorService io = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "Photonics cache");
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY + 1);
        return thread;
    });
    private World world;
    private Path file;
    private int generation;
    private volatile CacheFile.Result loaded;
    private volatile int loadedGeneration;
    private long lastSave;
    // the stitch the file of this world was accepted for
    private int openStitch;
    private boolean warnedWrite, warnedSignature;
    long fileSections, fileLooks;

    CacheStore(LookCache cache) {
        this.cache = cache;
    }

    // called every frame: follows the world the player is in
    void follow(World now, SectionTracker tracker) {
        if (now != world) {
            if (world != null) close(tracker);
            open(now);
        }
        CacheFile.Result result = loaded;
        if (result != null) {
            loaded = null;
            if (loadedGeneration == generation) use(result);
        }
        long time = System.currentTimeMillis();
        if (file != null && (time - lastSave > SAVE_INTERVAL || time < lastSave)) {
            lastSave = time;
            save(tracker, false);
        }
    }

    private void use(CacheFile.Result result) {
        if (result.snapshot == null) {
            if (result.problem != null) Boot.LOG.warn("Look cache {} ignored: {}", file, result.problem);
            return;
        }
        fileSections = result.snapshot.sections.size();
        fileLooks = result.snapshot.looks.size();
        cache.merge(result.snapshot, openStitch);
        Boot.LOG.info("Look cache read: {} sections, {} looks ({} with what their capture measured) from {}", fileSections, fileLooks,
            result.snapshot.facts.size(), file);
    }

    private void open(World now) {
        world = now;
        generation++;
        file = null;
        fileSections = fileLooks = 0;
        lastSave = System.currentTimeMillis();
        if (!ENABLED) return;
        openStitch = stitch;
        long signature = signature();
        if (signature == 0) {
            if (!warnedSignature) Boot.LOG.warn("The block atlas could not be described: looks are not kept on disk");
            warnedSignature = true;
            return;
        }
        try {
            String name = worldName();
            if (name == null) return;
            File root = new File(new File(Minecraft.getMinecraft().mcDataDir, "photonics"), "cache");
            file = new File(new File(root, name), "DIM" + now.provider.dimensionId + ".phc").toPath();
        } catch (Throwable t) {
            Boot.LOG.warn("No look cache for this world: {}", t.toString());
            return;
        }
        final Path from = file;
        final int tag = generation;
        io.execute(() -> {
            CacheFile.Result result = CacheFile.read(from, signature);
            loadedGeneration = tag;
            loaded = result;
        });
    }

    // the file of the lamp light table of this world, null when there is none
    Path bakeFile() {
        if (file == null) return null;
        String name = file.getFileName().toString();
        return file.resolveSibling(name.substring(0, name.length() - 4) + ".bake");
    }

    // the world is going away: what is known of it is written, then forgotten
    void close(SectionTracker tracker) {
        if (world == null) return;
        tracker.park();
        if (file != null) save(tracker, true);
        cache.clear();
        world = null;
        file = null;
        generation++;
    }

    private void save(SectionTracker tracker, boolean wait) {
        if (file == null) return;
        long signature = signature();
        if (signature == 0) return;
        if (!wait) tracker.checkpoint();
        final LookCache.Snapshot snapshot = cache.snapshot(stitch);
        if (snapshot.sections.isEmpty()) return;
        final Path to = file;
        Future<?> done = io.submit(() -> {
            try {
                CacheFile.write(to, signature, snapshot);
                if (wait) {
                    Boot.LOG.info(
                        "Look cache written: {} sections, {} looks ({} with what their capture measured), {} KiB in {}",
                        snapshot.sections.size(),
                        snapshot.looks.size(),
                        snapshot.facts.size(),
                        to.toFile().length() >> 10,
                        to);
                }
            } catch (Throwable t) {
                if (!warnedWrite) Boot.LOG.warn("Look cache {} cannot be written: {}", to, t.toString());
                warnedWrite = true;
            }
        });
        if (!wait) return;
        try {
            done.get(4, TimeUnit.SECONDS);
        } catch (Throwable t) {
            // goes on in the background
        }
    }

    private static String worldName() {
        Minecraft mc = Minecraft.getMinecraft();
        String kind, id;
        if (mc.isIntegratedServerRunning() && mc.getIntegratedServer() != null) {
            kind = "sp";
            id = mc.getIntegratedServer().getFolderName();
        } else {
            kind = "mp";
            ServerData server = mc.func_147104_D();
            id = server != null ? server.serverIP : null;
            if (id == null || id.trim().isEmpty()) {
                if (mc.getNetHandler() == null) return null;
                SocketAddress address = mc.getNetHandler().getNetworkManager().getSocketAddress();
                if (address == null) return null;
                id = address.toString();
            }
            id = serverId(id);
        }
        if (id == null || id.isEmpty()) return null;
        return kind + "-" + fileName(id);
    }

    // host and port of a server address as typed in the server list
    static String serverId(String address) {
        String id = address.trim().toLowerCase(Locale.ROOT);
        boolean hasPort = id.startsWith("[") ? id.contains("]:") : id.indexOf(':') >= 0 && id.indexOf(':') == id.lastIndexOf(':');
        return hasPort ? id : id + ":25565";
    }

    // a name safe for a folder, still distinct for distinct worlds
    static String fileName(String id) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < id.length() && out.length() < 60; i++) {
            char c = id.charAt(i);
            out.append(c < 128 && (Character.isLetterOrDigit(c) || c == '.' || c == '-') ? c : '_');
        }
        return out + "-" + Integer.toHexString(id.hashCode());
    }

    private static long mix(long h, String text) {
        for (int i = 0; i < text.length(); i++) h = (h ^ text.charAt(i)) * 0x100000001b3L;
        return (h ^ 0xff) * 0x100000001b3L;
    }

    // what the cached models depend on: mods, resource packs, the block atlas, the model format
    private static long signature() {
        long atlas = atlasSignature;
        if (atlas == 0) return 0;
        long h = mix(0xcbf29ce484222325L, CacheFile.VERSION + "/" + Layout.NODE + "/" + atlas);
        List<String> mods = new ArrayList<>();
        for (ModContainer mod : Loader.instance().getActiveModList()) mods.add(mod.getModId() + ":" + mod.getVersion());
        Collections.sort(mods);
        for (String mod : mods) h = mix(h, mod);
        Minecraft mc = Minecraft.getMinecraft();
        File packs = new File(mc.mcDataDir, "resourcepacks");
        for (Object pack : mc.gameSettings.resourcePacks) {
            File packFile = new File(packs, String.valueOf(pack));
            h = mix(h, pack + "/" + packFile.length() + "/" + packFile.lastModified());
        }
        return h == 0 ? 1 : h;
    }

    private static Field sprites;

    // describes the block atlas after a stitch
    static long describe(TextureMap map) {
        stitch++;
        try {
            if (sprites == null) {
                Field found;
                try {
                    found = TextureMap.class.getDeclaredField("field_94252_e");
                } catch (NoSuchFieldException e) {
                    found = TextureMap.class.getDeclaredField("mapUploadedSprites");
                }
                found.setAccessible(true);
                sprites = found;
            }
            Map<?, ?> uploaded = (Map<?, ?>) sprites.get(map);
            List<String> lines = new ArrayList<>(uploaded.size());
            for (Object value : uploaded.values()) {
                TextureAtlasSprite sprite = (TextureAtlasSprite) value;
                lines.add(
                    sprite.getIconName() + " " + sprite.getOriginX() + " " + sprite.getOriginY() + " " + sprite.getIconWidth()
                        + " " + sprite.getIconHeight());
            }
            Collections.sort(lines);
            long h = 0xcbf29ce484222325L;
            for (String line : lines) h = mix(h, line);
            return h == 0 ? 1 : h;
        } catch (Throwable t) {
            Boot.LOG.warn("The block atlas cannot be described: {}", t.toString());
            return 0;
        }
    }
}
