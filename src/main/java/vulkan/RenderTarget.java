package vulkan;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import static org.lwjgl.vulkan.VK10.*;

public class RenderTarget {
    public long image;
    public long memory;
    public long imageView;
    public int format;
    public int width;
    public int height;

    public static RenderTarget create(VkDevice device, VkPhysicalDevice physDevice, int format, int width, int height,
                                     int usage) {
        RenderTarget rt = new RenderTarget();
        rt.format = format;
        rt.width = width;
        rt.height = height;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageCreateInfo imageInfo = VkImageCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO)
                    .imageType(VK_IMAGE_TYPE_2D)
                    .extent(e -> e.width(width).height(height).depth(1))
                    .mipLevels(1).arrayLayers(1)
                    .format(format)
                    .tiling(VK_IMAGE_TILING_OPTIMAL)
                    .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED)
                    .usage(usage)
                    .samples(VK_SAMPLE_COUNT_1_BIT)
                    .sharingMode(VK_SHARING_MODE_EXCLUSIVE);
            org.lwjgl.PointerBuffer pImage = stack.mallocPointer(1);
            java.nio.LongBuffer pImageL = stack.mallocLong(1);
            vkCreateImage(device, imageInfo, null, pImageL);
            rt.image = pImageL.get(0);

            VkMemoryRequirements memReq = VkMemoryRequirements.malloc(stack);
            vkGetImageMemoryRequirements(device, rt.image, memReq);
            VkMemoryAllocateInfo allocInfo = VkMemoryAllocateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO)
                    .allocationSize(memReq.size())
                    .memoryTypeIndex(Buffer.findMemoryType(physDevice, memReq.memoryTypeBits(),
                            VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT));
            java.nio.LongBuffer pMem = stack.mallocLong(1);
            vkAllocateMemory(device, allocInfo, null, pMem);
            rt.memory = pMem.get(0);
            vkBindImageMemory(device, rt.image, rt.memory, 0);

            VkImageViewCreateInfo viewInfo = VkImageViewCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO)
                    .image(rt.image)
                    .viewType(VK_IMAGE_VIEW_TYPE_2D)
                    .format(format)
                    .subresourceRange(r -> r.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).baseMipLevel(0).levelCount(1).baseArrayLayer(0).layerCount(1));
            java.nio.LongBuffer pView = stack.mallocLong(1);
            vkCreateImageView(device, viewInfo, null, pView);
            rt.imageView = pView.get(0);
        }
        return rt;
    }

    public void destroy(VkDevice device) {
        if (imageView != 0) vkDestroyImageView(device, imageView, null);
        if (image != 0) vkDestroyImage(device, image, null);
        if (memory != 0) vkFreeMemory(device, memory, null);
        imageView = 0; image = 0; memory = 0;
    }
}