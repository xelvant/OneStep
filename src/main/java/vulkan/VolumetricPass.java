package vulkan;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkAttachmentDescription;
import org.lwjgl.vulkan.VkAttachmentReference;
import org.lwjgl.vulkan.VkDescriptorBufferInfo;
import org.lwjgl.vulkan.VkDescriptorImageInfo;
import org.lwjgl.vulkan.VkDescriptorPoolCreateInfo;
import org.lwjgl.vulkan.VkDescriptorPoolSize;
import org.lwjgl.vulkan.VkDescriptorSetAllocateInfo;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkFramebufferCreateInfo;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkRenderPassCreateInfo;
import org.lwjgl.vulkan.VkSamplerCreateInfo;
import org.lwjgl.vulkan.VkSubpassDependency;
import org.lwjgl.vulkan.VkSubpassDescription;
import org.lwjgl.vulkan.VkWriteDescriptorSet;

import java.nio.LongBuffer;

import static org.lwjgl.vulkan.VK10.*;

/** Half-resolution depth-aware ray-marched volumetric scattering pass. */
public final class VolumetricPass {
    public long renderPass;
    public RenderTarget target;
    public long framebuffer;
    public long depthSampler;

    public DescriptorSetsLayout descLayout;
    public long descPool;
    public DescriptorSet descSet;
    public GraphicsPipeline pipeline;

    private long shadowView;
    private long shadowSampler;
    private long pointShadowView;
    private long pointShadowSampler;

