package onestep.internal.gpu;

import onestep.core.GameException;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkBufferImageCopy;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkExtent3D;
import org.lwjgl.vulkan.VkImageBlit;
import org.lwjgl.vulkan.VkImageCreateInfo;
import org.lwjgl.vulkan.VkImageMemoryBarrier;
import org.lwjgl.vulkan.VkImageViewCreateInfo;
import org.lwjgl.vulkan.VkOffset3D;
import org.lwjgl.vulkan.VkPhysicalDevice;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;

import static org.lwjgl.vulkan.VK10.*;

/**
 * One 2D array image with per-layer mip chains. Used only by {@link BlockTextureArray};
 * the classic 2D atlas images and their layouts are untouched.
 */
public final class ArrayTextureImage {
    public final int size, mipLevels, arrayLayers, format;
    public final long image, view;

    private final VkDevice device;
    private final GpuAllocator.Allocation allocation;
    private final int[][] mipLayouts;
    private boolean destroyed;

    private ArrayTextureImage(VkDevice device, int size, int format, int mipLevels, int arrayLayers,
                              long image, long view, GpuAllocator.Allocation allocation) {
        this.device = device;
        this.size = size;
        this.format = format;
        this.mipLevels = mipLevels;
        this.arrayLayers = arrayLayers;
        this.image = image;
        this.view = view;
        this.allocation = allocation;
        this.mipLayouts = new int[arrayLayers][mipLevels];
        // Vulkan 1.0 requires UNDEFINED as the initial layout; each layer is transitioned
        // to SHADER_READ_ONLY_OPTIMAL when its first upload completes.
        for (int[] layer : mipLayouts) java.util.Arrays.fill(layer, VK_IMAGE_LAYOUT_UNDEFINED);
    }

