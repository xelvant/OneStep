package vulkan;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;

import static org.lwjgl.vulkan.VK10.*;

public class GraphicsPipeline {
    public long pipeline;
    public long layout;

    public enum VertexFormat {
        /** pos3, uv2, normal3, tangent3, material(float slot) = 48 bytes. */
        PBR(MeshLayout.PBR_STRIDE),
        /** pos2, uv2, color4 = 32 bytes. */
        GUI(MeshLayout.GUI_STRIDE),
        /** pos3, color4 = 28 bytes. */
        LINE(MeshLayout.LINE_STRIDE),
        /** pos3 only = 12 bytes. Water plane vertices. */
        WATER(MeshLayout.WATER_STRIDE),
        /** pos3 only, but bound from the 48-byte PBR vertex buffer in the depth pass. */
        DEPTH(MeshLayout.PBR_STRIDE),
        /** pos2, uv2, packed sRGB RGBA8, params4, geom4, clip4, clipParams4 = 84 bytes. */
        CANVAS(MeshLayout.CANVAS_STRIDE),
        /** pos3, normal3, uv2, color4, layer/material/flags/face = 64 bytes. M3b chunk meshes. */
        CHUNK(MeshLayout.CHUNK_STRIDE),
        /** pos3, normal3, uv2, color4 = 48 bytes. M3x immediate solid primitives. */
        DRAW3D(MeshLayout.DRAW3D_STRIDE),
        /** pos3 at offset 0, bound from the 64-byte CHUNK vertex buffer in the shadow pass. */
        CHUNK_SHADOW(MeshLayout.CHUNK_STRIDE);

        public final int stride;
        VertexFormat(int stride) { this.stride = stride; }
    }

    public static final class MeshLayout {
        public static final int PBR_STRIDE = (3 + 2 + 3 + 3 + 1) * Float.BYTES;
        public static final int GUI_STRIDE = (2 + 2 + 4) * Float.BYTES;
        public static final int LINE_STRIDE = (3 + 4) * Float.BYTES;
        public static final int WATER_STRIDE = 3 * Float.BYTES;
        public static final int CANVAS_STRIDE = 2 * Float.BYTES + 2 * Float.BYTES + 4
                + 4 * Float.BYTES + 4 * Float.BYTES + 4 * Float.BYTES + 4 * Float.BYTES;
        public static final int CHUNK_STRIDE = (3 + 3 + 2 + 4 + 4) * Float.BYTES;
        public static final int DRAW3D_STRIDE = (3 + 3 + 2 + 4) * Float.BYTES;
    }

    /** Backward-compatible PBR pipeline. */
    public static GraphicsPipeline create(VkDevice device, long renderPass,
                                          long descSetLayout, ByteBuffer vertSpv, ByteBuffer fragSpv, boolean hasVertexInput) {
        return create(device, renderPass, descSetLayout, vertSpv, fragSpv,
                hasVertexInput ? VertexFormat.PBR : null,
                hasVertexInput, hasVertexInput, false,
                VK_COMPARE_OP_LESS, VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST);
    }

    /**
     * Full configuration used by the GUI (no depth, blending, GUI vertices) and
     * the gizmo (line topology, depth test, no depth write).
     */
    public static GraphicsPipeline create(VkDevice device, long renderPass,
                                          long descSetLayout, ByteBuffer vertSpv, ByteBuffer fragSpv,
                                          VertexFormat format, boolean depthTest, boolean depthWrite,
                                          boolean blend, int depthCompareOp, int topology) {
        return create(device, renderPass, descSetLayout, vertSpv, fragSpv, format, depthTest, depthWrite,
                blend, depthCompareOp, topology, 1, 128);
    }

    /** Full configuration with explicit color-attachment and push-constant sizes. */
    public static GraphicsPipeline create(VkDevice device, long renderPass,
                                          long descSetLayout, ByteBuffer vertSpv, ByteBuffer fragSpv,
                                          VertexFormat format, boolean depthTest, boolean depthWrite,
                                          boolean blend, int depthCompareOp, int topology,
                                          int colorAttachmentCount, int pushConstantSize) {
        return create(device, renderPass, descSetLayout, vertSpv, fragSpv, format,
                depthTest, depthWrite, blend, depthCompareOp, topology, colorAttachmentCount,
                pushConstantSize, VK_BLEND_FACTOR_SRC_ALPHA, VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA,
                VK_BLEND_OP_ADD, VK_BLEND_FACTOR_ONE, VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA,
                VK_BLEND_OP_ADD);
    }

