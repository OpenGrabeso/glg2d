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

import java.awt.AlphaComposite;
import java.awt.Color;
import java.awt.Composite;
import java.awt.Paint;
import java.awt.RenderingHints.Key;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayDeque;
import java.util.Deque;

import com.github.opengrabeso.jaagl.GL;

import net.opengrabeso.glg2d.GLG2DColorHelper;
import net.opengrabeso.glg2d.GLGraphics2D;

public abstract class AbstractColorHelper implements GLG2DColorHelper {
    protected GLGraphics2D g2d;

    protected Deque<ColorState> stack = new ArrayDeque<ColorState>();

    @Override
    public void setG2D(GLGraphics2D g2d) {
        this.g2d = g2d;

        stack.clear();
        stack.push(new ColorState());
    }

    @Override
    public void push(GLGraphics2D newG2d) {
        stack.push(stack.peek().clone());
    }

    @Override
    public void pop(GLGraphics2D parentG2d) {
        stack.pop();

        // set all the states
        setComposite(getComposite());
        setPaint(getPaint());
        setBackground(getBackground());
    }

    @Override
    public void setHint(Key key, Object value) {
        // nop
    }

    @Override
    public void resetHints() {
        // nop
    }

    @Override
    public void dispose() {
    }

    @Override
    public void setComposite(Composite comp) {
        GL gl = g2d.getGL();
        gl.glEnable(gl.GL_BLEND());
        if (comp instanceof AlphaComposite) {
            switch (((AlphaComposite) comp).getRule()) {
                /*
                 * Since the destination _always_ covers the entire canvas (i.e. there are
                 * always color components for every pixel), some of these composites can
                 * be collapsed into each other. They matter when Java2D is drawing into
                 * an image and the destination may not take up the entire canvas.
                 */
                case AlphaComposite.SRC:
                case AlphaComposite.SRC_IN:
                    gl.glBlendFuncSeparate(gl.GL_SRC_ALPHA(), gl.GL_ZERO(), gl.GL_ZERO(), gl.GL_ONE());
                    break;

                case AlphaComposite.SRC_OVER:
                case AlphaComposite.SRC_ATOP:
                    gl.glBlendFuncSeparate(gl.GL_SRC_ALPHA(), gl.GL_ONE_MINUS_SRC_ALPHA(), gl.GL_ZERO(), gl.GL_ONE());
                    break;

                case AlphaComposite.SRC_OUT:
                case AlphaComposite.CLEAR:
                    gl.glBlendFuncSeparate(gl.GL_ZERO(), gl.GL_ZERO(), gl.GL_ZERO(), gl.GL_ONE());
                    break;

                case AlphaComposite.DST:
                case AlphaComposite.DST_OVER:
                    gl.glBlendFuncSeparate(gl.GL_ZERO(), gl.GL_ONE(), gl.GL_ZERO(), gl.GL_ONE());
                    break;

                case AlphaComposite.DST_IN:
                case AlphaComposite.DST_ATOP:
                    gl.glBlendFuncSeparate(gl.GL_ZERO(), gl.GL_SRC_ALPHA(), gl.GL_ZERO(), gl.GL_ONE());
                    break;

                case AlphaComposite.DST_OUT:
                case AlphaComposite.XOR:
                    gl.glBlendFuncSeparate(gl.GL_ZERO(), gl.GL_ONE_MINUS_SRC_ALPHA(), gl.GL_ZERO(), gl.GL_ONE());
                    break;
            }

            stack.peek().composite = comp;
            // need to pre-multiply the alpha
            setColor(getColor());
        } else if (isMultiplyComposite(comp)) {
            gl.glBlendFuncSeparate(
                    gl.GL_DST_COLOR(), gl.GL_ONE_MINUS_SRC_ALPHA(),
                    gl.GL_ZERO(), gl.GL_ONE());
            stack.peek().composite = comp;
            setColor(getColor());
        } else {
            GLG2DNotImplemented.notImplemented(
                    "setComposite(Composite) with "
                            + (comp == null ? "null Composite" : comp.getClass().getSimpleName()));
        }
    }

    /**
     * Recognizes the small structural protocol used by optional renderer integrations.
     * A custom {@link Composite} can request GPU multiply blending by exposing a public
     * {@code String getBlendMode()} method which returns {@code "multiply"}.
     */
    public static boolean isMultiplyComposite(Composite composite) {
        if (composite == null) {
            return false;
        }

        try {
            Method blendMode = composite.getClass().getMethod("getBlendMode");
            return "multiply".equals(blendMode.invoke(composite));
        } catch (NoSuchMethodException | IllegalAccessException | InvocationTargetException ignored) {
            return false;
        }
    }

    @Override
    public Composite getComposite() {
        return stack.peek().composite;
    }

    @Override
    public void setColor(Color c) {
        if (c == null) {
            return;
        }

        stack.peek().color = c;
        stack.peek().paint = c;
        setColorRespectComposite(c);
    }

    @Override
    public Color getColor() {
        return stack.peek().color;
    }

    @Override
    public void setBackground(Color color) {
        stack.peek().background = color;
    }

    @Override
    public Color getBackground() {
        return stack.peek().background;
    }

    @Override
    public void setPaint(Paint paint) {
        if (paint == null) {
            return;
        }

        if (paint instanceof Color) {
            setColor((Color) paint);
            return;
        }

        stack.peek().paint = paint;
    }

    @Override
    public Paint getPaint() {
        return stack.peek().paint;
    }

    protected static class ColorState implements Cloneable {
        public Composite composite;
        public Color color;
        public Paint paint;
        public Color background;

        @Override
        public ColorState clone() {
            try {
                return (ColorState) super.clone();
            } catch (CloneNotSupportedException e) {
                throw new AssertionError(e);
            }
        }
    }
}
