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

import java.awt.Shape;
import java.awt.geom.*;

public abstract class AbstractShapePainter implements ShapePainter {
    private final Ellipse2D.Float ellipse;
    private final RoundRectangle2D.Float roundRect;
    private final Arc2D.Float arc;
    private final Rectangle2D.Float rect;
    private final Line2D.Float line;

    protected AbstractShapePainter() {
        this(new Ellipse2D.Float(), new RoundRectangle2D.Float(), new Arc2D.Float(),
                new Rectangle2D.Float(), new Line2D.Float());
    }

    protected AbstractShapePainter(Ellipse2D.Float ellipse, RoundRectangle2D.Float roundRect, Arc2D.Float arc,
                                   Rectangle2D.Float rect, Line2D.Float line) {
        this.ellipse = ellipse;
        this.roundRect = roundRect;
        this.arc = arc;
        this.rect = rect;
        this.line = line;
    }

    @Override
    public void drawRoundRect(int x, int y, int width, int height, int arcWidth, int arcHeight, boolean fill) {
        roundRect.setRoundRect(x, y, width, height, arcWidth, arcHeight);
        if (fill) {
            fill(roundRect, true);
        } else {
            draw(roundRect);
        }
    }

    @Override
    public void drawRect(int x, int y, int width, int height, boolean fill) {
        rect.setRect(x, y, width, height);
        if (fill) {
            fill(rect, true);
        } else {
            draw(rect);
        }
    }

    @Override
    public void drawLine(int x1, int y1, int x2, int y2) {
        line.setLine(x1, y1, x2, y2);
        draw(line);
    }

    @Override
    public void drawOval(int x, int y, int width, int height, boolean fill) {
        ellipse.setFrame(x, y, width, height);
        if (fill) {
            fill(ellipse, true);
        } else {
            draw(ellipse);
        }
    }

    @Override
    public void drawArc(int x, int y, int width, int height, int startAngle, int arcAngle, boolean fill) {
        arc.setArc(x, y, width, height, startAngle, arcAngle, fill ? Arc2D.PIE : Arc2D.OPEN);
        if (fill) {
            fill(arc, true);
        } else {
            draw(arc);
        }
    }

    @Override
    public void drawPolyline(int[] xPoints, int[] yPoints, int nPoints) {
        drawPoly(xPoints, yPoints, nPoints, false, false);
    }

    @Override
    public void drawPolygon(int[] xPoints, int[] yPoints, int nPoints, boolean fill) {
        drawPoly(xPoints, yPoints, nPoints, fill, true);
    }

    protected void drawPoly(int[] xPoints, int[] yPoints, int nPoints, boolean fill, boolean close) {
        if (nPoints <= 0) return;
        Path2D.Float path = new Path2D.Float(PathIterator.WIND_NON_ZERO, nPoints);
        path.moveTo(xPoints[0], yPoints[0]);
        for (int i = 1; i < nPoints; i++) {
            path.lineTo(xPoints[i], yPoints[i]);
        }

        if (close) {
            path.closePath();
        }

        if (fill) {
            fill(path);
        } else {
            draw(path);
        }
    }

    @Override
    public void fill(Shape shape) {
        if (shape instanceof Rectangle2D ||
                shape instanceof Ellipse2D ||
                shape instanceof Arc2D ||
                shape instanceof RoundRectangle2D) {
            fill(shape, true);
        } else {
            fill(shape, false);
        }
    }

    protected abstract void fill(Shape shape, boolean isDefinitelySimpleConvex);
}
