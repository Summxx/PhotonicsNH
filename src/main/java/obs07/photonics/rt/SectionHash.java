package obs07.photonics.rt;

// Hash of what a section copy holds, to tell a copy that changed nothing from one that must be sent.
public final class SectionHash {

    private SectionHash() {}

    public static long of(int[] cells, byte[] sky) {
        long h = 0xcbf29ce484222325L;
        for (int cell : cells) {
            h = (h ^ cell) * 0x100000001b3L;
            h ^= h >>> 31;
        }
        for (byte light : sky) h = (h ^ light) * 0x100000001b3L;
        h ^= h >>> 29;
        return h == 0 ? 1 : h;
    }
}
