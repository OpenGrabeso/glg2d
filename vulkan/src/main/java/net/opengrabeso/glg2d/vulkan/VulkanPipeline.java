package net.opengrabeso.glg2d.vulkan;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.*;

import java.awt.AlphaComposite;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import java.util.HashMap;
import java.util.Map;

import static org.lwjgl.vulkan.VK10.*;

final class VulkanPipeline implements AutoCloseable {
    static final int SHADER_STAGES = VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT;
    static final int CONSTANT_BYTES = 32;

    private final VkDevice device;
    private final int sampleCount;
    private final Map<Integer, Long> pipelines = new HashMap<>();
    long renderPass;
    long overlayPass;
    long layout;
    long descriptorLayout;
    private long vertexShader;
    private long fragmentShader;

    VulkanPipeline(VkDevice device, int colorFormat, int sampleCount) {
        this.device = device;
        this.sampleCount = sampleCount;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer handle = stack.mallocLong(1);
            boolean multisampled = sampleCount != VK_SAMPLE_COUNT_1_BIT;
            VkAttachmentDescription.Buffer attachments = VkAttachmentDescription.calloc(multisampled ? 2 : 1, stack);
            attachments.get(0).format(colorFormat).samples(sampleCount).loadOp(VK_ATTACHMENT_LOAD_OP_CLEAR)
                    .storeOp(multisampled ? VK_ATTACHMENT_STORE_OP_DONT_CARE : VK_ATTACHMENT_STORE_OP_STORE)
                    .stencilLoadOp(VK_ATTACHMENT_LOAD_OP_DONT_CARE).stencilStoreOp(VK_ATTACHMENT_STORE_OP_DONT_CARE)
                    .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED)
                    .finalLayout(multisampled ? VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL : VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
            VkAttachmentReference.Buffer color = VkAttachmentReference.calloc(1, stack);
            color.get(0).attachment(0).layout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
            VkSubpassDescription.Buffer subpass = VkSubpassDescription.calloc(1, stack);
            subpass.get(0).pipelineBindPoint(VK_PIPELINE_BIND_POINT_GRAPHICS)
                    .colorAttachmentCount(1).pColorAttachments(color);
            if (multisampled) {
                attachments.get(1).format(colorFormat).samples(VK_SAMPLE_COUNT_1_BIT)
                        .loadOp(VK_ATTACHMENT_LOAD_OP_DONT_CARE).storeOp(VK_ATTACHMENT_STORE_OP_STORE)
                        .stencilLoadOp(VK_ATTACHMENT_LOAD_OP_DONT_CARE).stencilStoreOp(VK_ATTACHMENT_STORE_OP_DONT_CARE)
                        .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED).finalLayout(VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
                VkAttachmentReference.Buffer resolve = VkAttachmentReference.calloc(1, stack);
                resolve.get(0).attachment(1).layout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
                subpass.get(0).pResolveAttachments(resolve);
            }
            VkSubpassDependency.Buffer dependencies = VkSubpassDependency.calloc(2, stack);
            dependencies.get(0).srcSubpass(VK_SUBPASS_EXTERNAL).dstSubpass(0)
                    .srcStageMask(VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT)
                    .dstStageMask(VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT)
                    .srcAccessMask(VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT)
                    .dstAccessMask(VK_ACCESS_COLOR_ATTACHMENT_READ_BIT | VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT);
            dependencies.get(1).srcSubpass(0).dstSubpass(VK_SUBPASS_EXTERNAL)
                    .srcStageMask(VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT)
                    .dstStageMask(VK_PIPELINE_STAGE_TRANSFER_BIT | VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT)
                    .srcAccessMask(VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT).dstAccessMask(VK_ACCESS_TRANSFER_READ_BIT | VK_ACCESS_COLOR_ATTACHMENT_READ_BIT | VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT);
            VkRenderPassCreateInfo pass = VkRenderPassCreateInfo.calloc(stack).sType$Default()
                    .pAttachments(attachments).pSubpasses(subpass).pDependencies(dependencies);
            VulkanRenderer.check(vkCreateRenderPass(device, pass, null, handle), "create render pass");
            renderPass = handle.get(0);
            if (!multisampled) {
                attachments.get(0).loadOp(VK_ATTACHMENT_LOAD_OP_LOAD)
                        .initialLayout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL)
                        .finalLayout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
                VulkanRenderer.check(vkCreateRenderPass(device, pass, null, handle), "create overlay render pass");
                overlayPass = handle.get(0);
            }

