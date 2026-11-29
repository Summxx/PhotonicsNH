package obs07.photonics.vk;

import static org.lwjgl.system.MemoryStack.stackPush;
import static org.lwjgl.system.MemoryUtil.*;
import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.VK11.*;
import static org.lwjgl.vulkan.VK12.*;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

// Instance, device, queue and the plain objects on them.
final class Vk {

    static final class Buf {

        long buf, mem, size, alloc, addr, mapped;
        boolean host;
    }

    static final class Img {

        long img, mem, view, memSize;
        int w, h, format;
        boolean dedicated;
    }

    static final String[] NEEDED = { "VK_KHR_acceleration_structure", "VK_KHR_ray_query", "VK_KHR_deferred_host_operations",
        "VK_KHR_external_memory_fd", "VK_KHR_external_semaphore_fd" };
    static final int HOST = VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT;
    static final int DEVICE = VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT;

    VkInstance instance;
    VkPhysicalDevice phys;
    VkDevice dev;
    VkQueue queue;
    int qfam;
    long cmdPool, fence, tsPool;
    VkPhysicalDeviceMemoryProperties memProps;
    float timestampPeriod;
    // all the memory taken from the driver, and the part of it that is ordinary memory of the computer
    long allocated, hostBytes;
    int scratchAlign = 128;
    String deviceName = "?";
    boolean hasBudget;

    static void ck(int r, String what) {
        if (r != VK_SUCCESS) throw new IllegalStateException(what + " failed with VkResult " + r);
    }

