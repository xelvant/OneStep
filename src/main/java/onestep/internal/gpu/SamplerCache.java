package onestep.internal.gpu;

import onestep.assets.TextureOptions;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties;
import org.lwjgl.vulkan.VkSamplerCreateInfo;

import java.nio.LongBuffer;
import java.util.HashMap;
import java.util.Map;

import static org.lwjgl.vulkan.VK10.*;

/** Small sampler cache keyed by (filter, wrap, anisotropy, mip). */
public final class SamplerCache {
    public record Key(int filter, int wrap, float anisotropy, boolean mips) { }

    private final VkDevice device;
    private final boolean anisotropyEnabled;
    private final float maxAnisotropy;
    private final Map<Key, Long> cache = new HashMap<>();

    public SamplerCache(VkDevice device, VkPhysicalDevice physicalDevice, boolean anisotropyEnabled) {
        this.device = device;
        this.anisotropyEnabled = anisotropyEnabled;
        float limit = 1f;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPhysicalDeviceProperties props = VkPhysicalDeviceProperties.calloc(stack);
            vkGetPhysicalDeviceProperties(physicalDevice, props);
            limit = props.limits().maxSamplerAnisotropy();
        }
        this.maxAnisotropy = limit;
    }

    public long sampler(TextureOptions.Filter filter, TextureOptions.Wrap wrap,
                        float anisotropy, boolean mips) {
        float requested = anisotropyEnabled ? Math.max(1f, Math.min(anisotropy, maxAnisotropy)) : 1f;
        Key key = new Key(filter == TextureOptions.Filter.NEAREST ? VK_FILTER_NEAREST : VK_FILTER_LINEAR,
                switch (wrap) {
                    case REPEAT -> VK_SAMPLER_ADDRESS_MODE_REPEAT;
                    case CLAMP -> VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE;
                    case MIRROR -> VK_SAMPLER_ADDRESS_MODE_MIRRORED_REPEAT;
                }, requested, mips);
        Long existing = cache.get(key);
        if (existing != null) return existing;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkSamplerCreateInfo info = VkSamplerCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO)
                    .magFilter(key.filter())
                    .minFilter(key.filter())
                    .mipmapMode(mips ? VK_SAMPLER_MIPMAP_MODE_LINEAR : VK_SAMPLER_MIPMAP_MODE_NEAREST)
                    .addressModeU(key.wrap())
                    .addressModeV(key.wrap())
                    .addressModeW(key.wrap())
                    .mipLodBias(0f)
                    .anisotropyEnable(requested > 1f)
                    .maxAnisotropy(requested)
                    .compareEnable(false)
                    .compareOp(VK_COMPARE_OP_ALWAYS)
                    .minLod(0f)
                    .maxLod(mips ? 16f : 0f)
                    .borderColor(VK_BORDER_COLOR_INT_OPAQUE_BLACK)
                    .unnormalizedCoordinates(false);
            LongBuffer pSampler = stack.mallocLong(1);
            if (vkCreateSampler(device, info, null, pSampler) != VK_SUCCESS) {
                throw new IllegalStateException("vkCreateSampler failed");
            }
            long sampler = pSampler.get(0);
            cache.put(key, sampler);
            return sampler;
        }
    }

    public boolean anisotropyEnabled() { return anisotropyEnabled; }
    public float maxAnisotropy() { return maxAnisotropy; }
    public int size() { return cache.size(); }

    public void destroy() {
        for (long sampler : cache.values()) vkDestroySampler(device, sampler, null);
        cache.clear();
    }
}
