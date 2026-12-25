package onestep.internal.gpu;

import onestep.core.GameException;
import onestep.core.Log;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkMemoryAllocateInfo;
import org.lwjgl.vulkan.VkMemoryRequirements;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceMemoryProperties;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import static org.lwjgl.vulkan.VK10.*;

/**
 * Real Vulkan sub-allocator. Large {@code VkDeviceMemory} blocks are allocated per
 * (memory type, linear/optimal) and handed out through a coalescing free list.
 * All Vulkan calls go through {@link Backend}, so the bookkeeping can be tested
 * without a device; production uses {@link VulkanBackend}.
 */
public final class GpuAllocator {
    /** Vulkan limits that affect sub-allocation. Values are read from the physical device. */
    public static final class Limits {
        public final long deviceLocalBlockSize;
        public final long hostVisibleBlockSize;
        public final int maxMemoryAllocationCount;
        public final long bufferImageGranularity;

        public Limits(long deviceLocalBlockSize, long hostVisibleBlockSize,
                      int maxMemoryAllocationCount, long bufferImageGranularity) {
            this.deviceLocalBlockSize = deviceLocalBlockSize;
            this.hostVisibleBlockSize = hostVisibleBlockSize;
            this.maxMemoryAllocationCount = maxMemoryAllocationCount;
            this.bufferImageGranularity = Math.max(1, bufferImageGranularity);
        }

        public static Limits defaults() {
            return new Limits(64L * 1024 * 1024, 16L * 1024 * 1024, 4096, 256);
        }

        @Override public String toString() {
            return "limits{deviceLocal=" + deviceLocalBlockSize + ", hostVisible=" + hostVisibleBlockSize
                    + ", maxAllocations=" + maxMemoryAllocationCount
                    + ", granularity=" + bufferImageGranularity + '}';
        }
    }

    /** Thin wrapper around the Vulkan allocation calls; replaceable in headless tests. */
    public interface Backend {
        long allocateMemory(long size, int memoryTypeIndex, String label);
        void freeMemory(long handle);
        /** Maps the whole block once; may return null for device-local memory. */
        ByteBuffer mapMemory(long handle, long size);
        void unmapMemory(long handle);
        int findMemoryType(int typeBits, int requiredProperties);
        Limits limits();
    }

    /** Backend used by the library. Never called from worker threads. */
    public static final class VulkanBackend implements Backend {
        private final VkDevice device;
        private final VkPhysicalDevice physicalDevice;
        private final Limits limits;

        public VulkanBackend(VkDevice device, VkPhysicalDevice physicalDevice) {
            this.device = device;
            this.physicalDevice = physicalDevice;
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkPhysicalDeviceProperties props = VkPhysicalDeviceProperties.malloc(stack);
                vkGetPhysicalDeviceProperties(physicalDevice, props);
                limits = new Limits(64L * 1024 * 1024, 16L * 1024 * 1024,
                        props.limits().maxMemoryAllocationCount(),
                        props.limits().bufferImageGranularity());
            }
        }

