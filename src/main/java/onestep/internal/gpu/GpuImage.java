package onestep.internal.gpu;

import onestep.core.GameException;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkExtent3D;
import org.lwjgl.vulkan.VkFormatProperties;
import org.lwjgl.vulkan.VkImageCreateInfo;
import org.lwjgl.vulkan.VkImageMemoryBarrier;
import org.lwjgl.vulkan.VkImageViewCreateInfo;
import org.lwjgl.vulkan.VkOffset3D;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkBufferImageCopy;
import org.lwjgl.vulkan.VkImageBlit;

import java.nio.LongBuffer;

import static org.lwjgl.vulkan.VK10.*;

/** Owns one VkImage, its view and its sub-allocated device-local memory. */
public final class GpuImage {
    private final VkDevice device;
    public final int width, height, format, mipLevels;
    public final int aspectMask;
    public final boolean blitSupported;
    public final long image;
    public final long view;
    private final GpuAllocator.Allocation allocation;
    private final int[] mipLayouts;
    private boolean destroyed;

    private GpuImage(VkDevice device, int width, int height, int format, int mipLevels,
                     int aspectMask, boolean blitSupported, long image, long view,
                     GpuAllocator.Allocation allocation) {
        this.device = device;
        this.aspectMask = aspectMask;
        this.width = width;
        this.height = height;
        this.format = format;
        this.mipLevels = mipLevels;
        this.blitSupported = blitSupported;
        this.image = image;
        this.view = view;
        this.allocation = allocation;
        this.mipLayouts = new int[mipLevels];
        java.util.Arrays.fill(mipLayouts, VK_IMAGE_LAYOUT_UNDEFINED);
    }