            VkDescriptorSetLayoutBinding.Buffer binding = VkDescriptorSetLayoutBinding.calloc(1, stack);
            binding.get(0).binding(0).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                    .descriptorCount(1).stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT);
            VkDescriptorSetLayoutCreateInfo descriptors = VkDescriptorSetLayoutCreateInfo.calloc(stack)
                    .sType$Default().pBindings(binding);
            VulkanRenderer.check(vkCreateDescriptorSetLayout(device, descriptors, null, handle),
                    "create descriptor set layout");
            descriptorLayout = handle.get(0);

            VkPushConstantRange.Buffer constants = VkPushConstantRange.calloc(1, stack);
            constants.get(0).stageFlags(SHADER_STAGES).size(CONSTANT_BYTES);
            VkPipelineLayoutCreateInfo pipelineLayout = VkPipelineLayoutCreateInfo.calloc(stack).sType$Default()
                    .pSetLayouts(stack.longs(descriptorLayout)).pPushConstantRanges(constants);
            VulkanRenderer.check(vkCreatePipelineLayout(device, pipelineLayout, null, handle), "create pipeline layout");
            layout = handle.get(0);
            vertexShader = loadShader("draw.vert.spv");
            fragmentShader = loadShader("draw.frag.spv");
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    private long loadShader(String resource) {
        byte[] binary;
        try (InputStream input = VulkanPipeline.class.getResourceAsStream(resource)) {
            if (input == null) throw new IllegalStateException("Missing Vulkan shader " + resource);
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] chunk = new byte[4096];
            for (int count; (count = input.read(chunk)) != -1;) output.write(chunk, 0, count);
            binary = output.toByteArray();
        } catch (IOException failure) {
            throw new IllegalStateException("Cannot load Vulkan shader " + resource, failure);
        }
        ByteBuffer code = MemoryUtil.memAlloc(binary.length);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            code.put(binary).flip();
            VkShaderModuleCreateInfo info = VkShaderModuleCreateInfo.calloc(stack).sType$Default().pCode(code);
            LongBuffer result = stack.mallocLong(1);
            VulkanRenderer.check(vkCreateShaderModule(device, info, null, result), "create shader module");
            return result.get(0);
        } finally {
            MemoryUtil.memFree(code);
        }
    }

    long forComposite(int rule) {
        return pipelines.computeIfAbsent(rule, this::createPipeline);
    }

    private long createPipeline(int rule) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer entry = stack.UTF8("main");
            VkPipelineShaderStageCreateInfo.Buffer shaders = VkPipelineShaderStageCreateInfo.calloc(2, stack);
            shaders.get(0).sType$Default().stage(VK_SHADER_STAGE_VERTEX_BIT).module(vertexShader).pName(entry);
            shaders.get(1).sType$Default().stage(VK_SHADER_STAGE_FRAGMENT_BIT).module(fragmentShader).pName(entry);

            VkVertexInputBindingDescription.Buffer bindings = VkVertexInputBindingDescription.calloc(1, stack);
            bindings.get(0).binding(0).stride(VulkanFrame.FLOATS_PER_VERTEX * Float.BYTES)
                    .inputRate(VK_VERTEX_INPUT_RATE_VERTEX);
            VkVertexInputAttributeDescription.Buffer attributes = VkVertexInputAttributeDescription.calloc(2, stack);
            attributes.get(0).location(0).binding(0).format(VK_FORMAT_R32G32_SFLOAT).offset(0);
            attributes.get(1).location(1).binding(0).format(VK_FORMAT_R32G32_SFLOAT).offset(2 * Float.BYTES);
            VkPipelineVertexInputStateCreateInfo vertices = VkPipelineVertexInputStateCreateInfo.calloc(stack)
                    .sType$Default().pVertexBindingDescriptions(bindings).pVertexAttributeDescriptions(attributes);
            VkPipelineInputAssemblyStateCreateInfo assembly = VkPipelineInputAssemblyStateCreateInfo.calloc(stack)
                    .sType$Default().topology(VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST);
            VkPipelineViewportStateCreateInfo viewport = VkPipelineViewportStateCreateInfo.calloc(stack)
                    .sType$Default().viewportCount(1).scissorCount(1);
            VkPipelineRasterizationStateCreateInfo raster = VkPipelineRasterizationStateCreateInfo.calloc(stack)
                    .sType$Default().polygonMode(VK_POLYGON_MODE_FILL).cullMode(VK_CULL_MODE_NONE)
                    .frontFace(VK_FRONT_FACE_COUNTER_CLOCKWISE).lineWidth(1);
            VkPipelineMultisampleStateCreateInfo samples = VkPipelineMultisampleStateCreateInfo.calloc(stack)
                    .sType$Default().rasterizationSamples(sampleCount);
            VkPipelineColorBlendAttachmentState.Buffer attachment = VkPipelineColorBlendAttachmentState.calloc(1, stack);
            int packedFactors = blendFactors(rule);
            int source = packedFactors >>> 16;
            int destination = packedFactors & 0xFFFF;
            attachment.get(0).blendEnable(true).srcColorBlendFactor(source).dstColorBlendFactor(destination)
                    .srcAlphaBlendFactor(rule == MULTIPLY ? VK_BLEND_FACTOR_ZERO : source)
                    .dstAlphaBlendFactor(rule == MULTIPLY ? VK_BLEND_FACTOR_ONE : destination)
                    .colorBlendOp(VK_BLEND_OP_ADD).alphaBlendOp(VK_BLEND_OP_ADD)
                    .colorWriteMask(VK_COLOR_COMPONENT_R_BIT | VK_COLOR_COMPONENT_G_BIT |
                            VK_COLOR_COMPONENT_B_BIT | VK_COLOR_COMPONENT_A_BIT);
            VkPipelineColorBlendStateCreateInfo blend = VkPipelineColorBlendStateCreateInfo.calloc(stack)
                    .sType$Default().pAttachments(attachment);
            VkPipelineDynamicStateCreateInfo dynamic = VkPipelineDynamicStateCreateInfo.calloc(stack)
                    .sType$Default().pDynamicStates(stack.ints(VK_DYNAMIC_STATE_VIEWPORT, VK_DYNAMIC_STATE_SCISSOR));
            VkGraphicsPipelineCreateInfo.Buffer info = VkGraphicsPipelineCreateInfo.calloc(1, stack);
            info.get(0).sType$Default().pStages(shaders).pVertexInputState(vertices).pInputAssemblyState(assembly)
                    .pViewportState(viewport).pRasterizationState(raster).pMultisampleState(samples)
                    .pColorBlendState(blend).pDynamicState(dynamic).layout(layout).renderPass(renderPass);
            LongBuffer result = stack.mallocLong(1);
            VulkanRenderer.check(vkCreateGraphicsPipelines(device, VK_NULL_HANDLE, info, null, result),
                    "create graphics pipeline for composite " + rule);
            return result.get(0);
        }
    }

    static final int MULTIPLY = -1;

    private static int blendFactors(int rule) {
        switch (rule) {
            case MULTIPLY: return factors(VK_BLEND_FACTOR_DST_COLOR, VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA);
            case AlphaComposite.CLEAR: return factors(VK_BLEND_FACTOR_ZERO, VK_BLEND_FACTOR_ZERO);
            case AlphaComposite.SRC: return factors(VK_BLEND_FACTOR_ONE, VK_BLEND_FACTOR_ZERO);
            case AlphaComposite.SRC_OVER: return factors(VK_BLEND_FACTOR_ONE, VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA);
            case AlphaComposite.DST_OVER: return factors(VK_BLEND_FACTOR_ONE_MINUS_DST_ALPHA, VK_BLEND_FACTOR_ONE);
            case AlphaComposite.SRC_IN: return factors(VK_BLEND_FACTOR_DST_ALPHA, VK_BLEND_FACTOR_ZERO);
            case AlphaComposite.DST_IN: return factors(VK_BLEND_FACTOR_ZERO, VK_BLEND_FACTOR_SRC_ALPHA);
            case AlphaComposite.SRC_OUT: return factors(VK_BLEND_FACTOR_ONE_MINUS_DST_ALPHA, VK_BLEND_FACTOR_ZERO);
            case AlphaComposite.DST_OUT: return factors(VK_BLEND_FACTOR_ZERO, VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA);
            case AlphaComposite.SRC_ATOP: return factors(VK_BLEND_FACTOR_DST_ALPHA, VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA);
            case AlphaComposite.DST_ATOP: return factors(VK_BLEND_FACTOR_ONE_MINUS_DST_ALPHA, VK_BLEND_FACTOR_SRC_ALPHA);
            case AlphaComposite.XOR: return factors(VK_BLEND_FACTOR_ONE_MINUS_DST_ALPHA, VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA);
            default: throw new IllegalArgumentException("Unexpected AlphaComposite rule " + rule);
        }
    }

    private static int factors(int source, int destination) {
        return source << 16 | destination;
    }

    @Override
    public void close() {
        for (long pipeline : pipelines.values()) vkDestroyPipeline(device, pipeline, null);
        vkDestroyShaderModule(device, fragmentShader, null);
        vkDestroyShaderModule(device, vertexShader, null);
        vkDestroyPipelineLayout(device, layout, null);
        vkDestroyDescriptorSetLayout(device, descriptorLayout, null);
        vkDestroyRenderPass(device, overlayPass, null);
        vkDestroyRenderPass(device, renderPass, null);
    }
}
