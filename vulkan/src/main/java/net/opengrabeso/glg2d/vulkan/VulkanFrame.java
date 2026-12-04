package net.opengrabeso.glg2d.vulkan;

import net.opengrabeso.glg2d.VertexBuffer;
import net.opengrabeso.glg2d.impl.tessellation.GLU;
import net.opengrabeso.glg2d.impl.tessellation.GLUtessellator;
import net.opengrabeso.glg2d.impl.tessellation.GLUtessellatorCallbackAdapter;
import net.opengrabeso.glg2d.impl.tessellation.GLUtessellatorImpl;
import net.opengrabeso.glg2d.impl.tessellation.PolygonTessellation;

import java.awt.AlphaComposite;
import java.awt.Composite;
import java.awt.Rectangle;
import java.awt.Shape;
import java.awt.geom.AffineTransform;
import java.awt.geom.Area;
import java.awt.geom.PathIterator;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.List;

/** Java2D geometry and per-draw state, expressed in device coordinates. */
final class VulkanFrame {
    static final int FLOATS_PER_VERTEX = 4;
    final Rectangle bounds;
    final VulkanGraphicsConfiguration configuration;
    final List<Draw> draws = new ArrayList<>();
    private final VertexBuffer tessellationVertices = new VertexBuffer(32);
    boolean recording = true;
    int vertexCount;
    int pixelCount;

    VulkanFrame(int width, int height) {
        bounds = new Rectangle(width, height);
        configuration = new VulkanGraphicsConfiguration(width, height);
    }

    void add(Shape shape, Composite composite, int argb, RasterSource source, AffineTransform deviceToSource) {
        if ((composite instanceof AlphaComposite && ((AlphaComposite) composite).getRule() == AlphaComposite.DST)
                || shape.getBounds2D().isEmpty()) return;
        Draw draw = new Draw(composite, argb, source, pixelCount);
        tessellate(shape.getPathIterator(null, 0.2), new Triangulator(draw, deviceToSource, tessellationVertices));
        if (draw.vertexCount == 0) return;
        int newVertexCount = Math.addExact(vertexCount, draw.vertexCount);
        int newPixelCount = source == null ? pixelCount : Math.addExact(pixelCount, source.pixels.length);
        draws.add(draw);
        vertexCount = newVertexCount;
        pixelCount = newPixelCount;
    }

    private static void tessellate(PathIterator path, Triangulator triangulator) {
        GLUtessellator tessellator = GLUtessellatorImpl.gluNewTess();
        try {
            PolygonTessellation.configure(tessellator, path.getWindingRule(), triangulator);
            tessellator.gluTessBeginPolygon(null);
            boolean contour = false;
            double[] point = new double[3];
            for (; !path.isDone(); path.next()) {
                int segment = path.currentSegment(point);
                if (segment == PathIterator.SEG_MOVETO || segment == PathIterator.SEG_CLOSE) {
                    if (contour) tessellator.gluTessEndContour();
                    contour = false;
                }
                if (segment == PathIterator.SEG_CLOSE) continue;
                if (!contour) {
                    tessellator.gluTessBeginContour();
                    contour = true;
                }
                tessellator.gluTessVertex(point, 0, point);
                point = new double[3];
            }
            if (contour) tessellator.gluTessEndContour();
            tessellator.gluTessEndPolygon();
        } finally {
            tessellator.gluDeleteTess();
        }
    }

    Area visibleArea(Shape deviceShape, Shape deviceClip) {
        Area area = new Area(deviceShape);
        area.intersect(new Area(bounds));
        if (deviceClip != null) area.intersect(new Area(deviceClip));
        return area;
    }

    static int premultipliedRgba(int argb) {
        int a = argb >>> 24;
        int r = ((argb >>> 16 & 255) * a + 127) / 255;
        int g = ((argb >>> 8 & 255) * a + 127) / 255;
        int b = ((argb & 255) * a + 127) / 255;
        return a << 24 | b << 16 | g << 8 | r;
    }

    static final class RasterSource {
        final int width;
        final int height;
        final int[] pixels;
        final int interpolation;

        RasterSource(int width, int height, int[] pixels, int interpolation) {
            this.width = width;
            this.height = height;
            this.pixels = pixels;
            this.interpolation = interpolation;
        }
    }

    static final class Draw {
        final Composite composite;
        final int color;
        final RasterSource source;
        final int pixelOffset;
        final List<float[]> vertices = new ArrayList<>();
        int vertexCount;

        Draw(Composite composite, int argb, RasterSource source, int pixelOffset) {
            this.composite = composite;
            this.color = premultipliedRgba(argb);
            this.source = source;
            this.pixelOffset = pixelOffset;
        }

        void addTriangles(float[] triangles) {
            vertexCount = Math.addExact(vertexCount, triangles.length / FLOATS_PER_VERTEX);
            vertices.add(triangles);
        }
    }

    private static final class Triangulator extends GLUtessellatorCallbackAdapter {
        private final VertexBuffer vertices;
        private int drawMode;
        private final Draw draw;
        private final AffineTransform deviceToSource;

        Triangulator(Draw draw, AffineTransform deviceToSource, VertexBuffer vertices) {
            this.vertices = vertices;
            this.draw = draw;
            this.deviceToSource = deviceToSource;
        }

        @Override
        public void begin(int type) {
            drawMode = type;
            vertices.clear();
        }

        @Override
        public void vertex(Object value) {
            double[] point = (double[]) value;
            vertices.addVertex((float) point[0], (float) point[1]);
        }

        @Override
        public void combine(double[] position, Object[] data, float[] weights, Object[] result) {
            result[0] = position;
        }

        @Override
        public void error(int errorCode) {
            throw new IllegalStateException("Tessellation error: " + GLU.errorString(errorCode));
        }

        @Override
        public void end() {
            FloatBuffer points = vertices.getBuffer();
            points.flip();
            int count = points.remaining() / 2;
            if (count < 3) return;
            if (drawMode == GLU.GL_TRIANGLES) {
                float[] triangles = new float[count * FLOATS_PER_VERTEX];
                for (int i = 0; i < count; i++) put(triangles, i, points, i);
                draw.addTriangles(triangles);
                return;
            }
            float[] triangles = new float[(count - 2) * 3 * FLOATS_PER_VERTEX];
            for (int i = 2; i < count; i++) {
                int offset = (i - 2) * 3;
                put(triangles, offset, points, drawMode == GLU.GL_TRIANGLE_FAN ? 0 : i - 2);
                put(triangles, offset + 1, points, i - 1);
                put(triangles, offset + 2, points, i);
            }
            // The Vulkan pipeline disables face culling, so strip winding can alternate.
            draw.addTriangles(triangles);
        }

        private void put(float[] target, int index, FloatBuffer points, int vertex) {
            int offset = index * FLOATS_PER_VERTEX;
            target[offset] = points.get(vertex * 2);
            target[offset + 1] = points.get(vertex * 2 + 1);
            if (deviceToSource != null) {
                deviceToSource.transform(target, offset, target, offset + 2, 1);
            }
        }
    }
}
