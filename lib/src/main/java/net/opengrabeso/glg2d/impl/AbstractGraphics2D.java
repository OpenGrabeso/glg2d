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

import java.awt.Graphics2D;
import java.awt.Shape;

/** Graphics2D shape entry points shared by rendering backends. */
public abstract class AbstractGraphics2D extends Graphics2D {
    protected abstract ShapePainter getShapePainter();

    @Override
    public void draw(Shape s) {
        getShapePainter().draw(s);
    }

    @Override
    public void fill(Shape s) {
        getShapePainter().fill(s);
    }

    @Override
    public void drawLine(int x1, int y1, int x2, int y2) {
        getShapePainter().drawLine(x1, y1, x2, y2);
    }

    @Override
    public void fillRect(int x, int y, int width, int height) {
        getShapePainter().drawRect(x, y, width, height, true);
    }

    @Override
    public void drawRect(int x, int y, int width, int height) {
        getShapePainter().drawRect(x, y, width, height, false);
    }

    @Override
    public void drawRoundRect(int x, int y, int width, int height, int arcWidth, int arcHeight) {
        getShapePainter().drawRoundRect(x, y, width, height, arcWidth, arcHeight, false);
    }

    @Override
    public void fillRoundRect(int x, int y, int width, int height, int arcWidth, int arcHeight) {
        getShapePainter().drawRoundRect(x, y, width, height, arcWidth, arcHeight, true);
    }

    @Override
    public void drawOval(int x, int y, int width, int height) {
        getShapePainter().drawOval(x, y, width, height, false);
    }

    @Override
    public void fillOval(int x, int y, int width, int height) {
        getShapePainter().drawOval(x, y, width, height, true);
    }

    @Override
    public void drawArc(int x, int y, int width, int height, int startAngle, int arcAngle) {
        getShapePainter().drawArc(x, y, width, height, startAngle, arcAngle, false);
    }

    @Override
    public void fillArc(int x, int y, int width, int height, int startAngle, int arcAngle) {
        getShapePainter().drawArc(x, y, width, height, startAngle, arcAngle, true);
    }

    @Override
    public void drawPolyline(int[] xPoints, int[] yPoints, int nPoints) {
        getShapePainter().drawPolyline(xPoints, yPoints, nPoints);
    }

    @Override
    public void drawPolygon(int[] xPoints, int[] yPoints, int nPoints) {
        getShapePainter().drawPolygon(xPoints, yPoints, nPoints, false);
    }

    @Override
    public void fillPolygon(int[] xPoints, int[] yPoints, int nPoints) {
        getShapePainter().drawPolygon(xPoints, yPoints, nPoints, true);
    }
}