    static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format("%02x", x));
        return sb.toString();
    }

    void createInstance() {
        try (MemoryStack st = stackPush()) {
            VkApplicationInfo app = VkApplicationInfo.calloc(st).sType$Default().pApplicationName(st.UTF8("photonics"))
                .apiVersion(VK12.VK_API_VERSION_1_2);
            VkInstanceCreateInfo ci = VkInstanceCreateInfo.calloc(st).sType$Default().pApplicationInfo(app);
            PointerBuffer p = st.mallocPointer(1);
            ck(vkCreateInstance(ci, null, p), "vkCreateInstance");
            instance = new VkInstance(p.get(0), ci);
        }
    }

    // the device with one of these ids (those of the OpenGL context) that can trace; null and a reason in why[0]
    boolean pick(List<byte[]> glIds, String[] why) {
        try (MemoryStack st = stackPush()) {
            IntBuffer n = st.mallocInt(1);
            ck(vkEnumeratePhysicalDevices(instance, n, null), "vkEnumeratePhysicalDevices");
            if (n.get(0) == 0) {
                why[0] = "no Vulkan device";
                return false;
            }
            PointerBuffer pds = st.mallocPointer(n.get(0));
            ck(vkEnumeratePhysicalDevices(instance, n, pds), "vkEnumeratePhysicalDevices");
            int count = n.get(0);
            StringBuilder seen = new StringBuilder();
            String lacking = null;
            for (int i = 0; i < count; i++) {
                VkPhysicalDevice pd = new VkPhysicalDevice(pds.get(i), instance);
                VkPhysicalDeviceIDProperties pid = VkPhysicalDeviceIDProperties.calloc(st).sType$Default();
                VkPhysicalDeviceProperties2 p2 = VkPhysicalDeviceProperties2.calloc(st).sType$Default().pNext(pid);
                vkGetPhysicalDeviceProperties2(pd, p2);
                String name = p2.properties().deviceNameString();
                byte[] id = new byte[16];
                pid.deviceUUID().get(id);
                boolean same = false;
                for (byte[] gl : glIds) same |= Arrays.equals(gl, id);
                if (seen.indexOf(name) < 0) seen.append(seen.length() > 0 ? ", " : "").append(name);
                if (!same) continue;
                if (VK_API_VERSION_MAJOR(p2.properties().apiVersion()) == 1 && VK_API_VERSION_MINOR(p2.properties().apiVersion()) < 2) {
                    lacking = name + " has no Vulkan 1.2";
                    continue;
                }
                ck(vkEnumerateDeviceExtensionProperties(pd, (ByteBuffer) null, n, null), "extension count");
                VkExtensionProperties.Buffer ep = VkExtensionProperties.malloc(n.get(0));
                ck(vkEnumerateDeviceExtensionProperties(pd, (ByteBuffer) null, n, ep), "extension list");
                Set<String> exts = new HashSet<>();
                for (VkExtensionProperties e : ep) exts.add(e.extensionNameString());
                ep.free();
                StringBuilder missing = new StringBuilder();
                for (String e : NEEDED) if (!exts.contains(e)) missing.append(missing.length() > 0 ? ", " : "").append(e);
                // to see the refusal on a card that has everything
                String also = System.getProperty("photonics.rt.require");
                if (also != null && !exts.contains(also)) missing.append(missing.length() > 0 ? ", " : "").append(also);
                hasBudget = exts.contains("VK_EXT_memory_budget");
                if (missing.length() == 0) {
                    VkPhysicalDeviceVulkan12Features f12 = VkPhysicalDeviceVulkan12Features.calloc(st).sType$Default();
                    VkPhysicalDeviceAccelerationStructureFeaturesKHR fas = VkPhysicalDeviceAccelerationStructureFeaturesKHR.calloc(st)
                        .sType$Default();
                    VkPhysicalDeviceRayQueryFeaturesKHR frq = VkPhysicalDeviceRayQueryFeaturesKHR.calloc(st).sType$Default();
                    VkPhysicalDeviceFeatures2 f2 = VkPhysicalDeviceFeatures2.calloc(st).sType$Default().pNext(f12).pNext(fas).pNext(frq);
                    vkGetPhysicalDeviceFeatures2(pd, f2);
                    if (!fas.accelerationStructure()) missing.append("the accelerationStructure feature");
                    else if (!frq.rayQuery()) missing.append("the rayQuery feature");
                    else if (!f12.bufferDeviceAddress()) missing.append("the bufferDeviceAddress feature");
                }
                if (missing.length() > 0) {
                    lacking = name + " lacks " + missing;
                    continue;
                }
                vkGetPhysicalDeviceQueueFamilyProperties(pd, n, null);
                VkQueueFamilyProperties.Buffer qf = VkQueueFamilyProperties.malloc(n.get(0), st);
                vkGetPhysicalDeviceQueueFamilyProperties(pd, n, qf);
                qfam = -1;
                for (int q = 0; q < n.get(0) && qfam < 0; q++) {
                    int fl = qf.get(q).queueFlags();
                    if ((fl & VK_QUEUE_COMPUTE_BIT) != 0 && (fl & VK_QUEUE_GRAPHICS_BIT) != 0 && qf.get(q).timestampValidBits() > 0) qfam = q;
                }
                if (qfam < 0) {
                    lacking = name + " has no queue for compute work";
                    continue;
                }
                phys = pd;
                deviceName = name;
                timestampPeriod = p2.properties().limits().timestampPeriod();
                VkPhysicalDeviceAccelerationStructurePropertiesKHR pas = VkPhysicalDeviceAccelerationStructurePropertiesKHR.calloc(st)
                    .sType$Default();
                vkGetPhysicalDeviceProperties2(pd, VkPhysicalDeviceProperties2.calloc(st).sType$Default().pNext(pas));
                scratchAlign = Math.max(1, pas.minAccelerationStructureScratchOffsetAlignment());
                memProps = VkPhysicalDeviceMemoryProperties.malloc();
                vkGetPhysicalDeviceMemoryProperties(pd, memProps);
                return true;
            }
            why[0] = lacking != null ? lacking
                : "the OpenGL context of the game is not on a graphics card Vulkan knows (Vulkan: " + seen + ")";
            return false;
        }
    }

    // bytes in use on the card by every program, -1 when the driver does not say
    long heapUsage() {
        if (!hasBudget) return -1;
        try (MemoryStack st = stackPush()) {
            VkPhysicalDeviceMemoryBudgetPropertiesEXT b = VkPhysicalDeviceMemoryBudgetPropertiesEXT.calloc(st).sType$Default();
            VkPhysicalDeviceMemoryProperties2 m = VkPhysicalDeviceMemoryProperties2.calloc(st).sType$Default().pNext(b);
            vkGetPhysicalDeviceMemoryProperties2(phys, m);
            long sum = 0;
            for (int i = 0; i < m.memoryProperties().memoryHeapCount(); i++)
                if ((m.memoryProperties().memoryHeaps(i).flags() & VK_MEMORY_HEAP_DEVICE_LOCAL_BIT) != 0) sum += b.heapUsage(i);
            return sum;
        }
    }

    void createDevice() {
        try (MemoryStack st = stackPush()) {
            PointerBuffer names = st.mallocPointer(NEEDED.length + 1);
            for (String e : NEEDED) names.put(st.UTF8(e));
            if (hasBudget) names.put(st.UTF8("VK_EXT_memory_budget"));
            names.flip();
            VkDeviceQueueCreateInfo.Buffer q = VkDeviceQueueCreateInfo.calloc(1, st).sType$Default().queueFamilyIndex(qfam)
                .pQueuePriorities(st.floats(1f));
            VkPhysicalDeviceVulkan12Features e12 = VkPhysicalDeviceVulkan12Features.calloc(st).sType$Default().bufferDeviceAddress(true);
            VkPhysicalDeviceAccelerationStructureFeaturesKHR eas = VkPhysicalDeviceAccelerationStructureFeaturesKHR.calloc(st).sType$Default()
                .accelerationStructure(true);
            VkPhysicalDeviceRayQueryFeaturesKHR erq = VkPhysicalDeviceRayQueryFeaturesKHR.calloc(st).sType$Default().rayQuery(true);
            VkPhysicalDeviceFeatures2 ef = VkPhysicalDeviceFeatures2.calloc(st).sType$Default().pNext(e12).pNext(eas).pNext(erq);
            VkDeviceCreateInfo ci = VkDeviceCreateInfo.calloc(st).sType$Default().pNext(ef).pQueueCreateInfos(q)
                .ppEnabledExtensionNames(names);
            PointerBuffer p = st.mallocPointer(1);
            ck(vkCreateDevice(phys, ci, null, p), "vkCreateDevice");
            dev = new VkDevice(p.get(0), phys, ci);
            vkGetDeviceQueue(dev, qfam, 0, p);
            queue = new VkQueue(p.get(0), dev);
            LongBuffer l = st.mallocLong(1);
            VkCommandPoolCreateInfo pci = VkCommandPoolCreateInfo.calloc(st).sType$Default()
                .flags(VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT).queueFamilyIndex(qfam);
            ck(vkCreateCommandPool(dev, pci, null, l), "vkCreateCommandPool");
            cmdPool = l.get(0);
            ck(vkCreateFence(dev, VkFenceCreateInfo.calloc(st).sType$Default(), null, l), "vkCreateFence");
            fence = l.get(0);
            VkQueryPoolCreateInfo qci = VkQueryPoolCreateInfo.calloc(st).sType$Default().queryType(VK_QUERY_TYPE_TIMESTAMP).queryCount(8);
            ck(vkCreateQueryPool(dev, qci, null, l), "vkCreateQueryPool");
            tsPool = l.get(0);
        }
    }

    int findMemType(int bits, int flags) {
        for (int i = 0; i < memProps.memoryTypeCount(); i++)
            if ((bits & (1 << i)) != 0 && (memProps.memoryTypes(i).propertyFlags() & flags) == flags) return i;
        throw new IllegalStateException("no memory type for flags " + flags);
    }

    Buf createBuffer(long size, int usage, int memFlags) {
        try (MemoryStack st = stackPush()) {
            Buf b = new Buf();
            b.size = size;
            LongBuffer l = st.mallocLong(1);
            VkBufferCreateInfo ci = VkBufferCreateInfo.calloc(st).sType$Default().size(size).usage(usage).sharingMode(VK_SHARING_MODE_EXCLUSIVE);
            ck(vkCreateBuffer(dev, ci, null, l), "vkCreateBuffer");
            b.buf = l.get(0);
            VkMemoryRequirements mr = VkMemoryRequirements.malloc(st);
            vkGetBufferMemoryRequirements(dev, b.buf, mr);
            VkMemoryAllocateInfo ai = VkMemoryAllocateInfo.calloc(st).sType$Default().allocationSize(mr.size())
                .memoryTypeIndex(findMemType(mr.memoryTypeBits(), memFlags));
            boolean da = (usage & VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT) != 0;
            if (da) ai.pNext(VkMemoryAllocateFlagsInfo.calloc(st).sType$Default().flags(VK_MEMORY_ALLOCATE_DEVICE_ADDRESS_BIT));
            int r = vkAllocateMemory(dev, ai, null, l);
            if (r != VK_SUCCESS) {
                vkDestroyBuffer(dev, b.buf, null);
                throw new IllegalStateException("no memory on the graphics card for " + (size >> 20) + " MiB (VkResult " + r + ")");
            }
            b.mem = l.get(0);
            b.alloc = mr.size();
            b.host = (memFlags & VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT) != 0;
            allocated += mr.size();
            if (b.host) hostBytes += mr.size();
            ck(vkBindBufferMemory(dev, b.buf, b.mem, 0), "vkBindBufferMemory");
            if (da) b.addr = vkGetBufferDeviceAddress(dev, VkBufferDeviceAddressInfo.calloc(st).sType$Default().buffer(b.buf));
            if ((memFlags & VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT) != 0) {
                PointerBuffer p = st.mallocPointer(1);
                ck(vkMapMemory(dev, b.mem, 0, VK_WHOLE_SIZE, 0, p), "vkMapMemory");
                b.mapped = p.get(0);
            }
            return b;
        }
    }

    void destroy(Buf b) {
        if (b == null) return;
        vkDestroyBuffer(dev, b.buf, null);
        vkFreeMemory(dev, b.mem, null);
        allocated -= b.alloc;
        if (b.host) hostBytes -= b.alloc;
    }

    VkCommandBuffer allocCmd() {
        try (MemoryStack st = stackPush()) {
            PointerBuffer p = st.mallocPointer(1);
            VkCommandBufferAllocateInfo ai = VkCommandBufferAllocateInfo.calloc(st).sType$Default().commandPool(cmdPool)
                .level(VK_COMMAND_BUFFER_LEVEL_PRIMARY).commandBufferCount(1);
            ck(vkAllocateCommandBuffers(dev, ai, p), "vkAllocateCommandBuffers");
            return new VkCommandBuffer(p.get(0), dev);
        }
    }

    void begin(VkCommandBuffer c) {
        try (MemoryStack st = stackPush()) {
            ck(vkResetCommandBuffer(c, 0), "vkResetCommandBuffer");
            ck(vkBeginCommandBuffer(c, VkCommandBufferBeginInfo.calloc(st).sType$Default().flags(VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT)),
                "vkBeginCommandBuffer");
        }
    }

    // an image OpenGL can import, in the general layout
    Img createShared(int w, int h, int format, int usage, VkCommandBuffer c) {
        try (MemoryStack st = stackPush()) {
            Img im = new Img();
            im.w = w;
            im.h = h;
            im.format = format;
            LongBuffer l = st.mallocLong(1);
            VkPhysicalDeviceExternalImageFormatInfo xi = VkPhysicalDeviceExternalImageFormatInfo.calloc(st).sType$Default()
                .handleType(VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_FD_BIT);
            VkPhysicalDeviceImageFormatInfo2 fi = VkPhysicalDeviceImageFormatInfo2.calloc(st).sType$Default().pNext(xi).format(format)
                .type(VK_IMAGE_TYPE_2D).tiling(VK_IMAGE_TILING_OPTIMAL).usage(usage);
            VkExternalImageFormatProperties xp = VkExternalImageFormatProperties.calloc(st).sType$Default();
            VkImageFormatProperties2 fp = VkImageFormatProperties2.calloc(st).sType$Default().pNext(xp);
            ck(vkGetPhysicalDeviceImageFormatProperties2(phys, fi, fp), "shared image format " + format);
            int feat = xp.externalMemoryProperties().externalMemoryFeatures();
            if ((feat & VK_EXTERNAL_MEMORY_FEATURE_EXPORTABLE_BIT) == 0) throw new IllegalStateException("image format " + format + " cannot be shared");
            im.dedicated = (feat & VK_EXTERNAL_MEMORY_FEATURE_DEDICATED_ONLY_BIT) != 0;
            VkImageCreateInfo ci = VkImageCreateInfo.calloc(st).sType$Default().imageType(VK_IMAGE_TYPE_2D).format(format).mipLevels(1)
                .arrayLayers(1).samples(VK_SAMPLE_COUNT_1_BIT).tiling(VK_IMAGE_TILING_OPTIMAL).usage(usage)
                .sharingMode(VK_SHARING_MODE_EXCLUSIVE).initialLayout(VK_IMAGE_LAYOUT_UNDEFINED);
            ci.extent().set(w, h, 1);
            ci.pNext(VkExternalMemoryImageCreateInfo.calloc(st).sType$Default().handleTypes(VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_FD_BIT));
            ck(vkCreateImage(dev, ci, null, l), "vkCreateImage");
            im.img = l.get(0);
            VkMemoryRequirements mr = VkMemoryRequirements.malloc(st);
            vkGetImageMemoryRequirements(dev, im.img, mr);
            VkMemoryAllocateInfo ai = VkMemoryAllocateInfo.calloc(st).sType$Default().allocationSize(mr.size())
                .memoryTypeIndex(findMemType(mr.memoryTypeBits(), DEVICE));
            ai.pNext(VkExportMemoryAllocateInfo.calloc(st).sType$Default().handleTypes(VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_FD_BIT));
            if (im.dedicated) ai.pNext(VkMemoryDedicatedAllocateInfo.calloc(st).sType$Default().image(im.img));
            ck(vkAllocateMemory(dev, ai, null, l), "vkAllocateMemory(image)");
            im.mem = l.get(0);
            im.memSize = mr.size();
            allocated += mr.size();
            ck(vkBindImageMemory(dev, im.img, im.mem, 0), "vkBindImageMemory");
            VkImageViewCreateInfo vi = VkImageViewCreateInfo.calloc(st).sType$Default().image(im.img).viewType(VK_IMAGE_VIEW_TYPE_2D)
                .format(format);
            vi.subresourceRange().set(VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1);
            ck(vkCreateImageView(dev, vi, null, l), "vkCreateImageView");
            im.view = l.get(0);
            VkImageMemoryBarrier.Buffer b = VkImageMemoryBarrier.calloc(1, st).sType$Default().oldLayout(VK_IMAGE_LAYOUT_UNDEFINED)
                .newLayout(VK_IMAGE_LAYOUT_GENERAL).srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                .image(im.img).srcAccessMask(0).dstAccessMask(VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT);
            b.subresourceRange().set(VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1);
            vkCmdPipelineBarrier(c, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0, null, null, b);
            VkClearColorValue cc = VkClearColorValue.calloc(st);
            VkImageSubresourceRange rg = VkImageSubresourceRange.calloc(st).set(VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1);
            vkCmdClearColorImage(c, im.img, VK_IMAGE_LAYOUT_GENERAL, cc, rg);
            return im;
        }
    }

    void destroy(Img im) {
        if (im == null) return;
        vkDestroyImageView(dev, im.view, null);
        vkDestroyImage(dev, im.img, null);
        vkFreeMemory(dev, im.mem, null);
        allocated -= im.memSize;
    }

    int exportFd(Img im) {
        try (MemoryStack st = stackPush()) {
            IntBuffer fd = st.mallocInt(1);
            VkMemoryGetFdInfoKHR gi = VkMemoryGetFdInfoKHR.calloc(st).sType$Default().memory(im.mem)
                .handleType(VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_FD_BIT);
            ck(KHRExternalMemoryFd.vkGetMemoryFdKHR(dev, gi, fd), "vkGetMemoryFdKHR");
            return fd.get(0);
        }
    }

    // ends and submits; wait and signal are semaphores or 0
    void submit(VkCommandBuffer c, long wait, long signal) {
        try (MemoryStack st = stackPush()) {
            ck(vkEndCommandBuffer(c), "vkEndCommandBuffer");
            VkSubmitInfo si = VkSubmitInfo.calloc(st).sType$Default().pCommandBuffers(st.pointers(c));
            if (wait != 0) si.waitSemaphoreCount(1).pWaitSemaphores(st.longs(wait)).pWaitDstStageMask(st.ints(VK_PIPELINE_STAGE_ALL_COMMANDS_BIT));
            if (signal != 0) si.pSignalSemaphores(st.longs(signal));
            ck(vkQueueSubmit(queue, si, fence), "vkQueueSubmit");
        }
    }

    // until what was submitted last is done
    void await() {
        int r = vkWaitForFences(dev, fence, true, 5_000_000_000L);
        if (r != VK_SUCCESS) throw new IllegalStateException("the graphics card did not finish the last trace (VkResult " + r + ")");
        ck(vkResetFences(dev, fence), "vkResetFences");
    }

    void destroyAll() {
        if (dev != null) {
            vkDeviceWaitIdle(dev);
            if (tsPool != 0) vkDestroyQueryPool(dev, tsPool, null);
            if (fence != 0) vkDestroyFence(dev, fence, null);
            if (cmdPool != 0) vkDestroyCommandPool(dev, cmdPool, null);
            vkDestroyDevice(dev, null);
            dev = null;
        }
        if (instance != null) vkDestroyInstance(instance, null);
        instance = null;
        if (memProps != null) memProps.free();
        memProps = null;
    }
}
