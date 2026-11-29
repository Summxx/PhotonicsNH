package obs07.photonics.vk;

import static org.lwjgl.opengl.EXTMemoryObject.*;
import static org.lwjgl.opengl.EXTMemoryObjectFD.*;
import static org.lwjgl.opengl.EXTSemaphore.*;
import static org.lwjgl.opengl.EXTSemaphoreFD.glImportSemaphoreFdEXT;
import static org.lwjgl.opengl.GL45C.*;
import static org.lwjgl.system.MemoryStack.stackPush;
import static org.lwjgl.system.MemoryUtil.*;
import static org.lwjgl.vulkan.KHRAccelerationStructure.*;
import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.VK11.*;

import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.List;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import obs07.photonics.runtime.RayTracer;

// The compute pass that traces the mask, its copies of the light buffers, and the three images it shares
// with OpenGL: place and face are written by the lighting pass, the mask is read by the lamp pass. Two
// semaphores shared with OpenGL order the three.
final class Pass {

    private static final int USAGE = VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT
        | VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT;
    private static final int[] FORMATS = { VK_FORMAT_R32G32B32A32_SFLOAT, VK_FORMAT_R32G32B32A32_SFLOAT, VK_FORMAT_R32G32B32A32_UINT };
    private static final int[] GL_FORMATS = { GL_RGBA32F, GL_RGBA32F, GL_RGBA32UI };
    // nodes of the light grid: 64 x 64 x 64
    private static final long NODES = 64L * 64 * 64;

    private static final class Copy {

        Vk.Buf from, to;
        long fromAt, toAt, size;
    }

    private final Vk vk;
    private long module, setLayout, layout, pipeline, pool, set, sampler;
    private long vkReady, vkDone;
    private int glReady, glDone;
    private final Vk.Img[] images = new Vk.Img[3];
    private final int[] textures = new int[3], memories = new int[3];
    private boolean released, described, clearLights;
    private long boundTlas, boundVersion = -1;
    private int width, height;
    private Vk.Buf list, registry;
    private int maxLights, samples;
    private final List<Vk.Buf> staging = new ArrayList<>();
    private final List<Copy> copies = new ArrayList<>();
    private long stagingAt;
    private boolean consumed;
    private float originX, originY, originZ;
    private final ByteBuffer push = memAlloc(80);
    long sentBytes;

