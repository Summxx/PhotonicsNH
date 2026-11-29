package obs07.photonics.vk;

import java.util.Map;
import java.util.TreeMap;

// Free stretches of a line of units, first fit, neighbours joined when they are given back.
final class Ranges {

    private final TreeMap<Long, Long> free = new TreeMap<>();
    private long size, used;

    Ranges(long size) {
        grow(size);
    }

    void grow(long newSize) {
        if (newSize <= size) return;
        give(size, newSize - size, false);
        size = newSize;
    }

    long size() {
        return size;
    }

    long used() {
        return used;
    }

    // one past the last unit in use
    long top() {
        Map.Entry<Long, Long> last = free.lastEntry();
        return last != null && last.getKey() + last.getValue() == size ? last.getKey() : size;
    }

    // offset of a stretch of this length, -1 when there is none
    long take(long length) {
        for (Map.Entry<Long, Long> e : free.entrySet()) {
            if (e.getValue() < length) continue;
            long at = e.getKey(), rest = e.getValue() - length;
            free.remove(at);
            if (rest > 0) free.put(at + length, rest);
            used += length;
            return at;
        }
        return -1;
    }

    void give(long at, long length) {
        give(at, length, true);
    }

    private void give(long at, long length, boolean wasUsed) {
        if (length <= 0) return;
        if (wasUsed) used -= length;
        Map.Entry<Long, Long> before = free.floorEntry(at);
        if (before != null && before.getKey() + before.getValue() == at) {
            at = before.getKey();
            length += before.getValue();
            free.remove(at);
        }
        Long after = free.get(at + length);
        if (after != null) {
            free.remove(at + length);
            length += after;
        }
        free.put(at, length);
    }
}
