package onestep.internal.gpu;

import onestep.core.GameException;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkBufferCreateInfo;
import org.lwjgl.vulkan.VkDevice;

import java.nio.LongBuffer;

import static org.lwjgl.vulkan.VK10.*;

/** A VkBuffer whose memory always comes from {@link GpuAllocator}. */
public final class GpuBuffer {
    public final long buffer;
    public final long size;
    private final VkDevice device;
    private final GpuAllocator.Allocation allocation;
    private boolean destroyed;

    private GpuBuffer(VkDevice device, long buffer, long size, GpuAllocator.Allocation allocation) {
        this.device = device;
        this.buffer = buffer;
        this.size = size;
        this.allocation = allocation;
    }

    public static GpuBuffer create(VkDevice device, GpuAllocator allocator, long size,
                                   int usage, boolean hostVisible, String label) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkBufferCreateInfo info = VkBufferCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO)
                    .size(size)
                    .usage(usage)
                    .sharingMode(VK_SHARING_MODE_EXCLUSIVE);
            LongBuffer pBuffer = stack.mallocLong(1);
            if (vkCreateBuffer(device, info, null, pBuffer) != VK_SUCCESS) {
                throw new GameException("vkCreateBuffer failed for " + label);
            }
            long handle = pBuffer.get(0);
            org.lwjgl.vulkan.VkMemoryRequirements req = org.lwjgl.vulkan.VkMemoryRequirements.malloc(stack);
            vkGetBufferMemoryRequirements(device, handle, req);
            int properties = hostVisible
                    ? VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT
                    : VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT;
            GpuAllocator.Allocation alloc = allocator.allocate(
                    GpuAllocator.Requirements.of(req), properties, GpuAllocator.Kind.LINEAR, label);
            if (vkBindBufferMemory(device, handle, alloc.memory, alloc.offset) != VK_SUCCESS) {
                alloc.free();
                vkDestroyBuffer(device, handle, null);
                throw new GameException("vkBindBufferMemory failed for " + label);
            }
            return new GpuBuffer(device, handle, size, alloc);
        }
    }

    public java.nio.ByteBuffer mapped() {
        java.nio.ByteBuffer b = allocation.mappedPtr();
        if (b == null) throw new GameException("Buffer " + allocation.label + " is not host visible");
        return b;
    }

    public void destroy() {
        if (destroyed) return;
        destroyed = true;
        vkDestroyBuffer(device, buffer, null);
        allocation.free();
    }

    public GpuAllocator.Allocation allocation() { return allocation; }
    public boolean isDestroyed() { return destroyed; }
}
