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
package net.opengrabeso.glg2d.impl.tessellation;

import java.awt.geom.PathIterator;

/** Common GLU tessellator setup for filled Java2D paths. */
public final class PolygonTessellation {
    private PolygonTessellation() {}

    public static void configure(GLUtessellator tessellator, int windingRule, GLUtessellatorCallback callback) {
        switch (windingRule) {
            case PathIterator.WIND_EVEN_ODD:
                tessellator.gluTessProperty(GLU.GLU_TESS_WINDING_RULE, GLU.GLU_TESS_WINDING_ODD);
                break;

            case PathIterator.WIND_NON_ZERO:
                tessellator.gluTessProperty(GLU.GLU_TESS_WINDING_RULE, GLU.GLU_TESS_WINDING_NONZERO);
                break;
        }

        tessellator.gluTessCallback(GLU.GLU_TESS_VERTEX, callback);
        tessellator.gluTessCallback(GLU.GLU_TESS_BEGIN, callback);
        tessellator.gluTessCallback(GLU.GLU_TESS_END, callback);
        tessellator.gluTessCallback(GLU.GLU_TESS_ERROR, callback);
        tessellator.gluTessCallback(GLU.GLU_TESS_COMBINE, callback);
        tessellator.gluTessNormal(0, 0, -1);
    }
}
