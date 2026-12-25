package vulkan;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkComputePipelineCreateInfo;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkPipelineLayoutCreateInfo;
import org.lwjgl.vulkan.VkPipelineShaderStageCreateInfo;
import org.lwjgl.vulkan.VkPushConstantRange;
import org.lwjgl.vulkan.VkShaderModuleCreateInfo;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;

import static org.lwjgl.vulkan.VK10.*;

/** Minimal compute pipeline wrapper for full-screen/image-processing passes. */
public final class ComputePipeline {
    public long pipeline;
    public long layout;

    public static ComputePipeline create(VkDevice device, long descriptorSetLayout, ByteBuffer computeSpv) {
        return create(device, descriptorSetLayout, computeSpv, 128);
    }

    public static ComputePipeline create(VkDevice device, long descriptorSetLayout, ByteBuffer computeSpv,
                                         int pushConstantSize) {
        ComputePipeline result = new ComputePipeline();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            long module = createShaderModule(device, computeSpv);

            VkPipelineShaderStageCreateInfo stage = VkPipelineShaderStageCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO)
                    .stage(VK_SHADER_STAGE_COMPUTE_BIT)
                    .module(module)
                    .pName(stack.UTF8("main"));

            VkPushConstantRange.Buffer pushRange = null;
            if (pushConstantSize > 0) {
                pushRange = VkPushConstantRange.calloc(1, stack)
                        .stageFlags(VK_SHADER_STAGE_COMPUTE_BIT)
                        .offset(0)
                        .size(pushConstantSize);
            }

            VkPipelineLayoutCreateInfo layoutInfo = VkPipelineLayoutCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO);
            if (descriptorSetLayout != VK_NULL_HANDLE) {
                layoutInfo.pSetLayouts(stack.longs(descriptorSetLayout));
            }
            if (pushRange != null) {
                layoutInfo.pPushConstantRanges(pushRange);
            }

            LongBuffer pLayout = stack.mallocLong(1);
            if (vkCreatePipelineLayout(device, layoutInfo, null, pLayout) != VK_SUCCESS) {
                vkDestroyShaderModule(device, module, null);
                throw new RuntimeException("Failed to create compute pipeline layout");
            }
            result.layout = pLayout.get(0);

            VkComputePipelineCreateInfo.Buffer pipelineInfo = VkComputePipelineCreateInfo.calloc(1, stack)
                    .sType(VK_STRUCTURE_TYPE_COMPUTE_PIPELINE_CREATE_INFO)
                    .stage(stage)
                    .layout(result.layout);

            LongBuffer pPipeline = stack.mallocLong(1);
            int err = vkCreateComputePipelines(device, VK_NULL_HANDLE, pipelineInfo, null, pPipeline);
            vkDestroyShaderModule(device, module, null);
            if (err != VK_SUCCESS) {
                vkDestroyPipelineLayout(device, result.layout, null);
                result.layout = VK_NULL_HANDLE;
                throw new RuntimeException("Failed to create compute pipeline: " + err);
            }
            result.pipeline = pPipeline.get(0);
        }
        return result;
    }

    private static long createShaderModule(VkDevice device, ByteBuffer code) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkShaderModuleCreateInfo createInfo = VkShaderModuleCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO)
                    .pCode(code);
            LongBuffer pModule = stack.mallocLong(1);
            if (vkCreateShaderModule(device, createInfo, null, pModule) != VK_SUCCESS) {
                throw new RuntimeException("Failed to create compute shader module");
            }
            return pModule.get(0);
        }
    }

    public void destroy(VkDevice device) {
        if (pipeline != VK_NULL_HANDLE) {
            vkDestroyPipeline(device, pipeline, null);
            pipeline = VK_NULL_HANDLE;
        }
        if (layout != VK_NULL_HANDLE) {
            vkDestroyPipelineLayout(device, layout, null);
            layout = VK_NULL_HANDLE;
        }
    }
}
