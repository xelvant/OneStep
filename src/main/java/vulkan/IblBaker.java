package vulkan;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkCommandBufferAllocateInfo;
import org.lwjgl.vulkan.VkCommandBufferBeginInfo;
import org.lwjgl.vulkan.VkDescriptorImageInfo;
import org.lwjgl.vulkan.VkDescriptorPoolCreateInfo;
import org.lwjgl.vulkan.VkDescriptorPoolSize;
import org.lwjgl.vulkan.VkDescriptorSetLayoutBinding;
import org.lwjgl.vulkan.VkDescriptorSetLayoutCreateInfo;
import org.lwjgl.vulkan.VkFramebufferCreateInfo;
import org.lwjgl.vulkan.VkImageCreateInfo;
import org.lwjgl.vulkan.VkImageViewCreateInfo;
import org.lwjgl.vulkan.VkMemoryAllocateInfo;
import org.lwjgl.vulkan.VkMemoryRequirements;
import org.lwjgl.vulkan.VkRenderPassCreateInfo;
import org.lwjgl.vulkan.VkSamplerCreateInfo;
import org.lwjgl.vulkan.VkSubpassDependency;
import org.lwjgl.vulkan.VkSubpassDescription;
import org.lwjgl.vulkan.VkAttachmentDescription;
import org.lwjgl.vulkan.VkAttachmentReference;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkFenceCreateInfo;
import org.lwjgl.vulkan.VkImageMemoryBarrier;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkQueue;
import org.lwjgl.vulkan.VkSubmitInfo;
import org.lwjgl.vulkan.VkViewport;
import org.lwjgl.vulkan.VkRect2D;
import org.lwjgl.vulkan.VkWriteDescriptorSet;
import org.lwjgl.vulkan.VkRenderPassBeginInfo;
import org.lwjgl.vulkan.VkClearValue;
import org.lwjgl.system.Pointer;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;

import static org.lwjgl.vulkan.VK10.*;

/**
 * Bakes the split-sum IBL tables from the scene reflection probe:
 *   BRDF LUT  -> 2D RGBA16F
 *   irradiance -> cosine-convolved cube map
 *   prefiltered specular -> GGX-convolved mips of the probe cube
 */
public final class IblBaker {
    public static final int BRDF_SIZE = 256;
    public static final int IRRADIANCE_SIZE = 64;
    public static final int PREFILTERED_SIZE = 128;
    public static final int MIP_LEVELS = 5;
    public static final int FACES = 6;

    private VkDevice device;

    private long renderPass;
    private RenderTarget brdfLut;
    private long brdfFramebuffer;
    private GraphicsPipeline brdfPipeline;
    private GraphicsPipeline irradiancePipeline;
    private GraphicsPipeline prefilterPipeline;
    private boolean brdfBaked;

    private long irradianceImage;
    private long irradianceMemory;
    private long irradianceCubeView;
    private final long[] irradianceFaceViews = new long[FACES];
    private final long[] irradianceFramebuffers = new long[FACES];

    private long prefilteredImage;
    private long prefilteredMemory;
    private long prefilteredCubeView;
    private final long[][] prefilteredFaceViews = new long[MIP_LEVELS][FACES];
    private final long[][] prefilteredFramebuffers = new long[MIP_LEVELS][FACES];

    private DescriptorSetsLayout cubeDescLayout;
    private long cubeDescPool;
    private DescriptorSet cubeDescSet;
    private long sourceSampler;

    public RenderTarget brdfLut() { return brdfLut; }
    public long irradianceCubeView() { return irradianceCubeView; }
    public long prefilteredCubeView() { return prefilteredCubeView; }

    public void create(VkDevice device, VkPhysicalDevice physicalDevice,
                       long commandPool, VkQueue queue) {
        this.device = device;
        createRenderPass();

        brdfLut = RenderTarget.create(device, physicalDevice, VK_FORMAT_R16G16B16A16_SFLOAT,
                BRDF_SIZE, BRDF_SIZE,
                VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT);
        brdfFramebuffer = createFramebuffer(brdfLut.imageView, BRDF_SIZE);

        createIrradianceCube(device, physicalDevice);
        createPrefilteredCube(device, physicalDevice);
        createDescriptors();
        createPipelines();
        transitionTargetsToShaderRead(commandPool, queue);
    }

