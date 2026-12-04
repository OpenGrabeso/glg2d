/*
 * Copyright 2015 Brandon Borkholder
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package net.opengrabeso.glg2d.impl;


import java.awt.BasicStroke;
import java.awt.RenderingHints;
import java.awt.RenderingHints.Key;
import java.awt.Shape;
import java.awt.Stroke;
import java.awt.geom.*;
import java.util.ArrayDeque;
import java.util.Deque;

import net.opengrabeso.glg2d.GLG2DShapeHelper;
import net.opengrabeso.glg2d.GLGraphics2D;
import net.opengrabeso.glg2d.PathVisitor;

public abstract class AbstractShapeHelper extends AbstractShapePainter implements GLG2DShapeHelper {
    // The OpenGL helper historically shares these scratch shapes.
    protected static final Ellipse2D.Float ELLIPSE = new Ellipse2D.Float();
    protected static final RoundRectangle2D.Float ROUND_RECT = new RoundRectangle2D.Float();
    protected static final Arc2D.Float ARC = new Arc2D.Float();
    protected static final Rectangle2D.Float RECT = new Rectangle2D.Float();
    protected static final Line2D.Float LINE = new Line2D.Float();

    protected Deque<Stroke> strokeStack = new ArrayDeque<Stroke>();

    public AbstractShapeHelper() {
        super(ELLIPSE, ROUND_RECT, ARC, RECT, LINE);
        strokeStack.push(new BasicStroke());
    }

    @Override
    public void setG2D(GLGraphics2D g2d) {
        strokeStack.clear();
        strokeStack.push(new BasicStroke());
    }

    @Override
    public void push(GLGraphics2D newG2d) {
        strokeStack.push(newG2d.getStroke());
    }

    @Override
    public void pop(GLGraphics2D parentG2d) {
        strokeStack.pop();
    }

    @Override
    public void setHint(Key key, Object value) {
        // nop
    }

    @Override
    public void resetHints() {
        setHint(RenderingHints.KEY_ANTIALIASING, null);
    }

    @Override
    public void dispose() {
        // nop
    }

    @Override
    public void setStroke(Stroke stroke) {
        strokeStack.pop();
        strokeStack.push(stroke);
    }

    @Override
    public Stroke getStroke() {
        return strokeStack.peek();
    }

    protected void traceShape(Shape shape, PathVisitor visitor) {
        visitShape(shape, visitor);
    }

    public static void visitShape(Shape shape, PathVisitor visitor) {
        PathIterator iterator = shape.getPathIterator(null);
        visitor.beginPoly(iterator.getWindingRule());

        float[] coords = new float[10];
        float[] previousVertex = new float[2];
        for (; !iterator.isDone(); iterator.next()) {
            int type = iterator.currentSegment(coords);
            switch (type) {
                case PathIterator.SEG_MOVETO:
                    visitor.moveTo(coords);
                    break;

                case PathIterator.SEG_LINETO:
                    visitor.lineTo(coords);
                    break;

                case PathIterator.SEG_QUADTO:
                    visitor.quadTo(previousVertex, coords);
                    break;

                case PathIterator.SEG_CUBICTO:
                    visitor.cubicTo(previousVertex, coords);
                    break;

                case PathIterator.SEG_CLOSE:
                    visitor.closeLine();
                    break;
            }

            switch (type) {
                case PathIterator.SEG_LINETO:
                case PathIterator.SEG_MOVETO:
                    previousVertex[0] = coords[0];
                    previousVertex[1] = coords[1];
                    break;

                case PathIterator.SEG_QUADTO:
                    previousVertex[0] = coords[2];
                    previousVertex[1] = coords[3];
                    break;

                case PathIterator.SEG_CUBICTO:
                    previousVertex[0] = coords[4];
                    previousVertex[1] = coords[5];
                    break;
            }
        }

        visitor.endPoly();
    }
}
