package onestep.internal.gpu;

import onestep.core.Log;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkBufferCopy;
import org.lwjgl.vulkan.VkBufferImageCopy;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDevice;

import java.nio.ByteBuffer;
import java.util.ArrayDeque;

import static org.lwjgl.vulkan.VK10.*;

/**
 * Persistently mapped upload ring: one host-visible/coherent buffer per frame in flight.
 * The frame fence (owned by VulkanContext) guarantees that a region can be reused only
 * after the GPU finished reading it. Excess bytes stay in a FIFO queue; oversized uploads
 * get a dedicated staging buffer which is freed once that frame's fence has been waited on.
 */
public final class StagingRing {
    private interface Upload {
        long bytes();
        String label();
        void record(VkCommandBuffer cmd, GpuBuffer source, long sourceOffset, StagingRing ring);
    }

    private static final class ImageUpload implements Upload {
        final GpuImage image;
        final ByteBuffer pixels;
        final boolean generateMips;
        final String label;

        ImageUpload(GpuImage image, ByteBuffer pixels, boolean generateMips, String label) {
            this.image = image;
            this.pixels = copyToHeap(pixels);
            this.generateMips = generateMips;
            this.label = label;
        }

        @Override public long bytes() { return pixels.remaining(); }
        @Override public String label() { return label; }

        @Override public void record(VkCommandBuffer cmd, GpuBuffer source, long sourceOffset, StagingRing ring) {
            ring.recordImage(cmd, source, sourceOffset, image, pixels, generateMips, label);
        }
    }

    private static final class SubImageUpload implements Upload {
        final GpuImage image;
        final int x, y, w, h;
        final ByteBuffer pixels;
        final String label;

        SubImageUpload(GpuImage image, int x, int y, int w, int h, ByteBuffer pixels, String label) {
            this.image = image;
            this.x = x;
            this.y = y;
            this.w = w;
            this.h = h;
            this.pixels = copyToHeap(pixels);
            this.label = label;
        }

        @Override public long bytes() { return pixels.remaining(); }
        @Override public String label() { return label; }

        @Override public void record(VkCommandBuffer cmd, GpuBuffer source, long sourceOffset, StagingRing ring) {
            ring.recordSubImage(cmd, source, sourceOffset, image, x, y, w, h, pixels, label);
        }
    }

    private static final class ArrayLayerUpload implements Upload {
        final ArrayTextureImage image;
        final int layer;
        final ByteBuffer pixels;
        final String label;

        ArrayLayerUpload(ArrayTextureImage image, int layer, ByteBuffer pixels, String label) {
            this.image = image;
            this.layer = layer;
            this.pixels = copyToHeap(pixels);
            this.label = label;
        }

        @Override public long bytes() { return pixels.remaining(); }
        @Override public String label() { return label; }

        @Override public void record(VkCommandBuffer cmd, GpuBuffer source, long sourceOffset, StagingRing ring) {
            ring.recordArrayLayer(cmd, source, sourceOffset, image, layer, pixels, label);
        }
    }

    private static final class BufferUpload implements Upload {
        final long dstBuffer;
        final long dstOffset;
        final ByteBuffer data;
        final String label;

        BufferUpload(long dstBuffer, long dstOffset, ByteBuffer data, String label) {
            this.dstBuffer = dstBuffer;
            this.dstOffset = dstOffset;
            this.data = copyToHeap(data);
            this.label = label;
        }

        @Override public long bytes() { return data.remaining(); }
        @Override public String label() { return label; }

        @Override public void record(VkCommandBuffer cmd, GpuBuffer source, long sourceOffset, StagingRing ring) {
            ring.recordBuffer(cmd, source, sourceOffset, dstBuffer, dstOffset, data, label);
        }
    }

    private static final class RingFrame {
        final GpuBuffer buffer;
        final UploadBudget budget;
        final ArrayDeque<GpuBuffer> oneOffs = new ArrayDeque<>();

        RingFrame(GpuBuffer buffer, UploadBudget budget) {
            this.buffer = buffer;
            this.budget = budget;
        }
    }