        @Override public long allocateMemory(long size, int memoryTypeIndex, String label) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkMemoryAllocateInfo info = VkMemoryAllocateInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO)
                        .allocationSize(size)
                        .memoryTypeIndex(memoryTypeIndex);
                LongBuffer pMemory = stack.mallocLong(1);
                int result = vkAllocateMemory(device, info, null, pMemory);
                if (result != VK_SUCCESS) {
                    throw new GameException("vkAllocateMemory failed (" + result + ") for " + label
                            + " size=" + size + " type=" + memoryTypeIndex);
                }
                return pMemory.get(0);
            }
        }

        @Override public void freeMemory(long handle) {
            vkFreeMemory(device, handle, null);
        }

        @Override public ByteBuffer mapMemory(long handle, long size) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                PointerBuffer pp = stack.mallocPointer(1);
                int result = vkMapMemory(device, handle, 0, size, 0, pp);
                if (result != VK_SUCCESS) return null;
                return MemoryUtil.memByteBuffer(pp.get(0), (int) size);
            }
        }

        @Override public void unmapMemory(long handle) {
            vkUnmapMemory(device, handle);
        }

        @Override public int findMemoryType(int typeBits, int requiredProperties) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkPhysicalDeviceMemoryProperties props = VkPhysicalDeviceMemoryProperties.malloc(stack);
                vkGetPhysicalDeviceMemoryProperties(physicalDevice, props);
                for (int i = 0; i < props.memoryTypeCount(); i++) {
                    if ((typeBits & (1 << i)) != 0
                            && (props.memoryTypes(i).propertyFlags() & requiredProperties) == requiredProperties) {
                        return i;
                    }
                }
            }
            throw new GameException("No Vulkan memory type for bits=0x" + Integer.toHexString(typeBits)
                    + " properties=0x" + Integer.toHexString(requiredProperties));
        }

        @Override public Limits limits() { return limits; }
    }

    /** Plain-Java memory requirements, so allocator tests do not need a device. */
    public static final class Requirements {
        public final long size;
        public final long alignment;
        public final int memoryTypeBits;

        public Requirements(long size, long alignment, int memoryTypeBits) {
            if (size <= 0) throw new GameException("Allocation size must be positive");
            this.size = size;
            this.alignment = Math.max(1, alignment);
            this.memoryTypeBits = memoryTypeBits == 0 ? 0xFFFF : memoryTypeBits;
        }

        public static Requirements of(VkMemoryRequirements req) {
            return new Requirements(req.size(), req.alignment(), req.memoryTypeBits());
        }
    }

    /**
     * LINEAR packs buffers and linear images. OPTIMAL images get their own blocks so a
     * buffer can never share granularity-sensitive memory with a tiled image.
     */
    public enum Kind { LINEAR, OPTIMAL }

    /** A sub-allocation. {@code mappedPtr()} is non-null only for host-visible memory. */
    public static final class Allocation {
        public final long memory;
        public final long offset;
        public final long size;
        public final String label;
        public final Kind kind;
        public final boolean dedicated;
        public final int memoryTypeIndex;
        private final GpuAllocator owner;
        private final ByteBuffer mapped;
        private boolean freed;

        private Allocation(GpuAllocator owner, long memory, long offset, long size,
                           String label, Kind kind, boolean dedicated, int memoryTypeIndex,
                           ByteBuffer mapped) {
            this.owner = owner;
            this.memory = memory;
            this.offset = offset;
            this.size = size;
            this.label = label;
            this.kind = kind;
            this.dedicated = dedicated;
            this.memoryTypeIndex = memoryTypeIndex;
            this.mapped = mapped;
        }

        public ByteBuffer mappedPtr() {
            if (mapped == null) return null;
            ByteBuffer b = mapped.duplicate();
            b.position((int) offset);
            b.limit((int) (offset + size));
            // ByteBuffer.duplicate()/slice() reset the view to BIG_ENDIAN, while mapped
            // Vulkan memory on this platform is native little-endian. Callers create
            // typed views (asFloatBuffer/asIntBuffer) from this buffer, so the
            // returned view must explicitly restore native byte order.
            return b.slice().order(ByteOrder.nativeOrder());
        }

        public boolean isFreed() { return freed; }

        public void free() { owner.free(this); }

        @Override public String toString() {
            return "Allocation{" + label + ", mem=" + memory + ", off=" + offset
                    + ", size=" + size + ", " + kind + (dedicated ? ", dedicated" : "") + '}';
        }
    }

    public static final class Stats {
        public int blocks;
        public int dedicatedBlocks;
        public long bytesUsed;
        public long bytesFree;
        public long largestFreeRange;
        public int allocationCount;
        public int memoryAllocations;
        public int maxMemoryAllocations;

        @Override public String toString() {
            return "blocks=" + blocks + " (dedicated=" + dedicatedBlocks + ")"
                    + " used=" + bytesUsed + " free=" + bytesFree
                    + " largestFree=" + largestFreeRange
                    + " allocations=" + allocationCount
                    + " vkAllocations=" + memoryAllocations + "/" + maxMemoryAllocations;
        }
    }

    /** Plain key with explicit equality; avoids invokedynamic record access on hot paths. */
    private static final class PoolKey {
        final int typeIndex;
        final Kind kind;

        PoolKey(int typeIndex, Kind kind) { this.typeIndex = typeIndex; this.kind = kind; }

        @Override public boolean equals(Object other) {
            return other instanceof PoolKey k && k.typeIndex == typeIndex && k.kind == kind;
        }

        @Override public int hashCode() { return typeIndex * 31 + kind.hashCode(); }
    }

    private static final class Range {
        long start, end;
        Range(long s, long e) { start = s; end = e; }
        long size() { return end - start; }
    }

    private static final class Block {
        final long memory;
        final long size;
        final PoolKey key;
        final ByteBuffer mapped;
        final List<Range> free = new ArrayList<>();
        int liveAllocations;

        Block(long memory, long size, PoolKey key, ByteBuffer mapped) {
            this.memory = memory;
            this.size = size;
            this.key = key;
            this.mapped = mapped;
            free.add(new Range(0, size));
        }
    }

    private final Backend backend;
    private final Limits limits;
    private final java.util.Map<PoolKey, List<Block>> blocks = new java.util.HashMap<>();
    private int memoryAllocations;
    private int allocationCount;
    private long bytesUsed;
    private long totalRequested;
    private long totalFreed;

    public GpuAllocator(Backend backend) {
        this.backend = backend;
        this.limits = backend.limits();
    }

    /** Convenience overload used by callers that already have LWJGL requirements. */
    public Allocation allocate(VkMemoryRequirements req, int properties) {
        return allocate(Requirements.of(req), properties, Kind.LINEAR, "buffer");
    }

    public Allocation allocate(VkMemoryRequirements req, int properties, Kind kind, String label) {
        return allocate(Requirements.of(req), properties, kind, label);
    }

    public synchronized Allocation allocate(Requirements req, int properties, Kind kind, String label) {
        int typeIndex = backend.findMemoryType(req.memoryTypeBits, properties);
        long granularity = kind == Kind.OPTIMAL ? limits.bufferImageGranularity : 1;
        long wanted = alignUp(req.size, Math.max(req.alignment, granularity));
        PoolKey key = new PoolKey(typeIndex, kind);
        boolean hostVisible = (properties & VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT) != 0;

        // Very large resources get their own VkDeviceMemory block (dedicated allocation).
        // The allocation-count limit is checked before every vkAllocateMemory call.
        long blockSize = hostVisible ? limits.hostVisibleBlockSize : limits.deviceLocalBlockSize;
        if (wanted > blockSize) {
            reserveSlot(1, label);
            long mem = backend.allocateMemory(wanted, typeIndex, label);
            ByteBuffer mapped = hostVisible ? backend.mapMemory(mem, wanted) : null;
            memoryAllocations++;
            Allocation a = new Allocation(this, mem, 0, wanted, label, kind, true, typeIndex, mapped);
            register(a);
            return a;
        }

        List<Block> pool = blocks.computeIfAbsent(key, k -> new ArrayList<>());
        Block chosen = null;
        long chosenStart = 0;
        for (Block b : pool) {
            long start = alignUp(0, Math.max(req.alignment, granularity));
            for (Range r : b.free) {
                long candidate = alignUp(Math.max(r.start, start), req.alignment);
                if (kind == Kind.OPTIMAL) candidate = alignUp(candidate, granularity);
                if (candidate + wanted <= r.end) {
                    chosen = b;
                    chosenStart = candidate;
                    break;
                }
            }
            if (chosen != null) break;
        }
        if (chosen == null) {
            reserveSlot(1, label);
            long size = alignUp(Math.max(blockSize, wanted), granularity);
            long mem = backend.allocateMemory(size, typeIndex, label);
            ByteBuffer mapped = hostVisible ? backend.mapMemory(mem, size) : null;
            memoryAllocations++;
            chosen = new Block(mem, size, key, mapped);
            pool.add(chosen);
            chosenStart = alignUp(0, Math.max(req.alignment, granularity));
        }
        carve(chosen, chosenStart, wanted, req.alignment, granularity);
        Allocation a = new Allocation(this, chosen.memory, chosenStart, wanted,
                label, kind, false, typeIndex, chosen.mapped);
        register(a);
        return a;
    }

    private void reserveSlot(int count, String label) {
        if (memoryAllocations + count > limits.maxMemoryAllocationCount) {
            throw new GameException("GpuAllocator would exceed maxMemoryAllocationCount ("
                    + limits.maxMemoryAllocationCount + ") while allocating " + label);
        }
    }

    private void carve(Block b, long offset, long size, long alignment, long granularity) {
        for (int i = 0; i < b.free.size(); i++) {
            Range r = b.free.get(i);
            long start = alignUp(Math.max(r.start, offset), alignment);
            if (granularity > 1) start = alignUp(start, granularity);
            if (start + size > r.end) continue;
            b.free.remove(i);
            if (start > r.start) b.free.add(i, new Range(r.start, start));
            long end = start + size;
            if (end < r.end) b.free.add(i + (start > r.start ? 1 : 0), new Range(end, r.end));
            b.liveAllocations++;
            return;
        }
        throw new IllegalStateException("allocator free-list inconsistency");
    }

    private void register(Allocation a) {
        allocationCount++;
        bytesUsed += a.size;
        totalRequested += a.size;
    }

    public synchronized void free(Allocation a) {
        if (a == null || a.owner != this || a.freed) {
            Log.warn("GpuAllocator: invalid or duplicate free of %s", a);
            return;
        }
        a.freed = true;
        allocationCount--;
        bytesUsed -= a.size;
        totalFreed += a.size;
        if (a.dedicated) {
            if (a.mapped != null) backend.unmapMemory(a.memory);
            backend.freeMemory(a.memory);
            memoryAllocations--;
            return;
        }
        List<Block> pool = blocks.get(new PoolKey(a.memoryTypeIndex, a.kind));
        if (pool == null) {
            Log.warn("GpuAllocator: missing pool for %s", a);
            return;
        }
        for (Block b : pool) {
            if (b.memory != a.memory) continue;
            b.free.add(new Range(a.offset, a.offset + a.size));
            b.free.sort(Comparator.comparingLong(r -> r.start));
            b.liveAllocations--;
            coalesce(b);
            if (b.liveAllocations == 0 && b.free.size() == 1 && b.free.get(0).size() == b.size) {
                if (b.mapped != null) backend.unmapMemory(b.memory);
                backend.freeMemory(b.memory);
                memoryAllocations--;
                pool.remove(b);
                if (pool.isEmpty()) blocks.remove(new PoolKey(a.memoryTypeIndex, a.kind));
            }
            return;
        }
        Log.warn("GpuAllocator: unknown block for %s", a);
    }

    private static void coalesce(Block b) {
        for (int i = 0; i + 1 < b.free.size();) {
            Range a = b.free.get(i), next = b.free.get(i + 1);
            if (a.end >= next.start) {
                a.end = Math.max(a.end, next.end);
                b.free.remove(i + 1);
            } else i++;
        }
    }

    /** Explicit coalescing hook (free already coalesces; this is for stats/defrag users). */
    public synchronized void coalesce() {
        for (List<Block> pool : blocks.values()) for (Block b : pool) coalesce(b);
    }

    public synchronized Stats stats() {
        Stats s = new Stats();
        s.blocks = 0;
        for (List<Block> pool : blocks.values()) {
            s.blocks += pool.size();
            for (Block b : pool) {
                long freeBytes = 0;
                for (Range r : b.free) {
                    freeBytes += r.end - r.start;
                    s.largestFreeRange = Math.max(s.largestFreeRange, r.end - r.start);
                }
                s.bytesFree += freeBytes;
            }
        }
        s.dedicatedBlocks = memoryAllocations - s.blocks;
        s.bytesUsed = bytesUsed;
        s.allocationCount = allocationCount;
        s.memoryAllocations = memoryAllocations;
        s.maxMemoryAllocations = limits.maxMemoryAllocationCount;
        return s;
    }

    /** Allocation lifetimes for the shutdown report. */
    public synchronized String shutdownReport() {
        Stats s = stats();
        return s + " requested=" + totalRequested + " freed=" + totalFreed;
    }

    /** Called at shutdown; returns the number of live allocations and blocks. */
    public synchronized int assertClean() {
        int live = allocationCount + memoryAllocations;
        if (live != 0) {
            Log.warn("GpuAllocator leaks: %s", shutdownReport());
        } else {
            Log.info("GpuAllocator shutdown: 0 leaks (%s)", shutdownReport());
        }
        return live;
    }

    public Limits limits() { return limits; }
    public Backend backend() { return backend; }

    private static long alignUp(long v, long a) {
        return ((v + a - 1) / a) * a;
    }
}