    public void create(VkDevice device, VkPhysicalDevice physDevice,
                       Buffer cameraUbo, Buffer lightUbo, Buffer spotSsbo,
                       long sceneDepthView, long shadowMapView, long shadowMapSampler,
                       long pointShadowView, long pointShadowSampler,
                       int width, int height) {
        shadowView = shadowMapView;
        shadowSampler = shadowMapSampler;
        this.pointShadowView = pointShadowView;
        this.pointShadowSampler = pointShadowSampler;

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkAttachmentDescription.Buffer attachments = VkAttachmentDescription.calloc(1, stack);
            attachments.get(0)
                    .format(VK_FORMAT_R16G16B16A16_SFLOAT)
                    .samples(VK_SAMPLE_COUNT_1_BIT)
                    .loadOp(VK_ATTACHMENT_LOAD_OP_CLEAR)
                    .storeOp(VK_ATTACHMENT_STORE_OP_STORE)
                    .stencilLoadOp(VK_ATTACHMENT_LOAD_OP_DONT_CARE)
                    .stencilStoreOp(VK_ATTACHMENT_STORE_OP_DONT_CARE)
                    .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED)
                    .finalLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);

            VkAttachmentReference.Buffer colorRefs = VkAttachmentReference.calloc(1, stack);
            colorRefs.get(0).attachment(0).layout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
            VkSubpassDescription.Buffer subpasses = VkSubpassDescription.calloc(1, stack);
            subpasses.get(0).pipelineBindPoint(VK_PIPELINE_BIND_POINT_GRAPHICS)
                    .colorAttachmentCount(1).pColorAttachments(colorRefs);

            VkSubpassDependency.Buffer deps = VkSubpassDependency.calloc(2, stack);
            deps.get(0).srcSubpass(VK_SUBPASS_EXTERNAL).dstSubpass(0)
                    .srcStageMask(VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT)
                    .srcAccessMask(0)
                    .dstStageMask(VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT)
                    .dstAccessMask(VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT);
            deps.get(1).srcSubpass(0).dstSubpass(VK_SUBPASS_EXTERNAL)
                    .srcStageMask(VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT)
                    .srcAccessMask(VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT)
                    .dstStageMask(VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT)
                    .dstAccessMask(VK_ACCESS_SHADER_READ_BIT);

            VkRenderPassCreateInfo rpInfo = VkRenderPassCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_RENDER_PASS_CREATE_INFO)
                    .pAttachments(attachments).pSubpasses(subpasses).pDependencies(deps);
            LongBuffer pRp = stack.mallocLong(1);
            if (vkCreateRenderPass(device, rpInfo, null, pRp) != VK_SUCCESS) {
                throw new RuntimeException("Failed to create volumetric render pass");
            }
            renderPass = pRp.get(0);
        }

        descLayout = DescriptorSetsLayout.create(device, new int[]{
                        VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER,
                        VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER,
                        VK_DESCRIPTOR_TYPE_STORAGE_BUFFER,
                        VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,
                        VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,
                        VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER
                }, new int[]{
                        VK_SHADER_STAGE_FRAGMENT_BIT,
                        VK_SHADER_STAGE_FRAGMENT_BIT,
                        VK_SHADER_STAGE_FRAGMENT_BIT,
                        VK_SHADER_STAGE_FRAGMENT_BIT,
                        VK_SHADER_STAGE_FRAGMENT_BIT,
                        VK_SHADER_STAGE_FRAGMENT_BIT
                });

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorPoolSize.Buffer sizes = VkDescriptorPoolSize.calloc(3, stack);
            sizes.get(0).type(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).descriptorCount(2);
            sizes.get(1).type(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).descriptorCount(1);
            sizes.get(2).type(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(3);
            VkDescriptorPoolCreateInfo poolInfo = VkDescriptorPoolCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO)
                    .pPoolSizes(sizes).maxSets(1);
            LongBuffer pPool = stack.mallocLong(1);
            vkCreateDescriptorPool(device, poolInfo, null, pPool);
            descPool = pPool.get(0);
        }
        descSet = DescriptorSet.allocate(device, descPool, descLayout.layout);

        try (MemoryStack stack = MemoryStack.stackPush()) {
            // Nearest filtering: D32_SFLOAT depth is not guaranteed filterable.
            VkSamplerCreateInfo si = VkSamplerCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO)
                    .magFilter(VK_FILTER_NEAREST).minFilter(VK_FILTER_NEAREST)
                    .addressModeU(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .addressModeV(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .addressModeW(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .anisotropyEnable(false).maxAnisotropy(1f)
                    .borderColor(VK_BORDER_COLOR_FLOAT_OPAQUE_WHITE)
                    .unnormalizedCoordinates(false).compareEnable(false)
                    .mipmapMode(VK_SAMPLER_MIPMAP_MODE_NEAREST)
                    .mipLodBias(0f).minLod(0f).maxLod(0f);
            LongBuffer pS = stack.mallocLong(1);
            vkCreateSampler(device, si, null, pS);
            depthSampler = pS.get(0);
        }

        pipeline = GraphicsPipeline.create(device, renderPass, descLayout.layout,
                ShaderManager.loadSpv("shaders/composite_vert.spv"),
                ShaderManager.loadSpv("shaders/volumetric_frag.spv"), false);

        resize(device, physDevice, width, height);
        writeDescriptors(device, cameraUbo, lightUbo, spotSsbo, sceneDepthView);
    }

    private void writeDescriptors(VkDevice device, Buffer cameraUbo, Buffer lightUbo,
                                  Buffer spotSsbo, long sceneDepthView) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorBufferInfo.Buffer camInfo = VkDescriptorBufferInfo.calloc(1, stack)
                    .buffer(cameraUbo.buffer).offset(0).range(cameraUbo.size);
            VkDescriptorBufferInfo.Buffer lightInfo = VkDescriptorBufferInfo.calloc(1, stack)
                    .buffer(lightUbo.buffer).offset(0).range(lightUbo.size);
            VkDescriptorBufferInfo.Buffer spotInfo = VkDescriptorBufferInfo.calloc(1, stack)
                    .buffer(spotSsbo.buffer).offset(0).range(spotSsbo.size);
            VkDescriptorImageInfo.Buffer depthInfo = VkDescriptorImageInfo.calloc(1, stack);
            depthInfo.get(0).imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
                    .imageView(sceneDepthView).sampler(depthSampler);
            VkDescriptorImageInfo.Buffer shadowInfo = VkDescriptorImageInfo.calloc(1, stack);
            shadowInfo.get(0).imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
                    .imageView(shadowView).sampler(shadowSampler);
            VkDescriptorImageInfo.Buffer pointShadowInfo = VkDescriptorImageInfo.calloc(1, stack);
            pointShadowInfo.get(0).imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
                    .imageView(pointShadowView).sampler(pointShadowSampler);

            VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(6, stack);
            writes.get(0).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                    .dstSet(descSet.set).dstBinding(0).descriptorCount(1)
                    .descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).pBufferInfo(camInfo);
            writes.get(1).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                    .dstSet(descSet.set).dstBinding(1).descriptorCount(1)
                    .descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).pBufferInfo(lightInfo);
            writes.get(2).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                    .dstSet(descSet.set).dstBinding(2).descriptorCount(1)
                    .descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).pBufferInfo(spotInfo);
            writes.get(3).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                    .dstSet(descSet.set).dstBinding(3).descriptorCount(1)
                    .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).pImageInfo(depthInfo);
            writes.get(4).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                    .dstSet(descSet.set).dstBinding(4).descriptorCount(1)
                    .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).pImageInfo(shadowInfo);
            writes.get(5).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                    .dstSet(descSet.set).dstBinding(5).descriptorCount(1)
                    .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .pImageInfo(pointShadowInfo);
            vkUpdateDescriptorSets(device, writes, null);
        }
    }

    public void updateDepthView(VkDevice device, Buffer cameraUbo, Buffer lightUbo,
                                Buffer spotSsbo, long sceneDepthView) {
        writeDescriptors(device, cameraUbo, lightUbo, spotSsbo, sceneDepthView);
    }

    public void resize(VkDevice device, VkPhysicalDevice physDevice, int width, int height) {
        int w = Math.max(1, width / 2);
        int h = Math.max(1, height / 2);
        if (framebuffer != 0) vkDestroyFramebuffer(device, framebuffer, null);
        if (target != null) target.destroy(device);
        target = RenderTarget.create(device, physDevice, VK_FORMAT_R16G16B16A16_SFLOAT, w, h,
                VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer attachments = stack.longs(target.imageView);
            VkFramebufferCreateInfo fbInfo = VkFramebufferCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_FRAMEBUFFER_CREATE_INFO)
                    .renderPass(renderPass)
                    .pAttachments(attachments).width(w).height(h).layers(1);
            LongBuffer pFb = stack.mallocLong(1);
            if (vkCreateFramebuffer(device, fbInfo, null, pFb) != VK_SUCCESS) {
                throw new RuntimeException("Failed to create volumetric framebuffer");
            }
            framebuffer = pFb.get(0);
        }
    }

    public void destroy(VkDevice device) {
        if (pipeline != null) { pipeline.destroy(device); pipeline = null; }
        if (framebuffer != 0) { vkDestroyFramebuffer(device, framebuffer, null); framebuffer = 0; }
        if (target != null) { target.destroy(device); target = null; }
        if (depthSampler != 0) { vkDestroySampler(device, depthSampler, null); depthSampler = 0; }
        if (descPool != 0) { vkDestroyDescriptorPool(device, descPool, null); descPool = 0; }
        if (descLayout != null) { descLayout.destroy(device); descLayout = null; }
        if (renderPass != 0) { vkDestroyRenderPass(device, renderPass, null); renderPass = 0; }
    }
}