    private final VkDevice device;
    private final GpuAllocator allocator;
    private final int frameCount;
    private final long budgetBytes;
    private final RingFrame[] frames;
    private final FrameBudgetQueue<Upload> queued = new FrameBudgetQueue<>(Upload::bytes);
    private int currentFrame = -1;
    private VkCommandBuffer currentCmd;
    private long oneOffBytes;
    private long peakOneOffBytes;
    private long lastFrameBytes;
    private long uploadNanosCurrent;
    private long lastUploadNanos;
    private long peakUploadNanos;
    private boolean shutdown;

    public StagingRing(VkDevice device, GpuAllocator allocator, int frameCount, long budgetBytes) {
        if (frameCount <= 0 || budgetBytes <= 0) throw new IllegalArgumentException("bad staging ring config");
        this.device = device;
        this.allocator = allocator;
        this.frameCount = frameCount;
        this.budgetBytes = budgetBytes;
        this.frames = new RingFrame[frameCount];
        for (int i = 0; i < frameCount; i++) {
            GpuBuffer buffer = GpuBuffer.create(device, allocator, budgetBytes,
                    VK_BUFFER_USAGE_TRANSFER_SRC_BIT, true, "staging-ring-" + i);
            frames[i] = new RingFrame(buffer, new UploadBudget(budgetBytes));
        }
    }

    /**
     * Called from FrameGpu.beginFrame. Frees one-offs from the previous use of this frame
     * (the context has just waited on that frame's fence), resets the budget and flushes
     * whatever was queued by earlier frames.
     */
    public void beginFrame(VkCommandBuffer cmd, int frameIndex) {
        checkFrame(frameIndex);
        RingFrame f = frames[frameIndex];
        for (GpuBuffer oneOff : f.oneOffs) {
            oneOffBytes -= oneOff.size;
            oneOff.destroy();
        }
        f.oneOffs.clear();
        f.budget.reset();
        currentFrame = frameIndex;
        currentCmd = cmd;
        uploadNanosCurrent = 0;

        long queuedStart = System.nanoTime();
        try {
            while (!queued.isEmpty()) {
                Upload u = queued.peek();
                long bytes = u.bytes();
                if (bytes > budgetBytes) {
                    queued.poll();
                    recordOneOff(cmd, frameIndex, u);
                } else if (!f.budget.fits(bytes)) {
                    break; // next frame
                } else {
                    queued.poll();
                    long offset = f.budget.reserve(bytes);
                    u.record(cmd, f.buffer, offset, this);
                }
            }
        } finally {
            uploadNanosCurrent += System.nanoTime() - queuedStart;
        }
    }

    public void endFrame() {
        if (currentFrame >= 0) lastFrameBytes = frames[currentFrame].budget.used();
        lastUploadNanos = uploadNanosCurrent;
        peakUploadNanos = Math.max(peakUploadNanos, lastUploadNanos);
        currentFrame = -1;
        currentCmd = null;
    }

    /** Queues a full-image upload; immediate when this frame has room. */
    public void uploadImage(GpuImage image, ByteBuffer pixels, boolean generateMips, String label) {
        submit(new ImageUpload(image, pixels, generateMips, label));
    }

    /** Queues a sub-region upload into an already uploaded image. */
    public void uploadImageRegion(GpuImage image, int x, int y, int w, int h,
                                  ByteBuffer pixels, String label) {
        submit(new SubImageUpload(image, x, y, w, h, pixels, label));
    }

    /** Queues one full layer upload into a 2D array image (block texture arrays). */
    public void uploadArrayLayer(ArrayTextureImage image, int layer, ByteBuffer pixels, String label) {
        submit(new ArrayLayerUpload(image, layer, pixels, label));
    }

    /** True when a deferred upload still references this array image. */
    public boolean isQueued(ArrayTextureImage image) {
        for (Upload u : queued) {
            if (u instanceof ArrayLayerUpload a && a.image == image) return true;
        }
        return false;
    }

    /** Queues a buffer upload (used by DebugQuadPass vertex data). */
    public void uploadBuffer(long dstBuffer, long dstOffset, ByteBuffer data, String label) {
        submit(new BufferUpload(dstBuffer, dstOffset, data, label));
    }