    Pass(Vk vk) {
        this.vk = vk;
        try (MemoryStack st = stackPush()) {
            LongBuffer l = st.mallocLong(1);
            ByteBuffer code;
            try (InputStream in = Pass.class.getResourceAsStream("shadow.spv")) {
                if (in == null) throw new IllegalStateException("shadow.spv is not in the jar");
                byte[] bytes = in.readAllBytes();
                code = memAlloc(bytes.length);
                code.put(bytes).flip();
            } catch (java.io.IOException e) {
                throw new IllegalStateException("shadow.spv cannot be read", e);
            }
            try {
                Vk.ck(vkCreateShaderModule(vk.dev, VkShaderModuleCreateInfo.calloc(st).sType$Default().pCode(code), null, l), "vkCreateShaderModule");
            } finally {
                memFree(code);
            }
            module = l.get(0);
            int[] types = { VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,
                VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER,
                VK_DESCRIPTOR_TYPE_STORAGE_BUFFER };
            VkDescriptorSetLayoutBinding.Buffer b = VkDescriptorSetLayoutBinding.calloc(types.length, st);
            for (int i = 0; i < types.length; i++) b.get(i).binding(i).descriptorType(types[i]).descriptorCount(1).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
            Vk.ck(vkCreateDescriptorSetLayout(vk.dev, VkDescriptorSetLayoutCreateInfo.calloc(st).sType$Default().pBindings(b), null, l),
                "vkCreateDescriptorSetLayout");
            setLayout = l.get(0);
            VkPushConstantRange.Buffer pr = VkPushConstantRange.calloc(1, st).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT).offset(0).size(80);
            Vk.ck(vkCreatePipelineLayout(vk.dev, VkPipelineLayoutCreateInfo.calloc(st).sType$Default().pSetLayouts(st.longs(setLayout))
                .pPushConstantRanges(pr), null, l), "vkCreatePipelineLayout");
            layout = l.get(0);
            VkComputePipelineCreateInfo.Buffer ci = VkComputePipelineCreateInfo.calloc(1, st).sType$Default().layout(layout);
            ci.stage().sType$Default().stage(VK_SHADER_STAGE_COMPUTE_BIT).module(module).pName(st.UTF8("main"));
            Vk.ck(vkCreateComputePipelines(vk.dev, VK_NULL_HANDLE, ci, null, l), "vkCreateComputePipelines");
            pipeline = l.get(0);
            VkDescriptorPoolSize.Buffer ps = VkDescriptorPoolSize.calloc(4, st);
            ps.get(0).type(VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR).descriptorCount(1);
            ps.get(1).type(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(2);
            ps.get(2).type(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE).descriptorCount(1);
            ps.get(3).type(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).descriptorCount(2);
            Vk.ck(vkCreateDescriptorPool(vk.dev, VkDescriptorPoolCreateInfo.calloc(st).sType$Default().maxSets(1).pPoolSizes(ps), null, l),
                "vkCreateDescriptorPool");
            pool = l.get(0);
            Vk.ck(vkAllocateDescriptorSets(vk.dev, VkDescriptorSetAllocateInfo.calloc(st).sType$Default().descriptorPool(pool)
                .pSetLayouts(st.longs(setLayout)), l), "vkAllocateDescriptorSets");
            set = l.get(0);
            VkSamplerCreateInfo sci = VkSamplerCreateInfo.calloc(st).sType$Default().magFilter(VK_FILTER_NEAREST).minFilter(VK_FILTER_NEAREST)
                .mipmapMode(VK_SAMPLER_MIPMAP_MODE_NEAREST).addressModeU(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                .addressModeV(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE).addressModeW(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE);
            Vk.ck(vkCreateSampler(vk.dev, sci, null, l), "vkCreateSampler");
            sampler = l.get(0);
            // one semaphore each way
            IntBuffer fd = st.mallocInt(1);
            long[] vks = new long[2];
            int[] gls = new int[2];
            while (glGetError() != GL_NO_ERROR) {
                // errors of others are not ours
            }
            for (int i = 0; i < 2; i++) {
                VkExportSemaphoreCreateInfo ex = VkExportSemaphoreCreateInfo.calloc(st).sType$Default()
                    .handleTypes(VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_OPAQUE_FD_BIT);
                Vk.ck(vkCreateSemaphore(vk.dev, VkSemaphoreCreateInfo.calloc(st).sType$Default().pNext(ex), null, l), "vkCreateSemaphore");
                vks[i] = l.get(0);
                VkSemaphoreGetFdInfoKHR gi = VkSemaphoreGetFdInfoKHR.calloc(st).sType$Default().semaphore(vks[i])
                    .handleType(VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_OPAQUE_FD_BIT);
                Vk.ck(KHRExternalSemaphoreFd.vkGetSemaphoreFdKHR(vk.dev, gi, fd), "vkGetSemaphoreFdKHR");
                gls[i] = glGenSemaphoresEXT();
                glImportSemaphoreFdEXT(gls[i], GL_HANDLE_TYPE_OPAQUE_FD_EXT, fd.get(0));
            }
            glck("the shared semaphores");
            vkReady = vks[0];
            vkDone = vks[1];
            glReady = gls[0];
            glDone = gls[1];
        }
    }

    private static void glck(String what) {
        int e = glGetError();
        if (e != GL_NO_ERROR) throw new IllegalStateException("OpenGL error 0x" + Integer.toHexString(e) + " on " + what);
    }

    // the block the structures are built around
    void origin(int x, int y, int z) {
        originX = x;
        originY = y;
        originZ = z;
    }

    void lights(int maxLights, int samples) {
        vk.destroy(list);
        vk.destroy(registry);
        this.maxLights = maxLights;
        this.samples = samples;
        int usage = VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT;
        list = vk.createBuffer(48L * maxLights + 16, usage, Vk.DEVICE);
        registry = vk.createBuffer(4L * NODES * (1 + samples), usage, Vk.DEVICE);
        copies.clear();
        clearLights = true;
        described = false;
    }

    private long stage(long address, long bytes) {
        if (consumed) {
            // what the last frame copied from is free again
            while (staging.size() > 1) vk.destroy(staging.remove(0));
            stagingAt = 0;
            consumed = false;
        }
        Vk.Buf chunk = staging.isEmpty() ? null : staging.get(staging.size() - 1);
        if (chunk == null || stagingAt + bytes > chunk.size) {
            chunk = vk.createBuffer(Math.max(4L << 20, bytes), VK_BUFFER_USAGE_TRANSFER_SRC_BIT, Vk.HOST);
            staging.add(chunk);
            stagingAt = 0;
        }
        memCopy(address, chunk.mapped + stagingAt, bytes);
        long at = stagingAt;
        stagingAt += (bytes + 15) & ~15L;
        sentBytes += bytes;
        return at;
    }

    private void copy(Vk.Buf to, long toAt, long address, long bytes) {
        if (to == null || bytes <= 0) return;
        if (toAt < 0 || toAt + bytes > to.size) throw new IllegalStateException("light data past the end of its buffer");
        Copy c = new Copy();
        c.fromAt = stage(address, bytes);
        c.from = staging.get(staging.size() - 1);
        c.to = to;
        c.toAt = toAt;
        c.size = bytes;
        copies.add(c);
    }

    void lightList(FloatBuffer data) {
        copy(list, 0, memAddress(data), 4L * data.remaining());
    }

    void lightGrid(long firstInt, IntBuffer data) {
        copy(registry, 4L * firstInt, memAddress(data), 4L * data.remaining());
    }

    int[] targets(int w, int h) {
        if (w == width && h == height && textures[0] != 0) return textures.clone();
        dropTargets();
        VkCommandBuffer c = vk.allocCmd();
        try {
            vk.begin(c);
            for (int i = 0; i < 3; i++) images[i] = vk.createShared(w, h, FORMATS[i], USAGE, c);
            vk.submit(c, 0, 0);
            vk.await();
        } finally {
            vkFreeCommandBuffers(vk.dev, vk.cmdPool, c);
        }
        while (glGetError() != GL_NO_ERROR) {
            // errors of others are not ours
        }
        for (int i = 0; i < 3; i++) {
            int fd = vk.exportFd(images[i]);
            memories[i] = glCreateMemoryObjectsEXT();
            if (images[i].dedicated) glMemoryObjectParameteriEXT(memories[i], GL_DEDICATED_MEMORY_OBJECT_EXT, GL_TRUE);
            glImportMemoryFdEXT(memories[i], images[i].memSize, GL_HANDLE_TYPE_OPAQUE_FD_EXT, fd);
            textures[i] = glCreateTextures(GL_TEXTURE_2D);
            glTextureStorageMem2DEXT(textures[i], 1, GL_FORMATS[i], w, h, memories[i], 0);
            glTextureParameteri(textures[i], GL_TEXTURE_MIN_FILTER, GL_NEAREST);
            glTextureParameteri(textures[i], GL_TEXTURE_MAG_FILTER, GL_NEAREST);
            glTextureParameteri(textures[i], GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
            glTextureParameteri(textures[i], GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        }
        glck("the shared textures");
        width = w;
        height = h;
        released = false;
        described = false;
        return textures.clone();
    }

    // OpenGL may still have work queued on the textures: their memory is freed once a fence after them passed
    private void dropTargets() {
        List<Vk.Img> gone = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            if (textures[i] != 0) glDeleteTextures(textures[i]);
            if (memories[i] != 0) glDeleteMemoryObjectsEXT(memories[i]);
            textures[i] = memories[i] = 0;
            if (images[i] != null) gone.add(images[i]);
            images[i] = null;
        }
        if (!gone.isEmpty()) fence(gone);
        width = height = 0;
    }

    private void fence(List<Vk.Img> gone) {
        fences.add(glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE, 0));
        retired.add(gone);
        glFlush();
    }

    // frees what OpenGL is done with; wait: nanoseconds to wait for the last fence, 0 to only look
    boolean release(long wait) {
        // fences pass in order: once the last has, all have
        if (wait > 0 && !fences.isEmpty()) {
            int r = glClientWaitSync(fences.get(fences.size() - 1), GL_SYNC_FLUSH_COMMANDS_BIT, wait);
            if (r != GL_ALREADY_SIGNALED && r != GL_CONDITION_SATISFIED) return false;
        }
        while (!fences.isEmpty()) {
            int r = glClientWaitSync(fences.get(0), 0, 0L);
            if (r != GL_ALREADY_SIGNALED && r != GL_CONDITION_SATISFIED) return false;
            glDeleteSync(fences.remove(0));
            for (Vk.Img im : retired.remove(0)) vk.destroy(im);
        }
        return true;
    }

    private final List<Long> fences = new ArrayList<>();
    private final List<List<Vk.Img>> retired = new ArrayList<>();

    boolean ready() {
        return textures[0] != 0 && list != null;
    }

    private void describe(long tlas) {
        try (MemoryStack st = stackPush()) {
            VkWriteDescriptorSetAccelerationStructureKHR as = VkWriteDescriptorSetAccelerationStructureKHR.calloc(st).sType$Default()
                .pAccelerationStructures(st.longs(tlas));
            VkWriteDescriptorSet.Buffer w = VkWriteDescriptorSet.calloc(6, st);
            w.get(0).sType$Default().pNext(as).dstSet(set).dstBinding(0).descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR);
            for (int i = 0; i < 3; i++) {
                VkDescriptorImageInfo.Buffer info = VkDescriptorImageInfo.calloc(1, st).imageView(images[i].view).imageLayout(VK_IMAGE_LAYOUT_GENERAL);
                if (i < 2) info.sampler(sampler);
                w.get(1 + i).sType$Default().dstSet(set).dstBinding(1 + i).descriptorCount(1)
                    .descriptorType(i < 2 ? VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER : VK_DESCRIPTOR_TYPE_STORAGE_IMAGE).pImageInfo(info);
            }
            Vk.Buf[] buffers = { list, registry };
            for (int i = 0; i < 2; i++) {
                VkDescriptorBufferInfo.Buffer info = VkDescriptorBufferInfo.calloc(1, st).buffer(buffers[i].buf).offset(0).range(VK_WHOLE_SIZE);
                w.get(4 + i).sType$Default().dstSet(set).dstBinding(4 + i).descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                    .pBufferInfo(info);
            }
            vkUpdateDescriptorSets(vk.dev, w, null);
        }
        boundTlas = tlas;
        described = true;
    }

