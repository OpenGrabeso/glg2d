package net.opengrabeso.glg2d.vulkan;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.ArrayDeque;
import java.util.Objects;
import java.util.function.Consumer;

import static org.lwjgl.vulkan.VK10.*;

/**
 * Renders Java2D operations through LWJGL Vulkan 1.0.
 * The application owns the device and graphics queue and must externally synchronize
 * other access to that queue during rendering. Close this renderer before the device.
 * Calls render synchronously. A rendering callback must stay on the calling thread.
 */
public final class VulkanRenderer implements AutoCloseable {
    public static final int COLOR_FORMAT = VK_FORMAT_R8G8B8A8_UNORM;

    private final VkDevice device;
    private final VkQueue queue;
    private final VulkanMemory memory;
    private final int sampleCount;
    private final int maxWidth;
    private final int maxHeight;
    private final long maxStorageBytes;
    private VulkanPipeline pipeline;
    private long commandPool;
    private VkCommandBuffer commandBuffer;
    private long fence;
    private long descriptorPool;
    private long descriptorSet;
    private boolean closed;
    private boolean rendering;
    private final ArrayDeque<OverlayStorage> idleOverlays = new ArrayDeque<>();
    private int outstandingOverlays;

    /**
     * @param queue a graphics queue from the application's logical device
     * @param queueFamilyIndex the family from which the application obtained the queue
     */
    public VulkanRenderer(VkQueue queue, int queueFamilyIndex) {
        this(queue, queueFamilyIndex, VK_SAMPLE_COUNT_1_BIT);
    }

