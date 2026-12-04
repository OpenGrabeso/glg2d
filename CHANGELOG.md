# Changelog

## 0.13.0

- Added `net.opengrabeso:glg2d-vulkan`, a Graphics2D backend for LWJGL Vulkan.
  It renders into an application-owned Vulkan image view or returns a
  `BufferedImage` from an offscreen render. It supports shapes and strokes,
  text outlines, image transforms and interpolation, complex clipping,
  `AlphaComposite` and optional multisampling.
- Added `VulkanRenderer.renderOverlayToImageView` for drawing over an existing
  scene in a single-sample color attachment while preserving its contents and
  layout.
- Shared shape primitives, tessellator setup, and graphics configuration code
  between Vulkan and the existing OpenGL backends.

Vulkan applications supply LWJGL 3.3.4 and its platform natives, a Vulkan
driver, and a graphics queue from their logical device. The application owns
the swapchain and presentation. Vulkan supports Porter–Duff compositing through
`AlphaComposite`. Java2D's XOR drawing mode, custom `Composite`
implementations, and `copyArea` are outside the Vulkan backend's scope.
See [Vulkan setup and examples](README.md#vulkan-with-lwjgl).