    /** Descriptors declare SHADER_READ_ONLY, so put freshly created targets there once. */
    private void transitionTargetsToShaderRead(long commandPool, VkQueue queue) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkCommandBufferAllocateInfo alloc = VkCommandBufferAllocateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO)
                    .commandPool(commandPool).level(VK_COMMAND_BUFFER_LEVEL_PRIMARY)
                    .commandBufferCount(1);
            PointerBuffer pCmd = stack.mallocPointer(1);
            vkAllocateCommandBuffers(device, alloc, pCmd);
            VkCommandBuffer cmd = new VkCommandBuffer(pCmd.get(0), device);

            VkCommandBufferBeginInfo begin = VkCommandBufferBeginInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO)
                    .flags(VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT);
            vkBeginCommandBuffer(cmd, begin);

            VkImageMemoryBarrier.Buffer barriers = VkImageMemoryBarrier.calloc(3, stack);
            barriers.get(0).sType(VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER)
                    .oldLayout(VK_IMAGE_LAYOUT_UNDEFINED)
                    .newLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
                    .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .image(brdfLut.image)
                    .subresourceRange(r -> r.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                            .baseMipLevel(0).levelCount(1).baseArrayLayer(0).layerCount(1));
            barriers.get(1).sType(VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER)
                    .oldLayout(VK_IMAGE_LAYOUT_UNDEFINED)
                    .newLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
                    .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .image(irradianceImage)
                    .subresourceRange(r -> r.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                            .baseMipLevel(0).levelCount(1).baseArrayLayer(0).layerCount(FACES));
            barriers.get(2).sType(VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER)
                    .oldLayout(VK_IMAGE_LAYOUT_UNDEFINED)
                    .newLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
                    .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .image(prefilteredImage)
                    .subresourceRange(r -> r.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                            .baseMipLevel(0).levelCount(MIP_LEVELS)
                            .baseArrayLayer(0).layerCount(FACES));
            vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,
                    VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, 0, null, null, barriers);
            vkEndCommandBuffer(cmd);

            VkSubmitInfo submit = VkSubmitInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_SUBMIT_INFO)
                    .pCommandBuffers(pCmd);
            VkFenceCreateInfo fenceInfo = VkFenceCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_FENCE_CREATE_INFO);
            LongBuffer pFence = stack.mallocLong(1);
            vkCreateFence(device, fenceInfo, null, pFence);
            long fence = pFence.get(0);
            vkQueueSubmit(queue, submit, fence);
            vkWaitForFences(device, pFence, true, Long.MAX_VALUE);
            vkDestroyFence(device, fence, null);
            vkFreeCommandBuffers(device, commandPool, pCmd);
        }
    }

    private void createRenderPass() {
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

            VkAttachmentReference.Buffer refs = VkAttachmentReference.calloc(1, stack);
            refs.get(0).attachment(0).layout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);

            VkSubpassDescription.Buffer subpasses = VkSubpassDescription.calloc(1, stack);
            subpasses.get(0).pipelineBindPoint(VK_PIPELINE_BIND_POINT_GRAPHICS)
                    .colorAttachmentCount(1).pColorAttachments(refs);

            VkSubpassDependency.Buffer deps = VkSubpassDependency.calloc(2, stack);
            deps.get(0).srcSubpass(VK_SUBPASS_EXTERNAL).dstSubpass(0)
                    .srcStageMask(VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT)
                    .srcAccessMask(VK_ACCESS_SHADER_READ_BIT)
                    .dstStageMask(VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT)
                    .dstAccessMask(VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT);
            deps.get(1).srcSubpass(0).dstSubpass(VK_SUBPASS_EXTERNAL)
                    .srcStageMask(VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT)
                    .srcAccessMask(VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT)
                    .dstStageMask(VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT)
                    .dstAccessMask(VK_ACCESS_SHADER_READ_BIT);

            VkRenderPassCreateInfo info = VkRenderPassCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_RENDER_PASS_CREATE_INFO)
                    .pAttachments(attachments).pSubpasses(subpasses).pDependencies(deps);
            LongBuffer p = stack.mallocLong(1);
            if (vkCreateRenderPass(device, info, null, p) != VK_SUCCESS) {
                throw new RuntimeException("Failed to create IBL bake render pass");
            }
            renderPass = p.get(0);
        }
    }

    private void createIrradianceCube(VkDevice device, VkPhysicalDevice physicalDevice) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageCreateInfo info = VkImageCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO)
                    .flags(VK_IMAGE_CREATE_CUBE_COMPATIBLE_BIT)
                    .imageType(VK_IMAGE_TYPE_2D)
                    .extent(e -> e.width(IRRADIANCE_SIZE).height(IRRADIANCE_SIZE).depth(1))
                    .mipLevels(1).arrayLayers(FACES)
                    .format(VK_FORMAT_R16G16B16A16_SFLOAT)
                    .tiling(VK_IMAGE_TILING_OPTIMAL)
                    .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED)
                    .usage(VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT)
                    .samples(VK_SAMPLE_COUNT_1_BIT)
                    .sharingMode(VK_SHARING_MODE_EXCLUSIVE);
            LongBuffer pImage = stack.mallocLong(1);
            if (vkCreateImage(device, info, null, pImage) != VK_SUCCESS) {
                throw new RuntimeException("Failed to create irradiance cube");
            }
            irradianceImage = pImage.get(0);

            VkMemoryRequirements req = VkMemoryRequirements.malloc(stack);
            vkGetImageMemoryRequirements(device, irradianceImage, req);
            VkMemoryAllocateInfo alloc = VkMemoryAllocateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO)
                    .allocationSize(req.size())
                    .memoryTypeIndex(Buffer.findMemoryType(physicalDevice, req.memoryTypeBits(),
                            VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT));
            LongBuffer pMem = stack.mallocLong(1);
            vkAllocateMemory(device, alloc, null, pMem);
            irradianceMemory = pMem.get(0);
            vkBindImageMemory(device, irradianceImage, irradianceMemory, 0);

            VkImageViewCreateInfo cubeView = VkImageViewCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO)
                    .image(irradianceImage).viewType(VK_IMAGE_VIEW_TYPE_CUBE)
                    .format(VK_FORMAT_R16G16B16A16_SFLOAT)
                    .subresourceRange(r -> r.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                            .baseMipLevel(0).levelCount(1).baseArrayLayer(0).layerCount(FACES));
            LongBuffer pView = stack.mallocLong(1);
            vkCreateImageView(device, cubeView, null, pView);
            irradianceCubeView = pView.get(0);

            for (int i = 0; i < FACES; i++) {
                final int layer = i;
                VkImageViewCreateInfo faceView = VkImageViewCreateInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO)
                        .image(irradianceImage).viewType(VK_IMAGE_VIEW_TYPE_2D)
                        .format(VK_FORMAT_R16G16B16A16_SFLOAT)
                        .subresourceRange(r -> r.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                                .baseMipLevel(0).levelCount(1).baseArrayLayer(layer).layerCount(1));
                pView.clear();
                vkCreateImageView(device, faceView, null, pView);
                irradianceFaceViews[i] = pView.get(0);
                irradianceFramebuffers[i] = createFramebuffer(irradianceFaceViews[i], IRRADIANCE_SIZE);
            }
        }
    }

    private void createPrefilteredCube(VkDevice device, VkPhysicalDevice physicalDevice) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageCreateInfo info = VkImageCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO)
                    .flags(VK_IMAGE_CREATE_CUBE_COMPATIBLE_BIT)
                    .imageType(VK_IMAGE_TYPE_2D)
                    .extent(e -> e.width(PREFILTERED_SIZE).height(PREFILTERED_SIZE).depth(1))
                    .mipLevels(MIP_LEVELS).arrayLayers(FACES)
                    .format(VK_FORMAT_R16G16B16A16_SFLOAT)
                    .tiling(VK_IMAGE_TILING_OPTIMAL)
                    .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED)
                    .usage(VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT)
                    .samples(VK_SAMPLE_COUNT_1_BIT)
                    .sharingMode(VK_SHARING_MODE_EXCLUSIVE);
            LongBuffer pImage = stack.mallocLong(1);
            if (vkCreateImage(device, info, null, pImage) != VK_SUCCESS) {
                throw new RuntimeException("Failed to create prefiltered environment cube");
            }
            prefilteredImage = pImage.get(0);

            VkMemoryRequirements req = VkMemoryRequirements.malloc(stack);
            vkGetImageMemoryRequirements(device, prefilteredImage, req);
            VkMemoryAllocateInfo alloc = VkMemoryAllocateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO)
                    .allocationSize(req.size())
                    .memoryTypeIndex(Buffer.findMemoryType(physicalDevice, req.memoryTypeBits(),
                            VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT));
            LongBuffer pMem = stack.mallocLong(1);
            vkAllocateMemory(device, alloc, null, pMem);
            prefilteredMemory = pMem.get(0);
            vkBindImageMemory(device, prefilteredImage, prefilteredMemory, 0);

            VkImageViewCreateInfo cubeView = VkImageViewCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO)
                    .image(prefilteredImage).viewType(VK_IMAGE_VIEW_TYPE_CUBE)
                    .format(VK_FORMAT_R16G16B16A16_SFLOAT)
                    .subresourceRange(r -> r.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                            .baseMipLevel(0).levelCount(MIP_LEVELS)
                            .baseArrayLayer(0).layerCount(FACES));
            LongBuffer pView = stack.mallocLong(1);
            vkCreateImageView(device, cubeView, null, pView);
            prefilteredCubeView = pView.get(0);

            for (int mip = 0; mip < MIP_LEVELS; mip++) {
                int size = Math.max(1, PREFILTERED_SIZE >> mip);
                for (int face = 0; face < FACES; face++) {
                    final int level = mip;
                    final int layer = face;
                    VkImageViewCreateInfo faceView = VkImageViewCreateInfo.calloc(stack)
                            .sType(VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO)
                            .image(prefilteredImage).viewType(VK_IMAGE_VIEW_TYPE_2D)
                            .format(VK_FORMAT_R16G16B16A16_SFLOAT)
                            .subresourceRange(r -> r.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                                    .baseMipLevel(level).levelCount(1)
                                    .baseArrayLayer(layer).layerCount(1));
                    pView.clear();
                    vkCreateImageView(device, faceView, null, pView);
                    prefilteredFaceViews[mip][face] = pView.get(0);
                    prefilteredFramebuffers[mip][face] =
                            createFramebuffer(prefilteredFaceViews[mip][face], size);
                }
            }
        }
    }

    private void createDescriptors() {
        cubeDescLayout = DescriptorSetsLayout.create(device,
                new int[]{VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER},
                new int[]{VK_SHADER_STAGE_FRAGMENT_BIT});

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorPoolSize.Buffer size = VkDescriptorPoolSize.calloc(1, stack);
            size.get(0).type(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(1);
            VkDescriptorPoolCreateInfo pool = VkDescriptorPoolCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO)
                    .pPoolSizes(size).maxSets(1);
            LongBuffer p = stack.mallocLong(1);
            vkCreateDescriptorPool(device, pool, null, p);
            cubeDescPool = p.get(0);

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
            vkCreateSampler(device, si, null, p);
            sourceSampler = p.get(0);
        }

        cubeDescSet = DescriptorSet.allocate(device, cubeDescPool, cubeDescLayout.layout);
    }

    private void createPipelines() {
        brdfPipeline = GraphicsPipeline.create(device, renderPass, 0,
                ShaderManager.loadSpv("shaders/composite_vert.spv"),
                ShaderManager.loadSpv("shaders/brdf_lut.spv"), false);
        irradiancePipeline = GraphicsPipeline.create(device, renderPass, cubeDescLayout.layout,
                ShaderManager.loadSpv("shaders/composite_vert.spv"),
                ShaderManager.loadSpv("shaders/irradiance.spv"), false);
        prefilterPipeline = GraphicsPipeline.create(device, renderPass, cubeDescLayout.layout,
                ShaderManager.loadSpv("shaders/composite_vert.spv"),
                ShaderManager.loadSpv("shaders/prefilter.spv"), false);
    }

    private long createFramebuffer(long attachment, int size) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer attachments = stack.longs(attachment);
            VkFramebufferCreateInfo info = VkFramebufferCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_FRAMEBUFFER_CREATE_INFO)
                    .renderPass(renderPass).pAttachments(attachments)
                    .width(size).height(size).layers(1);
            LongBuffer p = stack.mallocLong(1);
            if (vkCreateFramebuffer(device, info, null, p) != VK_SUCCESS) {
                throw new RuntimeException("Failed to create IBL framebuffer");
            }
            return p.get(0);
        }
    }

    private void updateSourceDescriptor(long sourceCubeView) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorImageInfo.Buffer imageInfo = VkDescriptorImageInfo.calloc(1, stack);
            imageInfo.get(0).imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
                    .imageView(sourceCubeView).sampler(sourceSampler);
            VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(1, stack);
            writes.get(0).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                    .dstSet(cubeDescSet.set).dstBinding(0).descriptorCount(1)
                    .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .pImageInfo(imageInfo);
            vkUpdateDescriptorSets(device, writes, null);
        }
    }

    /** Bakes the LUT once and all cube maps whenever the reflection probe is refreshed. */
    public void bake(VkCommandBuffer cmd, long sourceCubeView) {
        updateSourceDescriptor(sourceCubeView);

        if (!brdfBaked) {
            beginPass(cmd, brdfFramebuffer, BRDF_SIZE);
            vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, brdfPipeline.pipeline);
            vkCmdDraw(cmd, 3, 1, 0, 0);
            vkCmdEndRenderPass(cmd);
            brdfBaked = true;
        }

        for (int face = 0; face < FACES; face++) {
            beginPass(cmd, irradianceFramebuffers[face], IRRADIANCE_SIZE);
            vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, irradiancePipeline.pipeline);
            vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, irradiancePipeline.layout,
                    0, new long[]{cubeDescSet.set}, null);
            pushParams(cmd, irradiancePipeline, face, 0f, 0f);
            vkCmdDraw(cmd, 3, 1, 0, 0);
            vkCmdEndRenderPass(cmd);
        }

        for (int mip = 0; mip < MIP_LEVELS; mip++) {
            float roughness = (float) mip / (float) (MIP_LEVELS - 1);
            int size = Math.max(1, PREFILTERED_SIZE >> mip);
            for (int face = 0; face < FACES; face++) {
                beginPass(cmd, prefilteredFramebuffers[mip][face], size);
                vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, prefilterPipeline.pipeline);
                vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, prefilterPipeline.layout,
                        0, new long[]{cubeDescSet.set}, null);
                pushParams(cmd, prefilterPipeline, face, roughness, mip);
                vkCmdDraw(cmd, 3, 1, 0, 0);
                vkCmdEndRenderPass(cmd);
            }
        }
    }

    private void pushParams(VkCommandBuffer cmd, GraphicsPipeline pipeline,
                            int face, float roughness, float mip) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer pc = stack.malloc(16);
            pc.putFloat(face).putFloat(roughness).putFloat(mip).putFloat(0f).flip();
            vkCmdPushConstants(cmd, pipeline.layout,
                    VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT, 0, pc);
        }
    }

    private void beginPass(VkCommandBuffer cmd, long framebuffer, int size) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkRenderPassBeginInfo begin = VkRenderPassBeginInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_RENDER_PASS_BEGIN_INFO)
                    .renderPass(renderPass).framebuffer(framebuffer)
                    .renderArea(a -> a.offset(o -> o.x(0).y(0))
                            .extent(e -> e.width(size).height(size)));
            VkClearValue.Buffer clear = VkClearValue.calloc(1, stack);
            clear.get(0).color().float32(0, 0f).float32(1, 0f).float32(2, 0f).float32(3, 1f);
            begin.pClearValues(clear);
            vkCmdBeginRenderPass(cmd, begin, VK_SUBPASS_CONTENTS_INLINE);

            VkViewport.Buffer vp = VkViewport.calloc(1, stack);
            vp.get(0).x(0).y(0).width(size).height(size).minDepth(0f).maxDepth(1f);
            VkRect2D.Buffer scissor = VkRect2D.calloc(1, stack);
            scissor.get(0).offset(o -> o.x(0).y(0)).extent(e -> e.width(size).height(size));
            vkCmdSetViewport(cmd, 0, vp);
            vkCmdSetScissor(cmd, 0, scissor);
        }
    }

    public void destroy(VkDevice device) {
        if (brdfPipeline != null) { brdfPipeline.destroy(device); brdfPipeline = null; }
        if (irradiancePipeline != null) { irradiancePipeline.destroy(device); irradiancePipeline = null; }
        if (prefilterPipeline != null) { prefilterPipeline.destroy(device); prefilterPipeline = null; }
        if (brdfFramebuffer != 0) { vkDestroyFramebuffer(device, brdfFramebuffer, null); brdfFramebuffer = 0; }
        if (brdfLut != null) { brdfLut.destroy(device); brdfLut = null; }
        for (int mip = 0; mip < MIP_LEVELS; mip++) {
            for (int face = 0; face < FACES; face++) {
                if (prefilteredFramebuffers[mip][face] != 0) {
                    vkDestroyFramebuffer(device, prefilteredFramebuffers[mip][face], null);
                    prefilteredFramebuffers[mip][face] = 0;
                }
                if (prefilteredFaceViews[mip][face] != 0) {
                    vkDestroyImageView(device, prefilteredFaceViews[mip][face], null);
                    prefilteredFaceViews[mip][face] = 0;
                }
            }
        }
        if (prefilteredCubeView != 0) {
            vkDestroyImageView(device, prefilteredCubeView, null);
            prefilteredCubeView = 0;
        }
        if (prefilteredImage != 0) { vkDestroyImage(device, prefilteredImage, null); prefilteredImage = 0; }
        if (prefilteredMemory != 0) { vkFreeMemory(device, prefilteredMemory, null); prefilteredMemory = 0; }
        for (int i = 0; i < FACES; i++) {
            if (irradianceFramebuffers[i] != 0) {
                vkDestroyFramebuffer(device, irradianceFramebuffers[i], null);
                irradianceFramebuffers[i] = 0;
            }
            if (irradianceFaceViews[i] != 0) {
                vkDestroyImageView(device, irradianceFaceViews[i], null);
                irradianceFaceViews[i] = 0;
            }
        }
        if (irradianceCubeView != 0) { vkDestroyImageView(device, irradianceCubeView, null); irradianceCubeView = 0; }
        if (irradianceImage != 0) { vkDestroyImage(device, irradianceImage, null); irradianceImage = 0; }
        if (irradianceMemory != 0) { vkFreeMemory(device, irradianceMemory, null); irradianceMemory = 0; }
        if (sourceSampler != 0) { vkDestroySampler(device, sourceSampler, null); sourceSampler = 0; }
        if (cubeDescLayout != null) { cubeDescLayout.destroy(device); cubeDescLayout = null; }
        if (cubeDescPool != 0) { vkDestroyDescriptorPool(device, cubeDescPool, null); cubeDescPool = 0; }
        if (renderPass != 0) { vkDestroyRenderPass(device, renderPass, null); renderPass = 0; }
    }
}
