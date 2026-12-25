package vulkan;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.List;

import static org.lwjgl.vulkan.VK10.*;

public class BloomPass {
    public VkDevice device;
    public VkPhysicalDevice physDevice;
    public long commandPool;
    public VkQueue queue;

    public int format;
    public int levels = 2;
    public boolean enabled = true;
    public float threshold = 1.0f;
    public float knee = 0.5f;
    public float intensity = 0.03f;

    public List<RenderTarget> targets = new ArrayList<>();   // 0=bright half, 1..4 downsampled
    public List<RenderTarget> upTargets = new ArrayList<>(); // upsample results
    public List<Long> framebuffers = new ArrayList<>();
    public List<Long> upFramebuffers = new ArrayList<>();
    public long colorRenderPass;
    public long sampler;

    public GraphicsPipeline brightPipeline;
    public GraphicsPipeline downPipeline;
    public GraphicsPipeline upPipeline;
    public long dualLayout;

    public List<DescriptorSet> descSets = new ArrayList<>();
    public long descPool;

    public long dummyImageView;
    public long dummyImage;
    public long dummyMemory;
    public long hdrImageView; // set by Renderer before resize

    public void create(VkDevice dev, VkPhysicalDevice phys, long cmdPool, VkQueue q) {
        this.device = dev;
        this.physDevice = phys;
        this.commandPool = cmdPool;
        this.queue = q;

        // Format check
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkFormatProperties props = VkFormatProperties.malloc(stack);
            vkGetPhysicalDeviceFormatProperties(phys, VK_FORMAT_B10G11R11_UFLOAT_PACK32, props);
            if ((props.optimalTilingFeatures() & VK_FORMAT_FEATURE_COLOR_ATTACHMENT_BIT) != 0 &&
                (props.optimalTilingFeatures() & VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT) != 0) {
                format = VK_FORMAT_B10G11R11_UFLOAT_PACK32;
            } else {
                format = VK_FORMAT_R16G16B16A16_SFLOAT;
            }
        }

