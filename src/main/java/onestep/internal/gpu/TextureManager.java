package onestep.internal.gpu;

import onestep.assets.Texture;
import onestep.assets.TextureOptions;
import onestep.core.GameException;
import onestep.core.Log;
import vulkan.VulkanContext;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkPhysicalDevice;

import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Consumer;

import static org.lwjgl.vulkan.VK10.*;

/** Owns GPU atlas pages, texture slots, hot reload and fenced readback. Render-thread only. */
public final class TextureManager {
    /** New textures are bound in small batches so a bulk load never hitches one frame. */
    private static final int NEW_TEXTURES_PER_FRAME = 12;

    private final VulkanContext context;
    private final VkDevice device;
    private final VkPhysicalDevice physicalDevice;
    private final GpuAllocator allocator;
    private final StagingRing staging;
    private final SamplerCache samplers;

    private final List<TexturePage> pages = new ArrayList<>();
    private final Map<Texture, TextureBinding> bindings = new IdentityHashMap<>();
    private final Queue<Texture> dirty = new ConcurrentLinkedQueue<>();
    private final Set<Texture> dirtySet = ConcurrentHashMap.newKeySet();
    private final Queue<PendingReadback> pendingReadbacks = new ConcurrentLinkedQueue<>();
    private final Map<Integer, List<PendingReadback>> inFlight = new java.util.HashMap<>();
    private final List<Texture> dirtyOrdered = new ArrayList<>();
    private final List<Texture> dirtyFresh = new ArrayList<>();
    /** Dedicated pages awaiting the frame fence after a streaming upgrade grew a texture. */
    private final List<RetiredPage> retiredPages = new ArrayList<>();
    private int nextPage;
    private int uploadsThisFrame;
    private int currentFrame = -1;

    private record PendingReadback(Texture texture, int width, int height,
                                   GpuBuffer buffer, CompletableFuture<ByteBuffer> future,
                                   Consumer<ByteBuffer> callback) { }

    private record RetiredPage(TexturePage page, int destroyAtFrame) { }

    public TextureManager(VulkanContext context, GpuAllocator allocator, StagingRing staging,
                          SamplerCache samplers) {
        this.context = context;
        this.device = context.device;
        this.physicalDevice = context.physicalDevice;
        this.allocator = allocator;
        this.staging = staging;
        this.samplers = samplers;
    }

    public void markDirty(Texture texture) {
        if (texture == null || dirtySet.add(texture)) dirty.add(texture);
    }

    /** Called by FrameGpu.beginFrame: uploads dirty textures through the staging ring. */
    public void processDirty(int frameIndex) {
        uploadsThisFrame = 0;
        currentFrame = frameIndex;
        releaseRetiredPages(frameIndex);
        // Hot reloads (existing slots) take priority over first-time bindings.
        List<Texture> ordered = dirtyOrdered;
        List<Texture> fresh = dirtyFresh;
        ordered.clear();
        fresh.clear();
        Texture t;
        while ((t = dirty.poll()) != null) {
            (bindings.containsKey(t) ? ordered : fresh).add(t);
        }
        ordered.addAll(fresh);
        for (Texture item : ordered) {
            if (bindings.containsKey(item) || uploadsThisFrame < NEW_TEXTURES_PER_FRAME) {
                upload(item, frameIndex);
            } else {
                // Budgeted out: retry next frame.
                dirtySet.add(item);
                dirty.add(item);
            }
        }
        deliverReadbacks(frameIndex);
        recordPendingReadbacks();
    }

