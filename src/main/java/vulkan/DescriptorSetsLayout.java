package vulkan;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;
import java.nio.LongBuffer;

import static org.lwjgl.vulkan.VK10.*;

public class DescriptorSetsLayout {
    public long layout;

    public static DescriptorSetsLayout create(VkDevice device, int[] bindingTypes, int[] stages) {
        int[] counts = new int[bindingTypes.length];
        java.util.Arrays.fill(counts, 1);
        return create(device, bindingTypes, stages, counts);
    }

    public static DescriptorSetsLayout create(VkDevice device, int[] bindingTypes, int[] stages, int[] descriptorCounts) {
        if (descriptorCounts == null || descriptorCounts.length != bindingTypes.length) {
            throw new IllegalArgumentException("descriptorCounts must match bindingTypes length");
        }
        DescriptorSetsLayout dsl = new DescriptorSetsLayout();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorSetLayoutBinding.Buffer bindings = VkDescriptorSetLayoutBinding.calloc(bindingTypes.length, stack);
            for (int i = 0; i < bindingTypes.length; i++) {
                bindings.get(i)
                        .binding(i)
                        .descriptorType(bindingTypes[i])
                        .descriptorCount(Math.max(1, descriptorCounts[i]))
                        .stageFlags(stages[i]);
            }
            VkDescriptorSetLayoutCreateInfo layoutInfo = VkDescriptorSetLayoutCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO)
                    .pBindings(bindings);
            LongBuffer pLayout = stack.mallocLong(1);
            if (vkCreateDescriptorSetLayout(device, layoutInfo, null, pLayout) != VK_SUCCESS) {
                throw new RuntimeException("Failed to create descriptor set layout");
            }
            dsl.layout = pLayout.get(0);
        }
        return dsl;
    }

    public void destroy(VkDevice device) {
        vkDestroyDescriptorSetLayout(device, layout, null);
    }
}