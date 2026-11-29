package obs07.photonics.vk;

import static org.lwjgl.vulkan.KHRAccelerationStructure.VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_STORAGE_BIT_KHR;
import static org.lwjgl.vulkan.VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT;

import java.util.ArrayList;
import java.util.List;

// Storage of the acceleration structures: a few large buffers cut into pieces, so that thousands of small
// structures do not each take an allocation of the graphics card.
final class Arena {

    static final class Slice {

        Chunk chunk;
        long offset, size;
    }

    static final class Chunk {

        Vk.Buf buf;
        Ranges ranges;
    }

    private static final long ALIGN = 256;
    private final Vk vk;
    private final long chunkBytes;
    private final List<Chunk> chunks = new ArrayList<>();
    long used;

    Arena(Vk vk, long chunkBytes) {
        this.vk = vk;
        this.chunkBytes = chunkBytes;
    }

    Slice take(long bytes) {
        long size = (bytes + ALIGN - 1) / ALIGN * ALIGN;
        Slice s = new Slice();
        s.size = size;
        for (Chunk c : chunks) {
            long at = c.ranges.take(size);
            if (at >= 0) {
                s.chunk = c;
                s.offset = at;
                used += size;
                return s;
            }
        }
        Chunk c = new Chunk();
        long cap = Math.max(chunkBytes, size);
        c.buf = vk.createBuffer(cap, VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_STORAGE_BIT_KHR | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT, Vk.DEVICE);
        c.ranges = new Ranges(cap);
        chunks.add(c);
        s.chunk = c;
        s.offset = c.ranges.take(size);
        used += size;
        return s;
    }

    // the structure in the slice must be destroyed and no longer in use
    void give(Slice s) {
        if (s == null || s.chunk == null) return;
        s.chunk.ranges.give(s.offset, s.size);
        used -= s.size;
        if (s.chunk.ranges.used() == 0 && chunks.size() > 1) {
            chunks.remove(s.chunk);
            vk.destroy(s.chunk.buf);
        }
        s.chunk = null;
    }

    long reserved() {
        long sum = 0;
        for (Chunk c : chunks) sum += c.buf.alloc;
        return sum;
    }

    void destroy() {
        for (Chunk c : chunks) vk.destroy(c.buf);
        chunks.clear();
        used = 0;
    }
}
