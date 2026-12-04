package net.opengrabeso.glg2d.vulkan;

import net.opengrabeso.glg2d.impl.RasterGraphicsConfiguration;

import java.awt.GraphicsConfiguration;
import java.awt.GraphicsDevice;

final class VulkanGraphicsConfiguration extends RasterGraphicsConfiguration {
    private final GraphicsDevice device = new GraphicsDevice() {
        @Override
        public int getType() {
            return TYPE_IMAGE_BUFFER;
        }

        @Override
        public String getIDstring() {
            return "glg2d-vulkan";
        }

        @Override
        public GraphicsConfiguration[] getConfigurations() {
            return new GraphicsConfiguration[]{getDefaultConfiguration()};
        }

        @Override
        public GraphicsConfiguration getDefaultConfiguration() {
            return VulkanGraphicsConfiguration.this;
        }
    };

    VulkanGraphicsConfiguration(int width, int height) {
        super(width, height);
    }

    @Override
    public GraphicsDevice getDevice() {
        return device;
    }
}