        // Sampler
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkSamplerCreateInfo si = VkSamplerCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO)
                    .magFilter(VK_FILTER_LINEAR).minFilter(VK_FILTER_LINEAR)
                    .addressModeU(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .addressModeV(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .addressModeW(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .anisotropyEnable(false).maxAnisotropy(1f)
                    .borderColor(VK_BORDER_COLOR_INT_OPAQUE_BLACK)
                    .unnormalizedCoordinates(false).compareEnable(false)
                    .mipmapMode(VK_SAMPLER_MIPMAP_MODE_LINEAR)
                    .mipLodBias(0f).minLod(0f).maxLod(0f);
            java.nio.LongBuffer pS = stack.mallocLong(1);
            vkCreateSampler(device, si, null, pS);
            sampler = pS.get(0);
        }

        // Shared color-only render pass
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkAttachmentDescription.Buffer attachments = VkAttachmentDescription.calloc(1, stack);
            attachments.get(0)
                    .format(format)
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
            VkRenderPassCreateInfo rpInfo = VkRenderPassCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_RENDER_PASS_CREATE_INFO)
                    .pAttachments(attachments).pSubpasses(subpasses);
            java.nio.LongBuffer pRp = stack.mallocLong(1);
            vkCreateRenderPass(device, rpInfo, null, pRp);
            colorRenderPass = pRp.get(0);
        }

        // Dummy 1x1 black image
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageCreateInfo ii = VkImageCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO)
                    .imageType(VK_IMAGE_TYPE_2D)
                    .extent(e -> e.width(1).height(1).depth(1))
                    .mipLevels(1).arrayLayers(1).format(VK_FORMAT_R8G8B8A8_UNORM)
                    .tiling(VK_IMAGE_TILING_OPTIMAL).initialLayout(VK_IMAGE_LAYOUT_UNDEFINED)
                    .usage(VK_IMAGE_USAGE_SAMPLED_BIT).samples(VK_SAMPLE_COUNT_1_BIT)
                    .sharingMode(VK_SHARING_MODE_EXCLUSIVE);
            java.nio.LongBuffer pImg = stack.mallocLong(1);
            vkCreateImage(device, ii, null, pImg);
            dummyImage = pImg.get(0);
            VkMemoryRequirements mr = VkMemoryRequirements.malloc(stack);
            vkGetImageMemoryRequirements(device, dummyImage, mr);
            VkMemoryAllocateInfo ai = VkMemoryAllocateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO)
                    .allocationSize(mr.size())
                    .memoryTypeIndex(Buffer.findMemoryType(physDevice, mr.memoryTypeBits(), VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT));
            java.nio.LongBuffer pMem = stack.mallocLong(1);
            vkAllocateMemory(device, ai, null, pMem);
            dummyMemory = pMem.get(0);
            vkBindImageMemory(device, dummyImage, dummyMemory, 0);
            VkImageViewCreateInfo vi = VkImageViewCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO)
                    .image(dummyImage).viewType(VK_IMAGE_VIEW_TYPE_2D).format(VK_FORMAT_R8G8B8A8_UNORM)
                    .subresourceRange(r -> r.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).baseMipLevel(0).levelCount(1).baseArrayLayer(0).layerCount(1));
            java.nio.LongBuffer pV = stack.mallocLong(1);
            vkCreateImageView(device, vi, null, pV);
            dummyImageView = pV.get(0);
        }

        // Descriptor layout: 2 combined image samplers (src + accum)
        dualLayout = DescriptorSetsLayout.create(device,
                new int[]{ VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER },
                new int[]{ VK_SHADER_STAGE_FRAGMENT_BIT, VK_SHADER_STAGE_FRAGMENT_BIT }).layout;

        // layouts stored in pipeline.layout

        // Pipelines
        ByteBuffer vert = ShaderManager.loadSpv("shaders/composite_vert.spv");
        ByteBuffer brightFrag = ShaderManager.loadSpv("shaders/bloom_bright.spv");
        ByteBuffer downFrag = ShaderManager.loadSpv("shaders/bloom_down.spv");
        ByteBuffer upFrag = ShaderManager.loadSpv("shaders/bloom_up.spv");

        brightPipeline = GraphicsPipeline.create(device, colorRenderPass, dualLayout, vert, brightFrag, false);
        downPipeline = GraphicsPipeline.create(device, colorRenderPass, dualLayout, vert, downFrag, false);
        upPipeline = GraphicsPipeline.create(device, colorRenderPass, dualLayout, vert, upFrag, false);

        // Descriptor pool
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorPoolSize.Buffer poolSizes = VkDescriptorPoolSize.calloc(1, stack);
            poolSizes.get(0).type(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(20);
            VkDescriptorPoolCreateInfo poolInfo = VkDescriptorPoolCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO)
                    .pPoolSizes(poolSizes)
                    .maxSets(20);
            java.nio.LongBuffer pPoolL = stack.mallocLong(1);
            vkCreateDescriptorPool(device, poolInfo, null, pPoolL);
            descPool = pPoolL.get(0);
        }
    }

    public void resize(int w, int h) {
        // Destroy old targets/framebuffers/desc sets
        for (RenderTarget rt : targets) rt.destroy(device);
        targets.clear();
        for (RenderTarget rt : upTargets) rt.destroy(device);
        upTargets.clear();
        for (long fb : framebuffers) vkDestroyFramebuffer(device, fb, null);
        framebuffers.clear();
        for (long fb : upFramebuffers) vkDestroyFramebuffer(device, fb, null);
        upFramebuffers.clear();
        descSets.clear();

        int rw = Math.max(1, w / 2);
        int rh = Math.max(1, h / 2);
        for (int i = 0; i < levels; i++) {
            RenderTarget rt = RenderTarget.create(device, physDevice, format, Math.max(1, rw), Math.max(1, rh),
                    VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT);
            targets.add(rt);
            try (MemoryStack stack = MemoryStack.stackPush()) {
                java.nio.LongBuffer attachments = stack.longs(rt.imageView);
                VkFramebufferCreateInfo fbInfo = VkFramebufferCreateInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_FRAMEBUFFER_CREATE_INFO)
                        .renderPass(colorRenderPass)
                        .pAttachments(attachments)
                        .width(rt.width).height(rt.height).layers(1);
                java.nio.LongBuffer pFb = stack.mallocLong(1);
                vkCreateFramebuffer(device, fbInfo, null, pFb);
                framebuffers.add(pFb.get(0));
            }
            // upsample target same size
            RenderTarget urt = RenderTarget.create(device, physDevice, format, Math.max(1, rw), Math.max(1, rh),
                    VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT);
            upTargets.add(urt);
            try (MemoryStack stack = MemoryStack.stackPush()) {
                java.nio.LongBuffer attachments = stack.longs(urt.imageView);
                VkFramebufferCreateInfo fbInfo = VkFramebufferCreateInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_FRAMEBUFFER_CREATE_INFO)
                        .renderPass(colorRenderPass)
                        .pAttachments(attachments)
                        .width(urt.width).height(urt.height).layers(1);
                java.nio.LongBuffer pFb = stack.mallocLong(1);
                vkCreateFramebuffer(device, fbInfo, null, pFb);
                upFramebuffers.add(pFb.get(0));
            }
            rw = Math.max(1, rw / 2);
            rh = Math.max(1, rh / 2);
        }

        // Create descriptor sets: bright + (levels-1) down + (levels-1) up
        for (int i = 0; i < 1 + (levels - 1) + (levels - 1); i++) {
            descSets.add(DescriptorSet.allocate(device, descPool, dualLayout));
        }

        // Update descriptor sets (image views are fixed after resize)
        updateDesc(descSets.get(0), hdrImageView, sampler, dummyImageView, sampler);
        int idx = 1;
        for (int i = 1; i < levels; i++) {
            updateDesc(descSets.get(idx++), targets.get(i-1).imageView, sampler, dummyImageView, sampler);
        }
        for (int i = levels - 2; i >= 0; i--) {
            updateDesc(descSets.get(idx++), targets.get(i+1).imageView, sampler, targets.get(i).imageView, sampler);
        }
    }

    public void destroy() {
        for (RenderTarget rt : targets) rt.destroy(device);
        targets.clear();
        for (RenderTarget rt : upTargets) rt.destroy(device);
        upTargets.clear();
        for (long fb : framebuffers) vkDestroyFramebuffer(device, fb, null);
        framebuffers.clear();
        for (long fb : upFramebuffers) vkDestroyFramebuffer(device, fb, null);
        upFramebuffers.clear();
        if (brightPipeline != null) brightPipeline.destroy(device);
        if (downPipeline != null) downPipeline.destroy(device);
        if (upPipeline != null) upPipeline.destroy(device);
        brightPipeline = null; downPipeline = null; upPipeline = null;
        if (sampler != 0) vkDestroySampler(device, sampler, null);
        sampler = 0;
        if (dummyImageView != 0) vkDestroyImageView(device, dummyImageView, null);
        if (dummyImage != 0) vkDestroyImage(device, dummyImage, null);
        if (dummyMemory != 0) vkFreeMemory(device, dummyMemory, null);
        dummyImageView = 0; dummyImage = 0; dummyMemory = 0;
        if (colorRenderPass != 0) vkDestroyRenderPass(device, colorRenderPass, null);
        colorRenderPass = 0;
        if (descPool != 0) vkDestroyDescriptorPool(device, descPool, null);
        descPool = 0;
        if (dualLayout != 0) vkDestroyDescriptorSetLayout(device, dualLayout, null);
        dualLayout = 0;
    }

    private void updateDesc(DescriptorSet ds, long srcView, long srcSampler, long accumView, long accumSampler) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorImageInfo.Buffer i0 = VkDescriptorImageInfo.calloc(1, stack);
            i0.get(0).imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL).imageView(srcView).sampler(srcSampler);
            VkDescriptorImageInfo.Buffer i1 = VkDescriptorImageInfo.calloc(1, stack);
            i1.get(0).imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL).imageView(accumView).sampler(accumSampler);
            VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(2, stack);
            writes.get(0).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(ds.set).dstBinding(0).descriptorCount(1)
                    .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).pImageInfo(i0);
            writes.get(1).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(ds.set).dstBinding(1).descriptorCount(1)
                    .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).pImageInfo(i1);
            vkUpdateDescriptorSets(device, writes, null);
        }
    }

    private void pushConstants(org.lwjgl.vulkan.VkCommandBuffer cmd, long pipelineLayout, float[] data) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer buf = stack.malloc(data.length * 4);
            FloatBuffer fb = buf.asFloatBuffer();
            for (float f : data) fb.put(f);
            fb.flip();
            vkCmdPushConstants(cmd, pipelineLayout,
                    VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT, 0, buf);
        }
    }

    public void render(VulkanContext ctx, org.lwjgl.vulkan.VkCommandBuffer cmd, long hdrImageView, int w, int h) {
        if (!enabled || targets.isEmpty()) return;
        int idx = 0;

        // Bright pass: targets[0] (half) <- HDR
        ctx.beginRenderPass(cmd, colorRenderPass, framebuffers.get(0), targets.get(0).width, targets.get(0).height, 0,0,0, false);
        vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, brightPipeline.pipeline);
        vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, brightPipeline.layout, 0,
                new long[]{descSets.get(idx).set}, null);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer pc = stack.malloc(8);
            pc.asFloatBuffer().put(threshold).put(knee).flip();
            vkCmdPushConstants(cmd, brightPipeline.layout,
                    VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT, 0, pc);
        }
        vkCmdDraw(cmd, 3, 1, 0, 0);
        vkCmdEndRenderPass(cmd);
        idx++;

        // Downsample passes
        for (int i = 1; i < levels; i++) {
            ctx.beginRenderPass(cmd, colorRenderPass, framebuffers.get(i), targets.get(i).width, targets.get(i).height, 0,0,0, false);
            vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, downPipeline.pipeline);
            vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, downPipeline.layout, 0,
                    new long[]{descSets.get(idx).set}, null);
            float tsX = 1.0f / targets.get(i-1).width;
            float tsY = 1.0f / targets.get(i-1).height;
            try (MemoryStack stack = MemoryStack.stackPush()) {
                ByteBuffer pc = stack.malloc(8);
                pc.asFloatBuffer().put(tsX).put(tsY).flip();
                vkCmdPushConstants(cmd, downPipeline.layout,
                        VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT, 0, pc);
            }
            vkCmdDraw(cmd, 3, 1, 0, 0);
            vkCmdEndRenderPass(cmd);
            idx++;
        }

        // Upsample passes: from smallest to largest, accumulating
        for (int i = levels - 2; i >= 0; i--) {
            ctx.beginRenderPass(cmd, colorRenderPass, upFramebuffers.get(i), upTargets.get(i).width, upTargets.get(i).height, 0,0,0, false);
            vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, upPipeline.pipeline);
            vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, upPipeline.layout, 0,
                    new long[]{descSets.get(idx).set}, null);
            float tsX = 1.0f / targets.get(i+1).width;
            float tsY = 1.0f / targets.get(i+1).height;
            try (MemoryStack stack = MemoryStack.stackPush()) {
                ByteBuffer pc = stack.malloc(12);
                java.nio.FloatBuffer fb = pc.asFloatBuffer();
                fb.put(tsX).put(tsY).put(intensity);
                fb.flip();
                pc.limit(12);
                pc.position(0);
                vkCmdPushConstants(cmd, upPipeline.layout,
                        VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT, 0, pc);
            }
            vkCmdDraw(cmd, 3, 1, 0, 0);
            vkCmdEndRenderPass(cmd);
            idx++;
        }
    }

    public long getResultImageView() {
        if (upTargets.isEmpty()) return targets.isEmpty() ? 0 : targets.get(0).imageView;
        return upTargets.get(0).imageView;
    }

    /** Backing image for the composite bloom sampler. */
    public long getResultImage() {
        if (upTargets.isEmpty()) return targets.isEmpty() ? 0 : targets.get(0).image;
        return upTargets.get(0).image;
    }
}