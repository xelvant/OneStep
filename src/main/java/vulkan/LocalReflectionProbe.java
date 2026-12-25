package vulkan;

import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkFramebufferCreateInfo;
import org.lwjgl.vulkan.VkImageBlit;
import org.lwjgl.vulkan.VkImageCreateInfo;
import org.lwjgl.vulkan.VkImageViewCreateInfo;
import org.lwjgl.vulkan.VkMemoryAllocateInfo;
import org.lwjgl.vulkan.VkMemoryRequirements;
import org.lwjgl.vulkan.VkSamplerCreateInfo;

import java.nio.LongBuffer;

import static org.lwjgl.vulkan.VK10.*;

/**
 * CryoTheatre-style local reflection probe resource set.
 *
 * <p>This is deliberately separate from {@link ReflectionProbe}, which is still used by
 * OneStep's dormant one-shot IBL bake. This class owns the capture cubemap, per-face
 * framebuffers, influence volume state, and a mip-chain prefiltered output cubemap.</p>
 */
public final class LocalReflectionProbe implements AutoCloseable {
    public static final int CAPTURE_SIZE = 1024;
    public static final int CAPTURE_FORMAT = VK_FORMAT_R16G16B16A16_SFLOAT;
    public static final int PREFILTERED_SIZE = 128;
    public static final int PREFILTERED_FORMAT = VK_FORMAT_R16G16B16A16_SFLOAT;
    public static final int MIP_LEVELS = 5;
    public static final int CAPTURE_MIP_LEVELS = mipLevelsFor(CAPTURE_SIZE);

    private final VulkanContext ctx;

    private long captureImage;
    private long captureImageMemory;
    private long captureImageView;
    private final long[] captureFaceViews = new long[6];
    private long captureSampler;

    private long captureDepthImage;
    private long captureDepthMemory;
    private long captureDepthView;

    private long prefilteredImage;
    private long prefilteredMemory;
    private long prefilteredImageView;
    private final long[] prefilteredMipViews = new long[MIP_LEVELS];
    private long prefilteredSampler;

    private final long[] framebuffers = new long[6];

    private float x, y, z;
    private float influenceRadius = 15f;
    private float boxMinX, boxMinY, boxMinZ;
    private float boxMaxX, boxMaxY, boxMaxZ;
    private boolean dirty = true;
    private boolean capturedOnce = false;
    private float priority = 0f;

    public LocalReflectionProbe(VulkanContext ctx, long captureRenderPass, float x, float y, float z) {
        this.ctx = ctx;
        this.x = x;
        this.y = y;
        this.z = z;
        createCaptureCubemap();
        createCaptureDepth();
        createFramebuffers(captureRenderPass);
        createPrefilteredCubemap();
        clearPrefilteredToBlack();
    }

    private static int mipLevelsFor(int size) {
        return (int) (Math.floor(Math.log(size) / Math.log(2)) + 1);
    }

    public long captureImage() { return captureImage; }
    public long captureImageView() { return captureImageView; }
    public long captureFaceView(int face) { return captureFaceViews[face]; }
    public long captureSampler() { return captureSampler; }
    public long captureDepthView() { return captureDepthView; }
    public long framebuffer(int face) { return framebuffers[face]; }

    public long prefilteredImage() { return prefilteredImage; }
    public long prefilteredImageView() { return prefilteredImageView; }
    public long prefilteredMipView(int mip) { return prefilteredMipViews[mip]; }
    public long prefilteredSampler() { return prefilteredSampler; }

    public float x() { return x; }
    public float y() { return y; }
    public float z() { return z; }
    public void setPosition(float x, float y, float z) {
        this.x = x;
        this.y = y;
        this.z = z;
        markDirty();
    }

    public boolean isDirty() { return dirty; }
    public void markDirty() { dirty = true; }
    public void markClean() { dirty = false; capturedOnce = true; }
    public boolean hasBeenCapturedOnce() { return capturedOnce; }

    public float priority() { return priority; }
    public void setPriority(float priority) { this.priority = priority; }
    public float influenceRadius() { return influenceRadius; }
    public void setInfluenceRadius(float influenceRadius) { this.influenceRadius = influenceRadius; }

