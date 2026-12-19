package obs07.photonics.rt;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.CRC32;
import java.util.zip.CheckedInputStream;
import java.util.zip.CheckedOutputStream;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;

// The look cache of one world and dimension on disk. A file is only used whole: wrong version, wrong
// signature (mods, resource packs, block atlas), bad checksum or any unexpected value and it is ignored.
// Format 2: look facts. 3: animated textures averaged. 4: covered faces in the look name. Older files are ignored.
public final class CacheFile {

    public static final int MAGIC = 0x50484C43;
    public static final int VERSION = 4;
    public static final long MAX_BYTES = 256L << 20;
    private static final int MAX_LOOKS = 1 << 18, MAX_SECTIONS = 1 << 18, MAX_LOOK_BYTES = Layout.NODE_CELLS * 4 + 4096;

    public static final class Result {

        // null when the file was not used, with the reason in problem (null when there is simply no file)
        public final LookCache.Snapshot snapshot;
        public final String problem;

        Result(LookCache.Snapshot snapshot, String problem) {
            this.snapshot = snapshot;
            this.problem = problem;
        }
    }

    private CacheFile() {}

    public static void write(Path file, long signature, LookCache.Snapshot snapshot) throws IOException {
        Files.createDirectories(file.getParent());
        Path temp = file.resolveSibling(file.getFileName() + ".tmp");
        try (OutputStream raw = Files.newOutputStream(temp)) {
            DataOutputStream head = new DataOutputStream(raw);
            head.writeInt(MAGIC);
            head.writeInt(VERSION);
            head.writeLong(signature);
            head.flush();
            Deflater deflater = new Deflater(Deflater.BEST_SPEED);
            CRC32 crc = new CRC32();
            try {
                BufferedOutputStream buffered = new BufferedOutputStream(raw, 1 << 16);
                DeflaterOutputStream packed = new DeflaterOutputStream(buffered, deflater);
                DataOutputStream out = new DataOutputStream(new CheckedOutputStream(packed, crc));
                out.writeInt(snapshot.looks.size());
                out.writeInt(snapshot.sections.size());
                out.writeInt(snapshot.facts.size());
                for (Map.Entry<Long, byte[]> e : snapshot.looks.entrySet()) {
                    out.writeLong(e.getKey());
                    out.writeInt(e.getValue().length);
                    out.write(e.getValue());
                }
                for (Map.Entry<Long, LookCache.Section> e : snapshot.sections.entrySet()) {
                    LookCache.Section s = e.getValue();
                    out.writeLong(e.getKey());
                    out.writeLong(s.blocks);
                    out.writeInt(s.size());
                    for (int i = 0; i < s.size(); i++) out.writeShort(s.index[i]);
                    for (int i = 0; i < s.size(); i++) out.writeLong(s.stable[i]);
                    for (int i = 0; i < s.size(); i++) out.writeLong(s.look[i]);
                    out.write(s.flags, 0, s.size());
                }
                for (Map.Entry<Long, LookFacts> e : snapshot.facts.entrySet()) {
                    LookFacts f = e.getValue();
                    out.writeLong(e.getKey());
                    out.writeByte(f.measured);
                    out.writeInt(f.glow);
                    out.writeFloat(f.area);
                    out.writeFloat(f.emissiveShare);
                    out.writeFloat(f.emissiveArea);
                    out.writeFloat(f.emission);
                    out.writeInt(f.emissiveColor);
                    out.writeFloat(f.faceShare);
                    out.writeInt(f.faceColor);
                    int materials = Math.min(f.materials.length, LookFacts.MAX_MATERIALS);
                    out.writeByte(materials);
                    for (int i = 0; i < materials; i++) {
                        out.writeUTF(f.materials[i]);
                        out.writeInt(f.materialMetas[i]);
                    }
                }
                out.flush();
                long sum = crc.getValue();
                out.writeLong(sum);
                out.flush();
                packed.finish();
                buffered.flush();
            } finally {
                deflater.end();
            }
        }
        Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
    }