    // the images change hands between OpenGL and Vulkan
    private void ownership(VkCommandBuffer c, boolean release, MemoryStack st) {
        VkImageMemoryBarrier.Buffer b = VkImageMemoryBarrier.calloc(3, st);
        for (int i = 0; i < 3; i++) {
            b.get(i).sType$Default().oldLayout(VK_IMAGE_LAYOUT_GENERAL).newLayout(VK_IMAGE_LAYOUT_GENERAL).image(images[i].img)
                .srcQueueFamilyIndex(release ? vk.qfam : VK_QUEUE_FAMILY_EXTERNAL).dstQueueFamilyIndex(release ? VK_QUEUE_FAMILY_EXTERNAL : vk.qfam)
                .srcAccessMask(release ? VK_ACCESS_SHADER_WRITE_BIT | VK_ACCESS_SHADER_READ_BIT : 0)
                .dstAccessMask(release ? 0 : VK_ACCESS_SHADER_WRITE_BIT | VK_ACCESS_SHADER_READ_BIT);
            b.get(i).subresourceRange().set(VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1);
        }
        vkCmdPipelineBarrier(c, release ? VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT : VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,
            release ? VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT : VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0, null, null, b);
    }

    // bytes of light data waiting for a frame to copy them
    long waiting() {
        long sum = 0;
        for (Copy copy : copies) sum += copy.size;
        return sum;
    }

