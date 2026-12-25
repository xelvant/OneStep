package vulkan;

import core.Loader.ImageData;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.util.List;

import static org.lwjgl.vulkan.VK10.*;

/**
 * Packs multiple images into a single VkImage atlas (grid layout).
 * Texture index -> tile in the grid. UVs for a tile are returned as a rect
 * (u0,v0,u1,v1) so meshes keep 0..1 UVs and the renderer offsets them.
 */
public class TextureAtlas {
    public long image;
    public long memory;
    public long imageView;
    public long sampler;
    public int tileSize;
    public int tilesPerRow;
    public int tileCount;

    public static TextureAtlas create(VkDevice device, VkPhysicalDevice physDevice, long commandPool, VkQueue queue,
                                     List<ImageData> images, int tileSize, int format) {
        TextureAtlas a = new TextureAtlas();
        a.tileSize = tileSize;
        a.tileCount = images.size();
        a.tilesPerRow = (int) Math.ceil(Math.sqrt(images.size()));
        if (a.tilesPerRow < 1) a.tilesPerRow = 1;
        int atlasSize = a.tilesPerRow * tileSize;

        // Build a CPU-side RGBA buffer for the whole atlas.
        java.nio.ByteBuffer atlasPixels = org.lwjgl.system.MemoryUtil.memAlloc(atlasSize * atlasSize * 4);
        for (int idx = 0; idx < images.size(); idx++) {
            ImageData img = images.get(idx);
            int tx = (idx % a.tilesPerRow) * tileSize;
            int ty = (idx / a.tilesPerRow) * tileSize;
            for (int y = 0; y < tileSize; y++) {
                for (int x = 0; x < tileSize; x++) {
                    int sx = Math.min(x * img.width / tileSize, img.width - 1);
                    int sy = Math.min(y * img.height / tileSize, img.height - 1);
                    int off = (sy * img.width + sx) * 4;
                    byte r = img.pixels.get(off);
                    byte g = img.pixels.get(off + 1);
                    byte b = img.pixels.get(off + 2);
                    byte aa = img.pixels.get(off + 3);
                    int dst = ((ty + y) * atlasSize + (tx + x)) * 4;
                    atlasPixels.put(dst, r);
                    atlasPixels.put(dst + 1, g);
                    atlasPixels.put(dst + 2, b);
                    atlasPixels.put(dst + 3, aa);
                }
            }
        }
        // position/limit already 0/capacity (absolute puts)

        // Upload via staging buffer
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageCreateInfo imageInfo = VkImageCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO)
                    .imageType(VK_IMAGE_TYPE_2D)
                    .extent(e -> e.width(atlasSize).height(atlasSize).depth(1))
                    .mipLevels(1).arrayLayers(1)
                    .format(format)
                    .tiling(VK_IMAGE_TILING_OPTIMAL)
                    .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED)
                    .usage(VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_SAMPLED_BIT)
                    .samples(VK_SAMPLE_COUNT_1_BIT)
                    .sharingMode(VK_SHARING_MODE_EXCLUSIVE);
            org.lwjgl.PointerBuffer pImage = stack.mallocPointer(1);
            java.nio.LongBuffer pImageL = stack.mallocLong(1);
            vkCreateImage(device, imageInfo, null, pImageL);
            a.image = pImageL.get(0);

            VkMemoryRequirements memReq = VkMemoryRequirements.malloc(stack);
            vkGetImageMemoryRequirements(device, a.image, memReq);
            VkMemoryAllocateInfo allocInfo = VkMemoryAllocateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO)
                    .allocationSize(memReq.size())
                    .memoryTypeIndex(Buffer.findMemoryType(physDevice, memReq.memoryTypeBits(), VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT));
            java.nio.LongBuffer pMem = stack.mallocLong(1);
            vkAllocateMemory(device, allocInfo, null, pMem);
            a.memory = pMem.get(0);
            vkBindImageMemory(device, a.image, a.memory, 0);

            long size = (long) atlasSize * atlasSize * 4;
            Buffer staging = Buffer.create(device, physDevice, size,
                    VK_BUFFER_USAGE_TRANSFER_SRC_BIT,
                    VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT);
            org.lwjgl.PointerBuffer pp = stack.mallocPointer(1);
            vkMapMemory(device, staging.memory, 0, size, 0, pp);
            org.lwjgl.system.MemoryUtil.memCopy(org.lwjgl.system.MemoryUtil.memAddress(atlasPixels), pp.get(0), size);
            vkUnmapMemory(device, staging.memory);

            // transition + copy + transition
            transition(device, commandPool, queue, a.image, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
            copyBufferToImage(device, commandPool, queue, staging.buffer, a.image, atlasSize, atlasSize);
            transition(device, commandPool, queue, a.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);

            staging.destroy(device);
            org.lwjgl.system.MemoryUtil.memFree(atlasPixels);

            VkImageViewCreateInfo viewInfo = VkImageViewCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO)
                    .image(a.image)
                    .viewType(VK_IMAGE_VIEW_TYPE_2D)
                    .format(format)
                    .subresourceRange(r -> r.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).baseMipLevel(0).levelCount(1).baseArrayLayer(0).layerCount(1));
            java.nio.LongBuffer pView = stack.mallocLong(1);
            vkCreateImageView(device, viewInfo, null, pView);
            a.imageView = pView.get(0);

            VkSamplerCreateInfo samplerInfo = VkSamplerCreateInfo.calloc(stack)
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
            java.nio.LongBuffer pSampler = stack.mallocLong(1);
            vkCreateSampler(device, samplerInfo, null, pSampler);
            a.sampler = pSampler.get(0);
        }
        return a;
    }

    /** Returns UV rect (u0,v0,u1,v1) for a tile index. */
    public float[] tileUV(int index) {
        int tx = index % tilesPerRow;
        int ty = index / tilesPerRow;
        float u0 = (float) (tx * tileSize) / (tilesPerRow * tileSize);
        float v0 = (float) (ty * tileSize) / (tilesPerRow * tileSize);
        float u1 = (float) ((tx + 1) * tileSize) / (tilesPerRow * tileSize);
        float v1 = (float) ((ty + 1) * tileSize) / (tilesPerRow * tileSize);
        return new float[]{u0, v0, u1, v1};
    }

    public void destroy(VkDevice device) {
        if (sampler != 0) vkDestroySampler(device, sampler, null);
        if (imageView != 0) vkDestroyImageView(device, imageView, null);
        if (image != 0) vkDestroyImage(device, image, null);
        if (memory != 0) vkFreeMemory(device, memory, null);
    }

    // helpers reused from Texture
    private static void transition(VkDevice device, long commandPool, VkQueue queue, long image, int oldL, int newL) {
        Texture.transitionImageLayout(device, commandPool, queue, image, oldL, newL);
    }
    private static void copyBufferToImage(VkDevice device, long commandPool, VkQueue queue, long buffer, long image, int w, int h) {
        Texture.copyBufferToImage(device, commandPool, queue, buffer, image, w, h);
    }
}