    /**
     * @param queue a graphics queue from the application's logical device
     * @param queueFamilyIndex the family from which the application obtained the queue
     * @param sampleCount one supported {@code VK_SAMPLE_COUNT_*_BIT} for frame-wide multisampling
     */
    public VulkanRenderer(VkQueue queue, int queueFamilyIndex, int sampleCount) {
        this.queue = Objects.requireNonNull(queue, "queue");
        device = queue.getDevice();
        memory = new VulkanMemory(device);
        this.sampleCount = sampleCount;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer familyCount = stack.mallocInt(1);
            vkGetPhysicalDeviceQueueFamilyProperties(device.getPhysicalDevice(), familyCount, null);
            if (queueFamilyIndex < 0 || queueFamilyIndex >= familyCount.get(0)) {
                throw new IllegalArgumentException("Invalid Vulkan queue family index " + queueFamilyIndex);
            }
            VkQueueFamilyProperties.Buffer families = VkQueueFamilyProperties.calloc(familyCount.get(0), stack);
            vkGetPhysicalDeviceQueueFamilyProperties(device.getPhysicalDevice(), familyCount, families);
            if ((families.get(queueFamilyIndex).queueFlags() & VK_QUEUE_GRAPHICS_BIT) == 0) {
                throw new IllegalArgumentException("Vulkan renderer requires a graphics queue family");
            }

            VkPhysicalDeviceProperties properties = VkPhysicalDeviceProperties.calloc(stack);
            vkGetPhysicalDeviceProperties(device.getPhysicalDevice(), properties);
            VkPhysicalDeviceLimits limits = properties.limits();
            maxWidth = Math.min(limits.maxImageDimension2D(),
                    Math.min(limits.maxFramebufferWidth(), limits.maxViewportDimensions(0)));
            maxHeight = Math.min(limits.maxImageDimension2D(),
                    Math.min(limits.maxFramebufferHeight(), limits.maxViewportDimensions(1)));
            maxStorageBytes = Integer.toUnsignedLong(limits.maxStorageBufferRange());

            VkImageFormatProperties imageLimits = VkImageFormatProperties.malloc(stack);
            check(vkGetPhysicalDeviceImageFormatProperties(device.getPhysicalDevice(), COLOR_FORMAT, VK_IMAGE_TYPE_2D,
                    VK_IMAGE_TILING_OPTIMAL, VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT, 0, imageLimits),
                    "query color attachment limits");
            if (Integer.bitCount(sampleCount) != 1 || (imageLimits.sampleCounts() & sampleCount) == 0) {
                throw new IllegalArgumentException("Unsupported Vulkan color attachment sample count " + sampleCount);
            }

            pipeline = new VulkanPipeline(device, COLOR_FORMAT, sampleCount);
            LongBuffer handle = stack.mallocLong(1);
            VkCommandPoolCreateInfo pool = VkCommandPoolCreateInfo.calloc(stack).sType$Default()
                    .queueFamilyIndex(queueFamilyIndex).flags(VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT);
            check(vkCreateCommandPool(device, pool, null, handle), "create command pool");
            commandPool = handle.get(0);
            VkCommandBufferAllocateInfo allocation = VkCommandBufferAllocateInfo.calloc(stack).sType$Default()
                    .commandPool(commandPool).level(VK_COMMAND_BUFFER_LEVEL_PRIMARY).commandBufferCount(1);
            PointerBuffer command = stack.mallocPointer(1);
            check(vkAllocateCommandBuffers(device, allocation, command), "allocate command buffer");
            commandBuffer = new VkCommandBuffer(command.get(0), device);

            check(vkCreateFence(device, VkFenceCreateInfo.calloc(stack).sType$Default(), null, handle), "create fence");
            fence = handle.get(0);

            VkDescriptorPoolSize.Buffer sizes = VkDescriptorPoolSize.calloc(1, stack);
            sizes.get(0).type(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).descriptorCount(1);
            VkDescriptorPoolCreateInfo poolInfo = VkDescriptorPoolCreateInfo.calloc(stack).sType$Default()
                    .maxSets(1).pPoolSizes(sizes);
            check(vkCreateDescriptorPool(device, poolInfo, null, handle), "create descriptor pool");
            descriptorPool = handle.get(0);
            VkDescriptorSetAllocateInfo setInfo = VkDescriptorSetAllocateInfo.calloc(stack).sType$Default()
                    .descriptorPool(descriptorPool).pSetLayouts(stack.longs(pipeline.descriptorLayout));
            check(vkAllocateDescriptorSets(device, setInfo, handle), "allocate descriptor set");
            descriptorSet = handle.get(0);
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    /** Renders to an offscreen color attachment and returns a premultiplied ARGB image. */
    public synchronized BufferedImage render(int width, int height, Color clear,
                                              Consumer<? super VulkanGraphics2D> drawing) {
        return renderFrame(width, height, Objects.requireNonNull(clear, "clear"), drawing, 0);
    }

    /**
     * Renders into an application-owned 2D color image view and waits for completion.
     * The image must be single-sampled, use {@link #COLOR_FORMAT}, have color attachment
     * and transfer-source usage, and be owned by this graphics queue family. The view
     * must cover a single mip level and layer of exactly the supplied dimensions.
     * Finish any prior use before calling. The frame clears the attachment and leaves it
     * in {@code VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL}, with premultiplied RGBA pixels.
     */
    public synchronized void renderToImageView(long imageView, int width, int height, Color clear,
                                               Consumer<? super VulkanGraphics2D> drawing) {
        if (imageView == VK_NULL_HANDLE) throw new IllegalArgumentException("Image view is null");
        renderFrame(width, height, Objects.requireNonNull(clear, "clear"), drawing, imageView);
    }

    /**
     * Draws over the contents of a single-sample application color attachment on the
     * renderer's queue and waits for completion. The view must use {@link #COLOR_FORMAT},
     * cover one mip level and layer, and already be in VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL.
     * The attachment remains in that layout after the call. The caller synchronizes prior use.
     */
    public synchronized void renderOverlayToImageView(long imageView, int width, int height,
                                                       Consumer<? super VulkanGraphics2D> drawing) {
        if (imageView == VK_NULL_HANDLE) throw new IllegalArgumentException("Image view is null");
        if (sampleCount != VK_SAMPLE_COUNT_1_BIT) throw new IllegalStateException("Overlay requires a single-sample renderer");
        renderFrame(width, height, null, drawing, imageView);
    }

    private BufferedImage renderFrame(int width, int height, Color clear,
                                      Consumer<? super VulkanGraphics2D> drawing, long imageView) {
        validateDrawing(width, height, drawing);
        rendering = true;
        try {
            VulkanFrame frame = collectDrawing(width, height, drawing);
            if (imageView != VK_NULL_HANDLE) {
                submitFrame(frame, clear, imageView, VK_NULL_HANDLE, null);
                return null;
            }
            int bytes = Math.multiplyExact(Math.multiplyExact(width, height), Integer.BYTES);
            try (VulkanMemory.Image target = memory.new Image(width, height, COLOR_FORMAT);
                 VulkanMemory.Buffer readback = memory.new Buffer(bytes, VK_BUFFER_USAGE_TRANSFER_DST_BIT)) {
                submitFrame(frame, clear, target.view, target.handle, readback);
                return readImage(readback, width, height);
            }
        } finally {
            rendering = false;
        }
    }

    private void validateDrawing(int width, int height, Consumer<? super VulkanGraphics2D> drawing) {
        if (closed) throw new IllegalStateException("Vulkan renderer is closed");
        if (rendering) throw new IllegalStateException("Vulkan renderer is already rendering");
        if (width <= 0 || height <= 0 || width > maxWidth || height > maxHeight) {
            throw new IllegalArgumentException("Unsupported Vulkan frame dimensions " + width + "x" + height);
        }
        Objects.requireNonNull(drawing, "drawing");
    }

    private static VulkanFrame collectDrawing(int width, int height, Consumer<? super VulkanGraphics2D> drawing) {
        VulkanFrame frame = new VulkanFrame(width, height);
        VulkanGraphics2D graphics = new VulkanGraphics2D(frame);
        try {
            drawing.accept(graphics);
        } finally {
            frame.recording = false;
            graphics.dispose();
        }
        return frame;
    }

    /**
     * Records an overlay into the application's recording command buffer. The application must
     * run the returned cleanup after the submission completes, or after discarding its commands.
     * An empty overlay records nothing and returns null. The before/after callbacks bracket
     * the subpass so the application can arrange its image layout transitions in the same submission.
     */
    public synchronized Runnable recordOverlayToImageView(VkCommandBuffer commands, long imageView,
                                                          int width, int height, Consumer<? super VulkanGraphics2D> drawing,
                                                          Runnable before, Runnable after) {
        validateDrawing(width, height, drawing);
        if (imageView == VK_NULL_HANDLE) throw new IllegalArgumentException("Image view is null");
        if (sampleCount != VK_SAMPLE_COUNT_1_BIT) throw new IllegalStateException("Overlay requires a single-sample renderer");
        if (commands.getDevice() != device) throw new IllegalArgumentException("Overlay command buffer uses a different device");
        Objects.requireNonNull(before, "before");
        Objects.requireNonNull(after, "after");
        rendering = true;
        try {
            VulkanFrame frame = collectDrawing(width, height, drawing);
            if (frame.vertexCount == 0) return null;
            OverlayStorage storage = idleOverlays.pollFirst();
            if (storage == null) storage = new OverlayStorage();
            long framebuffer = 0;
            try (MemoryStack stack = MemoryStack.stackPush()) {
                storage.prepare(frame);
                updateDescriptor(storage.pixels, storage.set, stack);
                VkFramebufferCreateInfo info = VkFramebufferCreateInfo.calloc(stack).sType$Default()
                        .renderPass(pipeline.overlayPass).pAttachments(stack.longs(imageView))
                        .width(width).height(height).layers(1);
                LongBuffer handle = stack.mallocLong(1);
                check(vkCreateFramebuffer(device, info, null, handle), "create recorded overlay framebuffer");
                framebuffer = handle.get(0);
                before.run();
                recordDraws(commands, storage.set, frame, null, pipeline.overlayPass, framebuffer, storage.vertices.handle, stack);
                after.run();
                outstandingOverlays++;
                return new OverlayRelease(storage, framebuffer);
            } catch (RuntimeException | Error failure) {
                if (framebuffer != 0) vkDestroyFramebuffer(device, framebuffer, null);
                storage.close();
                throw failure;
            }
        } finally {
            rendering = false;
        }
    }

    private final class OverlayRelease implements Runnable {
        private OverlayStorage storage;
        private final long framebuffer;

        OverlayRelease(OverlayStorage storage, long framebuffer) {
            this.storage = storage;
            this.framebuffer = framebuffer;
        }
        @Override public void run() {
            synchronized (VulkanRenderer.this) {
                if (storage == null) return;
                vkDestroyFramebuffer(device, framebuffer, null);
                outstandingOverlays--;
                if (idleOverlays.size() < 4) idleOverlays.addLast(storage);
                else storage.close();
                storage = null;
            }
        }
    }

    private final class OverlayStorage implements AutoCloseable {
        long pool;
        long set;
        VulkanMemory.Buffer vertices;
        VulkanMemory.Buffer pixels;

        OverlayStorage() {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                LongBuffer out = stack.mallocLong(1);
                VkDescriptorPoolSize.Buffer sizes = VkDescriptorPoolSize.calloc(1, stack);
                sizes.get(0).type(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).descriptorCount(1);
                VkDescriptorPoolCreateInfo poolInfo = VkDescriptorPoolCreateInfo.calloc(stack).sType$Default()
                        .maxSets(1).pPoolSizes(sizes);
                check(vkCreateDescriptorPool(device, poolInfo, null, out), "create overlay descriptor pool");
                pool = out.get(0);
                VkDescriptorSetAllocateInfo alloc = VkDescriptorSetAllocateInfo.calloc(stack).sType$Default()
                        .descriptorPool(pool).pSetLayouts(stack.longs(pipeline.descriptorLayout));
                check(vkAllocateDescriptorSets(device, alloc, out), "allocate overlay descriptor set");
                set = out.get(0);
            } catch (RuntimeException | Error failure) {
                close();
                throw failure;
            }
        }

        void prepare(VulkanFrame frame) {
            int vertexBytes = Math.multiplyExact(frame.vertexCount, VulkanFrame.FLOATS_PER_VERTEX * Float.BYTES);
            int pixelBytes = Math.multiplyExact(Math.max(1, frame.pixelCount), Integer.BYTES);
            if (pixelBytes > maxStorageBytes) {
                throw new IllegalArgumentException("Overlay raster data exceeds the Vulkan storage buffer range");
            }
            if (vertices == null || vertices.size < vertexBytes) {
                VulkanMemory.Buffer replacement = memory.new Buffer(vertexBytes, VK_BUFFER_USAGE_VERTEX_BUFFER_BIT);
                if (vertices != null) vertices.close();
                vertices = replacement;
            }
            if (pixels == null || pixels.size < pixelBytes) {
                VulkanMemory.Buffer replacement = memory.new Buffer(pixelBytes, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
                if (pixels != null) pixels.close();
                pixels = replacement;
            }
            upload(frame, vertices, pixels);
        }

        @Override public void close() {
            if (pool != 0) vkDestroyDescriptorPool(device, pool, null);
            if (pixels != null) pixels.close();
            if (vertices != null) vertices.close();
        }
    }

    private void submitFrame(VulkanFrame frame, Color clear, long imageView, long image, VulkanMemory.Buffer readback) {
        int vertexBytes = Math.multiplyExact(Math.max(1, frame.vertexCount), VulkanFrame.FLOATS_PER_VERTEX * Float.BYTES);
        int pixelBytes = Math.multiplyExact(Math.max(1, frame.pixelCount), Integer.BYTES);
        if (pixelBytes > maxStorageBytes) {
            throw new IllegalArgumentException("Frame raster data exceeds the Vulkan storage buffer range");
        }
        int width = frame.bounds.width;
        int height = frame.bounds.height;
        try (MemoryStack stack = MemoryStack.stackPush();
             VulkanMemory.Image multisampling = sampleCount == VK_SAMPLE_COUNT_1_BIT ? null :
                     memory.new Image(width, height, COLOR_FORMAT, sampleCount, VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT);
             VulkanMemory.Buffer vertices = memory.new Buffer(vertexBytes, VK_BUFFER_USAGE_VERTEX_BUFFER_BIT);
             VulkanMemory.Buffer pixels = memory.new Buffer(pixelBytes, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT)) {
            upload(frame, vertices, pixels);
            updateDescriptor(pixels, descriptorSet, stack);
            LongBuffer attachments = multisampling == null ? stack.longs(imageView) :
                    stack.longs(multisampling.view, imageView);
            long renderPass = clear == null ? pipeline.overlayPass : pipeline.renderPass;
            VkFramebufferCreateInfo info = VkFramebufferCreateInfo.calloc(stack).sType$Default()
                    .renderPass(renderPass).pAttachments(attachments)
                    .width(width).height(height).layers(1);
            LongBuffer handle = stack.mallocLong(1);
            check(vkCreateFramebuffer(device, info, null, handle), "create framebuffer");
            long framebuffer = handle.get(0);
            try {
                check(vkResetCommandBuffer(commandBuffer, 0), "reset command buffer");
                VkCommandBufferBeginInfo begin = VkCommandBufferBeginInfo.calloc(stack).sType$Default()
                        .flags(VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT);
                check(vkBeginCommandBuffer(commandBuffer, begin), "begin command buffer");
                recordDraws(commandBuffer, descriptorSet, frame, clear, renderPass, framebuffer, vertices.handle, stack);
                if (readback != null) recordReadback(image, readback, width, height, stack);
                check(vkEndCommandBuffer(commandBuffer), "end command buffer");
                check(vkResetFences(device, fence), "reset fence");
                VkSubmitInfo submit = VkSubmitInfo.calloc(stack).sType$Default()
                        .pCommandBuffers(stack.pointers(commandBuffer.address()));
                check(vkQueueSubmit(queue, submit, fence), "submit frame");
                check(vkWaitForFences(device, fence, true, -1L), "wait for frame");
            } finally {
                vkDestroyFramebuffer(device, framebuffer, null);
            }
        }
    }

    private void upload(VulkanFrame frame, VulkanMemory.Buffer vertices, VulkanMemory.Buffer pixels) {
        FloatBuffer vertexData = vertices.map().asFloatBuffer();
        try {
            IntBuffer pixelData = pixels.map().asIntBuffer();
            try {
                for (VulkanFrame.Draw draw : frame.draws) {
                    for (float[] batch : draw.vertices) vertexData.put(batch);
                    if (draw.source != null) {
                        for (int argb : draw.source.pixels) pixelData.put(VulkanFrame.premultipliedRgba(argb));
                    }
                }
            } finally {
                pixels.unmap();
            }
        } finally {
            vertices.unmap();
        }
    }

    private void updateDescriptor(VulkanMemory.Buffer pixels, long descriptorSet, MemoryStack stack) {
        VkDescriptorBufferInfo.Buffer bufferInfo = VkDescriptorBufferInfo.calloc(1, stack);
        bufferInfo.get(0).buffer(pixels.handle).range(pixels.size);
        VkWriteDescriptorSet.Buffer write = VkWriteDescriptorSet.calloc(1, stack);
        write.get(0).sType$Default().dstSet(descriptorSet).dstBinding(0).descriptorCount(1)
                .descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).pBufferInfo(bufferInfo);
        vkUpdateDescriptorSets(device, write, null);
    }

