package obs07.photonics.runtime;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL43;

import obs07.photonics.core.Boot;
import obs07.photonics.rt.Layout;
import obs07.photonics.rt.NodeEncoder;

// GL objects: the two structure buffers, placeholders for the light buffers, the GI images.
final class GpuStore {

    static final String[] BLOCKS = { "root_uniform", "cb_block", "ph_light_list", "ph_light_list_mapping",
        "light_registry_block", "ph_bake_block", "ph_bake_epoch_block" };
    static final String[] IMAGES = { "gi_x", "gi_y", "gi_z", "gi_w", "gi_d" };
    // size of the gi images until the indirect light passes ask for the size of the view
    private static final int GI_SIZE = 4;

    private final int[] buffers = new int[4];
    private final int[] images = new int[5];
    private final IntBuffer scratch = BufferUtils.createIntBuffer(Layout.ROOT_CELLS);
    private boolean created;
    long uploadedBytes;

    boolean created() {
        return created;
    }

    private int paletteSlots;

    int paletteSlots() {
        return paletteSlots;
    }

    boolean create(int maxSections, int paletteSlots) {
        this.paletteSlots = paletteSlots;
        int previous = GL11.glGetInteger(GL43.GL_SHADER_STORAGE_BUFFER_BINDING);
        while (GL11.glGetError() != GL11.GL_NO_ERROR) {
            // start from a clean error state
        }
        long[] sizes = { 4L * Layout.ROOT_CELLS, Layout.cbBytes(maxSections, paletteSlots), 64, 16 };
        for (int i = 0; i < 4; i++) {
            buffers[i] = GL15.glGenBuffers();
            GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, buffers[i]);
            GL15.glBufferData(GL43.GL_SHADER_STORAGE_BUFFER, sizes[i], GL15.GL_DYNAMIC_DRAW);
        }
        int error = GL11.glGetError();
        // nothing is loaded until the first batch
        int[] root = new int[Layout.ROOT_CELLS];
        new NodeEncoder(Layout.ROOT).encode(new int[Layout.ROOT_CELLS], root, 0);
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, buffers[0]);
        put(0, root);
        for (int i = 2; i < 4; i++) {
            GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, buffers[i]);
            put(0, new int[(int) sizes[i] / 4]);
        }
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, previous);

        int previousTexture = GL11.glGetInteger(GL12.GL_TEXTURE_BINDING_3D);
        for (int i = 0; i < images.length; i++) {
            images[i] = GL11.glGenTextures();
            GL11.glBindTexture(GL12.GL_TEXTURE_3D, images[i]);
            GL11.glTexParameteri(GL12.GL_TEXTURE_3D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
            GL11.glTexParameteri(GL12.GL_TEXTURE_3D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
            GL11.glTexParameteri(GL12.GL_TEXTURE_3D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
            GL11.glTexParameteri(GL12.GL_TEXTURE_3D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
            GL11.glTexParameteri(GL12.GL_TEXTURE_3D, GL12.GL_TEXTURE_WRAP_R, GL12.GL_CLAMP_TO_EDGE);
            GL12.glTexImage3D(
                GL12.GL_TEXTURE_3D,
                0,
                GL30.GL_R32UI,
                GI_SIZE,
                GI_SIZE,
                2,
                0,
                GL30.GL_RED_INTEGER,
                GL11.GL_UNSIGNED_INT,
                (ByteBuffer) null);
        }
        GL11.glBindTexture(GL12.GL_TEXTURE_3D, previousTexture);
        created = true;
        if (error == GL11.GL_NO_ERROR) error = GL11.glGetError();
        if (error != GL11.GL_NO_ERROR) {
            Boot.LOG.error("OpenGL error 0x{} while allocating {} MiB for the structure", Integer.toHexString(error), sizes[1] >> 20);
            destroy();
            return false;
        }
        Boot.LOG.info("Structure buffers allocated: {} MiB for {} palette entries and up to {} sections", sizes[1] >> 20, paletteSlots - 1, maxSections);
        return true;
    }

    private void put(int intOffset, int[] data) {
        scratch.clear();
        scratch.put(data);
        scratch.flip();
        GL15.glBufferSubData(GL43.GL_SHADER_STORAGE_BUFFER, 4L * intOffset, scratch);
        uploadedBytes += 4L * data.length;
    }

    // palette records, then sections, then the root that points at them
    void upload(Compiler.Batch batch) {
        int previous = GL11.glGetInteger(GL43.GL_SHADER_STORAGE_BUFFER_BINDING);
        if (!batch.records.isEmpty()) {
            GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, buffers[1]);
            for (int i = 0; i < batch.records.size(); i++) put(batch.offsets.get(i), batch.records.get(i));
        }
        if (batch.root != null) {
            GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, buffers[0]);
            put(0, batch.root);
        }
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, previous);
    }

    void bind(int[] indices) {
        int previous = GL11.glGetInteger(GL43.GL_SHADER_STORAGE_BUFFER_BINDING);
        for (int i = 0; i < 4; i++) GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, indices[i], buffers[i]);
        // without traced lamps the light registry is never read: it gets the empty mapping buffer
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, indices[4], buffers[3]);
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, previous);
    }

    private int giWidth = GI_SIZE, giHeight = GI_SIZE;

    // the gi images at the size of the view, two layers, zeroed
    void resizeImages(int width, int height) {
        if (!created || (width == giWidth && height == giHeight)) return;
        int previousTexture = GL11.glGetInteger(GL12.GL_TEXTURE_BINDING_3D);
        int rowLength = GL11.glGetInteger(GL11.GL_UNPACK_ROW_LENGTH), skipPixels = GL11.glGetInteger(GL11.GL_UNPACK_SKIP_PIXELS);
        int skipRows = GL11.glGetInteger(GL11.GL_UNPACK_SKIP_ROWS), alignment = GL11.glGetInteger(GL11.GL_UNPACK_ALIGNMENT);
        GL11.glPixelStorei(GL11.GL_UNPACK_ROW_LENGTH, 0);
        GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_PIXELS, 0);
        GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_ROWS, 0);
        GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 4);
        ByteBuffer zero = BufferUtils.createByteBuffer(width * height * 2 * 4);
        for (int image : images) {
            GL11.glBindTexture(GL12.GL_TEXTURE_3D, image);
            GL12.glTexImage3D(GL12.GL_TEXTURE_3D, 0, GL30.GL_R32UI, width, height, 2, 0, GL30.GL_RED_INTEGER, GL11.GL_UNSIGNED_INT, zero);
        }
        GL11.glPixelStorei(GL11.GL_UNPACK_ROW_LENGTH, rowLength);
        GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_PIXELS, skipPixels);
        GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_ROWS, skipRows);
        GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, alignment);
        GL11.glBindTexture(GL12.GL_TEXTURE_3D, previousTexture);
        giWidth = width;
        giHeight = height;
    }

    int image(int index) {
        return created ? images[index] : 0;
    }

    // the table of the lamp cache: 1024 x 1024 cells of four ints, 16 MiB
    static final int CACHE_SIZE = 1024;
    private int cache;

    int cache() {
        return cache;
    }

    // makes the table when it is wanted and not there, empties it when clear is set
    void cache(boolean wanted, boolean clear) {
        if (!wanted) {
            if (cache != 0) GL11.glDeleteTextures(cache);
            cache = 0;
            return;
        }
        if (cache != 0 && !clear) return;
        int previousTexture = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        int rowLength = GL11.glGetInteger(GL11.GL_UNPACK_ROW_LENGTH), skipPixels = GL11.glGetInteger(GL11.GL_UNPACK_SKIP_PIXELS);
        int skipRows = GL11.glGetInteger(GL11.GL_UNPACK_SKIP_ROWS), alignment = GL11.glGetInteger(GL11.GL_UNPACK_ALIGNMENT);
        GL11.glPixelStorei(GL11.GL_UNPACK_ROW_LENGTH, 0);
        GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_PIXELS, 0);
        GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_ROWS, 0);
        GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 4);
        boolean fresh = cache == 0;
        if (fresh) cache = GL11.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, cache);
        if (fresh) {
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        }
        ByteBuffer zero = BufferUtils.createByteBuffer(CACHE_SIZE * CACHE_SIZE * 16);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL30.GL_RGBA32UI, CACHE_SIZE, CACHE_SIZE, 0, GL30.GL_RGBA_INTEGER, GL11.GL_UNSIGNED_INT, zero);
        GL11.glPixelStorei(GL11.GL_UNPACK_ROW_LENGTH, rowLength);
        GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_PIXELS, skipPixels);
        GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_ROWS, skipRows);
        GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, alignment);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, previousTexture);
    }

    void destroy() {
        if (!created) return;
        for (int i = 0; i < 4; i++) {
            if (buffers[i] != 0) GL15.glDeleteBuffers(buffers[i]);
            buffers[i] = 0;
        }
        for (int i = 0; i < images.length; i++) {
            if (images[i] != 0) GL11.glDeleteTextures(images[i]);
            images[i] = 0;
        }
        giWidth = giHeight = GI_SIZE;
        cache(false, false);
        created = false;
    }
}
