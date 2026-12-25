package onestep.internal.gfx3d;

import onestep.core.Log;
import onestep.shader.Shader;
import org.lwjgl.vulkan.VkDevice;
import vulkan.GraphicsPipeline;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Off-render-thread builder/cache for M5 custom {@code Draw3D} surface pipelines.
 *
 * <p>The outer map is keyed by shader identity and each slot is a Draw3D variant, so
 * {@link #request(Shader, int, String)} and {@link #get(Shader, int)} are allocation-free
 * lookups on the render thread. Completed pipelines are published through volatile
 * fields; {@link #pollReady()} is a non-blocking counter read intended to be called once
 * per frame. Nothing here throws into the render path.</p>
 */
public final class M5MaterialPipelineCache {
    /** Supplies a ready pipeline. Called only on the {@code m5-pipeline} worker. */
    @FunctionalInterface
    public interface Factory {
        GraphicsPipeline create(Shader shader, int variant) throws Exception;
    }

    private static final int VARIANT_SLOTS = 32;

    private final VkDevice device;
    private final Factory factory;
    private final ExecutorService worker;
    private final boolean enabled;
    private final ConcurrentHashMap<Shader, Entry[]> byShader = new ConcurrentHashMap<>();
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicInteger ready = new AtomicInteger();

    /** Production constructor. A null device disables all work (headless-safe). */
    public M5MaterialPipelineCache(VkDevice device, Factory factory) {
        this(device, factory, device != null);
    }

    /**
     * Test seam: {@code enabled} allows exercising keying with a stub factory while no
     * Vulkan device is available. Stub pipelines must leave their handles at zero so
     * cleanup never reaches native code.
     */
    public M5MaterialPipelineCache(VkDevice device, Factory factory, boolean enabled) {
        this.device = device;
        this.factory = factory;
        this.enabled = enabled && factory != null;
        this.worker = this.enabled ? Executors.newSingleThreadExecutor(task -> {
            Thread thread = new Thread(task, "m5-pipeline");
            thread.setDaemon(true);
            return thread;
        }) : null;
    }

    /** Returns false (without side effects) when there is no device or the cache is closed. */
    public boolean request(Shader shader, int variant, String materialName) {
        if (!enabled || closed.get() || shader == null) return false;
        int key = variant & (VARIANT_SLOTS - 1);
        Entry[] slots = byShader.get(shader);
        if (slots == null) {
            Entry[] fresh = new Entry[VARIANT_SLOTS];
            Entry[] existing = byShader.putIfAbsent(shader, fresh);
            slots = existing == null ? fresh : existing;
        }
        Entry entry = slots[key];
        if (entry == null) {
            synchronized (slots) {
                entry = slots[key];
                if (entry == null) {
                    entry = new Entry(shader, key, materialName);
                    slots[key] = entry;
                }
            }
        }
        if (materialName != null && entry.material == null) entry.material = materialName;
        if (!entry.submitted.compareAndSet(false, true)) return true;
        final Entry target = entry;
        try {
            worker.execute(() -> build(target));
        } catch (RejectedExecutionException e) {
            entry.submitted.set(false);
            entry.failed = true;
            Log.error("[M5] custom draw3d pipeline worker unavailable for shader '%s' "
                    + "(material '%s', variant %d): %s",
                    shaderName(shader), materialName == null ? "?" : materialName, key, e.getMessage());
            return false;
        }
        return true;
    }

    /** Non-blocking lookup; returns null until the worker publishes the pipeline. */
    public GraphicsPipeline get(Shader shader, int variant) {
        if (shader == null) return null;
        Entry[] slots = byShader.get(shader);
        if (slots == null) return null;
        Entry entry = slots[variant & (VARIANT_SLOTS - 1)];
        return entry == null ? null : entry.pipeline;
    }

    /** True when this shader/variant has been requested (ready or still compiling). */
    public boolean has(Shader shader, int variant) {
        return get(shader, variant) != null || entry(shader, variant) != null;
    }

    /** True when pipeline construction for this shader/variant failed. */
    public boolean failed(Shader shader, int variant) {
        Entry entry = entry(shader, variant);
        return entry != null && entry.failed;
    }

    /** Polls the ready publication once per frame; never blocks or iterates on the render thread. */
    public int pollReady() { return ready.get(); }

    /** Stops accepting work. Safe to call repeatedly. */
    public void shutdown() {
        if (!closed.compareAndSet(false, true)) return;
        ExecutorService executor = worker;
        if (executor != null) executor.shutdownNow();
    }

    /** Shuts down the worker and destroys every published pipeline. */
    public void destroy() {
        shutdown();
        ExecutorService executor = worker;
        if (executor != null) {
            try { executor.awaitTermination(5, TimeUnit.SECONDS); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
        for (Entry[] slots : byShader.values()) {
            for (Entry entry : slots) {
                if (entry == null) continue;
                GraphicsPipeline pipeline = entry.pipeline;
                entry.pipeline = null;
                destroyQuietly(pipeline);
            }
        }
        byShader.clear();
        ready.set(0);
    }

    private Entry entry(Shader shader, int variant) {
        if (shader == null) return null;
        Entry[] slots = byShader.get(shader);
        return slots == null ? null : slots[variant & (VARIANT_SLOTS - 1)];
    }

    private void build(Entry entry) {
        GraphicsPipeline pipeline = null;
        try {
            pipeline = factory.create(entry.shader, entry.variant);
            if (pipeline == null || pipeline.pipeline == 0L) {
                throw new IllegalStateException("factory returned no graphics pipeline");
            }
            if (closed.get()) {
                destroyQuietly(pipeline);
                return;
            }
            entry.pipeline = pipeline;
            if (closed.get()) {
                entry.pipeline = null;
                destroyQuietly(pipeline);
            } else {
                ready.incrementAndGet();
            }
        } catch (Throwable t) {
            entry.failed = true;
            destroyQuietly(pipeline);
            Log.error("[M5] custom draw3d pipeline failed for shader '%s' (material '%s', variant %d): %s",
                    shaderName(entry.shader), entry.material == null ? "?" : entry.material,
                    entry.variant, t.getMessage());
        }
    }

    private void destroyQuietly(GraphicsPipeline pipeline) {
        if (pipeline == null || device == null || (pipeline.pipeline == 0L && pipeline.layout == 0L)) return;
        try { pipeline.destroy(device); }
        catch (Throwable t) { Log.error("[M5] custom draw3d pipeline cleanup failed: %s", t.getMessage()); }
    }

    private static String shaderName(Shader shader) {
        return shader == null ? "null" : shader.name();
    }

    private static final class Entry {
        final Shader shader;
        final int variant;
        final AtomicBoolean submitted = new AtomicBoolean();
        volatile String material;
        volatile GraphicsPipeline pipeline;
        volatile boolean failed;

        Entry(Shader shader, int variant, String material) {
            this.shader = shader;
            this.variant = variant;
            this.material = material;
        }
    }
}
