package obs07.photonics.shader;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

// The official Photonics 0.3.4 jar supplied by the user. Only read as an archive, never loaded as code.
public final class OfficialJar {

    public static final String FOLDER = "photonics";
    public static final String FILE_NAME = "Photonics-0.3.4.jar";
    public static final String VERSION_DEFINE = "304";
    public static final String SHA512 = "b6d5417eebc251b4f38cd3b3d7184763615f42623a243d69027ffa7665bca0aa"
        + "9e00450e692f933f04c4288ee6c11dfe4c130c7f8f4fef857f7a1f067f9105af";
    private static final String SHADER_ROOT = "assets/photonics/shaders/";

    private final Map<String, String> shaders;
    private final String problem;

    private OfficialJar(Map<String, String> shaders, String problem) {
        this.shaders = shaders;
        this.problem = problem;
    }

    public static File location(File gameDir) {
        return new File(new File(gameDir, FOLDER), FILE_NAME);
    }

    public static OfficialJar load(File gameDir) {
        File file = location(gameDir);
        if (!file.isFile()) return failed("not found at " + file.getAbsolutePath());
        byte[] bytes;
        try {
            bytes = Files.readAllBytes(file.toPath());
        } catch (IOException e) {
            return failed("cannot read " + file.getAbsolutePath() + ": " + e);
        }
        String hash = sha512(bytes);
        if (!SHA512.equals(hash)) {
            return failed(file.getAbsolutePath() + " is not the official " + FILE_NAME + " (sha512 " + hash + ")");
        }
        Map<String, String> shaders = new HashMap<>();
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            ZipEntry entry;
            byte[] buffer = new byte[8192];
            while ((entry = zip.getNextEntry()) != null) {
                String name = entry.getName();
                if (entry.isDirectory() || !name.startsWith(SHADER_ROOT)) continue;
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                int n;
                while ((n = zip.read(buffer)) > 0) out.write(buffer, 0, n);
                shaders.put(name.substring(SHADER_ROOT.length()), new String(out.toByteArray(), StandardCharsets.UTF_8));
            }
        } catch (IOException e) {
            return failed("cannot read " + file.getAbsolutePath() + ": " + e);
        }
        if (!shaders.containsKey("photonics.glsl")) return failed("no photonics.glsl in " + file.getAbsolutePath());
        return new OfficialJar(Collections.unmodifiableMap(shaders), null);
    }

    private static OfficialJar failed(String problem) {
        return new OfficialJar(Collections.<String, String>emptyMap(), problem);
    }

    static String sha512(byte[] bytes) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-512").digest(bytes);
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) hex.append(Character.forDigit((b >> 4) & 15, 16)).append(Character.forDigit(b & 15, 16));
            return hex.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public boolean usable() {
        return problem == null;
    }

    public String problem() {
        return problem;
    }

    public int shaderCount() {
        return shaders.size();
    }

    // path relative to the virtual /photonics/ folder, null when the jar has no such file
    public String shader(String relative) {
        return shaders.get(relative);
    }
}