    private void upload(Texture t, int frameIndex) {
        dirtySet.remove(t);
        ByteBuffer pixels = t.pixels();
        if (pixels == null || t.width() <= 0 || t.height() <= 0) return;
        TextureBinding old = bindings.get(t);
        int w = t.width(), h = t.height();
        TextureBinding binding = old;
        if (old != null && (w > old.width || h > old.height)) {
            TexturePage oldPage = old.page();
            oldPage.release(old); // hot reload/stream upgrade grew: return the old slot first
            binding = null;
            if (oldPage.isDedicated() && oldPage.slots() == 0) retirePage(oldPage, frameIndex);
        }
        if (binding == null) {
            binding = findSlot(w, h, t.options());
            if (binding == null) {
                Log.warn("No atlas slot for %s (%dx%d)", t.path(), w, h);
                return;
            }
            bindings.put(t, binding);
            uploadsThisFrame++;
        } else if (w != binding.width || h != binding.height) {
            float[] uv = AtlasMath.safeUv(binding.x(), binding.y(), w, h,
                    binding.image().width, binding.image().height, 0);
            binding = binding.withSize(w, h, uv[0], uv[1], uv[2], uv[3], binding.mipLevel());
            bindings.put(t, binding);
        }
        t.setBinding(binding);
        String label = t.path() == null ? "texture" : t.path();
        if (binding.page().isDedicated()) {
            staging.uploadImageRegion(binding.image(), 0, 0, w, h, pixels, label);
        } else {
            // Blit an edge-clamped border into the 32-texel gutter, then expose only
            // the original rect through the UVs. Mip generation can never bleed a
            // neighbouring slot into this one.
            ByteBuffer padded = padForAtlas(binding, pixels);
            staging.uploadImageRegion(binding.image(),
                    binding.x() - AtlasMath.PADDING, binding.y() - AtlasMath.PADDING,
                    binding.width() + 2 * AtlasMath.PADDING,
                    binding.height() + 2 * AtlasMath.PADDING, padded, label);
        }
    }

    private static ByteBuffer padForAtlas(TextureBinding b, ByteBuffer source) {
        int pad = AtlasMath.PADDING;
        int w = b.width(), h = b.height();
        int ew = w + 2 * pad, eh = h + 2 * pad;
        ByteBuffer src = source.duplicate();
        src.rewind();
        ByteBuffer dst = ByteBuffer.allocate(ew * eh * 4);
        for (int ey = 0; ey < eh; ey++) {
            int sy = Math.max(0, Math.min(h - 1, ey - pad));
            for (int ex = 0; ex < ew; ex++) {
                int sx = Math.max(0, Math.min(w - 1, ex - pad));
                int index = (sy * w + sx) * 4;
                dst.put(src.get(index)).put(src.get(index + 1))
                   .put(src.get(index + 2)).put(src.get(index + 3));
            }
        }
        dst.flip();
        return dst;
    }

    /**
     * Dedicated pages are one-texture images. Keeping them after a streaming upgrade
     * would leak a full-resolution GPU image per upgrade, so retire them and destroy
     * only after the frame that may still sample the old descriptor has retired.
     */
    private void retirePage(TexturePage page, int frameIndex) {
        if (page == null || !page.isDedicated()) return;
        pages.remove(page);
        int base = Math.max(frameIndex, currentFrame);
        retiredPages.add(new RetiredPage(page, base + VulkanContext.MAX_FRAMES_IN_FLIGHT + 1));
    }

    private void releaseRetiredPages(int frameIndex) {
        for (int i = retiredPages.size() - 1; i >= 0; i--) {
            RetiredPage retired = retiredPages.get(i);
            if (frameIndex >= retired.destroyAtFrame()) {
                retired.page().destroy();
                retiredPages.remove(i);
            }
        }
    }

    /** Removes a texture's GPU binding and recycles its atlas slot. */
    public void release(Texture texture) {
        if (texture == null) return;
        TextureBinding b = bindings.remove(texture);
        if (b != null) {
            TexturePage page = b.page();
            page.release(b);
            if (page.isDedicated() && page.slots() == 0) retirePage(page, currentFrame);
        }
        texture.setBinding(null);
        dirtySet.remove(texture);
        List<Texture> keep = new ArrayList<>();
        Texture t;
        while ((t = dirty.poll()) != null) if (t != texture) keep.add(t);
        for (Texture item : keep) {
            dirtySet.add(item);
            dirty.add(item);
        }
    }