    public static Result read(Path file, long signature) {
        if (!Files.isRegularFile(file)) return new Result(null, null);
        try {
            if (Files.size(file) > MAX_BYTES) return new Result(null, "file too large");
            try (InputStream raw = new BufferedInputStream(Files.newInputStream(file), 1 << 16)) {
                DataInputStream head = new DataInputStream(raw);
                if (head.readInt() != MAGIC) return new Result(null, "not a cache file");
                int version = head.readInt();
                if (version != VERSION) return new Result(null, "format " + version + ", expected " + VERSION);
                if (head.readLong() != signature) return new Result(null, "made with other mods, resource packs or textures");
                CRC32 crc = new CRC32();
                DataInputStream in = new DataInputStream(new CheckedInputStream(new InflaterInputStream(raw), crc));
                int lookCount = in.readInt(), sectionCount = in.readInt(), factCount = in.readInt();
                if (lookCount < 0 || lookCount > MAX_LOOKS || sectionCount < 0 || sectionCount > MAX_SECTIONS
                    || factCount < 0 || factCount > MAX_LOOKS) {
                    return new Result(null, "damaged (counts)");
                }
                Map<Long, byte[]> looks = new LinkedHashMap<>(lookCount * 2);
                for (int i = 0; i < lookCount; i++) {
                    long key = in.readLong();
                    int length = in.readInt();
                    if (length <= 0 || length > MAX_LOOK_BYTES) return new Result(null, "damaged (model size)");
                    byte[] data = new byte[length];
                    in.readFully(data);
                    looks.put(key, data);
                }
                Map<Long, LookCache.Section> sections = new LinkedHashMap<>(sectionCount * 2);
                for (int i = 0; i < sectionCount; i++) {
                    long key = in.readLong();
                    long blocks = in.readLong();
                    int n = in.readInt();
                    if (n <= 0 || n > Layout.NODE_CELLS) return new Result(null, "damaged (section size)");
                    short[] index = new short[n];
                    long[] stable = new long[n], look = new long[n];
                    byte[] flags = new byte[n];
                    int last = -1;
                    for (int k = 0; k < n; k++) {
                        index[k] = in.readShort();
                        if (index[k] <= last || index[k] >= Layout.NODE_CELLS) return new Result(null, "damaged (cell order)");
                        last = index[k];
                    }
                    for (int k = 0; k < n; k++) stable[k] = in.readLong();
                    for (int k = 0; k < n; k++) look[k] = in.readLong();
                    in.readFully(flags);
                    sections.put(key, new LookCache.Section(blocks, index, stable, look, flags, false));
                }
                Map<Long, LookFacts> facts = new HashMap<>(factCount * 2);
                for (int i = 0; i < factCount; i++) {
                    long key = in.readLong();
                    int measured = in.readUnsignedByte();
                    int glow = in.readInt();
                    float area = in.readFloat(), emissiveShare = in.readFloat(), emissiveArea = in.readFloat(), emission = in.readFloat();
                    int emissiveColor = in.readInt();
                    float faceShare = in.readFloat();
                    int faceColor = in.readInt();
                    int materials = in.readUnsignedByte();
                    if ((measured & ~(LookFacts.EMISSION | LookFacts.AREA | LookFacts.SPECULAR)) != 0 || materials > LookFacts.MAX_MATERIALS
                        || !(area >= 0f && emissiveShare >= 0f && emissiveArea >= 0f && emission >= 0f && faceShare >= 0f)) {
                        return new Result(null, "damaged (look facts)");
                    }
                    String[] names = new String[materials];
                    int[] metas = new int[materials];
                    for (int k = 0; k < materials; k++) {
                        names[k] = in.readUTF();
                        metas[k] = in.readInt();
                    }
                    facts.put(key, new LookFacts(measured, glow, area, emissiveShare, emissiveArea, emission, emissiveColor, faceShare,
                        faceColor, names, metas));
                }
                long sum = crc.getValue();
                if (in.readLong() != sum) return new Result(null, "damaged (checksum)");
                return new Result(new LookCache.Snapshot(sections, looks, facts), null);
            }
        } catch (IOException | RuntimeException e) {
            return new Result(null, "unreadable (" + e + ")");
        }
    }
}
