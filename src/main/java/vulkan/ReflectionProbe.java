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
 * HDR cubemap reflection probe. One face is refreshed per frame to keep the
 * cost bounded; the probe captures every opaque entity in the scene.
 */
public final class ReflectionProbe {
    public static final int SIZE = 256;
    /** Slice stride; 512 is safe for typical 256-byte minUniformBufferOffsetAlignment. */
    public static final int CAMERA_UBO_SIZE = 512;
    public static final int FACES = 6;

    public long image;
    public long memory;
    public long cubeView;
    public final long[] faceViews = new long[FACES];
    public final long[] framebuffers = new long[FACES];
    public long sampler;

    public long depthImage;
    public long depthMemory;
    public long depthView;

    /** Six 320-byte camera UBO slices, one per cube face. */
    public Buffer cameraUbo;

    public void create(VkDevice device, VkPhysicalDevice physDevice, long compatibleRenderPass) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageCreateInfo imageInfo = VkImageCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO)
                    .flags(VK_IMAGE_CREATE_CUBE_COMPATIBLE_BIT)
                    .imageType(VK_IMAGE_TYPE_2D)
                    .extent(e -> e.width(SIZE).height(SIZE).depth(1))
                    .mipLevels(1).arrayLayers(FACES)
                    .format(VK_FORMAT_R16G16B16A16_SFLOAT)
                    .tiling(VK_IMAGE_TILING_OPTIMAL)
                    .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED)
                    .usage(VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT)
                    .samples(VK_SAMPLE_COUNT_1_BIT)
                    .sharingMode(VK_SHARING_MODE_EXCLUSIVE);
            LongBuffer pImage = stack.mallocLong(1);
            if (vkCreateImage(device, imageInfo, null, pImage) != VK_SUCCESS) {
                throw new RuntimeException("Failed to create reflection cubemap");
            }
            image = pImage.get(0);
            memory = allocDeviceLocal(device, physDevice, image);

            // One cube view for sampling and six 2D views for rendering.
            LongBuffer pView = stack.mallocLong(1);
            VkImageViewCreateInfo cubeInfo = VkImageViewCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO)
                    .image(image).viewType(VK_IMAGE_VIEW_TYPE_CUBE)
                    .format(VK_FORMAT_R16G16B16A16_SFLOAT)
                    .subresourceRange(r -> r.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                            .baseMipLevel(0).levelCount(1).baseArrayLayer(0).layerCount(FACES));
            vkCreateImageView(device, cubeInfo, null, pView);
            cubeView = pView.get(0);

            for (int i = 0; i < FACES; i++) {
                final int faceIndex = i;
                pView.clear();
                VkImageViewCreateInfo faceInfo = VkImageViewCreateInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO)
                        .image(image).viewType(VK_IMAGE_VIEW_TYPE_2D)
                        .format(VK_FORMAT_R16G16B16A16_SFLOAT)
                        .subresourceRange(r -> r.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                                .baseMipLevel(0).levelCount(1)
                                .baseArrayLayer(faceIndex).layerCount(1));
                vkCreateImageView(device, faceInfo, null, pView);
                faceViews[i] = pView.get(0);
            }
        }

        // Shared depth buffer for all six faces.
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageCreateInfo imageInfo = VkImageCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO)
                    .imageType(VK_IMAGE_TYPE_2D)
                    .extent(e -> e.width(SIZE).height(SIZE).depth(1))
                    .mipLevels(1).arrayLayers(1)
                    .format(VK_FORMAT_D32_SFLOAT)
                    .tiling(VK_IMAGE_TILING_OPTIMAL)
                    .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED)
                    .usage(VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT)
                    .samples(VK_SAMPLE_COUNT_1_BIT)
                    .sharingMode(VK_SHARING_MODE_EXCLUSIVE);
            LongBuffer pImage = stack.mallocLong(1);
            vkCreateImage(device, imageInfo, null, pImage);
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
        }

        // The HDR render pass is attachment-compatible with these framebuffers.
        for (int i = 0; i < FACES; i++) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                LongBuffer attachments = stack.longs(faceViews[i], depthView);
                VkFramebufferCreateInfo fbInfo = VkFramebufferCreateInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_FRAMEBUFFER_CREATE_INFO)
                        .renderPass(compatibleRenderPass)
                        .pAttachments(attachments).width(SIZE).height(SIZE).layers(1);
                LongBuffer pFb = stack.mallocLong(1);
                if (vkCreateFramebuffer(device, fbInfo, null, pFb) != VK_SUCCESS) {
                    throw new RuntimeException("Failed to create reflection probe framebuffer");
                }
                framebuffers[i] = pFb.get(0);
            }
        }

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
            LongBuffer pS = stack.mallocLong(1);
            vkCreateSampler(device, si, null, pS);
            sampler = pS.get(0);
        }

        int hostProps = VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT;
        cameraUbo = Buffer.create(device, physDevice, CAMERA_UBO_SIZE * FACES,
                VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT, hostProps);
    }

    private static long allocDeviceLocal(VkDevice device, VkPhysicalDevice phys, long image) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkMemoryRequirements memReq = VkMemoryRequirements.malloc(stack);
            vkGetImageMemoryRequirements(device, image, memReq);
            VkMemoryAllocateInfo allocInfo = VkMemoryAllocateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO)
                    .allocationSize(memReq.size())
                    .memoryTypeIndex(Buffer.findMemoryType(phys, memReq.memoryTypeBits(),
                            VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT));
            LongBuffer pMem = stack.mallocLong(1);
            vkAllocateMemory(device, allocInfo, null, pMem);
            long mem = pMem.get(0);
            vkBindImageMemory(device, image, mem, 0);
            return mem;
        }
    }

    public void destroy(VkDevice device) {
        if (cameraUbo != null) { cameraUbo.destroy(device); cameraUbo = null; }
        if (sampler != 0) { vkDestroySampler(device, sampler, null); sampler = 0; }
        for (int i = 0; i < FACES; i++) {
            if (framebuffers[i] != 0) { vkDestroyFramebuffer(device, framebuffers[i], null); framebuffers[i] = 0; }
            if (faceViews[i] != 0) { vkDestroyImageView(device, faceViews[i], null); faceViews[i] = 0; }
        }
        if (depthView != 0) { vkDestroyImageView(device, depthView, null); depthView = 0; }
        if (depthImage != 0) { vkDestroyImage(device, depthImage, null); depthImage = 0; }
        if (depthMemory != 0) { vkFreeMemory(device, depthMemory, null); depthMemory = 0; }
        if (cubeView != 0) { vkDestroyImageView(device, cubeView, null); cubeView = 0; }
        if (image != 0) { vkDestroyImage(device, image, null); image = 0; }
        if (memory != 0) { vkFreeMemory(device, memory, null); memory = 0; }
    }
}