    public void setInfluenceBox(float minX, float minY, float minZ, float maxX, float maxY, float maxZ) {
        boxMinX = minX; boxMinY = minY; boxMinZ = minZ;
        boxMaxX = maxX; boxMaxY = maxY; boxMaxZ = maxZ;
    }
    public float boxMinX() { return boxMinX; }
    public float boxMinY() { return boxMinY; }
    public float boxMinZ() { return boxMinZ; }
    public float boxMaxX() { return boxMaxX; }
    public float boxMaxY() { return boxMaxY; }
    public float boxMaxZ() { return boxMaxZ; }

    public Matrix4f[] captureViewMatrices() {
        Vector3f eye = new Vector3f(x, y, z);
        Vector3f[] targets = {
                new Vector3f(x + 1, y, z), new Vector3f(x - 1, y, z),
                new Vector3f(x, y + 1, z), new Vector3f(x, y - 1, z),
                new Vector3f(x, y, z + 1), new Vector3f(x, y, z - 1)
        };
        Vector3f[] ups = {
                new Vector3f(0, 0, 1), new Vector3f(0, 0, -1),
                new Vector3f(-1, 0, 0), new Vector3f(1, 0, 0),
                new Vector3f(0, 1, 0), new Vector3f(0, 0, 1)
        };
        Matrix4f[] views = new Matrix4f[6];
        for (int i = 0; i < 6; i++) {
            views[i] = new Matrix4f().lookAt(eye, targets[i], ups[i]);
        }
        return views;
    }

    public static Matrix4f captureProjection() {
        return new Matrix4f().perspective((float) Math.toRadians(90.0), 1f, 0.1f, 500f, true);
    }

