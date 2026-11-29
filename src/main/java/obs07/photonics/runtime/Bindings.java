package obs07.photonics.runtime;

import java.lang.ref.WeakReference;

import net.coderbot.iris.Iris;
import net.coderbot.iris.shaderpack.ShaderPack;

// Shader storage binding points: counted down from 15, skipping the ones the pack uses itself.
final class Bindings {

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
        int next = 15;
        for (int i = 0; i < indices.length; i++) {
            while (pack != null && next > 0 && pack.getBufferObjects().containsKey(next)) next--;
            indices[i] = next--;
        }
        return indices;
    }
}