    /** Full configuration with explicit blend factors. Used by Canvas/Sprite blend variants. */
    public static GraphicsPipeline create(VkDevice device, long renderPass,
                                          long descSetLayout, ByteBuffer vertSpv, ByteBuffer fragSpv,
                                          VertexFormat format, boolean depthTest, boolean depthWrite,
                                          boolean blend, int depthCompareOp, int topology,
                                          int colorAttachmentCount, int pushConstantSize,
                                          int srcColorFactor, int dstColorFactor, int colorOp,
                                          int srcAlphaFactor, int dstAlphaFactor, int alphaOp) {
        return create(device, renderPass, descSetLayout, vertSpv, fragSpv, format, depthTest, depthWrite,
                blend, depthCompareOp, topology, colorAttachmentCount, pushConstantSize,
                srcColorFactor, dstColorFactor, colorOp, srcAlphaFactor, dstAlphaFactor, alphaOp,
                VK_CULL_MODE_NONE);
    }

    /** M3x variant: full configuration including the rasterizer cull mode. */
    public static GraphicsPipeline create(VkDevice device, long renderPass,
                                          long descSetLayout, ByteBuffer vertSpv, ByteBuffer fragSpv,
                                          VertexFormat format, boolean depthTest, boolean depthWrite,
                                          boolean blend, int depthCompareOp, int topology,
                                          int colorAttachmentCount, int pushConstantSize,
                                          int srcColorFactor, int dstColorFactor, int colorOp,
                                          int srcAlphaFactor, int dstAlphaFactor, int alphaOp,
                                          int cullMode) {
        // Legacy callers use 0 to mean "no descriptor sets". Passing a zero handle
        // in pSetLayouts is invalid unless graphicsPipelineLibrary is enabled.
        long[] setLayouts = descSetLayout == 0L ? null : new long[]{descSetLayout};
        return createInternal(device, renderPass, setLayouts, vertSpv, fragSpv,
                format, depthTest, depthWrite, blend, depthCompareOp, topology,
                colorAttachmentCount, pushConstantSize, srcColorFactor, dstColorFactor, colorOp,
                srcAlphaFactor, dstAlphaFactor, alphaOp, cullMode);
    }

    /** M5 variant: full configuration with multiple descriptor set layouts. */
    public static GraphicsPipeline create(VkDevice device, long renderPass,
                                          long[] descSetLayouts, ByteBuffer vertSpv, ByteBuffer fragSpv,
                                          VertexFormat format, boolean depthTest, boolean depthWrite,
                                          boolean blend, int depthCompareOp, int topology,
                                          int colorAttachmentCount, int pushConstantSize,
                                          int srcColorFactor, int dstColorFactor, int colorOp,
                                          int srcAlphaFactor, int dstAlphaFactor, int alphaOp,
                                          int cullMode) {
        return createInternal(device, renderPass, descSetLayouts, vertSpv, fragSpv,
                format, depthTest, depthWrite, blend, depthCompareOp, topology,
                colorAttachmentCount, pushConstantSize, srcColorFactor, dstColorFactor, colorOp,
                srcAlphaFactor, dstAlphaFactor, alphaOp, cullMode);
    }