    /** Buffer upload needed by the current frame; never deferred, uses a one-off if full. */
    public void uploadBufferImmediate(long dstBuffer, long dstOffset, ByteBuffer data, String label) {
        long start = System.nanoTime();
        try {
            BufferUpload u = new BufferUpload(dstBuffer, dstOffset, data, label);
            if (currentFrame >= 0 && frames[currentFrame].budget.fits(u.bytes())) {
                RingFrame f = frames[currentFrame];
                u.record(currentCmd, f.buffer, f.budget.reserve(u.bytes()), this);
            } else if (currentFrame >= 0) {
                recordOneOff(currentCmd, currentFrame, u);
            } else {
                queued.add(u); // recorded at the next beginFrame
            }
        } finally {
            uploadNanosCurrent += System.nanoTime() - start;
        }
    }

    private void submit(Upload u) {
        long start = System.nanoTime();
        try {
            if (shutdown) throw new IllegalStateException("StagingRing is shut down");
            if (currentFrame >= 0 && frames[currentFrame].budget.fits(u.bytes())) {
                RingFrame f = frames[currentFrame];
                long offset = f.budget.reserve(u.bytes());
                u.record(currentCmd, f.buffer, offset, this);
            } else if (u.bytes() > budgetBytes && currentFrame >= 0) {
                recordOneOff(currentCmd, currentFrame, u);
            } else {
                queued.add(u);
            }
        } finally {
            uploadNanosCurrent += System.nanoTime() - start;
        }
    }

    private void recordOneOff(VkCommandBuffer cmd, int frameIndex, Upload u) {
        GpuBuffer oneOff = GpuBuffer.create(device, allocator, Math.max(4, UploadBudget.aligned(u.bytes())),
                VK_BUFFER_USAGE_TRANSFER_SRC_BIT, true, "one-off:" + u.label());
        ByteBuffer dst = oneOff.mapped();
        dst.put(bytesSource(u));
        u.record(cmd, oneOff, 0, this);
        frames[frameIndex].oneOffs.add(oneOff);
        oneOffBytes += oneOff.size;
        peakOneOffBytes = Math.max(peakOneOffBytes, oneOffBytes);
    }

    // Access to the private Upload payload for the one-off copy above.
    private static ByteBuffer bytesSource(Upload u) {
        if (u instanceof ImageUpload i) return i.pixels.duplicate();
        if (u instanceof SubImageUpload i) return i.pixels.duplicate();
        if (u instanceof ArrayLayerUpload i) return i.pixels.duplicate();
        if (u instanceof BufferUpload b) return b.data.duplicate();
        throw new IllegalStateException("unknown upload");
    }