    private TextureBinding findSlot(int width, int height, TextureOptions options) {
        boolean forceDedicated = options != null && options.dedicated;
        if (!forceDedicated) for (TexturePage page : pages) {
            if (page.isDedicated()) continue;
            TextureBinding b = page.allocate(width, height, AtlasMath.ATLAS_MIP_LEVELS);
            if (b != null) return b;
        }
        if (!forceDedicated
                && width <= AtlasMath.ATLAS_THRESHOLD && height <= AtlasMath.ATLAS_THRESHOLD) {
            TexturePage page = new TexturePage(this, nextPage++, false,
                    AtlasMath.PAGE_SIZE, AtlasMath.PAGE_SIZE, AtlasMath.ATLAS_MIP_LEVELS);
            pages.add(page);
            TextureBinding b = page.allocate(width, height, AtlasMath.ATLAS_MIP_LEVELS);
            if (b == null) throw new GameException("fresh atlas page could not fit texture");
            return b;
        }
        int requestedMips = 1;
        if (options == null || options.mipmaps) {
            while ((1 << requestedMips) < Math.max(width, height) && requestedMips < 10) requestedMips++;
        }
        TexturePage page = new TexturePage(this, nextPage++, true, width, height, requestedMips);
        pages.add(page);
        TextureBinding b = page.allocate(width, height, requestedMips);
        if (b == null) throw new GameException("dedicated page could not fit texture");
        Log.info("Dedicated texture page %d created (%dx%d)", page.index(), width, height);
        return b;
    }

    public TextureBinding binding(Texture texture) { return bindings.get(texture); }

    /** Dedicated image for non-texture atlases (font bitmaps/SDF). Freed by the caller. */
    public GpuImage createDedicatedImage(int width, int height, int mipLevels, String label) {
        return GpuImage.create(device, physicalDevice, allocator, width, height,
                VK_FORMAT_R8G8B8A8_SRGB,
                VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT,
                mipLevels, label);
    }

    /** Async fenced readback of mip 0, delivered on the next frame after the fence. */
    public CompletableFuture<ByteBuffer> readPixelsAsync(Texture texture, int frameIndex) {
        TextureBinding b = bindings.get(texture);
        if (b == null) return CompletableFuture.failedFuture(
                new GameException("texture has no GPU image yet: " + texture.path()));
        CompletableFuture<ByteBuffer> future = new CompletableFuture<>();
        GpuBuffer buffer = createReadbackBuffer(texture.width(), texture.height());
        PendingReadback rb = new PendingReadback(texture, texture.width(), texture.height(),
                buffer, future, null);
        if (frameIndex >= 0 && FrameGpu.currentCommandBuffer() != null) {
            b.image.recordReadback(FrameGpu.currentCommandBuffer(), buffer.buffer, 0);
            inFlight.computeIfAbsent(frameIndex, k -> new ArrayList<>()).add(rb);
        } else {
            pendingReadbacks.add(rb);
        }
        return future;
    }

    /** Blocking tool/test variant: uses a one-shot command buffer and waits on its fence. */
    public ByteBuffer readPixelsBlocking(Texture texture) {
        TextureBinding b = bindings.get(texture);
        if (b == null) throw new GameException("texture has no GPU image yet: " + texture.path());
        GpuBuffer buffer = createReadbackBuffer(texture.width(), texture.height());
        try {
            VkCommandBuffer cmd = context.beginSingleTimeCommands();
            b.image.recordReadback(cmd, buffer.buffer, 0);
            context.endSingleTimeCommands(cmd); // waits on the queue
            ByteBuffer dst = ByteBuffer.allocate(texture.width() * texture.height() * 4);
            dst.put(buffer.mapped().duplicate().limit(dst.capacity()));
            dst.flip();
            return dst;
        } finally {
            buffer.destroy();
        }
    }