    private static GraphicsPipeline createInternal(VkDevice device, long renderPass,
                                                   long[] descSetLayouts, ByteBuffer vertSpv, ByteBuffer fragSpv,
                                                   VertexFormat format, boolean depthTest, boolean depthWrite,
                                                   boolean blend, int depthCompareOp, int topology,
                                                   int colorAttachmentCount, int pushConstantSize,
                                                   int srcColorFactor, int dstColorFactor, int colorOp,
                                                   int srcAlphaFactor, int dstAlphaFactor, int alphaOp,
                                                   int cullMode) {
        GraphicsPipeline gp = new GraphicsPipeline();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            long vertModule = createShaderModule(device, vertSpv);
            long fragModule = createShaderModule(device, fragSpv);

            VkPipelineShaderStageCreateInfo.Buffer stages = VkPipelineShaderStageCreateInfo.calloc(2, stack);
            stages.get(0)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO)
                    .stage(VK_SHADER_STAGE_VERTEX_BIT)
                    .module(vertModule)
                    .pName(stack.UTF8("main"));
            stages.get(1)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO)
                    .stage(VK_SHADER_STAGE_FRAGMENT_BIT)
                    .module(fragModule)
                    .pName(stack.UTF8("main"));

            VkPipelineVertexInputStateCreateInfo vertexInput;
            if (format == null) {
                vertexInput = VkPipelineVertexInputStateCreateInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_PIPELINE_VERTEX_INPUT_STATE_CREATE_INFO);
            } else {
                VkVertexInputBindingDescription.Buffer bindingDesc = VkVertexInputBindingDescription.calloc(1, stack)
                        .binding(0).stride(format.stride).inputRate(VK_VERTEX_INPUT_RATE_VERTEX);

                int attributeCount = format == VertexFormat.PBR ? 5
                        : format == VertexFormat.CANVAS ? 7
                        : format == VertexFormat.CHUNK ? 5
                        : format == VertexFormat.DRAW3D ? 4
                        : format == VertexFormat.GUI ? 3
                        : format == VertexFormat.WATER || format == VertexFormat.DEPTH
                        || format == VertexFormat.CHUNK_SHADOW ? 1 : 2;
                VkVertexInputAttributeDescription.Buffer attrDesc = VkVertexInputAttributeDescription.calloc(attributeCount, stack);
                if (format == VertexFormat.WATER || format == VertexFormat.DEPTH
                        || format == VertexFormat.CHUNK_SHADOW) {
                    attrDesc.get(0).binding(0).location(0).format(VK_FORMAT_R32G32B32_SFLOAT).offset(0);
                } else if (format == VertexFormat.PBR) {
                    attrDesc.get(0).binding(0).location(0).format(VK_FORMAT_R32G32B32_SFLOAT).offset(0);
                    attrDesc.get(1).binding(0).location(1).format(VK_FORMAT_R32G32_SFLOAT).offset(3 * Float.BYTES);
                    attrDesc.get(2).binding(0).location(2).format(VK_FORMAT_R32G32B32_SFLOAT).offset(5 * Float.BYTES);
                    attrDesc.get(3).binding(0).location(3).format(VK_FORMAT_R32G32B32_SFLOAT).offset(8 * Float.BYTES);
                    attrDesc.get(4).binding(0).location(4).format(VK_FORMAT_R32_SFLOAT).offset(11 * Float.BYTES);
                } else if (format == VertexFormat.CANVAS) {
                    attrDesc.get(0).binding(0).location(0).format(VK_FORMAT_R32G32_SFLOAT).offset(0);
                    attrDesc.get(1).binding(0).location(1).format(VK_FORMAT_R32G32_SFLOAT).offset(2 * Float.BYTES);
                    attrDesc.get(2).binding(0).location(2).format(VK_FORMAT_R8G8B8A8_UNORM).offset(4 * Float.BYTES);
                    attrDesc.get(3).binding(0).location(3).format(VK_FORMAT_R32G32B32A32_SFLOAT).offset(5 * Float.BYTES);
                    attrDesc.get(4).binding(0).location(4).format(VK_FORMAT_R32G32B32A32_SFLOAT).offset(9 * Float.BYTES);
                    attrDesc.get(5).binding(0).location(5).format(VK_FORMAT_R32G32B32A32_SFLOAT).offset(13 * Float.BYTES);
                    attrDesc.get(6).binding(0).location(6).format(VK_FORMAT_R32G32B32A32_SFLOAT).offset(17 * Float.BYTES);
                } else if (format == VertexFormat.DRAW3D) {
                    attrDesc.get(0).binding(0).location(0).format(VK_FORMAT_R32G32B32_SFLOAT).offset(0);
                    attrDesc.get(1).binding(0).location(1).format(VK_FORMAT_R32G32B32_SFLOAT).offset(3 * Float.BYTES);
                    attrDesc.get(2).binding(0).location(2).format(VK_FORMAT_R32G32_SFLOAT).offset(6 * Float.BYTES);
                    attrDesc.get(3).binding(0).location(3).format(VK_FORMAT_R32G32B32A32_SFLOAT).offset(8 * Float.BYTES);
                } else if (format == VertexFormat.GUI) {
                    attrDesc.get(0).binding(0).location(0).format(VK_FORMAT_R32G32_SFLOAT).offset(0);
                    attrDesc.get(1).binding(0).location(1).format(VK_FORMAT_R32G32_SFLOAT).offset(2 * Float.BYTES);
                    attrDesc.get(2).binding(0).location(2).format(VK_FORMAT_R32G32B32A32_SFLOAT).offset(4 * Float.BYTES);
                } else if (format == VertexFormat.CHUNK) {
                    attrDesc.get(0).binding(0).location(0).format(VK_FORMAT_R32G32B32_SFLOAT).offset(0);
                    attrDesc.get(1).binding(0).location(1).format(VK_FORMAT_R32G32B32_SFLOAT).offset(3 * Float.BYTES);
                    attrDesc.get(2).binding(0).location(2).format(VK_FORMAT_R32G32_SFLOAT).offset(6 * Float.BYTES);
                    attrDesc.get(3).binding(0).location(3).format(VK_FORMAT_R32G32B32A32_SFLOAT).offset(8 * Float.BYTES);
                    attrDesc.get(4).binding(0).location(4).format(VK_FORMAT_R32G32B32A32_SFLOAT).offset(12 * Float.BYTES);
                } else {
                    attrDesc.get(0).binding(0).location(0).format(VK_FORMAT_R32G32B32_SFLOAT).offset(0);
                    attrDesc.get(1).binding(0).location(1).format(VK_FORMAT_R32G32B32A32_SFLOAT).offset(3 * Float.BYTES);
                }
                vertexInput = VkPipelineVertexInputStateCreateInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_PIPELINE_VERTEX_INPUT_STATE_CREATE_INFO)
                        .pVertexBindingDescriptions(bindingDesc)
                        .pVertexAttributeDescriptions(attrDesc);
            }

            VkPipelineInputAssemblyStateCreateInfo inputAssembly = VkPipelineInputAssemblyStateCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_INPUT_ASSEMBLY_STATE_CREATE_INFO)
                    .topology(topology)
                    .primitiveRestartEnable(false);

            VkPipelineViewportStateCreateInfo viewportState = VkPipelineViewportStateCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_VIEWPORT_STATE_CREATE_INFO)
                    .viewportCount(1)
                    .scissorCount(1);

            // Line pipelines set VK_DYNAMIC_STATE_LINE_WIDTH so the gizmo/structure wireframes
            // can use real Vulkan line rasterization width instead of stacked line geometry.
            int[] dynamicStates = topology == VK_PRIMITIVE_TOPOLOGY_LINE_LIST
                    ? new int[]{VK_DYNAMIC_STATE_VIEWPORT, VK_DYNAMIC_STATE_SCISSOR,
                            VK_DYNAMIC_STATE_LINE_WIDTH}
                    : new int[]{VK_DYNAMIC_STATE_VIEWPORT, VK_DYNAMIC_STATE_SCISSOR};
            VkPipelineDynamicStateCreateInfo dynamicState = VkPipelineDynamicStateCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_DYNAMIC_STATE_CREATE_INFO)
                    .pDynamicStates(stack.ints(dynamicStates));

            VkPipelineRasterizationStateCreateInfo rasterizer = VkPipelineRasterizationStateCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_RASTERIZATION_STATE_CREATE_INFO)
                    .depthClampEnable(false)
                    .rasterizerDiscardEnable(false)
                    .polygonMode(VK_POLYGON_MODE_FILL)
                    .lineWidth(1.0f)
                    .cullMode(cullMode)
                    .frontFace(VK_FRONT_FACE_COUNTER_CLOCKWISE)
                    .depthBiasEnable(false);

            VkPipelineMultisampleStateCreateInfo multisampling = VkPipelineMultisampleStateCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_MULTISAMPLE_STATE_CREATE_INFO)
                    .sampleShadingEnable(false)
                    .rasterizationSamples(VK_SAMPLE_COUNT_1_BIT);

            VkPipelineDepthStencilStateCreateInfo depthStencil = VkPipelineDepthStencilStateCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_DEPTH_STENCIL_STATE_CREATE_INFO)
                    .depthTestEnable(depthTest)
                    .depthWriteEnable(depthWrite)
                    .depthCompareOp(depthCompareOp)
                    .depthBoundsTestEnable(false)
                    .stencilTestEnable(false);

            VkPipelineColorBlendAttachmentState.Buffer colorBlendAttachment =
                    VkPipelineColorBlendAttachmentState.calloc(colorAttachmentCount, stack);
            for (int i = 0; i < colorAttachmentCount; i++) {
                colorBlendAttachment.get(i)
                        .colorWriteMask(VK_COLOR_COMPONENT_R_BIT | VK_COLOR_COMPONENT_G_BIT
                                | VK_COLOR_COMPONENT_B_BIT | VK_COLOR_COMPONENT_A_BIT)
                        .blendEnable(blend);
                if (blend) {
                    colorBlendAttachment.get(i)
                            .srcColorBlendFactor(srcColorFactor)
                            .dstColorBlendFactor(dstColorFactor)
                            .colorBlendOp(colorOp)
                            .srcAlphaBlendFactor(srcAlphaFactor)
                            .dstAlphaBlendFactor(dstAlphaFactor)
                            .alphaBlendOp(alphaOp);
                }
            }
            VkPipelineColorBlendStateCreateInfo colorBlending = VkPipelineColorBlendStateCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_COLOR_BLEND_STATE_CREATE_INFO)
                    .logicOpEnable(false)
                    .pAttachments(colorBlendAttachment);

            VkPushConstantRange.Buffer pushRange = VkPushConstantRange.calloc(pushConstantSize > 0 ? 1 : 0, stack);
            if (pushConstantSize > 0) {
                pushRange.get(0).stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT | VK_SHADER_STAGE_VERTEX_BIT)
                        .offset(0).size(pushConstantSize);
            }
            if (descSetLayouts != null) {
                for (int i = 0; i < descSetLayouts.length; i++) {
                    if (descSetLayouts[i] == 0L) {
                        throw new IllegalArgumentException(
                                "Descriptor set layout " + i + " is VK_NULL_HANDLE");
                    }
                }
            }
            VkPipelineLayoutCreateInfo pipelineLayoutInfo = VkPipelineLayoutCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO);
            if (descSetLayouts != null && descSetLayouts.length > 0) {
                pipelineLayoutInfo.pSetLayouts(stack.longs(descSetLayouts));
            }
            pipelineLayoutInfo.pPushConstantRanges(pushRange);

            LongBuffer pPipelineLayout = stack.mallocLong(1);
            if (vkCreatePipelineLayout(device, pipelineLayoutInfo, null, pPipelineLayout) != VK_SUCCESS) {
                throw new RuntimeException("Failed to create pipeline layout");
            }
            gp.layout = pPipelineLayout.get(0);

            VkGraphicsPipelineCreateInfo.Buffer pipelineInfo = VkGraphicsPipelineCreateInfo.calloc(1, stack)
                    .sType(VK_STRUCTURE_TYPE_GRAPHICS_PIPELINE_CREATE_INFO)
                    .pStages(stages)
                    .pVertexInputState(vertexInput)
                    .pInputAssemblyState(inputAssembly)
                    .pViewportState(viewportState)
                    .pRasterizationState(rasterizer)
                    .pMultisampleState(multisampling)
                    .pDepthStencilState(depthStencil)
                    .pColorBlendState(colorBlending)
                    .pDynamicState(dynamicState)
                    .layout(gp.layout)
                    .renderPass(renderPass)
                    .subpass(0);
            LongBuffer pPipeline = stack.mallocLong(1);
            if (vkCreateGraphicsPipelines(device, VK_NULL_HANDLE, pipelineInfo, null, pPipeline) != VK_SUCCESS) {
                throw new RuntimeException("Failed to create graphics pipeline");
            }
            gp.pipeline = pPipeline.get(0);

            vkDestroyShaderModule(device, vertModule, null);
            vkDestroyShaderModule(device, fragModule, null);
        }
        return gp;
    }

    private static long createShaderModule(VkDevice device, ByteBuffer code) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkShaderModuleCreateInfo createInfo = VkShaderModuleCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO)
                    .pCode(code);
            LongBuffer pModule = stack.mallocLong(1);
            if (vkCreateShaderModule(device, createInfo, null, pModule) != VK_SUCCESS) {
                throw new RuntimeException("Failed to create shader module");
            }
            return pModule.get(0);
        }
    }

    public void destroy(VkDevice device) {
        vkDestroyPipeline(device, pipeline, null);
        vkDestroyPipelineLayout(device, layout, null);
    }
}
