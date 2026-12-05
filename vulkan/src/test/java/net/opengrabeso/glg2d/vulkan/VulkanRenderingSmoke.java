package net.opengrabeso.glg2d.vulkan;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.awt.*;
import java.awt.geom.Area;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.nio.IntBuffer;
import java.util.function.Consumer;

import static org.lwjgl.vulkan.VK10.*;

/** Runs without a window system. Requires an installed Vulkan driver and LWJGL natives. */
public final class VulkanRenderingSmoke {
    private static final Color TRANSPARENT = new Color(0, true);

    public static void main(String[] args) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkApplicationInfo app = VkApplicationInfo.calloc(stack).sType$Default().apiVersion(VK_API_VERSION_1_0);
            VkInstanceCreateInfo create = VkInstanceCreateInfo.calloc(stack).sType$Default().pApplicationInfo(app);
            PointerBuffer out = stack.mallocPointer(1);
            VulkanRenderer.check(vkCreateInstance(create, null, out), "create smoke-test instance");
            VkInstance instance = new VkInstance(out.get(0), create);
            try {
                testInstance(instance, stack);
            } finally {
                vkDestroyInstance(instance, null);
            }
        }
        System.out.println("Vulkan rendering smoke passed");
    }

    private static void testInstance(VkInstance instance, MemoryStack stack) {
        IntBuffer count = stack.mallocInt(1);
        VulkanRenderer.check(vkEnumeratePhysicalDevices(instance, count, null), "count physical devices");
        if (count.get(0) == 0) throw new AssertionError("No Vulkan devices found");
        PointerBuffer devices = stack.mallocPointer(count.get(0));
        VulkanRenderer.check(vkEnumeratePhysicalDevices(instance, count, devices), "enumerate physical devices");
        for (int i = 0; i < count.get(0); i++) {
            VkPhysicalDevice physicalDevice = new VkPhysicalDevice(devices.get(i), instance);
            IntBuffer familyCount = stack.mallocInt(1);
            vkGetPhysicalDeviceQueueFamilyProperties(physicalDevice, familyCount, null);
            VkQueueFamilyProperties.Buffer families = VkQueueFamilyProperties.malloc(familyCount.get(0), stack);
            vkGetPhysicalDeviceQueueFamilyProperties(physicalDevice, familyCount, families);
            for (int family = 0; family < familyCount.get(0); family++) {
                if ((families.get(family).queueFlags() & VK_QUEUE_GRAPHICS_BIT) != 0) {
                    testDevice(physicalDevice, family, stack);
                    return;
                }
            }
        }
        throw new AssertionError("No Vulkan graphics queue found");
    }

    private static void testDevice(VkPhysicalDevice physicalDevice, int family, MemoryStack stack) {
        VkDeviceQueueCreateInfo.Buffer queues = VkDeviceQueueCreateInfo.calloc(1, stack);
        queues.get(0).sType$Default().queueFamilyIndex(family).pQueuePriorities(stack.floats(1));
        VkDeviceCreateInfo create = VkDeviceCreateInfo.calloc(stack).sType$Default().pQueueCreateInfos(queues);
        PointerBuffer out = stack.mallocPointer(1);
        VulkanRenderer.check(vkCreateDevice(physicalDevice, create, null, out), "create smoke-test device");
        VkDevice device = new VkDevice(out.get(0), physicalDevice, create);
        try {
            vkGetDeviceQueue(device, family, 0, out);
            VkQueue queue = new VkQueue(out.get(0), device);
            try (VulkanRenderer renderer = new VulkanRenderer(queue, family)) {
                testDrawing(renderer);
                testGlyphCoverage(renderer);
                testInterpolation(renderer);
                testComposites(renderer);
                testMultiply(renderer);
                testRecovery(renderer);
                testOverlay(renderer, queue, family, stack);
                try (VulkanMemory.Image image = new VulkanMemory(device).new Image(8, 8, VulkanRenderer.COLOR_FORMAT)) {
                    renderer.renderToImageView(image.view, 8, 8, Color.WHITE, g -> g.drawOval(1, 1, 6, 6));
                    renderer.renderToImageView(image.view, 8, 8, Color.BLACK, g -> g.fillRect(1, 1, 4, 4));
                }
            }
            VkImageFormatProperties limits = VkImageFormatProperties.malloc(stack);
            VulkanRenderer.check(vkGetPhysicalDeviceImageFormatProperties(physicalDevice, VulkanRenderer.COLOR_FORMAT,
                    VK_IMAGE_TYPE_2D, VK_IMAGE_TILING_OPTIMAL, VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT, 0, limits),
                    "query smoke-test format");
            if ((limits.sampleCounts() & VK_SAMPLE_COUNT_4_BIT) != 0) {
                try (VulkanRenderer renderer = new VulkanRenderer(queue, family, VK_SAMPLE_COUNT_4_BIT)) {
                    testMultisampling(renderer);
                }
            }
        } finally {
            vkDestroyDevice(device, null);
        }
    }

    private static void testOverlay(VulkanRenderer renderer, VkQueue queue, int family, MemoryStack stack) {
        VkDevice device = queue.getDevice();
        VulkanMemory memory = new VulkanMemory(device);
        try (VulkanMemory.Image image = memory.new Image(8, 4, VulkanRenderer.COLOR_FORMAT);
             VulkanMemory.Buffer pixels = memory.new Buffer(8 * 4 * 4, VK_BUFFER_USAGE_TRANSFER_DST_BIT)) {
            renderer.renderToImageView(image.view, 8, 4, Color.BLUE, g -> {});
            java.nio.LongBuffer pool = stack.mallocLong(1);
            VulkanRenderer.check(vkCreateCommandPool(device, VkCommandPoolCreateInfo.calloc(stack).sType$Default()
                    .queueFamilyIndex(family).flags(VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT), null, pool), "create overlay test pool");
            try {
                PointerBuffer pointer = stack.mallocPointer(1);
                VulkanRenderer.check(vkAllocateCommandBuffers(device, VkCommandBufferAllocateInfo.calloc(stack)
                        .sType$Default().commandPool(pool.get(0)).level(VK_COMMAND_BUFFER_LEVEL_PRIMARY)
                        .commandBufferCount(1), pointer), "allocate overlay test command buffer");
                VkCommandBuffer cmd = new VkCommandBuffer(pointer.get(0), device);
                VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, stack);
                barrier.get(0).sType$Default().image(image.handle)
                        .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                        .subresourceRange(range -> range.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).levelCount(1).layerCount(1));
                VkCommandBufferBeginInfo begin = VkCommandBufferBeginInfo.calloc(stack).sType$Default();
                VulkanRenderer.check(vkBeginCommandBuffer(cmd, begin), "begin overlay test setup");
                barrier.get(0).oldLayout(VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL).newLayout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL)
                        .srcAccessMask(VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT)
                        .dstAccessMask(VK_ACCESS_COLOR_ATTACHMENT_READ_BIT | VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT);
                vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT, VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT,
                        0, null, null, barrier);
                submitTest(queue, cmd, pointer, stack);

                BufferedImage icon = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
                icon.setRGB(0, 0, 0x80ff0000);
                renderer.renderOverlayToImageView(image.view, 8, 4, g -> g.drawImage(icon, 2, 1, 4, 2, null));

                VulkanRenderer.check(vkResetCommandBuffer(cmd, 0), "reset overlay test command buffer");
                VulkanRenderer.check(vkBeginCommandBuffer(cmd, begin), "begin overlay test readback");
                barrier.get(0).oldLayout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL).newLayout(VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL)
                        .srcAccessMask(VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT).dstAccessMask(VK_ACCESS_TRANSFER_READ_BIT);
                vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT,
                        0, null, null, barrier);
                VkBufferImageCopy.Buffer regions = VkBufferImageCopy.calloc(1, stack);
                regions.get(0).imageSubresource(layer -> layer.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1))
                        .imageExtent(extent -> extent.set(8, 4, 1));
                vkCmdCopyImageToBuffer(cmd, image.handle, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, pixels.handle, regions);
                VkMemoryBarrier.Buffer hostBarrier = VkMemoryBarrier.calloc(1, stack);
                hostBarrier.get(0).sType$Default().srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT).dstAccessMask(VK_ACCESS_HOST_READ_BIT);
                vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_HOST_BIT, 0, hostBarrier, null, null);
                submitTest(queue, cmd, pointer, stack);
                java.nio.ByteBuffer data = pixels.map();
                try {
                    for (int y = 0; y < 4; y++) for (int x = 0; x < 8; x++) {
                        boolean inside = x >= 2 && x < 6 && y >= 1 && y < 3;
                        int red = data.get() & 255, green = data.get() & 255, blue = data.get() & 255, alpha = data.get() & 255;
                        if (red != (inside ? 128 : 0) || green != 0 || blue != (inside ? 127 : 255) || alpha != 255) {
                            throw new AssertionError("Overlay pixel mismatch at " + x + "," + y);
                        }
                    }
                } finally {
                    pixels.unmap();
                }
            } finally {
                vkDestroyCommandPool(device, pool.get(0), null);
            }
        }
    }

    private static void submitTest(VkQueue queue, VkCommandBuffer cmd, PointerBuffer pointer, MemoryStack stack) {
        VulkanRenderer.check(vkEndCommandBuffer(cmd), "end overlay test command buffer");
        VulkanRenderer.check(vkQueueSubmit(queue, VkSubmitInfo.calloc(stack).sType$Default().pCommandBuffers(pointer),
                VK_NULL_HANDLE), "submit overlay test command buffer");
        VulkanRenderer.check(vkQueueWaitIdle(queue), "wait for overlay test queue");
    }

    private static void testGlyphCoverage(VulkanRenderer renderer) {
        Consumer<Graphics2D> text = g -> {
            g.translate(7.5, 2.25);
            g.scale(1.15, 0.9);
            g.setClip(8, 2, 102, 30);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
            g.setComposite(AlphaComposite.SrcOver.derive(0.7f));
            g.setPaint(new GradientPaint(0, 0, Color.WHITE, 112, 0, Color.YELLOW));
            g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 22));
            g.drawString("Příběh Vulkan", 1.25f, 27.5f);
        };
        BufferedImage expected = new BufferedImage(160, 42, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = expected.createGraphics();
        try { text.accept(g); } finally { g.dispose(); }
        BufferedImage actual = renderer.render(160, 42, TRANSPARENT, text);
        int antialiased = 0, nontransparent = 0, off = 0;
        for (int y = 0; y < 42; y++) for (int x = 0; x < 160; x++) {
            int alpha = actual.getRGB(x, y) >>> 24;
            int reference = expected.getRGB(x, y) >>> 24;
            if (Math.abs(alpha - reference) > 3) off++;
            if (alpha > 0) nontransparent++;
            if (alpha > 5 && alpha < 160) antialiased++;
        }
        // Fractional clip boundaries can round to adjacent device pixels.
        if (antialiased < 60 || nontransparent < 250 || off > 30)
            throw new AssertionError("Glyph coverage: antialiased=" + antialiased +
                    ", visible=" + nontransparent + ", different=" + off);
    }

    private static void testDrawing(VulkanRenderer renderer) {
        BufferedImage texture = new BufferedImage(2, 1, BufferedImage.TYPE_INT_ARGB);
        texture.setRGB(0, 0, Color.RED.getRGB());
        texture.setRGB(1, 0, Color.BLUE.getRGB());
        BufferedImage actual = renderer.render(80, 48, Color.WHITE, graphics -> {
            if (!graphics.getDeviceConfiguration().getBounds().equals(new Rectangle(80, 48))) {
                throw new AssertionError("Unexpected device bounds");
            }
            graphics.setColor(Color.BLACK);
            graphics.fillRect(2, 2, 10, 5);
            Graphics2D child = (Graphics2D) graphics.create();
            try {
                child.translate(14, 2);
                Area clip = new Area(new Rectangle2D.Double(0, 0, 16, 16));
                clip.subtract(new Area(new Ellipse2D.Double(4, 4, 8, 8)));
                child.setClip(clip);
                child.translate(1, 1);
                child.setColor(Color.GREEN);
                child.fillRect(0, 0, 20, 20);
            } finally {
                child.dispose();
            }
            graphics.fillRect(32, 2, 5, 5);
            graphics.setPaint(new GradientPaint(2, 20, Color.RED, 22, 20, Color.BLUE));
            graphics.fillRect(2, 20, 20, 8);
            graphics.drawImage(texture, 42, 2, 62, 12, 2, 0, 0, 1, null);
            graphics.setColor(Color.BLACK);
            graphics.setStroke(new BasicStroke(3));
            graphics.drawLine(4, 36, 18, 36);
            graphics.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 20));
            graphics.drawString("Hi", 43, 35);
        });
        expect(actual, 3, 3, Color.BLACK.getRGB(), 0);
        expect(actual, 16, 5, Color.GREEN.getRGB(), 0);
        expect(actual, 22, 10, Color.WHITE.getRGB(), 0);
        expect(actual, 33, 3, Color.BLACK.getRGB(), 0);
        expect(actual, 48, 6, Color.BLUE.getRGB(), 0);
        expect(actual, 57, 6, Color.RED.getRGB(), 0);
        expect(actual, 8, 36, Color.BLACK.getRGB(), 0);
        if (new Color(actual.getRGB(3, 23)).getRed() < 200 || new Color(actual.getRGB(20, 23)).getBlue() < 200) {
            throw new AssertionError("Gradient endpoint colors are missing");
        }
        int textPixels = 0;
        for (int y = 16; y < 36; y++) {
            for (int x = 43; x < 68; x++) {
                if (actual.getRGB(x, y) == Color.BLACK.getRGB()) textPixels++;
            }
        }
        if (textPixels < 20) throw new AssertionError("Glyphs are missing");
    }

    private static void testInterpolation(VulkanRenderer renderer) {
        BufferedImage texture = new BufferedImage(2, 1, BufferedImage.TYPE_INT_ARGB);
        texture.setRGB(0, 0, Color.RED.getRGB());
        texture.setRGB(1, 0, 0x0000ff00);
        for (Object filter : new Object[] {RenderingHints.VALUE_INTERPOLATION_BILINEAR,
                RenderingHints.VALUE_INTERPOLATION_BICUBIC}) {
            BufferedImage image = renderer.render(5, 3, TRANSPARENT, g -> {
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, filter);
                g.drawImage(texture, 0, 0, 5, 3, null);
            });
            expect(image, 0, 1, Color.RED.getRGB(), 0);
            expect(image, 2, 1, 0x80ff0000, 1);
            expect(image, 4, 1, 0, 0);
        }
    }

    public static final class MultiplyComposite implements Composite {
        public String getBlendMode() { return "multiply"; }
        public CompositeContext createContext(java.awt.image.ColorModel src, java.awt.image.ColorModel dst,
                                              RenderingHints hints) { throw new UnsupportedOperationException(); }
    }

    private static void testMultiply(VulkanRenderer renderer) {
        BufferedImage actual = renderer.render(4, 4, new Color(200, 120, 100), g -> {
            g.setComposite(new MultiplyComposite());
            g.setColor(new Color(128, 128, 64));
            g.fillRect(0, 0, 4, 4);
        });
        expectPixel(actual.getRGB(1, 1), 0xff643c19, 1, "multiply");

        Consumer<Graphics2D> text = g -> {
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
            g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 16));
            g.setColor(Color.BLACK);
            g.drawString("Multiply", 3.25f, 20.5f);
        };
        Color background = new Color(200, 120, 100);
        // Black with partial coverage blends identically in Multiply and SrcOver on an opaque background.
        BufferedImage reference = renderer.render(80, 30, background, text);
        BufferedImage multiply = renderer.render(80, 30, background, g -> {
            g.setComposite(new MultiplyComposite());
            text.accept(g);
        });
        for (int y = 0; y < reference.getHeight(); y++) {
            for (int x = 0; x < reference.getWidth(); x++) {
                expectPixel(multiply.getRGB(x, y), reference.getRGB(x, y), 1, "multiply glyph coverage");
            }
        }
    }

    private static void testComposites(VulkanRenderer renderer) {
        for (int rule = AlphaComposite.CLEAR; rule <= AlphaComposite.XOR; rule++) {
            AlphaComposite composite = AlphaComposite.getInstance(rule, 0.7f);
            Consumer<Graphics2D> scene = g -> {
                g.setColor(new Color(80, 40, 200, 190));
                g.fillRect(0, 0, 4, 4);
                g.setColor(new Color(200, 120, 10, 120));
                g.setComposite(composite);
                g.fillRect(1, 1, 2, 2);
            };
            BufferedImage reference = new BufferedImage(4, 4, BufferedImage.TYPE_INT_ARGB_PRE);
            Graphics2D graphics = reference.createGraphics();
            try {
                scene.accept(graphics);
            } finally {
                graphics.dispose();
            }
            BufferedImage actual = renderer.render(4, 4, TRANSPARENT, scene);
            int[] actualPixels = ((DataBufferInt) actual.getRaster().getDataBuffer()).getData();
            int[] referencePixels = ((DataBufferInt) reference.getRaster().getDataBuffer()).getData();
            expectPixel(actualPixels[0], referencePixels[0], 2, "composite " + rule + " backdrop");
            expectPixel(actualPixels[5], referencePixels[5], 2, "composite " + rule);
        }
    }

    private static void testMultisampling(VulkanRenderer renderer) {
        BufferedImage image = renderer.render(8, 8, Color.WHITE, g -> {
            g.setColor(Color.BLACK);
            g.fill(new Rectangle2D.Double(1.5, 1, 4, 6));
        });
        expect(image, 0, 4, Color.WHITE.getRGB(), 0);
        expect(image, 1, 4, new Color(128, 128, 128).getRGB(), 1);
        expect(image, 2, 4, Color.BLACK.getRGB(), 0);
    }

    private static void testRecovery(VulkanRenderer renderer) {
        RuntimeException marker = new RuntimeException("callback failure");
        try {
            renderer.render(4, 4, TRANSPARENT, g -> { throw marker; });
            throw new AssertionError("Expected callback failure");
        } catch (RuntimeException failure) {
            if (failure != marker) throw failure;
        }
        BufferedImage blank = renderer.render(17, 7, Color.CYAN, g -> {});
        expect(blank, 16, 6, Color.CYAN.getRGB(), 0);
    }

    private static void expect(BufferedImage image, int x, int y, int expected, int tolerance) {
        expectPixel(image.getRGB(x, y), expected, tolerance, "pixel (" + x + ", " + y + ")");
    }

    private static void expectPixel(int actual, int expected, int tolerance, String location) {
        for (int shift = 0; shift < 32; shift += 8) {
            if (Math.abs((actual >>> shift & 255) - (expected >>> shift & 255)) > tolerance) {
                throw new AssertionError(String.format("%s expected %08x, got %08x", location, expected, actual));
            }
        }
    }
}
