package obs07.photonics.rt;

import java.util.Arrays;

// long -> int hash map without boxing; values are never 0 (0 means absent).
public final class LongIntMap {

    private long[] keys = new long[64];
    private int[] values = new int[64];
    private int size;

    public int size() {
        return size;
    }

    public void clear() {
        Arrays.fill(values, 0);
        size = 0;
    }

    private static int slot(long key, int mask) {
        long h = key * 0x9E3779B97F4A7C15L;
        return (int) (h >>> 32) & mask;
    }

    public int get(long key) {
        int mask = keys.length - 1;
        for (int i = slot(key, mask);; i = (i + 1) & mask) {
            if (values[i] == 0) return 0;
            if (keys[i] == key) return values[i];
        }
    }

    public void put(long key, int value) {
        if (value == 0) throw new IllegalArgumentException("0 is reserved");
        if ((size + 1) * 2 > keys.length) grow();
        int mask = keys.length - 1;
        for (int i = slot(key, mask);; i = (i + 1) & mask) {
            if (values[i] == 0) {
                keys[i] = key;
                values[i] = value;
                size++;
                return;
            }
            if (keys[i] == key) {
                values[i] = value;
                return;
            }
        }
    }

    public void remove(long key) {
        int mask = keys.length - 1;
        int i = slot(key, mask);
        while (values[i] != 0 && keys[i] != key) i = (i + 1) & mask;
        if (values[i] == 0) return;
        size--;
        // close the gap so that later entries stay reachable
        int hole = i;
        for (int j = (i + 1) & mask; values[j] != 0; j = (j + 1) & mask) {
            int home = slot(keys[j], mask);
            boolean between = hole <= j ? (home > hole && home <= j) : (home > hole || home <= j);
            if (!between) {
                keys[hole] = keys[j];
                values[hole] = values[j];
                hole = j;
            }
        }
        values[hole] = 0;
    }

    private void grow() {
        long[] oldKeys = keys;
        int[] oldValues = values;
        keys = new long[oldKeys.length * 2];
        values = new int[oldValues.length * 2];
        size = 0;
        for (int i = 0; i < oldKeys.length; i++) if (oldValues[i] != 0) put(oldKeys[i], oldValues[i]);
    }
}
