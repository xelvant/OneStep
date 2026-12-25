package vulkan;

import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDescriptorPoolCreateInfo;
import org.lwjgl.vulkan.VkDescriptorPoolSize;
import org.lwjgl.vulkan.VkFramebufferCreateInfo;
import org.lwjgl.vulkan.VkImageBlit;
import org.lwjgl.vulkan.VkImageCreateInfo;
import org.lwjgl.vulkan.VkImageViewCreateInfo;
import org.lwjgl.vulkan.VkMemoryAllocateInfo;
import org.lwjgl.vulkan.VkMemoryRequirements;
import org.lwjgl.vulkan.VkRenderPassCreateInfo;
import org.lwjgl.vulkan.VkSamplerCreateInfo;
import org.lwjgl.vulkan.VkViewport;
import org.lwjgl.vulkan.VkRect2D;
import org.lwjgl.vulkan.VkAttachmentDescription;
import org.lwjgl.vulkan.VkAttachmentReference;
import org.lwjgl.vulkan.VkBufferImageCopy;
import org.lwjgl.vulkan.VkClearColorValue;
import org.lwjgl.vulkan.VkImageSubresourceRange;
import org.lwjgl.vulkan.VkSubpassDescription;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;

import static org.lwjgl.vulkan.VK10.*;

/**
 * HDR environment cubemap, ported from CryoTheatre.
 *
 * <p>The conversion pass is intentionally imperative rather than multiview: OneStep requests
 * Vulkan 1.0 with only the swapchain extension, so six small sequential face draws are safer
 * than requiring VK_KHR_multiview. An environment is never implicitly installed; new cubemaps
 * are cleared to opaque black until real HDR pixels are supplied.</p>
 */
public final class EnvironmentCubemap implements AutoCloseable {
    public static final int FACE_SIZE = 1024;
    public static final int FORMAT = VK_FORMAT_R32G32B32A32_SFLOAT;
    public static final int MIP_LEVELS = mipLevelsFor(FACE_SIZE);

    private final VulkanContext ctx;

    private long image;
    private long imageMemory;
    private long cubeView;
    private long sampler;
    private final long[] faceViews = new long[6];
    private int currentLayout = VK_IMAGE_LAYOUT_UNDEFINED;

    public EnvironmentCubemap(VulkanContext ctx) {
        this.ctx = ctx;
        createCubeImage();
        createCubeViews();
        createSampler();
        clearToBlack();
    }

    public static int faceSize() { return FACE_SIZE; }
    public static int format() { return FORMAT; }
    public long image() { return image; }
    public long imageView() { return cubeView; }
    public long sampler() { return sampler; }
    public long faceView(int face) { return faceViews[face]; }

    private static int mipLevelsFor(int size) {
        return (int) (Math.floor(Math.log(size) / Math.log(2)) + 1);
    }

