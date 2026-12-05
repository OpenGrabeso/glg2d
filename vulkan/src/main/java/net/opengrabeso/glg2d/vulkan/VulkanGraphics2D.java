package net.opengrabeso.glg2d.vulkan;

import net.opengrabeso.glg2d.impl.AbstractGraphics2D;
import net.opengrabeso.glg2d.impl.AbstractColorHelper;
import net.opengrabeso.glg2d.impl.AbstractShapePainter;
import net.opengrabeso.glg2d.impl.ShapePainter;

import java.awt.*;
import java.awt.font.FontRenderContext;
import java.awt.font.GlyphVector;
import java.awt.font.TextLayout;
import java.awt.geom.AffineTransform;
import java.awt.geom.Area;
import java.awt.geom.NoninvertibleTransformException;
import java.awt.geom.Rectangle2D;
import java.awt.image.*;
import java.awt.image.renderable.RenderableImage;
import java.awt.image.renderable.RenderContext;
import java.text.AttributedCharacterIterator;
import java.util.Map;

/** Graphics2D recording context supplied by {@link VulkanRenderer} for one frame. */
public final class VulkanGraphics2D extends AbstractGraphics2D {
    private final VulkanFrame frame;
    // Use Java2D for Graphics2D state semantics and font metrics. Drawing is recorded separately.
    private final Graphics2D state;
    private Area deviceClip;
    private boolean disposed;
    private final ShapePainter shapes = new AbstractShapePainter() {
        @Override
        public void draw(Shape shape) {
            VulkanGraphics2D.this.fill(getStroke().createStrokedShape(shape));
        }

        @Override
        protected void fill(Shape shape, boolean convex) {
            paintShape(shape, getPaint(), getComposite());
        }
    };

