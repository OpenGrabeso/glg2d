package net.opengrabeso.glg2d.vulkan;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.*;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;

import static org.lwjgl.vulkan.VK10.*;

final class VulkanMemory {
    private final VkDevice device;
    private final int[] memoryFlags;

    VulkanMemory(VkDevice device) {
        this.device = device;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPhysicalDeviceMemoryProperties properties = VkPhysicalDeviceMemoryProperties.calloc(stack);
            vkGetPhysicalDeviceMemoryProperties(device.getPhysicalDevice(), properties);
            memoryFlags = new int[properties.memoryTypeCount()];
            for (int i = 0; i < memoryFlags.length; i++) memoryFlags[i] = properties.memoryTypes(i).propertyFlags();
        }
    }

    private long allocate(VkMemoryRequirements requirements, int flags, MemoryStack stack) {
        int type = 0;
        while (type < memoryFlags.length) {
            if ((requirements.memoryTypeBits() & (1 << type)) != 0 && (memoryFlags[type] & flags) == flags) break;
            type++;
        }
        if (type == memoryFlags.length) throw new IllegalStateException("No compatible Vulkan memory type");
        VkMemoryAllocateInfo info = VkMemoryAllocateInfo.calloc(stack).sType$Default()
                .allocationSize(requirements.size()).memoryTypeIndex(type);
        LongBuffer result = stack.mallocLong(1);
        VulkanRenderer.check(vkAllocateMemory(device, info, null, result), "allocate device memory");
        return result.get(0);
    }

    final class Buffer implements AutoCloseable {
        final int size;
        long handle;
        private long memory;

        Buffer(int size, int usage) {
            this.size = size;
            try (MemoryStack stack = MemoryStack.stackPush()) {
                LongBuffer result = stack.mallocLong(1);
                VkBufferCreateInfo info = VkBufferCreateInfo.calloc(stack).sType$Default().size(size)
                        .usage(usage).sharingMode(VK_SHARING_MODE_EXCLUSIVE);
                VulkanRenderer.check(vkCreateBuffer(device, info, null, result), "create buffer");
                handle = result.get(0);
                VkMemoryRequirements requirements = VkMemoryRequirements.malloc(stack);
                vkGetBufferMemoryRequirements(device, handle, requirements);
                memory = allocate(requirements, VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT |
                        VK_MEMORY_PROPERTY_HOST_COHERENT_BIT, stack);
                VulkanRenderer.check(vkBindBufferMemory(device, handle, memory, 0), "bind buffer memory");
            } catch (RuntimeException | Error failure) {
                close();
                throw failure;
            }
        }

        ByteBuffer map() {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                PointerBuffer pointer = stack.mallocPointer(1);
                VulkanRenderer.check(vkMapMemory(device, memory, 0, size, 0, pointer), "map buffer");
                return MemoryUtil.memByteBuffer(pointer.get(0), size);
            }
        }

        void unmap() {
            vkUnmapMemory(device, memory);
        }

        @Override
        public void close() {
            vkDestroyBuffer(device, handle, null);
            vkFreeMemory(device, memory, null);
        }
    }

    final class Image implements AutoCloseable {
        long handle;
        long view;
        private long memory;

        Image(int width, int height, int format) {
            this(width, height, format, VK_SAMPLE_COUNT_1_BIT,
                    VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT);
        }

        Image(int width, int height, int format, int samples, int usage) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                LongBuffer result = stack.mallocLong(1);
                VkImageCreateInfo info = VkImageCreateInfo.calloc(stack).sType$Default()
                        .imageType(VK_IMAGE_TYPE_2D).format(format).extent(e -> e.set(width, height, 1))
                        .mipLevels(1).arrayLayers(1).samples(samples).tiling(VK_IMAGE_TILING_OPTIMAL)
                        .usage(usage)
                        .sharingMode(VK_SHARING_MODE_EXCLUSIVE).initialLayout(VK_IMAGE_LAYOUT_UNDEFINED);
                VulkanRenderer.check(vkCreateImage(device, info, null, result), "create offscreen image");
                handle = result.get(0);
                VkMemoryRequirements requirements = VkMemoryRequirements.malloc(stack);
                vkGetImageMemoryRequirements(device, handle, requirements);
                memory = allocate(requirements, VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT, stack);
                VulkanRenderer.check(vkBindImageMemory(device, handle, memory, 0), "bind image memory");

                VkImageViewCreateInfo viewInfo = VkImageViewCreateInfo.calloc(stack).sType$Default().image(handle)
                        .viewType(VK_IMAGE_VIEW_TYPE_2D).format(format).subresourceRange(range -> range
                                .aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).levelCount(1).layerCount(1));
                VulkanRenderer.check(vkCreateImageView(device, viewInfo, null, result), "create offscreen image view");
                view = result.get(0);
            } catch (RuntimeException | Error failure) {
                close();
                throw failure;
            }
        }

        @Override
        public void close() {
            vkDestroyImageView(device, view, null);
            vkDestroyImage(device, handle, null);
            vkFreeMemory(device, memory, null);
        }
    }
}
