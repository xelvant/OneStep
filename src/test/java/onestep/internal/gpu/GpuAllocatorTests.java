package onestep.internal.gpu;

import onestep.core.GameException;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.vulkan.VK10.VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT;

class GpuAllocatorTests {
    /** Fake Vulkan backend: no device needed, but every real allocator path is exercised. */
    static final class FakeBackend implements GpuAllocator.Backend {
        final GpuAllocator.Limits limits;
        final Set<Long> live = ConcurrentHashMap.newKeySet();
        final AtomicLong next = new AtomicLong(0x1000);
        int allocations;

        FakeBackend(long deviceBlock, long hostBlock, int maxAllocations, long granularity) {
            limits = new GpuAllocator.Limits(deviceBlock, hostBlock, maxAllocations, granularity);
        }

        @Override public long allocateMemory(long size, int type, String label) {
            if (live.size() + 1 > limits.maxMemoryAllocationCount) {
                throw new GameException("fake maxMemoryAllocationCount reached");
            }
            allocations++;
            long handle = next.getAndIncrement();
            live.add(handle);
            return handle;
        }
        @Override public void freeMemory(long handle) { live.remove(handle); }
        @Override public ByteBuffer mapMemory(long handle, long size) { return ByteBuffer.allocate((int) size); }
        @Override public void unmapMemory(long handle) { }
        @Override public int findMemoryType(int bits, int properties) {
            return (properties & VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT) != 0 ? 1 : 0;
        }
        @Override public GpuAllocator.Limits limits() { return limits; }
    }

    static GpuAllocator.Requirements req(long size, long alignment) {
        return new GpuAllocator.Requirements(size, alignment, 1);
    }

    @Test void alignsToRequirementsAndBufferImageGranularity() {
        GpuAllocator a = new GpuAllocator(new FakeBackend(1024, 512, 16, 256));
        GpuAllocator.Allocation x = a.allocate(req(100, 64),
                VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT, GpuAllocator.Kind.OPTIMAL, "aligned");
        assertEquals(0, x.offset % 256, "offset must respect granularity");
        assertEquals(0, x.size % 256, "size must respect granularity");
        assertNotNull(x.mappedPtr(), "host-visible memory should be mapped");
        assertEquals(256, x.mappedPtr().capacity());
        a.free(x);
        assertEquals(0, a.assertClean());
    }

    @Test void subAllocationsNeverOverlapAndCoalesceOnFree() {
        GpuAllocator a = new GpuAllocator(new FakeBackend(4096, 512, 16, 256));
        List<GpuAllocator.Allocation> list = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            list.add(a.allocate(req(120, 16), 0, GpuAllocator.Kind.LINEAR, "sub-" + i));
        }
        assertEquals(1, a.stats().blocks, "10 small allocations share one 4 KiB block");
        for (int i = 0; i < list.size(); i++) {
            for (int j = i + 1; j < list.size(); j++) {
                GpuAllocator.Allocation p = list.get(i), q = list.get(j);
                if (p.memory != q.memory) continue;
                assertFalse(p.offset < q.offset + q.size && q.offset < p.offset + p.size,
                        "sub-allocations must not overlap");
            }
        }
        for (int i = 1; i < list.size(); i++) a.free(list.get(i));
        a.coalesce();
        assertEquals(1, a.stats().blocks);
        assertEquals(4096L - 128, a.stats().largestFreeRange,
                "nine freed neighbours coalesce with the block tail");
        a.free(list.get(0));
        assertEquals(0, a.assertClean());
    }

    @Test void largeAllocationGetsDedicatedMemory() {
        FakeBackend backend = new FakeBackend(1024, 512, 16, 256);
        GpuAllocator a = new GpuAllocator(backend);
        GpuAllocator.Allocation big = a.allocate(req(3000, 4), 0, GpuAllocator.Kind.OPTIMAL, "big");
        assertTrue(big.dedicated);
        assertEquals(0, big.offset);
        assertEquals(1, backend.live.size());
        a.free(big);
        assertTrue(backend.live.isEmpty());
        assertEquals(0, a.assertClean());
    }

    @Test void maxMemoryAllocationCountIsEnforced() {
        GpuAllocator a = new GpuAllocator(new FakeBackend(1024, 512, 1, 256));
        GpuAllocator.Allocation first = a.allocate(req(2000, 4), 0, GpuAllocator.Kind.OPTIMAL, "one");
        assertThrows(GameException.class,
                () -> a.allocate(req(2000, 4), 0, GpuAllocator.Kind.OPTIMAL, "two"));
        a.free(first);
        assertDoesNotThrow(() -> a.allocate(req(2000, 4), 0, GpuAllocator.Kind.OPTIMAL, "three"));
    }

    @Test void mappedPtrRestoresNativeByteOrderForTypedViews() {
        GpuAllocator a = new GpuAllocator(new FakeBackend(1024, 512, 16, 256));
        GpuAllocator.Allocation x = a.allocate(req(64, 4),
                VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT, GpuAllocator.Kind.LINEAR, "native-order");
        ByteBuffer view = x.mappedPtr();
        assertEquals(ByteOrder.nativeOrder(), view.order());
        assertEquals(ByteOrder.nativeOrder(), view.asFloatBuffer().order());
        assertEquals(ByteOrder.nativeOrder(), view.asIntBuffer().order());

        view.putInt(0, 0x01020304);
        byte[] actual = new byte[4];
        x.mappedPtr().get(actual, 0, 4);
        byte[] expected = ByteBuffer.allocate(4).order(ByteOrder.nativeOrder())
                .putInt(0, 0x01020304).array();
        assertArrayEquals(expected, actual);

        a.free(x);
        assertEquals(0, a.assertClean());
    }

    @Test void concurrentAllocateFreeIsBalanced() throws Exception {
        GpuAllocator a = new GpuAllocator(new FakeBackend(65536, 16384, 64, 256));
        int threads = 8, perThread = 50;
        CountDownLatch start = new CountDownLatch(1);
        List<Thread> workers = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
            Thread thread = new Thread(() -> {
                try { start.await(); } catch (InterruptedException e) { throw new RuntimeException(e); }
                for (int i = 0; i < perThread; i++) {
                    GpuAllocator.Allocation x = a.allocate(req(64, 16), 0,
                            GpuAllocator.Kind.LINEAR, "threaded");
                    a.free(x);
                }
            });
            workers.add(thread);
            thread.start();
        }
        start.countDown();
        for (Thread thread : workers) thread.join();
        assertEquals(0, a.stats().allocationCount);
        assertEquals(0, a.assertClean());
    }
}