    VulkanGraphics2D(VulkanFrame frame) {
        this(frame, new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB_PRE).createGraphics(), null);
    }

    private VulkanGraphics2D(VulkanFrame frame, Graphics2D state, Area deviceClip) {
        this.frame = frame;
        this.state = state;
        this.deviceClip = deviceClip;
    }

    private void checkRecording() {
        if (disposed || !frame.recording) throw new IllegalStateException("Graphics2D is outside its Vulkan frame");
    }

    @Override
    public VulkanGraphics2D create() {
        checkRecording();
        return new VulkanGraphics2D(frame, (Graphics2D) state.create(), deviceClip);
    }

    @Override
    public void dispose() {
        if (!disposed) {
            disposed = true;
            state.dispose();
        }
    }

    @Override
    protected ShapePainter getShapePainter() {
        return shapes;
    }

    private void paintShape(Shape shape, Paint paint, Composite composite) {
        checkRecording();
        AffineTransform transform = getTransform();
        Area visible = frame.visibleArea(transform.createTransformedShape(shape), deviceClip);
        if (visible.isEmpty()) return;
        if (paint instanceof Color) {
            frame.add(visible, composite, ((Color) paint).getRGB(), null, null);
            return;
        }

        // PaintContext supplies color samples in device coordinates. The Vulkan pipeline
        // applies those samples only to the triangles of the clipped geometry.
        Rectangle bounds = visible.getBounds();
        PaintContext context = paint.createContext(ColorModel.getRGBdefault(), bounds,
                shape.getBounds2D(), transform, getRenderingHints());
        try {
            Raster raster = context.getRaster(bounds.x, bounds.y, bounds.width, bounds.height);
            ColorModel model = context.getColorModel();
            int[] pixels = new int[Math.multiplyExact(bounds.width, bounds.height)];
            Object components = null;
            int pixel = 0;
            for (int y = 0; y < bounds.height; y++) {
                for (int x = 0; x < bounds.width; x++) {
                    components = raster.getDataElements(raster.getMinX() + x, raster.getMinY() + y, components);
                    pixels[pixel++] = model.getRGB(components);
                }
            }
            VulkanFrame.RasterSource source = new VulkanFrame.RasterSource(bounds.width, bounds.height, pixels, 0);
            frame.add(visible, composite, 0, source, AffineTransform.getTranslateInstance(-bounds.x, -bounds.y));
        } finally {
            context.dispose();
        }
    }

    @Override
    public void clearRect(int x, int y, int width, int height) {
        paintShape(new Rectangle(x, y, width, height), getBackground(), AlphaComposite.Src);
    }

    @Override
    public void drawString(String text, int x, int y) {
        drawString(text, (float) x, y);
    }

    @Override
    public void drawString(String text, float x, float y) {
        if (!text.isEmpty()) {
            TextLayout layout = new TextLayout(text, getFont(), getFontRenderContext());
            layout.draw(this, x, y);
        }
    }

    @Override
    public void drawString(AttributedCharacterIterator text, int x, int y) {
        drawString(text, (float) x, y);
    }

    @Override
    public void drawString(AttributedCharacterIterator text, float x, float y) {
        if (text.getBeginIndex() != text.getEndIndex()) {
            new TextLayout(text, getFontRenderContext()).draw(this, x, y);
        }
    }

    @Override
    public void drawGlyphVector(GlyphVector glyphs, float x, float y) {
        checkRecording();
        Composite composite = getComposite();
        // Multiply leaves the destination unchanged at zero source alpha, like SrcOver.
        if (composite instanceof AlphaComposite && ((AlphaComposite) composite).getRule() != AlphaComposite.SRC_OVER) {
            // Some Porter-Duff rules also affect the destination at zero source alpha.
            // Apply them only inside the actual glyph geometry.
            fill(glyphs.getOutline(x, y));
            return;
        }

        // Rasterize the font strike in device coordinates. A whole text run becomes
        // one small textured draw, retaining Java's hinting and subpixel placement.
        AffineTransform transform = getTransform();
        Rectangle2D glyphBounds = glyphs.getVisualBounds();
        Rectangle2D placed = new Rectangle2D.Double(glyphBounds.getX() + x, glyphBounds.getY() + y,
                glyphBounds.getWidth(), glyphBounds.getHeight());
        if (placed.isEmpty()) return;
        Rectangle bounds = transform.createTransformedShape(placed).getBounds();
        bounds.grow(3, 3); // Allow for font hinting, fractional placement and AA coverage.
        bounds = bounds.intersection(frame.bounds);
        if (deviceClip != null) bounds = bounds.intersection(deviceClip.getBounds());
        if (bounds.isEmpty()) return;
        Area visible = frame.visibleArea(bounds, deviceClip);
        if (visible.isEmpty()) return;

        BufferedImage tile = new BufferedImage(bounds.width, bounds.height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D coverage = tile.createGraphics();
        try {
            coverage.setRenderingHints(getRenderingHints());
            coverage.translate(-bounds.x, -bounds.y);
            coverage.transform(transform);
            coverage.setPaint(getPaint());
            coverage.drawGlyphVector(glyphs, x, y);
        } finally {
            coverage.dispose();
        }
        int[] pixels = ((DataBufferInt) tile.getRaster().getDataBuffer()).getData();
        VulkanFrame.RasterSource source = new VulkanFrame.RasterSource(bounds.width, bounds.height, pixels, 0);
        frame.add(visible, composite, 0, source, AffineTransform.getTranslateInstance(-bounds.x, -bounds.y));
    }

    private boolean recordImage(Image image, AffineTransform imageToUser, Rectangle region,
                                Color background, ImageObserver observer) {
        checkRecording();
        if (image == null || region.isEmpty()) return true;
        AffineTransform imageToDevice = getTransform();
        if (imageToUser != null) imageToDevice.concatenate(imageToUser);
        AffineTransform deviceToImage;
        try {
            deviceToImage = imageToDevice.createInverse();
        } catch (NoninvertibleTransformException ignored) {
            return true;
        }
        Area visible = frame.visibleArea(imageToDevice.createTransformedShape(region), deviceClip);
        if (visible.isEmpty()) return true;

        int[] pixels;
        if (background == null && image instanceof BufferedImage) {
            pixels = ((BufferedImage) image).getRGB(region.x, region.y, region.width, region.height, null, 0, region.width);
        } else {
            BufferedImage copy = new BufferedImage(region.width, region.height, BufferedImage.TYPE_INT_ARGB);
            Graphics2D graphics = copy.createGraphics();
            try {
                boolean ready = graphics.drawImage(image, 0, 0, region.width, region.height, region.x, region.y,
                        region.x + region.width, region.y + region.height, background, observer);
                if (!ready) return false;
            } finally {
                graphics.dispose();
            }
            pixels = copy.getRGB(0, 0, region.width, region.height, null, 0, region.width);
        }
        Object hint = getRenderingHint(RenderingHints.KEY_INTERPOLATION);
        int interpolation = hint == RenderingHints.VALUE_INTERPOLATION_BICUBIC ? 2 :
                hint == RenderingHints.VALUE_INTERPOLATION_BILINEAR ? 1 : 0;
        AffineTransform deviceToSource = AffineTransform.getTranslateInstance(-region.x, -region.y);
        deviceToSource.concatenate(deviceToImage);
        frame.add(visible, getComposite(), 0,
                new VulkanFrame.RasterSource(region.width, region.height, pixels, interpolation), deviceToSource);
        return true;
    }

    private Rectangle imageBounds(Image image, ImageObserver observer) {
        return new Rectangle(image.getWidth(observer), image.getHeight(observer));
    }

    @Override
    public boolean drawImage(Image image, AffineTransform transform, ImageObserver observer) {
        if (image == null) return true;
        Rectangle bounds = imageBounds(image, observer);
        return bounds.width >= 0 && bounds.height >= 0 && recordImage(image, transform, bounds, null, observer);
    }

    @Override
    public boolean drawImage(Image image, int x, int y, ImageObserver observer) {
        return drawImage(image, x, y, null, observer);
    }

    @Override
    public boolean drawImage(Image image, int x, int y, Color background, ImageObserver observer) {
        if (image == null) return true;
        Rectangle bounds = imageBounds(image, observer);
        return bounds.width >= 0 && bounds.height >= 0 &&
                recordImage(image, AffineTransform.getTranslateInstance(x, y), bounds, background, observer);
    }

    @Override
    public boolean drawImage(Image image, int x, int y, int width, int height, ImageObserver observer) {
        return drawImage(image, x, y, width, height, null, observer);
    }

    @Override
    public boolean drawImage(Image image, int x, int y, int width, int height, Color background, ImageObserver observer) {
        if (image == null) return true;
        Rectangle bounds = imageBounds(image, observer);
        if (bounds.width < 0 || bounds.height < 0) return false;
        if (bounds.isEmpty()) return true;
        AffineTransform transform = AffineTransform.getTranslateInstance(x, y);
        transform.scale((double) width / bounds.width, (double) height / bounds.height);
        return recordImage(image, transform, bounds, background, observer);
    }

    @Override
    public boolean drawImage(Image image, int dx1, int dy1, int dx2, int dy2,
                             int sx1, int sy1, int sx2, int sy2, ImageObserver observer) {
        return drawImage(image, dx1, dy1, dx2, dy2, sx1, sy1, sx2, sy2, null, observer);
    }

    @Override
    public boolean drawImage(Image image, int dx1, int dy1, int dx2, int dy2,
                             int sx1, int sy1, int sx2, int sy2, Color background, ImageObserver observer) {
        if (image == null || sx1 == sx2 || sy1 == sy2) return true;
        Rectangle bounds = imageBounds(image, observer);
        if (bounds.width < 0 || bounds.height < 0) return false;
        int left = Math.max(0, Math.min(sx1, sx2));
        int top = Math.max(0, Math.min(sy1, sy2));
        int right = Math.min(bounds.width, Math.max(sx1, sx2));
        int bottom = Math.min(bounds.height, Math.max(sy1, sy2));
        AffineTransform transform = AffineTransform.getTranslateInstance(dx1, dy1);
        transform.scale((dx2 - (double) dx1) / (sx2 - (double) sx1), (dy2 - (double) dy1) / (sy2 - (double) sy1));
        transform.translate(-(double) sx1, -(double) sy1);
        return recordImage(image, transform, new Rectangle(left, top, right - left, bottom - top), background, observer);
    }

    @Override
    public void drawImage(BufferedImage image, BufferedImageOp op, int x, int y) {
        if (image != null) drawImage(op == null ? image : op.filter(image, null), x, y, null);
    }

    @Override
    public void drawRenderedImage(RenderedImage image, AffineTransform transform) {
        if (image instanceof BufferedImage) {
            drawImage((BufferedImage) image, transform, null);
            return;
        }
        ColorModel model = image.getColorModel();
        WritableRaster raster = model.createCompatibleWritableRaster(image.getWidth(), image.getHeight());
        image.copyData(raster.createWritableTranslatedChild(image.getMinX(), image.getMinY()));
        AffineTransform adjusted = new AffineTransform(transform);
        adjusted.translate(image.getMinX(), image.getMinY());
        drawImage(new BufferedImage(model, raster, model.isAlphaPremultiplied(), null), adjusted, null);
    }

    @Override
    public void drawRenderableImage(RenderableImage image, AffineTransform transform) {
        AffineTransform userToDevice = getTransform();
        AffineTransform deviceToUser;
        try {
            deviceToUser = userToDevice.createInverse();
        } catch (NoninvertibleTransformException ignored) {
            return;
        }
        userToDevice.concatenate(transform);
        RenderedImage rendered = image.createRendering(new RenderContext(userToDevice, getRenderingHints()));
        if (rendered != null) drawRenderedImage(rendered, deviceToUser);
    }

    @Override
    public boolean hit(Rectangle rectangle, Shape shape, boolean onStroke) {
        Shape geometry = onStroke ? getStroke().createStrokedShape(shape) : shape;
        return frame.visibleArea(getTransform().createTransformedShape(geometry), deviceClip).intersects(rectangle);
    }

    @Override
    public void setClip(Shape shape) {
        deviceClip = shape == null ? null : new Area(getTransform().createTransformedShape(shape));
    }

    @Override
    public void clip(Shape shape) {
        Area intersection = new Area(getTransform().createTransformedShape(shape));
        if (deviceClip != null) intersection.intersect(deviceClip);
        deviceClip = intersection;
    }

    @Override
    public Shape getClip() {
        if (deviceClip == null) return null;
        try {
            return getTransform().createInverse().createTransformedShape(deviceClip);
        } catch (NoninvertibleTransformException ignored) {
            return null;
        }
    }

    @Override
    public Rectangle getClipBounds() {
        Shape clip = getClip();
        return clip == null ? null : clip.getBounds();
    }

    @Override
    public void setClip(int x, int y, int width, int height) {
        setClip(new Rectangle2D.Double(x, y, width, height));
    }

    @Override
    public void clipRect(int x, int y, int width, int height) {
        clip(new Rectangle2D.Double(x, y, width, height));
    }

    @Override
    public void setComposite(Composite composite) {
        if (!(composite instanceof AlphaComposite) && !AbstractColorHelper.isMultiplyComposite(composite))
            throw new IllegalArgumentException("Unsupported Vulkan composite: " + composite);
        state.setComposite(composite);
    }

    @Override
    public void setXORMode(Color color) {
        throw new UnsupportedOperationException("Vulkan Graphics2D does not support XOR mode");
    }

    @Override
    public void copyArea(int x, int y, int width, int height, int dx, int dy) {
        throw new UnsupportedOperationException("Vulkan Graphics2D does not support copyArea");
    }

    @Override
    public void translate(int x, int y) { state.translate(x, y); }

    @Override
    public void translate(double x, double y) { state.translate(x, y); }

    @Override
    public void rotate(double theta) { state.rotate(theta); }

    @Override
    public void rotate(double theta, double x, double y) { state.rotate(theta, x, y); }

    @Override
    public void scale(double x, double y) { state.scale(x, y); }

    @Override
    public void shear(double x, double y) { state.shear(x, y); }

    @Override
    public void transform(AffineTransform transform) { state.transform(transform); }

    @Override
    public void setTransform(AffineTransform transform) { state.setTransform(transform); }

    @Override
    public AffineTransform getTransform() { return state.getTransform(); }

    @Override
    public Paint getPaint() { return state.getPaint(); }

    @Override
    public void setPaint(Paint paint) { state.setPaint(paint); }

    @Override
    public Composite getComposite() { return state.getComposite(); }

    @Override
    public Color getColor() { return state.getColor(); }

    @Override
    public void setColor(Color color) { state.setColor(color); }

    @Override
    public Color getBackground() { return state.getBackground(); }

    @Override
    public void setBackground(Color color) { state.setBackground(color); }

    @Override
    public Stroke getStroke() { return state.getStroke(); }

    @Override
    public void setStroke(Stroke stroke) { state.setStroke(stroke); }

    @Override
    public Font getFont() { return state.getFont(); }

    @Override
    public void setFont(Font font) { state.setFont(font); }

    @Override
    public FontMetrics getFontMetrics(Font font) { return state.getFontMetrics(font); }

    @Override
    public FontRenderContext getFontRenderContext() { return state.getFontRenderContext(); }

    @Override
    public GraphicsConfiguration getDeviceConfiguration() { return frame.configuration; }

    @Override
    public void setPaintMode() { state.setPaintMode(); }

    @Override
    public void setRenderingHint(RenderingHints.Key key, Object value) { state.setRenderingHint(key, value); }

    @Override
    public Object getRenderingHint(RenderingHints.Key key) { return state.getRenderingHint(key); }

    @Override
    public void setRenderingHints(Map<?, ?> hints) { state.setRenderingHints(hints); }

    @Override
    public void addRenderingHints(Map<?, ?> hints) { state.addRenderingHints(hints); }

    @Override
    public RenderingHints getRenderingHints() { return state.getRenderingHints(); }
}