    private void recordDraws(VkCommandBuffer commandBuffer, long descriptorSet, VulkanFrame frame, Color clear,
                             long renderPass, long framebuffer, long vertexBuffer, MemoryStack stack) {
        int width = frame.bounds.width;
        int height = frame.bounds.height;
        VkRenderPassBeginInfo pass = VkRenderPassBeginInfo.calloc(stack).sType$Default()
                .renderPass(renderPass).framebuffer(framebuffer)
                .renderArea(area -> area.extent(extent -> extent.set(width, height)));
        if (clear != null) {
            float alpha = clear.getAlpha() / 255f;
            VkClearValue.Buffer values = VkClearValue.calloc(1, stack);
            values.get(0).color().float32(0, clear.getRed() / 255f * alpha)
                    .float32(1, clear.getGreen() / 255f * alpha)
                    .float32(2, clear.getBlue() / 255f * alpha).float32(3, alpha);
            pass.pClearValues(values);
        }
        vkCmdBeginRenderPass(commandBuffer, pass, VK_SUBPASS_CONTENTS_INLINE);
        VkViewport.Buffer viewport = VkViewport.calloc(1, stack);
        viewport.get(0).width(width).height(height).maxDepth(1);
        VkRect2D.Buffer scissor = VkRect2D.calloc(1, stack);
        scissor.get(0).extent().set(width, height);
        vkCmdSetViewport(commandBuffer, 0, viewport);
        vkCmdSetScissor(commandBuffer, 0, scissor);
        vkCmdBindVertexBuffers(commandBuffer, 0, stack.longs(vertexBuffer), stack.longs(0));
        vkCmdBindDescriptorSets(commandBuffer, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline.layout, 0,
                stack.longs(descriptorSet), null);

        ByteBuffer constants = stack.malloc(VulkanPipeline.CONSTANT_BYTES);
        constants.putFloat(0, width).putFloat(4, height);
        int firstVertex = 0;
        int previousRule = 0;
        for (VulkanFrame.Draw draw : frame.draws) {
            int rule = draw.composite instanceof java.awt.AlphaComposite
                    ? ((java.awt.AlphaComposite) draw.composite).getRule() : VulkanPipeline.MULTIPLY;
            if (rule != previousRule) {
                vkCmdBindPipeline(commandBuffer, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline.forComposite(rule));
                previousRule = rule;
            }
            float alpha = draw.composite instanceof java.awt.AlphaComposite
                    ? ((java.awt.AlphaComposite) draw.composite).getAlpha() : 1f;
            constants.putInt(8, draw.color).putFloat(12, alpha).putInt(16, draw.pixelOffset);
            VulkanFrame.RasterSource source = draw.source;
            constants.putInt(20, source == null ? 0 : source.width).putInt(24, source == null ? 0 : source.height)
                    .putInt(28, source == null ? 0 : source.interpolation);
            vkCmdPushConstants(commandBuffer, pipeline.layout, VulkanPipeline.SHADER_STAGES, 0, constants);
            vkCmdDraw(commandBuffer, draw.vertexCount, 1, firstVertex, 0);
            firstVertex += draw.vertexCount;
        }
        vkCmdEndRenderPass(commandBuffer);
    }