    public static ArrayTextureImage create(VkDevice device, VkPhysicalDevice physicalDevice,
                                           GpuAllocator allocator, int size, int layers,
                                           int format, String label) {
        boolean blit = GpuImage.supportsBlit(physicalDevice, format);
        int mips = 1;
        if (blit) {
            while ((1 << (mips - 1)) < size && mips < 12) mips++;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageCreateInfo info = VkImageCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO)
                    .imageType(VK_IMAGE_TYPE_2D)
                    .format(format)
                    .extent(VkExtent3D.calloc(stack).width(size).height(size).depth(1))
                    .mipLevels(mips)
                    .arrayLayers(layers)
                    .samples(VK_SAMPLE_COUNT_1_BIT)
                    .tiling(VK_IMAGE_TILING_OPTIMAL)
                    .usage(VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT
                            | VK_IMAGE_USAGE_TRANSFER_SRC_BIT)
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
                allocation.free();
                vkDestroyImage(device, image, null);
                throw new GameException("vkBindImageMemory failed for " + label);
            }
            final int levelCount = mips;
            final int layerCount = layers;
            VkImageViewCreateInfo viewInfo = VkImageViewCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO)
                    .image(image)
                    .viewType(VK_IMAGE_VIEW_TYPE_2D_ARRAY)
                    .format(format)
                    .subresourceRange(r -> r.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                            .baseMipLevel(0).levelCount(levelCount).baseArrayLayer(0).layerCount(layerCount));
            LongBuffer pView = stack.mallocLong(1);
            if (vkCreateImageView(device, viewInfo, null, pView) != VK_SUCCESS) {
                vkDestroyImage(device, image, null);
                allocation.free();
                throw new GameException("vkCreateImageView failed for " + label);
            }
            return new ArrayTextureImage(device, size, format, mips, layers,
                    image, pView.get(0), allocation);
        }
    }

    /** Records a layer-local mip transition. Layout mirrors are per layer. */
    public void transition(VkCommandBuffer cmd, int layer, int newLayout, int baseMip, int levelCount) {
        if (destroyed) return;
        for (int i = baseMip; i < baseMip + levelCount && i < mipLevels; i++) {
            final int mip = i;
            final int arrayLayer = layer;
            int oldLayout = mipLayouts[layer][i];
            if (oldLayout == newLayout) continue;
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, stack)
                        .sType(VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER)
                        .oldLayout(oldLayout).newLayout(newLayout)
                        .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                        .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                        .image(image)
                        .subresourceRange(r -> r.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                                .baseMipLevel(mip).levelCount(1)
                                .baseArrayLayer(arrayLayer).layerCount(1));
                barrier.srcAccessMask(switch (oldLayout) {
                    case VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL -> VK_ACCESS_TRANSFER_WRITE_BIT;
                    case VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL -> VK_ACCESS_TRANSFER_READ_BIT;
                    case VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL -> VK_ACCESS_SHADER_READ_BIT;
                    default -> 0;
                });
                barrier.dstAccessMask(switch (newLayout) {
                    case VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL -> VK_ACCESS_TRANSFER_WRITE_BIT;
                    case VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL -> VK_ACCESS_TRANSFER_READ_BIT;
                    case VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL -> VK_ACCESS_SHADER_READ_BIT;
                    default -> 0;
                });
                int srcStage = oldLayout == VK_IMAGE_LAYOUT_UNDEFINED
                        ? VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT
                        : oldLayout == VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL
                                ? VK_PIPELINE_STAGE_ALL_COMMANDS_BIT : VK_PIPELINE_STAGE_TRANSFER_BIT;
                int dstStage = newLayout == VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL
                        ? VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT : VK_PIPELINE_STAGE_TRANSFER_BIT;
                vkCmdPipelineBarrier(cmd, srcStage, dstStage, 0, null, null, barrier);
            }
            mipLayouts[layer][i] = newLayout;
        }
    }

    /** Blits one layer's chain to SHADER_READ_ONLY_OPTIMAL. */
    public void generateMips(VkCommandBuffer cmd, int layer) {
        if (destroyed) return;
        if (mipLevels <= 1) {
            transition(cmd, layer, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, 0, 1);
            return;
        }
        transition(cmd, layer, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, 0, 1);
        for (int i = 1; i < mipLevels; i++) {
            final int srcMip = i - 1, dstMip = i;
            final int srcSize = Math.max(1, size >> srcMip);
            final int dstSize = Math.max(1, size >> dstMip);
            final int arrayLayer = layer;
            transition(cmd, layer, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, i, 1);
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkOffset3D s0 = VkOffset3D.calloc(stack).x(0).y(0).z(0);
                VkOffset3D s1 = VkOffset3D.calloc(stack).x(srcSize).y(srcSize).z(1);
                VkOffset3D d0 = VkOffset3D.calloc(stack).x(0).y(0).z(0);
                VkOffset3D d1 = VkOffset3D.calloc(stack).x(dstSize).y(dstSize).z(1);
                VkImageBlit.Buffer blit = VkImageBlit.calloc(1, stack)
                        .srcSubresource(s -> s.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                                .mipLevel(srcMip).baseArrayLayer(arrayLayer).layerCount(1))
                        .dstSubresource(s -> s.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                                .mipLevel(dstMip).baseArrayLayer(arrayLayer).layerCount(1))
                        .srcOffsets(0, s0).srcOffsets(1, s1)
                        .dstOffsets(0, d0).dstOffsets(1, d1);
                vkCmdBlitImage(cmd, image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                        image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, blit, VK_FILTER_LINEAR);
            }
            transition(cmd, layer, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, i, 1);
        }
        for (int i = 0; i < mipLevels; i++) {
            transition(cmd, layer, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, i, 1);
        }
    }

    /** Records a full-layer upload. Called from StagingRing while it owns the copy command buffer. */
    public void recordUpload(VkCommandBuffer cmd, long stagingBuffer, long stagingOffset,
                             ByteBuffer pixels, int layer, String label) {
        if (destroyed) return;
        transition(cmd, layer, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, 0, 1);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkBufferImageCopy.Buffer copy = VkBufferImageCopy.calloc(1, stack)
                    .bufferOffset(stagingOffset)
                    .bufferRowLength(0).bufferImageHeight(0)
                    .imageSubresource(s -> s.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                            .mipLevel(0).baseArrayLayer(layer).layerCount(1))
                    .imageOffset(o -> o.x(0).y(0).z(0))
                    .imageExtent(e -> e.width(size).height(size).depth(1));
            vkCmdCopyBufferToImage(cmd, stagingBuffer, image,
                    VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, copy);
        }
        generateMips(cmd, layer);
    }

    public void destroy() {
        if (destroyed) return;
        destroyed = true;
        vkDestroyImageView(device, view, null);
        vkDestroyImage(device, image, null);
        allocation.free();
    }

    public boolean isDestroyed() { return destroyed; }
    public GpuAllocator.Allocation allocation() { return allocation; }

    @Override public String toString() {
        return "ArrayTextureImage{" + size + "x" + size + "x" + arrayLayers
                + ", mips=" + mipLevels + '}';
    }
}