    // the light data sent since the last frame goes into the buffers
    void recordCopies(VkCommandBuffer c) {
        if (list == null) return;
        try (MemoryStack st = stackPush()) {
            if (clearLights) {
                vkCmdFillBuffer(c, list.buf, 0, VK_WHOLE_SIZE, 0);
                vkCmdFillBuffer(c, registry.buf, 0, VK_WHOLE_SIZE, 0);
                clearLights = false;
            }
            VkBufferCopy.Buffer region = VkBufferCopy.calloc(1, st);
            for (Copy copy : copies) {
                if (copy.to != list && copy.to != registry) continue;
                vkCmdCopyBuffer(c, copy.from.buf, copy.to.buf, region.srcOffset(copy.fromAt).dstOffset(copy.toAt).size(copy.size));
            }
            copies.clear();
            consumed = true;
            VkMemoryBarrier.Buffer mb = VkMemoryBarrier.calloc(1, st).sType$Default().srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
                .dstAccessMask(VK_ACCESS_SHADER_READ_BIT);
            vkCmdPipelineBarrier(c, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0, mb, null, null);
        }
    }

    // version: changes whenever the top level structure is made again, whatever its handle
    void record(VkCommandBuffer c, long tlas, long version, int[] ints, float[] floats) {
        if (!described || tlas != boundTlas || version != boundVersion) {
            describe(tlas);
            boundVersion = version;
        }
        recordCopies(c);
        try (MemoryStack st = stackPush()) {
            if (released) ownership(c, false, st);
            push.clear();
            push.putFloat(floats[RayTracer.WORLD_X] - originX).putFloat(floats[RayTracer.WORLD_Y] - originY).putFloat(floats[RayTracer.WORLD_Z] - originZ)
                .putFloat(floats[RayTracer.DISK]);
            push.putFloat(floats[RayTracer.WORLD_X]).putFloat(floats[RayTracer.WORLD_Y]).putFloat(floats[RayTracer.WORLD_Z]).putFloat(0f);
            push.putInt(ints[RayTracer.FRAME]).putInt(Math.min(ints[RayTracer.LIGHTS], maxLights)).putInt(samples).putInt(ints[RayTracer.SCALE]);
            push.putInt(ints[RayTracer.OFFSET_X]).putInt(ints[RayTracer.OFFSET_Y]).putInt(ints[RayTracer.FULL_X]).putInt(ints[RayTracer.FULL_Y]);
            push.putInt(Math.max(1, ints[RayTracer.RAYS])).putInt(Math.max(0, ints[RayTracer.FIXED])).putInt(ints[RayTracer.FLAGS]).putInt(0);
            push.flip();
            vkCmdBindPipeline(c, VK_PIPELINE_BIND_POINT_COMPUTE, pipeline);
            vkCmdBindDescriptorSets(c, VK_PIPELINE_BIND_POINT_COMPUTE, layout, 0, st.longs(set), null);
            vkCmdPushConstants(c, layout, VK_SHADER_STAGE_COMPUTE_BIT, 0, push);
            vkCmdDispatch(c, (width + 7) / 8, (height + 7) / 8, 1);
            ownership(c, true, st);
            released = true;
        }
    }

