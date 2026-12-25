package vulkan;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkImageMemoryBarrier;

import static org.lwjgl.vulkan.VK10.*;

/** Explicit image layout transitions for compute and post-processing passes. */
public final class ImageBarrier {
    private ImageBarrier() {
    }

    public static void transition(VkCommandBuffer cmd, long image,
                                  int oldLayout, int newLayout,
                                  int srcStage, int srcAccess,
                                  int dstStage, int dstAccess) {
        transition(cmd, image, oldLayout, newLayout, srcStage, srcAccess, dstStage, dstAccess,
                VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1);
    }

    public static void transition(VkCommandBuffer cmd, long image,
                                  int oldLayout, int newLayout,
                                  int srcStage, int srcAccess,
                                  int dstStage, int dstAccess,
                                  int aspectMask, int baseMipLevel, int mipLevels,
                                  int baseArrayLayer, int layerCount) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER)
                    .oldLayout(oldLayout)
                    .newLayout(newLayout)
                    .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .image(image)
                    .srcAccessMask(srcAccess)
                    .dstAccessMask(dstAccess)
                    .subresourceRange(r -> r.aspectMask(aspectMask)
                            .baseMipLevel(baseMipLevel).levelCount(mipLevels)
                            .baseArrayLayer(baseArrayLayer).layerCount(layerCount));
            vkCmdPipelineBarrier(cmd, srcStage, dstStage, 0, null, null, barrier);
        }
    }

    /** Shader-read image -> GENERAL for compute writes. */
    public static void toComputeWrite(VkCommandBuffer cmd, long image) {
        transition(cmd, image,
                VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, VK_IMAGE_LAYOUT_GENERAL,
                VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, VK_ACCESS_SHADER_READ_BIT,
                VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_ACCESS_SHADER_WRITE_BIT);
    }

    /** UNDEFINED -> GENERAL for a compute-only image. */
    public static void undefinedToComputeWrite(VkCommandBuffer cmd, long image) {
        transition(cmd, image,
                VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_GENERAL,
                VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, 0,
                VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_ACCESS_SHADER_WRITE_BIT);
    }

    /** GENERAL -> shader-read so fragment passes can sample compute output. */
    public static void fromComputeWrite(VkCommandBuffer cmd, long image) {
        transition(cmd, image,
                VK_IMAGE_LAYOUT_GENERAL, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_ACCESS_SHADER_WRITE_BIT,
                VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, VK_ACCESS_SHADER_READ_BIT);
    }
}