    public static boolean supportsBlit(VkPhysicalDevice physicalDevice, int format) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkFormatProperties props = VkFormatProperties.calloc(stack);
            vkGetPhysicalDeviceFormatProperties(physicalDevice, format, props);
            int needed = VK_FORMAT_FEATURE_BLIT_SRC_BIT | VK_FORMAT_FEATURE_BLIT_DST_BIT;
            return (props.optimalTilingFeatures() & needed) == needed;
        }
    }

    public static GpuImage create(VkDevice device, VkPhysicalDevice physicalDevice, GpuAllocator allocator,
                                  int width, int height, int format, int usage, int requestedMips,
                                  String label) {
        return create(device, physicalDevice, allocator, width, height, format, usage,
                requestedMips, label, VK_IMAGE_ASPECT_COLOR_BIT);
    }

    public static GpuImage create(VkDevice device, VkPhysicalDevice physicalDevice, GpuAllocator allocator,
                                   int width, int height, int format, int usage, int requestedMips,
                                   String label, int aspectMask) {
        boolean blit = aspectMask == VK_IMAGE_ASPECT_COLOR_BIT && supportsBlit(physicalDevice, format);
        int maxMips = 1;
        while ((1 << (maxMips - 1)) < Math.max(width, height) && maxMips < 12) maxMips++;
        int mips = blit ? Math.min(requestedMips, maxMips) : 1;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageCreateInfo info = VkImageCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO)
                    .imageType(VK_IMAGE_TYPE_2D)
                    .format(format)
                    .extent(VkExtent3D.calloc(stack).width(width).height(height).depth(1))
                    .mipLevels(mips)
                    .arrayLayers(1)
                    .samples(VK_SAMPLE_COUNT_1_BIT)
                    .tiling(VK_IMAGE_TILING_OPTIMAL)
                    .usage(usage)
                    .sharingMode(VK_SHARING_MODE_EXCLUSIVE)
                    .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED);
            LongBuffer pImage = stack.mallocLong(1);
            if (vkCreateImage(device, info, null, pImage) != VK_SUCCESS) {
                throw new GameException("vkCreateImage failed for " + label);
            }
            long image = pImage.get(0);

            org.lwjgl.vulkan.VkMemoryRequirements req = org.lwjgl.vulkan.VkMemoryRequirements.malloc(stack);
            vkGetImageMemoryRequirements(device, image, req);
            GpuAllocator.Allocation allocation = allocator.allocate(
                    GpuAllocator.Requirements.of(req), VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT,
                    GpuAllocator.Kind.OPTIMAL, label + " image");
            if (vkBindImageMemory(device, image, allocation.memory, allocation.offset) != VK_SUCCESS) {
                throw new GameException("vkBindImageMemory failed for " + label);
            }

            VkImageViewCreateInfo viewInfo = VkImageViewCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO)
                    .image(image)
                    .viewType(VK_IMAGE_VIEW_TYPE_2D)
                    .format(format)
                    .subresourceRange(r -> r.aspectMask(aspectMask)
                            .baseMipLevel(0).levelCount(mips).baseArrayLayer(0).layerCount(1));
            LongBuffer pView = stack.mallocLong(1);
            if (vkCreateImageView(device, viewInfo, null, pView) != VK_SUCCESS) {
                vkDestroyImage(device, image, null);
                allocation.free();
                throw new GameException("vkCreateImageView failed for " + label);
            }
            return new GpuImage(device, width, height, format, mips, aspectMask,
                    blit, image, pView.get(0), allocation);
        }
    }

    public void transition(VkCommandBuffer cmd, int newLayout, int baseMip, int levelCount) {
        if (destroyed) return;
        for (int i = baseMip; i < baseMip + levelCount; i++) {
            final int mip = i;
            int oldLayout = mipLayouts[i];
            if (oldLayout == newLayout) continue;
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, stack)
                        .sType(VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER)
                        .oldLayout(oldLayout)
                        .newLayout(newLayout)
                        .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                        .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                        .image(image)
                        .subresourceRange(r -> r.aspectMask(aspectMask)
                                .baseMipLevel(mip).levelCount(1).baseArrayLayer(0).layerCount(1));
                if (oldLayout == VK_IMAGE_LAYOUT_UNDEFINED) {
                    barrier.srcAccessMask(0);
                } else if (oldLayout == VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL) {
                    barrier.srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT);
                } else if (oldLayout == VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL) {
                    barrier.srcAccessMask(VK_ACCESS_TRANSFER_READ_BIT);
                } else {
                    barrier.srcAccessMask(VK_ACCESS_MEMORY_READ_BIT);
                }
                if (newLayout == VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL) {
                    barrier.dstAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT);
                } else if (newLayout == VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL) {
                    barrier.dstAccessMask(VK_ACCESS_TRANSFER_READ_BIT);
                } else if (newLayout == VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL) {
                    barrier.dstAccessMask(VK_ACCESS_SHADER_READ_BIT);
                } else {
                    barrier.dstAccessMask(VK_ACCESS_MEMORY_WRITE_BIT);
                }
                int srcStage = oldLayout == VK_IMAGE_LAYOUT_UNDEFINED
                        ? VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT
                        : oldLayout == VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL
                                ? VK_PIPELINE_STAGE_ALL_COMMANDS_BIT : VK_PIPELINE_STAGE_TRANSFER_BIT;
                int dstStage = newLayout == VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL
                        ? VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT : VK_PIPELINE_STAGE_TRANSFER_BIT;
                vkCmdPipelineBarrier(cmd, srcStage, dstStage, 0, null, null, barrier);
            }
            mipLayouts[i] = newLayout;
        }
    }

    /** Keeps the CPU-side layout mirror in sync after a render pass changes it. */
    public void setLayout(int layout, int baseMip, int levelCount){
        for (int i=baseMip;i<baseMip+levelCount && i<mipLayouts.length;i++) mipLayouts[i]=layout;
    }

    /** Blit chain from mip 0. Leaves all mips in SHADER_READ_ONLY_OPTIMAL. */
    public void generateMips(VkCommandBuffer cmd) {
        if (destroyed) return;
        if (mipLevels <= 1) {
            transition(cmd, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, 0, 1);
            return;
        }
        transition(cmd, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, 0, 1);
        for (int i = 1; i < mipLevels; i++) {
            final int srcMip = i - 1, dstMip = i;
            transition(cmd, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, i, 1);
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkOffset3D src0 = VkOffset3D.calloc(stack).x(0).y(0).z(0);
                VkOffset3D src1 = VkOffset3D.calloc(stack)
                        .x(Math.max(1, width >> (i - 1))).y(Math.max(1, height >> (i - 1))).z(1);
                VkOffset3D dst0 = VkOffset3D.calloc(stack).x(0).y(0).z(0);
                VkOffset3D dst1 = VkOffset3D.calloc(stack)
                        .x(Math.max(1, width >> i)).y(Math.max(1, height >> i)).z(1);
                VkImageBlit.Buffer blit = VkImageBlit.calloc(1, stack)
                        .srcSubresource(s -> s.aspectMask(aspectMask)
                                .mipLevel(srcMip).baseArrayLayer(0).layerCount(1))
                        .dstSubresource(s -> s.aspectMask(aspectMask)
                                .mipLevel(dstMip).baseArrayLayer(0).layerCount(1))
                        .srcOffsets(0, src0).srcOffsets(1, src1)
                        .dstOffsets(0, dst0).dstOffsets(1, dst1);
                vkCmdBlitImage(cmd, image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                        image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, blit, VK_FILTER_LINEAR);
            }
            transition(cmd, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, i, 1);
        }
        for (int i = 0; i < mipLevels; i++) {
            transition(cmd, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, i, 1);
        }
    }

    /** Records mip 0 copy into a host-visible buffer; caller waits on the frame fence. */
    public void recordReadback(VkCommandBuffer cmd, long buffer, long bufferOffset) {
        if (destroyed) return;
        transition(cmd, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, 0, 1);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkBufferImageCopy.Buffer copy = VkBufferImageCopy.calloc(1, stack)
                    .bufferOffset(bufferOffset)
                    .bufferRowLength(width)
                    .bufferImageHeight(height)
                    .imageSubresource(s -> s.aspectMask(aspectMask)
                            .mipLevel(0).baseArrayLayer(0).layerCount(1))
                    .imageOffset(o -> o.x(0).y(0).z(0))
                    .imageExtent(e -> e.width(width).height(height).depth(1));
            vkCmdCopyImageToBuffer(cmd, image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, buffer, copy);
        }
        transition(cmd, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, 0, 1);
    }

    public void destroy() {
        if (destroyed) return;
        destroyed = true;
        vkDestroyImageView(device, view, null);
        vkDestroyImage(device, image, null);
        allocation.free();
    }

    public GpuAllocator.Allocation allocation() { return allocation; }
    public boolean isDestroyed() { return destroyed; }

    @Override public String toString() {
        return "GpuImage{" + width + "x" + height + ", mips=" + mipLevels + ", image=" + image + '}';
    }
}