    // OpenGL hands over what it wrote, Vulkan traces, OpenGL takes the mask
    void submit(VkCommandBuffer c) {
        int[] none = new int[0], general = { GL_LAYOUT_GENERAL_EXT, GL_LAYOUT_GENERAL_EXT, GL_LAYOUT_GENERAL_EXT };
        glSignalSemaphoreEXT(glReady, none, textures, general);
        glFlush();
        vk.submit(c, vkReady, vkDone);
        glWaitSemaphoreEXT(glDone, none, textures, general);
        glck("the hand over to Vulkan");
    }

    String status() {
        return list == null ? "none"
            : String.format(java.util.Locale.ROOT, "%.1f MiB, %d KiB sent; shared images %dx%d", (list.alloc + registry.alloc) / 1048576.0, sentBytes >> 10,
                width, height);
    }

    // the OpenGL side: textures and semaphores; true when OpenGL is done with what they shared within wait
    boolean releaseGl(long wait) {
        dropTargets();
        if (glReady != 0) glDeleteSemaphoresEXT(glReady);
        if (glDone != 0) glDeleteSemaphoresEXT(glDone);
        glReady = glDone = 0;
        // the semaphores too were in OpenGL's hands
        fence(new ArrayList<>());
        return release(wait);
    }

    // the Vulkan side, once OpenGL no longer uses any of it
    void destroy() {
        for (Vk.Buf b : staging) vk.destroy(b);
        staging.clear();
        vk.destroy(list);
        vk.destroy(registry);
        list = registry = null;
        for (List<Vk.Img> gone : retired) for (Vk.Img im : gone) vk.destroy(im);
        retired.clear();
        for (long f : fences) glDeleteSync(f);
        fences.clear();
        if (vkReady != 0) vkDestroySemaphore(vk.dev, vkReady, null);
        if (vkDone != 0) vkDestroySemaphore(vk.dev, vkDone, null);
        if (sampler != 0) vkDestroySampler(vk.dev, sampler, null);
        if (pool != 0) vkDestroyDescriptorPool(vk.dev, pool, null);
        if (pipeline != 0) vkDestroyPipeline(vk.dev, pipeline, null);
        if (layout != 0) vkDestroyPipelineLayout(vk.dev, layout, null);
        if (setLayout != 0) vkDestroyDescriptorSetLayout(vk.dev, setLayout, null);
        if (module != 0) vkDestroyShaderModule(vk.dev, module, null);
        memFree(push);
    }
}
