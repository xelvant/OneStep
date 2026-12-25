package vulkan;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkFramebufferCreateInfo;
import org.lwjgl.vulkan.VkImageCreateInfo;
import org.lwjgl.vulkan.VkImageViewCreateInfo;
import org.lwjgl.vulkan.VkMemoryAllocateInfo;
import org.lwjgl.vulkan.VkMemoryRequirements;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkSamplerCreateInfo;

import java.nio.LongBuffer;

import static org.lwjgl.vulkan.VK10.*;

/**
 * Offscreen HDR target for planar (mirror-camera) water reflections.
 *
 * <p>The scene is rendered once more from a camera reflected across the water
 * plane. The water shader samples this image with projected coordinates, so a
 * model above the surface appears upside down in the surface. This is a true
 * geometry reflection, not a screen-space effect.</p>
 */
public final class PlanarReflection {
    public static final int FORMAT = VK_FORMAT_R16G16B16A16_SFLOAT;
    public static final int CAMERA_UBO_SIZE = 320;

    public int width;
    public int height;

    public long image;
    public long memory;
    public long view;
    public long sampler;

    public long depthImage;
    public long depthMemory;
    public long depthView;

    public long framebuffer;
    public Buffer cameraUbo;

    public void create(VkDevice device, VkPhysicalDevice physDevice, long compatibleRenderPass,
                       int width, int height) {
        this.width = Math.max(1, width);
        this.height = Math.max(1, height);

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageCreateInfo colorInfo = VkImageCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO)
                    .imageType(VK_IMAGE_TYPE_2D)
                    .extent(e -> e.width(this.width).height(this.height).depth(1))
                    .mipLevels(1).arrayLayers(1)
                    .format(FORMAT)
                    .tiling(VK_IMAGE_TILING_OPTIMAL)
                    .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED)
                    .usage(VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT)
                    .samples(VK_SAMPLE_COUNT_1_BIT)
                    .sharingMode(VK_SHARING_MODE_EXCLUSIVE);
            LongBuffer pImage = stack.mallocLong(1);
            if (vkCreateImage(device, colorInfo, null, pImage) != VK_SUCCESS) {
                throw new RuntimeException("Failed to create planar reflection image");
            }
            image = pImage.get(0);
            memory = allocDeviceLocal(device, physDevice, image);

            VkImageViewCreateInfo viewInfo = VkImageViewCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO)
                    .image(image).viewType(VK_IMAGE_VIEW_TYPE_2D).format(FORMAT)
                    .subresourceRange(r -> r.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                            .baseMipLevel(0).levelCount(1).baseArrayLayer(0).layerCount(1));
            LongBuffer pView = stack.mallocLong(1);
            vkCreateImageView(device, viewInfo, null, pView);
            view = pView.get(0);

            VkSamplerCreateInfo samplerInfo = VkSamplerCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO)
                    .magFilter(VK_FILTER_LINEAR).minFilter(VK_FILTER_LINEAR)
                    .addressModeU(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .addressModeV(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .addressModeW(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .anisotropyEnable(false).maxAnisotropy(1f)
                    .borderColor(VK_BORDER_COLOR_FLOAT_OPAQUE_BLACK)
                    .unnormalizedCoordinates(false).compareEnable(false)
                    .mipmapMode(VK_SAMPLER_MIPMAP_MODE_LINEAR)
                    .mipLodBias(0f).minLod(0f).maxLod(0f);
            LongBuffer pSampler = stack.mallocLong(1);
            vkCreateSampler(device, samplerInfo, null, pSampler);
            sampler = pSampler.get(0);
        }

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageCreateInfo depthInfo = VkImageCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO)
                    .imageType(VK_IMAGE_TYPE_2D)
                    .extent(e -> e.width(width).height(height).depth(1))
                    .mipLevels(1).arrayLayers(1)
                    .format(VK_FORMAT_D32_SFLOAT)
                    .tiling(VK_IMAGE_TILING_OPTIMAL)
                    .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED)
                    .usage(VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT)
                    .samples(VK_SAMPLE_COUNT_1_BIT)
                    .sharingMode(VK_SHARING_MODE_EXCLUSIVE);
            LongBuffer pImage = stack.mallocLong(1);
            vkCreateImage(device, depthInfo, null, pImage);
            depthImage = pImage.get(0);
            depthMemory = allocDeviceLocal(device, physDevice, depthImage);

            VkImageViewCreateInfo viewInfo = VkImageViewCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO)
                    .image(depthImage).viewType(VK_IMAGE_VIEW_TYPE_2D)
                    .format(VK_FORMAT_D32_SFLOAT)
                    .subresourceRange(r -> r.aspectMask(VK_IMAGE_ASPECT_DEPTH_BIT)
                            .baseMipLevel(0).levelCount(1).baseArrayLayer(0).layerCount(1));
            LongBuffer pView = stack.mallocLong(1);
            vkCreateImageView(device, viewInfo, null, pView);
            depthView = pView.get(0);

            LongBuffer attachments = stack.longs(view, depthView);
            VkFramebufferCreateInfo fbInfo = VkFramebufferCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_FRAMEBUFFER_CREATE_INFO)
                    .renderPass(compatibleRenderPass)
                    .pAttachments(attachments).width(width).height(height).layers(1);
            LongBuffer pFb = stack.mallocLong(1);
            if (vkCreateFramebuffer(device, fbInfo, null, pFb) != VK_SUCCESS) {
                throw new RuntimeException("Failed to create planar reflection framebuffer");
            }
            framebuffer = pFb.get(0);
        }

        int hostProps = VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT;
        cameraUbo = Buffer.create(device, physDevice, CAMERA_UBO_SIZE,
                VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT, hostProps);
    }

    private static long allocDeviceLocal(VkDevice device, VkPhysicalDevice phys, long image) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkMemoryRequirements req = VkMemoryRequirements.malloc(stack);
            vkGetImageMemoryRequirements(device, image, req);
            VkMemoryAllocateInfo alloc = VkMemoryAllocateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO)
                    .allocationSize(req.size())
                    .memoryTypeIndex(Buffer.findMemoryType(phys, req.memoryTypeBits(),
                            VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT));
            LongBuffer pMem = stack.mallocLong(1);
            vkAllocateMemory(device, alloc, null, pMem);
            long memory = pMem.get(0);
            vkBindImageMemory(device, image, memory, 0);
            return memory;
        }
    }

    public void destroy(VkDevice device) {
        if (cameraUbo != null) { cameraUbo.destroy(device); cameraUbo = null; }
        if (framebuffer != 0) { vkDestroyFramebuffer(device, framebuffer, null); framebuffer = 0; }
        if (sampler != 0) { vkDestroySampler(device, sampler, null); sampler = 0; }
        if (depthView != 0) { vkDestroyImageView(device, depthView, null); depthView = 0; }
        if (depthImage != 0) { vkDestroyImage(device, depthImage, null); depthImage = 0; }
        if (depthMemory != 0) { vkFreeMemory(device, depthMemory, null); depthMemory = 0; }
        if (view != 0) { vkDestroyImageView(device, view, null); view = 0; }
        if (image != 0) { vkDestroyImage(device, image, null); image = 0; }
        if (memory != 0) { vkFreeMemory(device, memory, null); memory = 0; }
    }
}