    /** Clears every face and mip to opaque black without touching any loader. */
    public void clearToBlack() {
        VkCommandBuffer cmd = ctx.beginSingleTimeCommands();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            int srcStage = currentLayout == VK_IMAGE_LAYOUT_UNDEFINED
                    ? VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT : VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT;
            int srcAccess = currentLayout == VK_IMAGE_LAYOUT_UNDEFINED
                    ? 0 : VK_ACCESS_SHADER_READ_BIT;

            ImageBarrier.transition(cmd, image, currentLayout, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    srcStage, srcAccess, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT,
                    VK_IMAGE_ASPECT_COLOR_BIT, 0, MIP_LEVELS, 0, 6);

            VkClearColorValue clear = VkClearColorValue.calloc(stack)
                    .float32(stack.floats(0f, 0f, 0f, 1f));
            VkImageSubresourceRange.Buffer range = VkImageSubresourceRange.calloc(1, stack)
                    .aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                    .baseMipLevel(0).levelCount(MIP_LEVELS)
                    .baseArrayLayer(0).layerCount(6);
            vkCmdClearColorImage(cmd, image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, clear, range);

            ImageBarrier.transition(cmd, image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                    VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT,
                    VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, VK_ACCESS_SHADER_READ_BIT,
                    VK_IMAGE_ASPECT_COLOR_BIT, 0, MIP_LEVELS, 0, 6);
            currentLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
        }
        ctx.endSingleTimeCommands(cmd);
    }

    /**
     * Converts an RGBA32F equirectangular source into the cube map. Callers own the HDR decoder;
     * this keeps OneStep free of image-format loaders while preserving CT's conversion pipeline.
     */
    public void loadEquirect(float[] pixels, int width, int height) {
        if (pixels == null || pixels.length < width * height * 4) {
            throw new IllegalArgumentException("Equirect source must contain RGBA32F pixels");
        }
        clearToBlack();

        SourceEquirect source = new SourceEquirect(ctx, pixels, width, height);
        ConversionResources conversion = new ConversionResources(source);
        try {
            conversion.convert(this);
            generateMipmaps();
        } finally {
            conversion.destroy();
            source.close();
        }
    }

    private void generateMipmaps() {
        VkCommandBuffer cmd = ctx.beginSingleTimeCommands();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            int mipWidth = FACE_SIZE;
            int mipHeight = FACE_SIZE;

            ImageBarrier.transition(cmd, image,
                    VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                    VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, VK_ACCESS_SHADER_READ_BIT,
                    VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_READ_BIT,
                    VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 6);

            for (int i = 1; i < MIP_LEVELS; i++) {
                final int srcMip = i - 1;
                final int dstMip = i;
                int dstWidth = Math.max(1, mipWidth / 2);
                int dstHeight = Math.max(1, mipHeight / 2);

                ImageBarrier.transition(cmd, image,
                        VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                        VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, VK_ACCESS_SHADER_READ_BIT,
                        VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT,
                        VK_IMAGE_ASPECT_COLOR_BIT, dstMip, 1, 0, 6);

                VkImageBlit.Buffer blit = VkImageBlit.calloc(1, stack);
                blit.srcSubresource(s -> s.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                        .mipLevel(srcMip).baseArrayLayer(0).layerCount(6));
                blit.srcOffsets(0).set(0, 0, 0);
                blit.srcOffsets(1).set(mipWidth, mipHeight, 1);
                blit.dstSubresource(s -> s.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                        .mipLevel(dstMip).baseArrayLayer(0).layerCount(6));
                blit.dstOffsets(0).set(0, 0, 0);
                blit.dstOffsets(1).set(dstWidth, dstHeight, 1);
                vkCmdBlitImage(cmd,
                        image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                        image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                        blit, VK_FILTER_LINEAR);

                ImageBarrier.transition(cmd, image,
                        VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                        VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT,
                        VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_READ_BIT,
                        VK_IMAGE_ASPECT_COLOR_BIT, i, 1, 0, 6);

                mipWidth = dstWidth;
                mipHeight = dstHeight;
            }

            ImageBarrier.transition(cmd, image,
                    VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                    VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_READ_BIT,
                    VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, VK_ACCESS_SHADER_READ_BIT,
                    VK_IMAGE_ASPECT_COLOR_BIT, 0, MIP_LEVELS, 0, 6);
            currentLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
        }
        ctx.endSingleTimeCommands(cmd);
    }

    private void createCubeImage() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageCreateInfo info = VkImageCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO)
                    .flags(VK_IMAGE_CREATE_CUBE_COMPATIBLE_BIT)
                    .imageType(VK_IMAGE_TYPE_2D)
                    .format(FORMAT)
                    .mipLevels(MIP_LEVELS).arrayLayers(6)
                    .samples(VK_SAMPLE_COUNT_1_BIT)
                    .tiling(VK_IMAGE_TILING_OPTIMAL)
                    .usage(VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT
                            | VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT)
                    .sharingMode(VK_SHARING_MODE_EXCLUSIVE)
                    .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED);
            info.extent().width(FACE_SIZE).height(FACE_SIZE).depth(1);

            LongBuffer pImage = stack.mallocLong(1);
            if (vkCreateImage(ctx.device, info, null, pImage) != VK_SUCCESS) {
                throw new RuntimeException("Failed to create environment cubemap image");
            }
            image = pImage.get(0);

            VkMemoryRequirements req = VkMemoryRequirements.malloc(stack);
            vkGetImageMemoryRequirements(ctx.device, image, req);
            VkMemoryAllocateInfo alloc = VkMemoryAllocateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO)
                    .allocationSize(req.size())
                    .memoryTypeIndex(Buffer.findMemoryType(ctx.physicalDevice, req.memoryTypeBits(),
                            VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT));
            LongBuffer pMem = stack.mallocLong(1);
            if (vkAllocateMemory(ctx.device, alloc, null, pMem) != VK_SUCCESS) {
                throw new RuntimeException("Failed to allocate environment cubemap memory");
            }
            imageMemory = pMem.get(0);
            vkBindImageMemory(ctx.device, image, imageMemory, 0);
        }
    }

    private void createCubeViews() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageViewCreateInfo cube = VkImageViewCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO)
                    .image(image).viewType(VK_IMAGE_VIEW_TYPE_CUBE).format(FORMAT);
            cube.subresourceRange(r -> r.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                    .baseMipLevel(0).levelCount(MIP_LEVELS)
                    .baseArrayLayer(0).layerCount(6));
            LongBuffer pView = stack.mallocLong(1);
            if (vkCreateImageView(ctx.device, cube, null, pView) != VK_SUCCESS) {
                throw new RuntimeException("Failed to create environment cubemap view");
            }
            cubeView = pView.get(0);

            for (int face = 0; face < 6; face++) {
                final int f = face;
                VkImageViewCreateInfo faceInfo = VkImageViewCreateInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO)
                        .image(image).viewType(VK_IMAGE_VIEW_TYPE_2D).format(FORMAT);
                faceInfo.subresourceRange(r -> r.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                        .baseMipLevel(0).levelCount(1)
                        .baseArrayLayer(f).layerCount(1));
                LongBuffer pFace = stack.mallocLong(1);
                vkCreateImageView(ctx.device, faceInfo, null, pFace);
                faceViews[face] = pFace.get(0);
            }
        }
    }

    private void createSampler() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkSamplerCreateInfo info = VkSamplerCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO)
                    .magFilter(VK_FILTER_LINEAR).minFilter(VK_FILTER_LINEAR)
                    .addressModeU(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .addressModeV(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .addressModeW(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .anisotropyEnable(false).maxAnisotropy(1f)
                    .borderColor(VK_BORDER_COLOR_INT_OPAQUE_BLACK)
                    .unnormalizedCoordinates(false).compareEnable(false)
                    .mipmapMode(VK_SAMPLER_MIPMAP_MODE_LINEAR)
                    .mipLodBias(0f).minLod(0f).maxLod(MIP_LEVELS);
            LongBuffer pSampler = stack.mallocLong(1);
            if (vkCreateSampler(ctx.device, info, null, pSampler) != VK_SUCCESS) {
                throw new RuntimeException("Failed to create environment cubemap sampler");
            }
            sampler = pSampler.get(0);
        }
    }

    private static Matrix4f[] cubeFaceViews() {
        Vector3f[] targets = {
                new Vector3f(-1, 0, 0), new Vector3f(1, 0, 0),
                new Vector3f(0, -1, 0), new Vector3f(0, 1, 0),
                new Vector3f(0, 0, 1), new Vector3f(0, 0, -1)
        };
        Vector3f[] ups = {
                new Vector3f(0, 1, 0), new Vector3f(0, 1, 0),
                new Vector3f(0, 0, 1), new Vector3f(0, 0, -1),
                new Vector3f(0, 1, 0), new Vector3f(0, 1, 0)
        };
        Matrix4f[] views = new Matrix4f[6];
        for (int i = 0; i < 6; i++) {
            views[i] = new Matrix4f().lookAt(new Vector3f(0, 0, 0), targets[i], ups[i]);
        }
        return views;
    }

    private static final class SourceEquirect implements AutoCloseable {
        private final VulkanContext ctx;
        private final long image;
        private final long memory;
        private final long view;
        private final long sampler;

        SourceEquirect(VulkanContext ctx, float[] pixels, int width, int height) {
            this.ctx = ctx;
            try (MemoryStack stack = MemoryStack.stackPush()) {
                long size = (long) pixels.length * Float.BYTES;

                VkImageCreateInfo info = VkImageCreateInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO)
                        .imageType(VK_IMAGE_TYPE_2D)
                        .format(FORMAT)
                        .mipLevels(1).arrayLayers(1)
                        .samples(VK_SAMPLE_COUNT_1_BIT)
                        .tiling(VK_IMAGE_TILING_OPTIMAL)
                        .usage(VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_SAMPLED_BIT)
                        .sharingMode(VK_SHARING_MODE_EXCLUSIVE)
                        .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED);
                info.extent().width(width).height(height).depth(1);
                LongBuffer pImage = stack.mallocLong(1);
                vkCreateImage(ctx.device, info, null, pImage);
                image = pImage.get(0);

                VkMemoryRequirements req = VkMemoryRequirements.malloc(stack);
                vkGetImageMemoryRequirements(ctx.device, image, req);
                VkMemoryAllocateInfo alloc = VkMemoryAllocateInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO)
                        .allocationSize(req.size())
                        .memoryTypeIndex(Buffer.findMemoryType(ctx.physicalDevice, req.memoryTypeBits(),
                                VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT));
                LongBuffer pMem = stack.mallocLong(1);
                vkAllocateMemory(ctx.device, alloc, null, pMem);
                memory = pMem.get(0);
                vkBindImageMemory(ctx.device, image, memory, 0);

                ByteBuffer data = MemoryUtil.memAlloc((int) size);
                try {
                    data.asFloatBuffer().put(pixels);
                    upload(data, width, height);
                } finally {
                    MemoryUtil.memFree(data);
                }

                VkImageViewCreateInfo viewInfo = VkImageViewCreateInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO)
                        .image(image).viewType(VK_IMAGE_VIEW_TYPE_2D).format(FORMAT);
                viewInfo.subresourceRange(r -> r.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                        .baseMipLevel(0).levelCount(1).baseArrayLayer(0).layerCount(1));
                LongBuffer pView = stack.mallocLong(1);
                vkCreateImageView(ctx.device, viewInfo, null, pView);
                view = pView.get(0);

                VkSamplerCreateInfo samplerInfo = VkSamplerCreateInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO)
                        .magFilter(VK_FILTER_LINEAR).minFilter(VK_FILTER_LINEAR)
                        .addressModeU(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                        .addressModeV(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                        .addressModeW(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                        .mipmapMode(VK_SAMPLER_MIPMAP_MODE_LINEAR)
                        .minLod(0).maxLod(0);
                LongBuffer pSampler = stack.mallocLong(1);
                vkCreateSampler(ctx.device, samplerInfo, null, pSampler);
                sampler = pSampler.get(0);
            }
        }

        private void upload(ByteBuffer data, int width, int height) {
            Buffer staging = Buffer.create(ctx.device, ctx.physicalDevice, data.remaining(),
                    VK_BUFFER_USAGE_TRANSFER_SRC_BIT,
                    VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT);
            try (MemoryStack stack = MemoryStack.stackPush()) {
                PointerBuffer mapped = stack.mallocPointer(1);
                vkMapMemory(ctx.device, staging.memory, 0, staging.size, 0, mapped);
                MemoryUtil.memCopy(MemoryUtil.memAddress(data), mapped.get(0), staging.size);
                vkUnmapMemory(ctx.device, staging.memory);
            }

            VkCommandBuffer cmd = ctx.beginSingleTimeCommands();
            try (MemoryStack stack = MemoryStack.stackPush()) {
                ImageBarrier.transition(cmd, image,
                        VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                        VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, 0,
                        VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT);
                VkBufferImageCopy.Buffer copy = VkBufferImageCopy.calloc(1, stack)
                        .bufferOffset(0).bufferRowLength(0).bufferImageHeight(0);
                copy.imageSubresource(s -> s.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                        .mipLevel(0).baseArrayLayer(0).layerCount(1));
                copy.imageExtent().set(width, height, 1);
                vkCmdCopyBufferToImage(cmd, staging.buffer, image,
                        VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, copy);
                ImageBarrier.transition(cmd, image,
                        VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                        VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT,
                        VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, VK_ACCESS_SHADER_READ_BIT);
            }
            ctx.endSingleTimeCommands(cmd);
            staging.destroy(ctx.device);
        }

        long imageView() { return view; }
        long sampler() { return sampler; }

        @Override
        public void close() {
            vkDestroySampler(ctx.device, sampler, null);
            vkDestroyImageView(ctx.device, view, null);
            vkDestroyImage(ctx.device, image, null);
            vkFreeMemory(ctx.device, memory, null);
        }
    }

    private final class ConversionResources {
        private final SourceEquirect source;
        private final Buffer viewMatrixBuffer;
        private long renderPass;
        private final long[] framebuffers = new long[6];
        private DescriptorSetsLayout descriptorLayout;
        private long descriptorPool;
        private DescriptorSet descriptorSet;
        private GraphicsPipeline pipeline;

        ConversionResources(SourceEquirect source) {
            this.source = source;
            this.viewMatrixBuffer = createViewMatrixBuffer();
            createRenderPass();
            createFramebuffers();
            createDescriptors();
            createPipeline();
        }

        private Buffer createViewMatrixBuffer() {
            Matrix4f[] views = cubeFaceViews();
            ByteBuffer data = MemoryUtil.memAlloc(6 * 16 * Float.BYTES);
            try {
                for (int i = 0; i < 6; i++) {
                    new Matrix4f(views[i]).invert().get(i * 16 * Float.BYTES, data);
                }
                Buffer buffer = Buffer.create(ctx.device, ctx.physicalDevice, data.capacity(),
                        VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT,
                        VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT);
                try (MemoryStack stack = MemoryStack.stackPush()) {
                    PointerBuffer mapped = stack.mallocPointer(1);
                    vkMapMemory(ctx.device, buffer.memory, 0, buffer.size, 0, mapped);
                    MemoryUtil.memCopy(MemoryUtil.memAddress(data), mapped.get(0), buffer.size);
                    vkUnmapMemory(ctx.device, buffer.memory);
                }
                return buffer;
            } finally {
                MemoryUtil.memFree(data);
            }
        }

        private void createRenderPass() {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkAttachmentDescription.Buffer attachments = VkAttachmentDescription.calloc(1, stack)
                        .format(FORMAT).samples(VK_SAMPLE_COUNT_1_BIT)
                        .loadOp(VK_ATTACHMENT_LOAD_OP_CLEAR).storeOp(VK_ATTACHMENT_STORE_OP_STORE)
                        .stencilLoadOp(VK_ATTACHMENT_LOAD_OP_DONT_CARE)
                        .stencilStoreOp(VK_ATTACHMENT_STORE_OP_DONT_CARE)
                        .initialLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
                        .finalLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                VkAttachmentReference.Buffer colorRef = VkAttachmentReference.calloc(1, stack)
                        .attachment(0).layout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
                VkSubpassDescription.Buffer subpass = VkSubpassDescription.calloc(1, stack)
                        .pipelineBindPoint(VK_PIPELINE_BIND_POINT_GRAPHICS)
                        .colorAttachmentCount(1).pColorAttachments(colorRef);
                VkRenderPassCreateInfo info = VkRenderPassCreateInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_RENDER_PASS_CREATE_INFO)
                        .pAttachments(attachments).pSubpasses(subpass);
                LongBuffer pPass = stack.mallocLong(1);
                if (vkCreateRenderPass(ctx.device, info, null, pPass) != VK_SUCCESS) {
                    throw new RuntimeException("Failed to create equirect conversion render pass");
                }
                renderPass = pPass.get(0);
            }
        }

        private void createFramebuffers() {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                for (int face = 0; face < 6; face++) {
                    VkFramebufferCreateInfo info = VkFramebufferCreateInfo.calloc(stack)
                            .sType(VK_STRUCTURE_TYPE_FRAMEBUFFER_CREATE_INFO)
                            .renderPass(renderPass)
                            .pAttachments(stack.longs(faceViews[face]))
                            .width(FACE_SIZE).height(FACE_SIZE).layers(1);
                    LongBuffer pFb = stack.mallocLong(1);
                    if (vkCreateFramebuffer(ctx.device, info, null, pFb) != VK_SUCCESS) {
                        throw new RuntimeException("Failed to create conversion framebuffer " + face);
                    }
                    framebuffers[face] = pFb.get(0);
                }
            }
        }

        private void createDescriptors() {
            descriptorLayout = DescriptorSetsLayout.create(ctx.device,
                    new int[]{VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER},
                    new int[]{VK_SHADER_STAGE_VERTEX_BIT, VK_SHADER_STAGE_FRAGMENT_BIT});
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkDescriptorPoolSize.Buffer sizes = VkDescriptorPoolSize.calloc(2, stack);
                sizes.get(0).type(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).descriptorCount(1);
                sizes.get(1).type(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(1);
                VkDescriptorPoolCreateInfo info = VkDescriptorPoolCreateInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO)
                        .pPoolSizes(sizes).maxSets(1);
                LongBuffer pPool = stack.mallocLong(1);
                if (vkCreateDescriptorPool(ctx.device, info, null, pPool) != VK_SUCCESS) {
                    throw new RuntimeException("Failed to create conversion descriptor pool");
                }
                descriptorPool = pPool.get(0);
            }
            descriptorSet = DescriptorSet.allocate(ctx.device, descriptorPool, descriptorLayout.layout);
            descriptorSet.updateUniformBuffer(ctx.device, 0, viewMatrixBuffer.buffer, viewMatrixBuffer.size);
            descriptorSet.updateCombinedImageSampler(ctx.device, 1, source.sampler(), source.imageView(),
                    VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        }

        private void createPipeline() {
            pipeline = GraphicsPipeline.create(ctx.device, renderPass, descriptorLayout.layout,
                    ShaderManager.loadSpv("shaders/equirect_to_cube_vert.spv"),
                    ShaderManager.loadSpv("shaders/equirect_to_cube_frag.spv"),
                    null, false, false, false,
                    VK_COMPARE_OP_ALWAYS, VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST);
        }

        void convert(EnvironmentCubemap env) {
            for (int face = 0; face < 6; face++) {
                VkCommandBuffer cmd = ctx.beginSingleTimeCommands();
                try (MemoryStack stack = MemoryStack.stackPush()) {
                    VkViewport.Buffer viewport = VkViewport.calloc(1, stack)
                            .x(0).y(0).width(FACE_SIZE).height(FACE_SIZE).minDepth(0).maxDepth(1);
                    VkRect2D.Buffer scissor = VkRect2D.calloc(1, stack);
                    scissor.get(0).offset(o -> o.x(0).y(0))
                            .extent(e -> e.width(FACE_SIZE).height(FACE_SIZE));
                    vkCmdSetViewport(cmd, 0, viewport);
                    vkCmdSetScissor(cmd, 0, scissor);

                    org.lwjgl.vulkan.VkClearValue.Buffer clear = org.lwjgl.vulkan.VkClearValue.calloc(1, stack);
                    clear.get(0).color(c -> c.float32(stack.floats(0f, 0f, 0f, 1f)));
                    org.lwjgl.vulkan.VkRenderPassBeginInfo passInfo =
                            org.lwjgl.vulkan.VkRenderPassBeginInfo.calloc(stack)
                                    .sType(VK_STRUCTURE_TYPE_RENDER_PASS_BEGIN_INFO)
                                    .renderPass(renderPass).framebuffer(framebuffers[face])
                                    .pClearValues(clear);
                    passInfo.renderArea().offset(o -> o.x(0).y(0))
                            .extent(e -> e.width(FACE_SIZE).height(FACE_SIZE));

                    vkCmdBeginRenderPass(cmd, passInfo, VK_SUBPASS_CONTENTS_INLINE);
                    vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline.pipeline);
                    vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline.layout,
                            0, stack.longs(descriptorSet.set), null);
                    ByteBuffer pc = stack.malloc(4);
                    pc.putInt(0, face);
                    vkCmdPushConstants(cmd, pipeline.layout,
                            VK_SHADER_STAGE_VERTEX_BIT, 0, pc);
                    vkCmdDraw(cmd, 3, 1, 0, 0);
                    vkCmdEndRenderPass(cmd);
                }
                ctx.endSingleTimeCommands(cmd);
            }
            env.currentLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
        }

        void destroy() {
            if (pipeline != null) pipeline.destroy(ctx.device);
            if (descriptorPool != VK_NULL_HANDLE) vkDestroyDescriptorPool(ctx.device, descriptorPool, null);
            if (descriptorLayout != null) descriptorLayout.destroy(ctx.device);
            for (long fb : framebuffers) {
                if (fb != VK_NULL_HANDLE) vkDestroyFramebuffer(ctx.device, fb, null);
            }
            if (renderPass != VK_NULL_HANDLE) vkDestroyRenderPass(ctx.device, renderPass, null);
            viewMatrixBuffer.destroy(ctx.device);
        }
    }

    @Override
    public void close() {
        if (sampler != VK_NULL_HANDLE) vkDestroySampler(ctx.device, sampler, null);
        for (long view : faceViews) {
            if (view != VK_NULL_HANDLE) vkDestroyImageView(ctx.device, view, null);
        }
        if (cubeView != VK_NULL_HANDLE) vkDestroyImageView(ctx.device, cubeView, null);
        if (image != VK_NULL_HANDLE) vkDestroyImage(ctx.device, image, null);
        if (imageMemory != VK_NULL_HANDLE) vkFreeMemory(ctx.device, imageMemory, null);
    }
}