    private GpuBuffer createReadbackBuffer(int width, int height) {
        return GpuBuffer.create(device, allocator, Math.max(4, (long) width * height * 4),
                VK_BUFFER_USAGE_TRANSFER_DST_BIT, true, "readback-" + width + 'x' + height);
    }

    private void recordPendingReadbacks() {
        if (FrameGpu.currentCommandBuffer() == null) return;
        int frame = FrameGpu.currentFrameIndex();
        PendingReadback rb;
        while ((rb = pendingReadbacks.poll()) != null) {
            TextureBinding b = bindings.get(rb.texture());
            if (b == null) {
                rb.future().completeExceptionally(new GameException("texture was removed before readback"));
                rb.buffer().destroy();
                continue;
            }
            b.image().recordReadback(FrameGpu.currentCommandBuffer(), rb.buffer().buffer, 0);
            inFlight.computeIfAbsent(frame, k -> new ArrayList<>()).add(rb);
        }
    }

    /** The fence for this frame has been waited on by VulkanContext.beginFrame(). */
    private void deliverReadbacks(int frameIndex) {
        List<PendingReadback> list = inFlight.remove(frameIndex);
        if (list == null) return;
        for (PendingReadback rb : list) {
            ByteBuffer dst = ByteBuffer.allocate(rb.width() * rb.height() * 4);
            ByteBuffer src = rb.buffer().mapped().duplicate();
            src.limit(Math.min(src.capacity(), dst.capacity()));
            dst.put(src);
            dst.flip();
            if (rb.callback() != null) rb.callback().accept(dst);
            rb.future().complete(dst);
            rb.buffer().destroy();
        }
    }

    public static final class Stats {
        public int textures;
        public int pages;
        public int atlasPages;
        public int dedicatedPages;
        public int images;
        public int dirty;
        public int readbacks;

        @Override public String toString() {
            return "textures=" + textures + " pages=" + pages + " (atlas=" + atlasPages
                    + ", dedicated=" + dedicatedPages + ") images=" + images
                    + " dirty=" + dirty + " readbacks=" + readbacks;
        }
    }

    public Stats stats() {
        Stats s = new Stats();
        s.textures = bindings.size();
        s.pages = pages.size();
        s.images = pages.size();
        for (TexturePage p : pages) {
            if (p.isDedicated()) s.dedicatedPages++;
            else s.atlasPages++;
        }
        s.dirty = dirtySet.size();
        for (List<PendingReadback> l : inFlight.values()) s.readbacks += l.size();
        s.readbacks += pendingReadbacks.size();
        return s;
    }

    public List<TexturePage> pages() { return pages; }
    public SamplerCache samplers() { return samplers; }
    public GpuAllocator allocator() { return allocator; }
    public VkDevice device() { return device; }
    public VkPhysicalDevice physicalDevice() { return physicalDevice; }

    public int leaks() {
        int leaks = dirtySet.size() + pendingReadbacks.size() + inFlight.values().stream()
                .mapToInt(List::size).sum();
        if (leaks != 0) Log.warn("TextureManager leaks: %s", stats());
        else Log.info("TextureManager shutdown: 0 leaks (%s)", stats());
        return leaks;
    }

    public void shutdown() {
        for (List<PendingReadback> list : inFlight.values()) {
            for (PendingReadback rb : list) rb.buffer().destroy();
        }
        inFlight.clear();
        PendingReadback rb;
        while ((rb = pendingReadbacks.poll()) != null) rb.buffer().destroy();
        for (RetiredPage retired : retiredPages) retired.page().destroy();
        retiredPages.clear();
        for (TexturePage page : pages) page.destroy();
        pages.clear();
        bindings.clear();
        dirty.clear();
        dirtySet.clear();
        samplers.destroy();
    }
}
