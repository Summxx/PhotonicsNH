package obs07.photonics.runtime;

import java.lang.ref.WeakReference;
import java.util.Arrays;

import net.coderbot.iris.Iris;
import net.coderbot.iris.shaderpack.ShaderPack;
import obs07.photonics.core.Boot;
import obs07.photonics.shader.Tuning;

// Shader storage binding points: counted down from 15, skipping the ones the pack uses itself.
final class Bindings {

    // with vertex pulling, Angelica 2.2.48+ binds the terrain vertex data there for every terrain draw; -1 on older versions
    private static final int TERRAIN_VERTICES = terrainVertexBinding();
    private static WeakReference<ShaderPack> cachedPack = new WeakReference<>(null);
    private static int[] cached = compute(null);

    private Bindings() {}

    static synchronized int[] current() {
        ShaderPack pack = Iris.getCurrentPack().orElse(null);
        if (pack != cachedPack.get()) {
            cached = compute(pack);
            cachedPack = new WeakReference<>(pack);
        }
        return cached;
    }

    private static int[] compute(ShaderPack pack) {
        int[] indices = new int[GpuStore.BLOCKS.length];
        boolean sdl = sdl();
        int vertices = Tuning.skip("pulling") ? -1 : TERRAIN_VERTICES;
        int next = 15;
        for (int i = 0; i < indices.length; i++) {
            while (next > 0 && (sdl && angelicaBlock(next) || next == vertices || pack != null && pack.getBufferObjects().containsKey(next))) next--;
            indices[i] = next--;
        }
        if (pack != null && vertices >= 0) {
            Boot.LOG.info("Photonics storage blocks at bindings {}, {} is kept for the vertex pulling of Angelica", Arrays.toString(indices), vertices);
        }
        return indices;
    }

    // read by reflection: the class only exists from Angelica 2.2.48
    private static int terrainVertexBinding() {
        Class<?> fetch;
        try {
            fetch = Class.forName("org.embeddedt.embeddium.impl.render.chunk.vertex.format.VertexFetchGenerator", false, Bindings.class.getClassLoader());
        } catch (Throwable t) {
            return -1;
        }
        try {
            return fetch.getField("VERTEX_DATA_STORAGE_BINDING").getInt(null);
        } catch (Throwable t) {
            return 15;
        }
    }

    // On SDL GPU Angelica feeds every program its uniforms through two storage blocks of its own, AngelicaPerFrame
    // at 15 and AngelicaPerPass at 14: a Photonics block there makes the pack read its matrices from voxel data.
    private static boolean angelicaBlock(int index) {
        return index == 15 || index == 14;
    }

    private static boolean sdl() {
        try {
            return com.gtnewhorizons.angelica.glsm.backend.BackendManager.RENDER_BACKEND.isSDLGPU();
        } catch (Throwable t) {
            return false;
        }
    }
}