    private void recordImage(VkCommandBuffer cmd, GpuBuffer source, long sourceOffset,
                             GpuImage image, ByteBuffer pixels, boolean generateMips, String label) {
        if (image == null || image.isDestroyed()) return;
        image.transition(cmd, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, 0, 1);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkBufferImageCopy.Buffer copy = VkBufferImageCopy.calloc(1, stack)
                    .bufferOffset(sourceOffset)
                    .bufferRowLength(0)
                    .bufferImageHeight(0)
                    .imageSubresource(s -> s.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                            .mipLevel(0).baseArrayLayer(0).layerCount(1))
                    .imageOffset(o -> o.x(0).y(0).z(0))
                    .imageExtent(e -> e.width(image.width).height(image.height).depth(1));
            vkCmdCopyBufferToImage(cmd, source.buffer, image.image,
                    VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, copy);
        }
        copyBytes(source, sourceOffset, pixels);
        if (generateMips && image.mipLevels > 1) image.generateMips(cmd);
        else image.transition(cmd, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, 0, 1);
    }

    private void recordSubImage(VkCommandBuffer cmd, GpuBuffer source, long sourceOffset,
                                GpuImage image, int x, int y, int w, int h,
                                ByteBuffer pixels, String label) {
        if (image == null || image.isDestroyed()) return;
        image.transition(cmd, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, 0, 1);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkBufferImageCopy.Buffer copy = VkBufferImageCopy.calloc(1, stack)
                    .bufferOffset(sourceOffset)
                    .bufferRowLength(0)
                    .bufferImageHeight(0)
                    .imageSubresource(s -> s.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                            .mipLevel(0).baseArrayLayer(0).layerCount(1))
                    .imageOffset(o -> o.x(x).y(y).z(0))
                    .imageExtent(e -> e.width(w).height(h).depth(1));
            vkCmdCopyBufferToImage(cmd, source.buffer, image.image,
                    VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, copy);
        }
        copyBytes(source, sourceOffset, pixels);
        // Sub-updates keep mip 0 authoritative; regenerate the whole chain afterwards.
        if (image.mipLevels > 1) image.generateMips(cmd);
        else image.transition(cmd, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, 0, 1);
    }

    private void recordArrayLayer(VkCommandBuffer cmd, GpuBuffer source, long sourceOffset,
                                  ArrayTextureImage image, int layer,
                                  ByteBuffer pixels, String label) {
        image.recordUpload(cmd, source.buffer, sourceOffset, pixels, layer, label);
        copyBytes(source, sourceOffset, pixels);
    }

    private void recordBuffer(VkCommandBuffer cmd, GpuBuffer source, long sourceOffset,
                              long dstBuffer, long dstOffset, ByteBuffer data, String label) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkBufferCopy.Buffer copy = VkBufferCopy.calloc(1, stack)
                    .srcOffset(sourceOffset).dstOffset(dstOffset).size(data.remaining());
            vkCmdCopyBuffer(cmd, source.buffer, dstBuffer, copy);
        }
        copyBytes(source, sourceOffset, data);
    }

    private static void copyBytes(GpuBuffer source, long offset, ByteBuffer data) {
        ByteBuffer dst = source.mapped().duplicate();
        dst.position((int) offset);
        ByteBuffer src = data.duplicate();
        dst.put(src);
    }

    public static final class Stats {
        public long bytesThisFrame;
        public long peakBytesPerFrame;
        public long queuedBytes;
        public int queuedItems;
        public long oneOffBytes;
        public long peakOneOffBytes;
        public double uploadMsLast;
        public double uploadMsPeak;

        @Override public String toString() {
            return "staged/frame=" + bytesThisFrame + " peak=" + peakBytesPerFrame
                    + " uploadMs=" + String.format("%.2f", uploadMsLast)
                    + "/peak " + String.format("%.2f", uploadMsPeak)
                    + " queued=" + queuedItems + "/" + queuedBytes
                    + " oneOff=" + oneOffBytes + " (peak " + peakOneOffBytes + ')';
        }
    }

    public Stats stats() {
        Stats s = new Stats();
        s.bytesThisFrame = currentFrame >= 0 ? frames[currentFrame].budget.used() : lastFrameBytes;
        for (RingFrame f : frames) s.peakBytesPerFrame = Math.max(s.peakBytesPerFrame, f.budget.peak());
        for (Upload u : queued) {
            s.queuedItems++;
            s.queuedBytes += u.bytes();
        }
        s.oneOffBytes = oneOffBytes;
        s.peakOneOffBytes = peakOneOffBytes;
        long nanos = currentFrame >= 0 ? uploadNanosCurrent : lastUploadNanos;
        s.uploadMsLast = nanos / 1_000_000.0;
        s.uploadMsPeak = peakUploadNanos / 1_000_000.0;
        return s;
    }

    public long budget() { return budgetBytes; }
    public int frameCount() { return frameCount; }
    public int queuedItems() { return queued.size(); }
    public void resetPeak() {
        for (RingFrame f : frames) f.budget.resetPeak();
        peakOneOffBytes = 0;
        lastFrameBytes = 0;
        uploadNanosCurrent = 0;
        lastUploadNanos = 0;
        peakUploadNanos = 0;
    }

    public void shutdown() {
        if (shutdown) return;
        shutdown = true;
        for (RingFrame f : frames) {
            for (GpuBuffer o : f.oneOffs) o.destroy();
            f.oneOffs.clear();
            f.buffer.destroy();
        }
        queued.clear();
        Log.info("StagingRing shutdown: 0 leaks (%s)", stats());
    }

    private void checkFrame(int frameIndex) {
        if (frameIndex < 0 || frameIndex >= frameCount) {
            throw new IllegalArgumentException("frame index " + frameIndex + " outside ring of " + frameCount);
        }
    }

    private static ByteBuffer copyToHeap(ByteBuffer src) {
        ByteBuffer b = ByteBuffer.allocate(src.remaining());
        b.put(src.duplicate());
        b.flip();
        return b;
    }
}