    private void recordReadback(long image, VulkanMemory.Buffer readback, int width, int height, MemoryStack stack) {
        VkBufferImageCopy.Buffer regions = VkBufferImageCopy.calloc(1, stack);
        regions.get(0).imageSubresource(s -> s.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1))
                .imageExtent(e -> e.set(width, height, 1));
        vkCmdCopyImageToBuffer(commandBuffer, image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, readback.handle, regions);
        VkBufferMemoryBarrier.Buffer barrier = VkBufferMemoryBarrier.calloc(1, stack);
        barrier.get(0).sType$Default().srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT).dstAccessMask(VK_ACCESS_HOST_READ_BIT)
                .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                .buffer(readback.handle).size(readback.size);
        vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_HOST_BIT,
                0, null, barrier, null);
    }

    private BufferedImage readImage(VulkanMemory.Buffer buffer, int width, int height) {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB_PRE);
        int[] pixels = ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
        ByteBuffer rgba = buffer.map();
        try {
            for (int i = 0; i < pixels.length; i++) {
                int r = rgba.get() & 255;
                int g = rgba.get() & 255;
                int b = rgba.get() & 255;
                int a = rgba.get() & 255;
                pixels[i] = a << 24 | r << 16 | g << 8 | b;
            }
        } finally {
            buffer.unmap();
        }
        return image;
    }

    static void check(int result, String operation) {
        if (result != VK_SUCCESS) throw new IllegalStateException("Could not " + operation + " (VkResult " + result + ")");
    }

    @Override
    public synchronized void close() {
        if (closed) return;
        if (rendering || outstandingOverlays != 0) throw new IllegalStateException("Cannot close while rendering");
        closed = true;
        for (OverlayStorage storage : idleOverlays) storage.close();
        idleOverlays.clear();
        vkDestroyCommandPool(device, commandPool, null);
        vkDestroyFence(device, fence, null);
        vkDestroyDescriptorPool(device, descriptorPool, null);
        if (pipeline != null) pipeline.close();
    }
}