    private void createCaptureCubemap() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageCreateInfo info = VkImageCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO)
                    .flags(VK_IMAGE_CREATE_CUBE_COMPATIBLE_BIT)
                    .imageType(VK_IMAGE_TYPE_2D)
                    .format(CAPTURE_FORMAT)
                    .mipLevels(CAPTURE_MIP_LEVELS).arrayLayers(6)
                    .samples(VK_SAMPLE_COUNT_1_BIT)
                    .tiling(VK_IMAGE_TILING_OPTIMAL)
                    .usage(VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT
                            | VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT)
                    .sharingMode(VK_SHARING_MODE_EXCLUSIVE)
                    .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED);
            info.extent().width(CAPTURE_SIZE).height(CAPTURE_SIZE).depth(1);
            LongBuffer pImage = stack.mallocLong(1);
            vkCreateImage(ctx.device, info, null, pImage);
            captureImage = pImage.get(0);

            VkMemoryRequirements req = VkMemoryRequirements.malloc(stack);
            vkGetImageMemoryRequirements(ctx.device, captureImage, req);
            VkMemoryAllocateInfo alloc = VkMemoryAllocateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO)
                    .allocationSize(req.size())
                    .memoryTypeIndex(Buffer.findMemoryType(ctx.physicalDevice, req.memoryTypeBits(),
                            VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT));
            LongBuffer pMem = stack.mallocLong(1);
            vkAllocateMemory(ctx.device, alloc, null, pMem);
            captureImageMemory = pMem.get(0);
            vkBindImageMemory(ctx.device, captureImage, captureImageMemory, 0);

            VkImageViewCreateInfo cube = VkImageViewCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO)
                    .image(captureImage).viewType(VK_IMAGE_VIEW_TYPE_CUBE).format(CAPTURE_FORMAT);
            cube.subresourceRange(r -> r.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                    .baseMipLevel(0).levelCount(CAPTURE_MIP_LEVELS)
                    .baseArrayLayer(0).layerCount(6));
            LongBuffer pView = stack.mallocLong(1);
            vkCreateImageView(ctx.device, cube, null, pView);
            captureImageView = pView.get(0);

            for (int face = 0; face < 6; face++) {
                final int f = face;
                VkImageViewCreateInfo faceInfo = VkImageViewCreateInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO)
                        .image(captureImage).viewType(VK_IMAGE_VIEW_TYPE_2D).format(CAPTURE_FORMAT);
                faceInfo.subresourceRange(r -> r.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                        .baseMipLevel(0).levelCount(1)
                        .baseArrayLayer(f).layerCount(1));
                LongBuffer pFace = stack.mallocLong(1);
                vkCreateImageView(ctx.device, faceInfo, null, pFace);
                captureFaceViews[face] = pFace.get(0);
            }

            VkSamplerCreateInfo samplerInfo = VkSamplerCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO)
                    .magFilter(VK_FILTER_LINEAR).minFilter(VK_FILTER_LINEAR)
                    .addressModeU(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .addressModeV(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .addressModeW(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .borderColor(VK_BORDER_COLOR_INT_OPAQUE_BLACK)
                    .mipmapMode(VK_SAMPLER_MIPMAP_MODE_LINEAR)
                    .minLod(0).maxLod(CAPTURE_MIP_LEVELS).mipLodBias(0);
            LongBuffer pSampler = stack.mallocLong(1);
            vkCreateSampler(ctx.device, samplerInfo, null, pSampler);
            captureSampler = pSampler.get(0);
        }
    }

    private void createCaptureDepth() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageCreateInfo info = VkImageCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO)
                    .imageType(VK_IMAGE_TYPE_2D)
                    .format(VK_FORMAT_D32_SFLOAT)
                    .mipLevels(1).arrayLayers(1)
                    .samples(VK_SAMPLE_COUNT_1_BIT)
                    .tiling(VK_IMAGE_TILING_OPTIMAL)
                    .usage(VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT)
                    .sharingMode(VK_SHARING_MODE_EXCLUSIVE)
                    .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED);
            info.extent().width(CAPTURE_SIZE).height(CAPTURE_SIZE).depth(1);
            LongBuffer pImage = stack.mallocLong(1);
            vkCreateImage(ctx.device, info, null, pImage);
            captureDepthImage = pImage.get(0);

            VkMemoryRequirements req = VkMemoryRequirements.malloc(stack);
            vkGetImageMemoryRequirements(ctx.device, captureDepthImage, req);
            VkMemoryAllocateInfo alloc = VkMemoryAllocateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO)
                    .allocationSize(req.size())
                    .memoryTypeIndex(Buffer.findMemoryType(ctx.physicalDevice, req.memoryTypeBits(),
                            VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT));
            LongBuffer pMem = stack.mallocLong(1);
            vkAllocateMemory(ctx.device, alloc, null, pMem);
            captureDepthMemory = pMem.get(0);
            vkBindImageMemory(ctx.device, captureDepthImage, captureDepthMemory, 0);

            VkImageViewCreateInfo view = VkImageViewCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO)
                    .image(captureDepthImage).viewType(VK_IMAGE_VIEW_TYPE_2D)
                    .format(VK_FORMAT_D32_SFLOAT);
            view.subresourceRange(r -> r.aspectMask(VK_IMAGE_ASPECT_DEPTH_BIT)
                    .baseMipLevel(0).levelCount(1).baseArrayLayer(0).layerCount(1));
            LongBuffer pView = stack.mallocLong(1);
            vkCreateImageView(ctx.device, view, null, pView);
            captureDepthView = pView.get(0);
        }
    }

    private void createFramebuffers(long renderPass) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            for (int face = 0; face < 6; face++) {
                VkFramebufferCreateInfo info = VkFramebufferCreateInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_FRAMEBUFFER_CREATE_INFO)
                        .renderPass(renderPass)
                        .pAttachments(stack.longs(captureFaceViews[face], captureDepthView))
                        .width(CAPTURE_SIZE).height(CAPTURE_SIZE).layers(1);
                LongBuffer pFb = stack.mallocLong(1);
                if (vkCreateFramebuffer(ctx.device, info, null, pFb) != VK_SUCCESS) {
                    throw new RuntimeException("Failed to create reflection probe framebuffer " + face);
                }
                framebuffers[face] = pFb.get(0);
            }
        }
    }

    private void createPrefilteredCubemap() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageCreateInfo info = VkImageCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO)
                    .flags(VK_IMAGE_CREATE_CUBE_COMPATIBLE_BIT)
                    .imageType(VK_IMAGE_TYPE_2D)
                    .format(PREFILTERED_FORMAT)
                    .mipLevels(MIP_LEVELS).arrayLayers(6)
                    .samples(VK_SAMPLE_COUNT_1_BIT)
                    .tiling(VK_IMAGE_TILING_OPTIMAL)
                    .usage(VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_SAMPLED_BIT
                            | VK_IMAGE_USAGE_TRANSFER_DST_BIT)
                    .sharingMode(VK_SHARING_MODE_EXCLUSIVE)
                    .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED);
            info.extent().width(PREFILTERED_SIZE).height(PREFILTERED_SIZE).depth(1);
            LongBuffer pImage = stack.mallocLong(1);
            vkCreateImage(ctx.device, info, null, pImage);
            prefilteredImage = pImage.get(0);

            VkMemoryRequirements req = VkMemoryRequirements.malloc(stack);
            vkGetImageMemoryRequirements(ctx.device, prefilteredImage, req);
            VkMemoryAllocateInfo alloc = VkMemoryAllocateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO)
                    .allocationSize(req.size())
                    .memoryTypeIndex(Buffer.findMemoryType(ctx.physicalDevice, req.memoryTypeBits(),
                            VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT));
            LongBuffer pMem = stack.mallocLong(1);
            vkAllocateMemory(ctx.device, alloc, null, pMem);
            prefilteredMemory = pMem.get(0);
            vkBindImageMemory(ctx.device, prefilteredImage, prefilteredMemory, 0);

            VkImageViewCreateInfo cube = VkImageViewCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO)
                    .image(prefilteredImage).viewType(VK_IMAGE_VIEW_TYPE_CUBE).format(PREFILTERED_FORMAT);
            cube.subresourceRange(r -> r.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                    .baseMipLevel(0).levelCount(MIP_LEVELS)
                    .baseArrayLayer(0).layerCount(6));
            LongBuffer pView = stack.mallocLong(1);
            vkCreateImageView(ctx.device, cube, null, pView);
            prefilteredImageView = pView.get(0);

            for (int mip = 0; mip < MIP_LEVELS; mip++) {
                final int m = mip;
                VkImageViewCreateInfo mipView = VkImageViewCreateInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO)
                        .image(prefilteredImage).viewType(VK_IMAGE_VIEW_TYPE_CUBE)
                        .format(PREFILTERED_FORMAT);
                mipView.subresourceRange(r -> r.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                        .baseMipLevel(m).levelCount(1)
                        .baseArrayLayer(0).layerCount(6));
                LongBuffer pMip = stack.mallocLong(1);
                vkCreateImageView(ctx.device, mipView, null, pMip);
                prefilteredMipViews[mip] = pMip.get(0);
            }

            VkSamplerCreateInfo samplerInfo = VkSamplerCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO)
                    .magFilter(VK_FILTER_LINEAR).minFilter(VK_FILTER_LINEAR)
                    .addressModeU(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .addressModeV(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .addressModeW(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .borderColor(VK_BORDER_COLOR_INT_OPAQUE_BLACK)
                    .mipmapMode(VK_SAMPLER_MIPMAP_MODE_LINEAR)
                    .minLod(0).maxLod(MIP_LEVELS).mipLodBias(0);
            LongBuffer pSampler = stack.mallocLong(1);
            vkCreateSampler(ctx.device, samplerInfo, null, pSampler);
            prefilteredSampler = pSampler.get(0);
        }
    }

    private void clearPrefilteredToBlack() {
        VkCommandBuffer cmd = ctx.beginSingleTimeCommands();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ImageBarrier.transition(cmd, prefilteredImage,
                    VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, 0,
                    VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT,
                    VK_IMAGE_ASPECT_COLOR_BIT, 0, MIP_LEVELS, 0, 6);
            org.lwjgl.vulkan.VkClearColorValue clear = org.lwjgl.vulkan.VkClearColorValue.calloc(stack)
                    .float32(stack.floats(0f, 0f, 0f, 1f));
            org.lwjgl.vulkan.VkImageSubresourceRange.Buffer range =
                    org.lwjgl.vulkan.VkImageSubresourceRange.calloc(1, stack)
                            .aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                            .baseMipLevel(0).levelCount(MIP_LEVELS)
                            .baseArrayLayer(0).layerCount(6);
            vkCmdClearColorImage(cmd, prefilteredImage,
                    VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, clear, range);
            ImageBarrier.transition(cmd, prefilteredImage,
                    VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, VK_IMAGE_LAYOUT_GENERAL,
                    VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT,
                    VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_ACCESS_SHADER_WRITE_BIT,
                    VK_IMAGE_ASPECT_COLOR_BIT, 0, MIP_LEVELS, 0, 6);
        }
        ctx.endSingleTimeCommands(cmd);
    }

    /** Builds the capture mip chain after the six capture faces have been rendered. */
    public void generateCaptureMipmaps() {
        VkCommandBuffer cmd = ctx.beginSingleTimeCommands();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            int mipWidth = CAPTURE_SIZE;
            int mipHeight = CAPTURE_SIZE;

            ImageBarrier.transition(cmd, captureImage,
                    VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                    VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, VK_ACCESS_SHADER_READ_BIT,
                    VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_READ_BIT,
                    VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 6);

            for (int i = 1; i < CAPTURE_MIP_LEVELS; i++) {
                final int srcMip = i - 1;
                final int dstMip = i;
                int dstWidth = Math.max(1, mipWidth / 2);
                int dstHeight = Math.max(1, mipHeight / 2);

                ImageBarrier.transition(cmd, captureImage,
                        VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                        VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, 0,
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
                        captureImage, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                        captureImage, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                        blit, VK_FILTER_LINEAR);

                ImageBarrier.transition(cmd, captureImage,
                        VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                        VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT,
                        VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_READ_BIT,
                        VK_IMAGE_ASPECT_COLOR_BIT, dstMip, 1, 0, 6);

                mipWidth = dstWidth;
                mipHeight = dstHeight;
            }

            ImageBarrier.transition(cmd, captureImage,
                    VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                    VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_READ_BIT,
                    VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, VK_ACCESS_SHADER_READ_BIT,
                    VK_IMAGE_ASPECT_COLOR_BIT, 0, CAPTURE_MIP_LEVELS, 0, 6);
        }
        ctx.endSingleTimeCommands(cmd);
    }

    @Override
    public void close() {
        for (long fb : framebuffers) {
            if (fb != VK_NULL_HANDLE) vkDestroyFramebuffer(ctx.device, fb, null);
        }
        if (prefilteredSampler != VK_NULL_HANDLE) vkDestroySampler(ctx.device, prefilteredSampler, null);
        for (long view : prefilteredMipViews) {
            if (view != VK_NULL_HANDLE) vkDestroyImageView(ctx.device, view, null);
        }
        if (prefilteredImageView != VK_NULL_HANDLE) vkDestroyImageView(ctx.device, prefilteredImageView, null);
        if (prefilteredImage != VK_NULL_HANDLE) vkDestroyImage(ctx.device, prefilteredImage, null);
        if (prefilteredMemory != VK_NULL_HANDLE) vkFreeMemory(ctx.device, prefilteredMemory, null);

        if (captureDepthView != VK_NULL_HANDLE) vkDestroyImageView(ctx.device, captureDepthView, null);
        if (captureDepthImage != VK_NULL_HANDLE) vkDestroyImage(ctx.device, captureDepthImage, null);
        if (captureDepthMemory != VK_NULL_HANDLE) vkFreeMemory(ctx.device, captureDepthMemory, null);

        if (captureSampler != VK_NULL_HANDLE) vkDestroySampler(ctx.device, captureSampler, null);
        for (long view : captureFaceViews) {
            if (view != VK_NULL_HANDLE) vkDestroyImageView(ctx.device, view, null);
        }
        if (captureImageView != VK_NULL_HANDLE) vkDestroyImageView(ctx.device, captureImageView, null);
        if (captureImage != VK_NULL_HANDLE) vkDestroyImage(ctx.device, captureImage, null);
        if (captureImageMemory != VK_NULL_HANDLE) vkFreeMemory(ctx.device, captureImageMemory, null);
    }
}
