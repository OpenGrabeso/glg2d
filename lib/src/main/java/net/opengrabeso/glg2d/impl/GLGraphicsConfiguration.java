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

import java.awt.GraphicsDevice;

import com.github.opengrabeso.jaagl.GL;

/**
 * Fulfills the contract of a {@code GraphicsConfiguration}.
 *
 * <p>
 * Implementation note: this object is intended primarily to allow callers to
 * create compatible images. The transforms and bounds should be thought out
 * before being used.
 * </p>
 */
public class GLGraphicsConfiguration extends RasterGraphicsConfiguration {
    private final boolean onScreen;

    private final GLGraphicsDevice device;

    public GLGraphicsConfiguration(GL gl, int width, int height) {
        super(width, height);
        onScreen = true; // TODO: distinguish onscreen and offscreen contexts
        device = new GLGraphicsDevice(this);
    }

    @Override
    public GraphicsDevice getDevice() {
        return device;
    }

    public boolean isOnScreen() {
        return onScreen;
    }
}
