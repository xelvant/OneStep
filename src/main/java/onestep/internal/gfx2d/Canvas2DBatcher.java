package onestep.internal.gfx2d;

import onestep.assets.TextureOptions;
import onestep.core.Log;
import core.Renderer;
import onestep.gfx2d.BlendMode;
import onestep.gfx2d.CanvasShader;
import onestep.internal.gpu.GpuAllocator;
import onestep.internal.gpu.GpuBuffer;
import onestep.internal.gpu.GpuImage;
import onestep.internal.gpu.SamplerCache;
import onestep.internal.gpu.StagingRing;
import onestep.internal.shader.ParamLayout;
import onestep.shader.Shader;
import vulkan.Buffer;
import vulkan.DescriptorSet;
import vulkan.DescriptorSetsLayout;
import vulkan.GraphicsPipeline;
import vulkan.ShaderManager;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkBufferMemoryBarrier;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDescriptorBufferInfo;
import org.lwjgl.vulkan.VkDescriptorPoolCreateInfo;
import org.lwjgl.vulkan.VkDescriptorPoolSize;
import org.lwjgl.vulkan.VkDescriptorSetLayoutBinding;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkWriteDescriptorSet;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

import static org.lwjgl.vulkan.VK10.*;

/**
 * Real Canvas batcher: records CPU commands, stably sorts by layer, merges compatible
 * draws, uploads one dynamic vertex stream through the staging ring and issues one draw
 * per batch. Vulkan types stay internal; the public Canvas API is Vulkan-free.
 */
public final class Canvas2DBatcher {
    public static final int SHADER_SOLID = 0;
    public static final int SHADER_TEXTURED = 1;
    public static final int SHADER_SHAPE = 2;
    public static final int SHADER_SDF = 3;
    public static final int VERTEX_FLOATS = 21;
    private static final int MAX_DESCRIPTORS = 2048;
    private static final int CUSTOM_MAX_SETS = 512;
    private static final int INITIAL_COMMANDS = 1024;

    public static final class FlushStats {
        public int texture, blend, clip, shader, layer, batches, draws, queued;
        public void reset(){ texture=blend=clip=shader=layer=batches=draws=queued=0; }
        @Override public String toString(){
            return "batches=" + batches + " draws=" + draws + " flush{texture=" + texture
                    + ",blend=" + blend + ",clip=" + clip + ",shader=" + shader + ",layer=" + layer + '}';
        }
    }

    /** Mutable lookup key; descriptor allocation only happens for a new image/sampler pair. */
    private static final class Key {
        GpuImage image;
        long samplerKey;

        Key() { }
        Key(GpuImage image, long samplerKey) { set(image, samplerKey); }
        Key(Key other) { set(other.image, other.samplerKey); }

        void set(GpuImage image, long samplerKey) {
            this.image = image; this.samplerKey = samplerKey;
        }

        @Override public boolean equals(Object o) {
            return o instanceof Key k && image == k.image && samplerKey == k.samplerKey;
        }

        @Override public int hashCode() {
            int result = image == null ? 0 : System.identityHashCode(image);
            return 31 * result + Long.hashCode(samplerKey);
        }
    }

    private static final class Batch {
        int start, count, shader, blend;
        GpuImage image;
        long samplerKey;
        float clipX0, clipY0, clipX1, clipY1, clipRadius;
        boolean clipEnabled;
        DescriptorSet set;
        Object customShader;
        DescriptorSet customSet;
        int paramOffset;
    }

    /** Per-shader async pipeline slot; a null entry means "not ready, keep built-in fallback". */
    private static final class CustomPipelines {
        final GraphicsPipeline[] byBlend = new GraphicsPipeline[BlendMode.values().length];
        volatile boolean submitted, failed;
    }

    private static final class PoolState {
        final long pool;
        final int capacity;
        int used;
        PoolState(long pool, int capacity) { this.pool = pool; this.capacity = capacity; }
    }

    private final VkDevice device;
    private final long renderPass;
    private final boolean depthTest;
    private final StagingRing staging;
    private final SamplerCache samplers;
    private final GpuBuffer vertexBuffer;
    private final DescriptorSetsLayout descriptorLayout;
    /** All pools ever created for this batcher; old pools stay alive while frames are in flight. */
    private final List<PoolState> descriptorPools = new ArrayList<>();
    private final GraphicsPipeline[][] pipelines;
    private final Map<Key, DescriptorSet> descriptors = new HashMap<>();
    private final Key descriptorKey = new Key();

    // M5 custom fragment path: separate layout/pool/pipelines, built off the render thread.
    private final ByteBuffer canvasVertSpv;
    private final DescriptorSetsLayout customDescriptorLayout;
    private final List<PoolState> customDescriptorPools = new ArrayList<>();
    private final Map<Object, CustomPipelines> customPipelines = new HashMap<>();
    private final Map<Key, DescriptorSet> customDescriptors = new HashMap<>();
    private final ExecutorService pipelineExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "onestep-canvas-pipeline");
        t.setDaemon(true);
        return t;
    });
    private final int paramStride;
    private final int paramSlotCount;
    private int paramSlotCursor;
    private Buffer frameBuffer;
    private Buffer paramBuffer;
    private ByteBuffer paramMapped;
    private DescriptorSet paramSet;
    private final Map<Shader, ParamUpload> paramUploads = new HashMap<>();
    private volatile boolean destroyed;
    private final float[] triangleP = new float[6];
    private final float[] triangleUv = new float[6];
    private final int[] triangleColor = new int[3];
    private final float[] triangleIndex = new float[3];
    private final GpuImage white;
    private final FlushStats stats = new FlushStats();

    private float[] vertices = new float[INITIAL_COMMANDS * 6 * VERTEX_FLOATS];
    private float[] ordered = new float[INITIAL_COMMANDS * 6 * VERTEX_FLOATS];
    private ByteBuffer upload = ByteBuffer.allocateDirect(INITIAL_COMMANDS * 6 * VERTEX_FLOATS * 4)
            .order(ByteOrder.LITTLE_ENDIAN);
    private int vertexCount;

    private int[] cmdVertex = new int[INITIAL_COMMANDS];
    private int[] cmdCount = new int[INITIAL_COMMANDS];
    private int[] cmdShader = new int[INITIAL_COMMANDS];
    private int[] cmdBlend = new int[INITIAL_COMMANDS];
    private int[] cmdLayer = new int[INITIAL_COMMANDS];
    private GpuImage[] cmdImage = new GpuImage[INITIAL_COMMANDS];
    private long[] cmdSamplerKey = new long[INITIAL_COMMANDS];
    private float[] cmdClip = new float[INITIAL_COMMANDS * 5];
    private boolean[] cmdClipEnabled = new boolean[INITIAL_COMMANDS];
    private Object[] cmdCustom = new Object[INITIAL_COMMANDS];
    private int commandCount;

    private int[] order = new int[INITIAL_COMMANDS];
    private int[] scratch = new int[INITIAL_COMMANDS];
    private Batch[] batches = new Batch[INITIAL_COMMANDS];
    private int batchCount;
    private int orderedCount;
    private int width = 1, height = 1;
    private float scaleX = 1f, scaleY = 1f;
    private long frameId;

    public Canvas2DBatcher(VkDevice device, VkPhysicalDevice physicalDevice, GpuAllocator allocator,
                           StagingRing staging, SamplerCache samplers, long renderPass,
                           boolean depthTest) {
        this.device = device;
        this.renderPass = renderPass;
        this.depthTest = depthTest;
        this.staging = staging;
        this.samplers = samplers;
        this.paramStride = Math.max(1, Renderer.m5ParamStride());
        this.paramSlotCount = Math.max(1, Renderer.m5ParamSlotCount());
        this.canvasVertSpv = ShaderManager.loadSpv("shaders/canvas_vert.spv");
        this.descriptorLayout = DescriptorSetsLayout.create(device,
                new int[]{VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER},
                new int[]{VK_SHADER_STAGE_FRAGMENT_BIT});
        descriptorPools.add(new PoolState(createDescriptorPool(device, MAX_DESCRIPTORS,
                VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER), MAX_DESCRIPTORS));
        this.white = GpuImage.create(device, physicalDevice, allocator, 1, 1,
                VK_FORMAT_R8G8B8A8_SRGB,
                VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT,
                1, "canvas-white");
        ByteBuffer px = ByteBuffer.allocateDirect(4).order(ByteOrder.LITTLE_ENDIAN);
        px.put((byte)255).put((byte)255).put((byte)255).put((byte)255).flip();
        staging.uploadImage(white, px, false, "canvas-white");

        pipelines = new GraphicsPipeline[4][BlendMode.values().length];
        String[] frag = {"shaders/canvas_solid_frag.spv", "shaders/canvas_textured_frag.spv",
                "shaders/canvas_shape_frag.spv", "shaders/canvas_sdf_frag.spv"};
        for (int s = 0; s < 4; s++) {
            for (BlendMode b : BlendMode.values()) {
                int[] f = blendFactors(b);
                pipelines[s][b.ordinal()] = GraphicsPipeline.create(device, renderPass,
                        descriptorLayout.layout, canvasVertSpv.duplicate(),
                        ShaderManager.loadSpv(frag[s]), GraphicsPipeline.VertexFormat.CANVAS,
                        depthTest, false, f[0] != 0,
                        depthTest ? VK_COMPARE_OP_LESS_OR_EQUAL : VK_COMPARE_OP_ALWAYS,
                        VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST, 1, 48,
                        f[0], f[1], f[2], f[3], f[4], f[5]);
            }
        }
        this.customDescriptorLayout = createCustomDescriptorLayout(device);
        customDescriptorPools.add(new PoolState(createCustomDescriptorPool(device, CUSTOM_MAX_SETS),
                CUSTOM_MAX_SETS));
        vertexBuffer = GpuBuffer.create(device, allocator,
                (long) INITIAL_COMMANDS * 6 * VERTEX_FLOATS * 4L * 4L,
                VK_BUFFER_USAGE_VERTEX_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT,
                false, "canvas2d-vertices");
    }

    private static int[] blendFactors(BlendMode b) {
        return switch (b) {
            case ALPHA -> new int[]{VK_BLEND_FACTOR_SRC_ALPHA, VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA,
                    VK_BLEND_OP_ADD, VK_BLEND_FACTOR_ONE, VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA, VK_BLEND_OP_ADD};
            case PREMULTIPLIED -> new int[]{VK_BLEND_FACTOR_ONE, VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA,
                    VK_BLEND_OP_ADD, VK_BLEND_FACTOR_ONE, VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA, VK_BLEND_OP_ADD};
            case ADD -> new int[]{VK_BLEND_FACTOR_SRC_ALPHA, VK_BLEND_FACTOR_ONE,
                    VK_BLEND_OP_ADD, VK_BLEND_FACTOR_ONE, VK_BLEND_FACTOR_ONE, VK_BLEND_OP_ADD};
            case MULTIPLY -> new int[]{VK_BLEND_FACTOR_DST_COLOR, VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA,
                    VK_BLEND_OP_ADD, VK_BLEND_FACTOR_ONE, VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA, VK_BLEND_OP_ADD};
            case SCREEN -> new int[]{VK_BLEND_FACTOR_ONE, VK_BLEND_FACTOR_ONE_MINUS_SRC_COLOR,
                    VK_BLEND_OP_ADD, VK_BLEND_FACTOR_ONE, VK_BLEND_FACTOR_ONE_MINUS_SRC_COLOR, VK_BLEND_OP_ADD};
            case NONE -> new int[]{0,0,0,0,0,0};
        };
    }

    // ------------------------------------------------------------- M5 custom path

    /**
     * Set 0 bindings: 0 (image sampler) and 18 (frame UBO). M5Params moved to
     * set 1 binding 0, which Renderer owns via {@link Renderer#m5ParamLayout()}.
     * DescriptorSetsLayout.create() only lays out sequential bindings from zero, so the
     * globals.glsl contract needs an explicit layout here.
     */
    private static DescriptorSetsLayout createCustomDescriptorLayout(VkDevice device) {
        DescriptorSetsLayout layout = new DescriptorSetsLayout();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorSetLayoutBinding.Buffer bindings = VkDescriptorSetLayoutBinding.calloc(2, stack);
            bindings.get(0).binding(0).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .descriptorCount(1).stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT);
            bindings.get(1).binding(18).descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER)
                    .descriptorCount(1).stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT);
            org.lwjgl.vulkan.VkDescriptorSetLayoutCreateInfo info =
                    org.lwjgl.vulkan.VkDescriptorSetLayoutCreateInfo.calloc(stack)
                            .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO)
                            .pBindings(bindings);
            LongBuffer p = stack.mallocLong(1);
            if (vkCreateDescriptorSetLayout(device, info, null, p) != VK_SUCCESS)
                throw new IllegalStateException("Canvas2DBatcher custom descriptor layout");
            layout.layout = p.get(0);
        }
        return layout;
    }

    /** Individual sets can be freed once their GpuImage is destroyed; pools never reset in flight. */
    private static long createDescriptorPool(VkDevice device, int capacity, int... types) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorPoolSize.Buffer sizes = VkDescriptorPoolSize.calloc(types.length, stack);
            for (int i = 0; i < types.length; i++) {
                sizes.get(i).type(types[i]).descriptorCount(capacity);
            }
            VkDescriptorPoolCreateInfo info = VkDescriptorPoolCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO)
                    .flags(VK_DESCRIPTOR_POOL_CREATE_FREE_DESCRIPTOR_SET_BIT)
                    .pPoolSizes(sizes).maxSets(capacity);
            LongBuffer p = stack.mallocLong(1);
            if (vkCreateDescriptorPool(device, info, null, p) != VK_SUCCESS)
                throw new IllegalStateException("Canvas2DBatcher descriptor pool");
            return p.get(0);
        }
    }

    private static long createCustomDescriptorPool(VkDevice device, int capacity) {
        return createDescriptorPool(device, capacity,
                VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER);
    }

    private void updateDynamicUniform(DescriptorSet set, int binding, long buffer, long range) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorBufferInfo.Buffer info = VkDescriptorBufferInfo.calloc(1, stack)
                    .buffer(buffer).offset(0).range(range);
            VkWriteDescriptorSet.Buffer write = VkWriteDescriptorSet.calloc(1, stack)
                    .sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                    .dstSet(set.set).dstBinding(binding).descriptorCount(1)
                    .descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER_DYNAMIC).pBufferInfo(info);
            vkUpdateDescriptorSets(device, write, null);
        }
    }

    /** Cached renderer M5 buffers; frame/param hooks may be unavailable in headless use. */
    private Buffer frameBuffer() {
        if (frameBuffer != null) return frameBuffer;
        try {
            Renderer renderer = Renderer.current();
            Buffer buffer = renderer == null ? null : renderer.m5FrameBuffer();
            if (buffer != null && buffer.buffer != 0) frameBuffer = buffer;
        } catch (Throwable ignored) { /* headless or renderer not ready */ }
        return frameBuffer;
    }

    private Buffer paramBuffer() {
        if (paramBuffer != null) return paramBuffer;
        try {
            Renderer renderer = Renderer.current();
            Buffer buffer = renderer == null ? null : renderer.m5ParamBuffer();
            if (buffer != null && buffer.buffer != 0) {
                paramBuffer = buffer;
                paramMapped = renderer.m5ParamMapped();
            }
        } catch (Throwable ignored) { /* headless or renderer not ready */ }
        return paramBuffer;
    }

    /** One shared set-1 descriptor; each batch supplies its dynamic 256-byte slot offset. */
    private DescriptorSet paramDescriptor() {
        if (paramSet != null) return paramSet;
        try {
            Renderer renderer = Renderer.current();
            Buffer params = paramBuffer();
            if (renderer == null || params == null) return null;
            DescriptorSet set = renderer.allocateM5ParamSet();
            if (set == null) return null;
            updateDynamicUniform(set, 0, params.buffer, paramStride);
            paramSet = set;
        } catch (Throwable t) {
            Log.warn("[Canvas2DBatcher] M5 param descriptor unavailable: %s", t.getMessage());
        }
        return paramSet;
    }

    private void uploadParams(Object customShader, int byteOffset) {
        Shader shader = shaderOf(customShader);
        if (shader == null || paramMapped == null || byteOffset < 0
                || byteOffset + paramStride > paramMapped.capacity()) return;
        ParamUpload upload = paramUploads.get(shader);
        if (upload == null) {
            upload = new ParamUpload(ParamLayout.compute(shader.params()));
            paramUploads.put(shader, upload);
        }
        for (int i = 0; i < paramStride; i += 4) paramMapped.putInt(byteOffset + i, 0);
        for (int i = 0; i < upload.count; i++) {
            int at = upload.offsets[i];
            int size = upload.sizes[i];
            if (at < 0 || at + size > paramStride) continue;
            writeValue(paramMapped, byteOffset + at, shader.paramValue(upload.keys[i]), size);
        }
    }

    private static Shader shaderOf(Object customShader) {
        if (customShader instanceof CanvasShader handle) return handle.shader();
        if (customShader instanceof Shader shader) return shader;
        return null;
    }

    private static void writeValue(ByteBuffer buffer, int at, Object value, int size) {
        if (value instanceof onestep.math.Color c) {
            buffer.putFloat(at, c.r).putFloat(at + 4, c.g).putFloat(at + 8, c.b).putFloat(at + 12, c.a);
        } else if (value instanceof onestep.math.Vec4 v) {
            buffer.putFloat(at, v.x).putFloat(at + 4, v.y).putFloat(at + 8, v.z).putFloat(at + 12, v.w);
        } else if (value instanceof onestep.math.Vec3 v) {
            buffer.putFloat(at, v.x).putFloat(at + 4, v.y).putFloat(at + 8, v.z);
        } else if (value instanceof onestep.math.Vec2 v) {
            buffer.putFloat(at, v.x).putFloat(at + 4, v.y);
        } else if (value instanceof org.joml.Vector4f v) {
            buffer.putFloat(at, v.x).putFloat(at + 4, v.y).putFloat(at + 8, v.z).putFloat(at + 12, v.w);
        } else if (value instanceof org.joml.Vector3f v) {
            buffer.putFloat(at, v.x).putFloat(at + 4, v.y).putFloat(at + 8, v.z);
        } else if (value instanceof org.joml.Vector2f v) {
            buffer.putFloat(at, v.x).putFloat(at + 4, v.y);
        } else if (value instanceof Boolean b) {
            buffer.putInt(at, b ? 1 : 0);
        } else if (value instanceof Number number) {
            if (value instanceof Double || value instanceof Float) buffer.putFloat(at, number.floatValue());
            else buffer.putInt(at, number.intValue());
        } else if (value instanceof float[] array) {
            for (int i = 0; i < Math.min(size / 4, array.length); i++) buffer.putFloat(at + i * 4, array[i]);
        } else if (value instanceof int[] array) {
            for (int i = 0; i < Math.min(size / 4, array.length); i++) buffer.putInt(at + i * 4, array[i]);
        }
    }

    /** Precomputed, allocation-free parameter layout for one compiled shader. */
    private static final class ParamUpload {
        final String[] keys;
        final int[] offsets;
        final int[] sizes;
        final int count;

        ParamUpload(ParamLayout layout) {
            Map<String, Integer> entries = layout.offsets();
            keys = new String[entries.size()];
            offsets = new int[entries.size()];
            sizes = new int[entries.size()];
            int n = 0;
            for (Map.Entry<String, Integer> entry : entries.entrySet()) {
                int offset = entry.getValue();
                int size = ParamLayout.sizeOf(layout.type(entry.getKey()));
                if (offset < 0 || size <= 0) continue;
                keys[n] = entry.getKey();
                offsets[n] = offset;
                sizes[n] = size;
                n++;
            }
            count = n;
        }
    }

    /** Frees cached sets whose GpuImage was destroyed, then grows the pool if needed. */
    private DescriptorSet allocateDescriptor(Map<Key, DescriptorSet> cache, List<PoolState> pools,
                                             long layout, int capacity, boolean custom) {
        List<DescriptorSet> dead = null;
        Iterator<Map.Entry<Key, DescriptorSet>> it = cache.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Key, DescriptorSet> e = it.next();
            if (e.getKey().image != null && e.getKey().image.isDestroyed()) {
                if (dead == null) dead = new ArrayList<>();
                dead.add(e.getValue());
                it.remove();
            }
        }
        if (dead != null) {
            // Wait for in-flight frames before freeing sets referencing destroyed images.
            vkDeviceWaitIdle(device);
            for (DescriptorSet set : dead) {
                for (PoolState p : pools) {
                    if (p.pool == set.pool) { p.used--; break; }
                }
                try (MemoryStack stack = MemoryStack.stackPush()) {
                    vkFreeDescriptorSets(device, set.pool, stack.longs(set.set));
                }
            }
        }
        PoolState state = pools.get(pools.size() - 1);
        if (state.used >= state.capacity) {
            long pool = custom ? createCustomDescriptorPool(device, capacity)
                    : createDescriptorPool(device, capacity, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER);
            state = new PoolState(pool, capacity);
            pools.add(state);
        }
        DescriptorSet set = DescriptorSet.allocate(device, state.pool, layout);
        state.used++;
        return set;
    }

    private DescriptorSet customDescriptor(Batch b) {
        GpuImage image = (b.image == null || b.image.isDestroyed()) ? white : b.image;
        b.image = image;
        descriptorKey.set(image, b.samplerKey);
        DescriptorSet existing = customDescriptors.get(descriptorKey);
        if (existing != null) return existing;
        Buffer frame = frameBuffer();
        if (frame == null) return null;
        try {
            long sampler = samplers.sampler(
                    (b.samplerKey & 3) == 1 ? TextureOptions.Filter.NEAREST : TextureOptions.Filter.LINEAR,
                    TextureOptions.Wrap.values()[Math.min(2, (int)((b.samplerKey >>> 2) & 3))],
                    Float.intBitsToFloat((int)((b.samplerKey >>> 16) & 0xffffffffL)),
                    ((b.samplerKey >>> 48) & 1) != 0);
            DescriptorSet set = allocateDescriptor(customDescriptors, customDescriptorPools,
                    customDescriptorLayout.layout, CUSTOM_MAX_SETS, true);
            set.updateCombinedImageSampler(device, 0, sampler, image.view,
                    VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            set.updateUniform(device, 18, frame.buffer, frame.size);
            customDescriptors.put(new Key(descriptorKey), set);
            return set;
        } catch (Throwable t) {
            Log.warn("[Canvas2DBatcher] custom set-0 descriptor failed: %s", t.getMessage());
            return null;
        }
    }

    private void ensureCustomPipeline(Object shader) {
        if (!(shader instanceof CanvasShader handle) || destroyed) return;
        Object key = handle.source();
        if (customPipelines.containsKey(key) || !handle.ready()) return;
        Renderer renderer = Renderer.current();
        long paramLayout = renderer == null ? 0L : renderer.m5ParamLayout();
        if (paramLayout == 0L) return;
        CustomPipelines entry = new CustomPipelines();
        customPipelines.put(key, entry);
        entry.submitted = true;
        long[] layouts = {customDescriptorLayout.layout, paramLayout};
        try {
            pipelineExecutor.execute(() -> buildCustomPipelines(handle, entry, layouts));
        } catch (RejectedExecutionException e) {
            entry.failed = true;
            Log.warn("[Canvas2DBatcher] custom pipeline worker unavailable for %s", handle.name());
        }
    }

    private void buildCustomPipelines(CanvasShader handle, CustomPipelines entry, long[] setLayouts) {
        try {
            ByteBuffer frag = handle.spirv();
            if (frag == null || frag.remaining() == 0) throw new IllegalStateException("no SPIR-V available");
            for (BlendMode mode : BlendMode.values()) {
                if (destroyed) break;
                int[] f = blendFactors(mode);
                GraphicsPipeline gp = GraphicsPipeline.create(device, renderPass, setLayouts,
                        canvasVertSpv.duplicate(), frag.duplicate(), GraphicsPipeline.VertexFormat.CANVAS,
                        depthTest, false, f[0] != 0,
                        depthTest ? VK_COMPARE_OP_LESS_OR_EQUAL : VK_COMPARE_OP_ALWAYS,
                        VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST, 1, 48,
                        f[0], f[1], f[2], f[3], f[4], f[5], VK_CULL_MODE_NONE);
                synchronized (entry) {
                    if (destroyed) { gp.destroy(device); break; }
                    entry.byBlend[mode.ordinal()] = gp;
                }
            }
            if (!destroyed) Log.info("[Canvas2DBatcher] custom canvas pipeline ready: %s", handle.name());
        } catch (Throwable t) {
            entry.failed = true;
            Log.error("[Canvas2DBatcher] custom pipeline for %s failed: %s", handle.name(), t.getMessage());
            destroyCustomPipelines(entry);
        }
    }

    private void destroyCustomPipelines(CustomPipelines entry) {
        synchronized (entry) {
            for (int i = 0; i < entry.byBlend.length; i++) {
                if (entry.byBlend[i] != null) entry.byBlend[i].destroy(device);
                entry.byBlend[i] = null;
            }
        }
    }

    private int nextParamSlot() {
        int slot = paramSlotCursor % paramSlotCount;
        paramSlotCursor = (paramSlotCursor + 1) % paramSlotCount;
        return slot;
    }

    public static long samplerKey(TextureOptions.Filter filter, TextureOptions.Wrap wrap,
                                  float anisotropy, boolean mips) {
        long k = (filter == TextureOptions.Filter.NEAREST ? 1L : 0L)
                | ((long)(wrap == null ? TextureOptions.Wrap.CLAMP : wrap).ordinal() << 2)
                | ((long)Float.floatToRawIntBits(anisotropy) << 16)
                | ((mips ? 1L : 0L) << 48);
        return k;
    }

    public void begin(int width, int height) {
        begin(width, height, 1f, 1f);
    }

    /** {@code scaleX/scaleY} map logical canvas coordinates to physical framebuffer pixels. */
    public void begin(int width, int height, float scaleX, float scaleY) {
        this.width = Math.max(1, width);
        this.height = Math.max(1, height);
        this.scaleX = scaleX > 0f ? scaleX : 1f;
        this.scaleY = scaleY > 0f ? scaleY : 1f;
        commandCount = 0;
        vertexCount = 0;
        stats.reset();
    }

    public int pendingCommands(){ return commandCount; }

    public void addQuad(int shader, BlendMode blend, int layer, GpuImage image, long samplerKey,
                        float[] xy, float[] uv, int[] colors, float[] params, float[] geom,
                        float clipX0, float clipY0, float clipX1, float clipY1,
                        float clipRadius, boolean clipEnabled) {
        addQuad(shader, blend, layer, image, samplerKey, xy, uv, colors, params, geom,
                clipX0, clipY0, clipX1, clipY1, clipRadius, clipEnabled, null);
    }

    /** Quad variant carrying the CanvasShader selected by the public Canvas state. */
    public void addQuad(int shader, BlendMode blend, int layer, GpuImage image, long samplerKey,
                        float[] xy, float[] uv, int[] colors, float[] params, float[] geom,
                        float clipX0, float clipY0, float clipX1, float clipY1,
                        float clipRadius, boolean clipEnabled, Object customShader) {
        addQuadDepth(shader, blend, layer, image, samplerKey, xy, uv, colors, params, geom,
                clipX0, clipY0, clipX1, clipY1, clipRadius, clipEnabled, 0f, customShader);
    }

    /** Adds a quad with an explicit 0..1 depth for the HDR SpritePass. */
    public void addQuadDepth(int shader, BlendMode blend, int layer, GpuImage image, long samplerKey,
                             float[] xy, float[] uv, int[] colors, float[] params, float[] geom,
                             float clipX0, float clipY0, float clipX1, float clipY1,
                             float clipRadius, boolean clipEnabled, float depth) {
        addQuadDepth(shader, blend, layer, image, samplerKey, xy, uv, colors, params, geom,
                clipX0, clipY0, clipX1, clipY1, clipRadius, clipEnabled, depth, null, null);
    }

    /** Sprite-pass quad variant forwarding a custom CanvasShader to the M5 path. */
    public void addQuadDepth(int shader, BlendMode blend, int layer, GpuImage image, long samplerKey,
                             float[] xy, float[] uv, int[] colors, float[] params, float[] geom,
                             float clipX0, float clipY0, float clipX1, float clipY1,
                             float clipRadius, boolean clipEnabled, float depth, Object customShader) {
        addQuadsDepth(shader, blend, layer, image, samplerKey, xy, uv, colors, params, geom,
                QUAD_INDEX, 6, clipX0, clipY0, clipX1, clipY1, clipRadius, clipEnabled,
                depth, null, null, customShader);
    }

    /** Variant with one explicit depth per corner (top-left, top-right, bottom-left, bottom-right). */
    public void addQuadDepth(int shader, BlendMode blend, int layer, GpuImage image, long samplerKey,
                             float[] xy, float[] uv, int[] colors, float[] params, float[] geom,
                             float clipX0, float clipY0, float clipX1, float clipY1,
                             float clipRadius, boolean clipEnabled, float depth, float[] depths,
                             Object customShader) {
        addQuadsDepth(shader, blend, layer, image, samplerKey, xy, uv, colors, params, geom,
                QUAD_INDEX, 6, clipX0, clipY0, clipX1, clipY1, clipRadius, clipEnabled,
                depth, depths, null, customShader);
    }

    /**
     * World-space face variant. {@code depths} carries projected NDC Z per corner and
     * {@code clipW} carries the matching clip W, which makes rasterizer UV interpolation
     * perspective correct. Both arrays may be null for ordinary screen-space quads.
     */
    public void addQuadDepth(int shader, BlendMode blend, int layer, GpuImage image, long samplerKey,
                             float[] xy, float[] uv, int[] colors, float[] params, float[] geom,
                             float clipX0, float clipY0, float clipX1, float clipY1,
                             float clipRadius, boolean clipEnabled, float depth, float[] depths,
                             float[] clipW, Object customShader) {
        addQuadsDepth(shader, blend, layer, image, samplerKey, xy, uv, colors, params, geom,
                QUAD_INDEX, 6, clipX0, clipY0, clipX1, clipY1, clipRadius, clipEnabled,
                depth, depths, clipW, customShader);
    }

    private void addQuadsDepth(int shader, BlendMode blend, int layer, GpuImage image, long samplerKey,
                               float[] xy, float[] uv, int[] colors, float[] params, float[] geom,
                               int[] index, int count, float cx0, float cy0, float cx1, float cy1,
                               float cr, boolean clipEnabled, float depth, float[] depths,
                               float[] clipW, Object customShader) {
        ensureCommandCapacity();
        ensureVertexCapacity(count * VERTEX_FLOATS);
        int vo = vertexCount;
        for (int i = 0; i < count; i++) {
            int c = index[i];
            putVertex(xy[c*2], xy[c*2+1], uv[c*2], uv[c*2+1], colors[c], params, geom,
                    cx0, cy0, cx1, cy1, cr, clipEnabled, depths == null ? depth : depths[c],
                    clipW == null ? 1f : clipW[c]);
        }
        recordCommand(vo, count, shader, blend, layer, image, samplerKey, cx0,cy0,cx1,cy1,cr,clipEnabled, customShader);
    }
    private static final int[] QUAD_INDEX = {0,1,2,2,1,3};
    private static final int[] TRI_INDEX = {0,1,2};

    public void addTriangles(int shader, BlendMode blend, int layer, GpuImage image, long samplerKey,
                             float[] positions, float[] uvs, int[] colors, float[] params, float[] geom,
                             float clipX0, float clipY0, float clipX1, float clipY1,
                             float clipRadius, boolean clipEnabled) {
        for (int t = 0; t < positions.length / 6; t++) {
            System.arraycopy(positions, t*6, triangleP, 0, 6);
            if (uvs.length >= (t+1)*6) System.arraycopy(uvs, t*6, triangleUv, 0, 6);
            else java.util.Arrays.fill(triangleUv, 0f);
            System.arraycopy(colors, t*3, triangleColor, 0, 3);
            triangleIndex[0]=t*3; triangleIndex[1]=t*3+1; triangleIndex[2]=t*3+2;
            addVerticesIndexed(shader, blend, layer, image, samplerKey, triangleP, triangleUv,
                    triangleColor, params, geom, triangleIndex, 3,
                    clipX0, clipY0, clipX1, clipY1, clipRadius, clipEnabled);
        }
    }

    private void addVertices(int shader, BlendMode blend, int layer, GpuImage image, long samplerKey,
                             float[] xy, float[] uv, int[] colors, float[] params, float[] geom,
                             int[] index, int count, float cx0, float cy0, float cx1, float cy1,
                             float cr, boolean clipEnabled) {
        ensureCommandCapacity();
        ensureVertexCapacity(count * VERTEX_FLOATS);
        int vo = vertexCount;
        for (int i = 0; i < count; i++) {
            int c = index[i];
            putVertex(xy[c*2], xy[c*2+1], uv[c*2], uv[c*2+1], colors[c], params, geom,
                    cx0, cy0, cx1, cy1, cr, clipEnabled);
        }
        recordCommand(vo, count, shader, blend, layer, image, samplerKey, cx0,cy0,cx1,cy1,cr,clipEnabled, null);
    }

    private void addVerticesIndexed(int shader, BlendMode blend, int layer, GpuImage image, long samplerKey,
                                    float[] xy, float[] uv, int[] colors, float[] params, float[] geom,
                                    float[] index, int count, float cx0, float cy0, float cx1, float cy1,
                                    float cr, boolean clipEnabled) {
        ensureCommandCapacity();
        ensureVertexCapacity(count * VERTEX_FLOATS);
        int vo = vertexCount;
        for (int i = 0; i < count; i++) {
            int c = (int) index[i];
            putVertex(xy[c*2], xy[c*2+1], uv[c*2], uv[c*2+1], colors[c], params, geom,
                    cx0, cy0, cx1, cy1, cr, clipEnabled);
        }
        recordCommand(vo, count, shader, blend, layer, image, samplerKey, cx0,cy0,cx1,cy1,cr,clipEnabled, null);
    }

    private void putVertex(float x, float y, float u, float v, int color, float[] params, float[] geom,
                           float cx0, float cy0, float cx1, float cy1, float cr, boolean clipEnabled) {
        putVertex(x,y,u,v,color,params,geom,cx0,cy0,cx1,cy1,cr,clipEnabled,0f,1f);
    }

    private void putVertex(float x, float y, float u, float v, int color, float[] params, float[] geom,
                           float cx0, float cy0, float cx1, float cy1, float cr, boolean clipEnabled,
                           float depth) {
        putVertex(x,y,u,v,color,params,geom,cx0,cy0,cx1,cy1,cr,clipEnabled,depth,1f);
    }

    private void putVertex(float x, float y, float u, float v, int color, float[] params, float[] geom,
                           float cx0, float cy0, float cx1, float cy1, float cr, boolean clipEnabled,
                           float depth, float clipW) {
        vertices[vertexCount++] = x;
        vertices[vertexCount++] = y;
        vertices[vertexCount++] = u;
        vertices[vertexCount++] = v;
        vertices[vertexCount++] = Float.intBitsToFloat(color);
        vertices[vertexCount++] = params[0];
        vertices[vertexCount++] = params[1];
        vertices[vertexCount++] = params[2];
        vertices[vertexCount++] = params[3];
        vertices[vertexCount++] = geom[0];
        vertices[vertexCount++] = geom[1];
        vertices[vertexCount++] = geom[2];
        vertices[vertexCount++] = geom[3];
        vertices[vertexCount++] = cx0;
        vertices[vertexCount++] = cy0;
        vertices[vertexCount++] = cx1;
        vertices[vertexCount++] = cy1;
        vertices[vertexCount++] = cr;
        vertices[vertexCount++] = clipEnabled ? 1f : 0f;
        vertices[vertexCount++] = depth;
        vertices[vertexCount++] = clipW;
    }

    private void recordCommand(int vo, int count, int shader, BlendMode blend, int layer,
                               GpuImage image, long samplerKey, float cx0, float cy0,
                               float cx1, float cy1, float cr, boolean clipEnabled,
                               Object customShader) {
        int n = commandCount++;
        cmdVertex[n]=vo; cmdCount[n]=count; cmdShader[n]=shader; cmdBlend[n]=blend.ordinal();
        cmdLayer[n]=layer; cmdImage[n]=image == null ? white : image; cmdSamplerKey[n]=samplerKey;
        int ci=n*5;
        cmdClip[ci]=cx0; cmdClip[ci+1]=cy0; cmdClip[ci+2]=cx1; cmdClip[ci+3]=cy1; cmdClip[ci+4]=cr;
        cmdClipEnabled[n]=clipEnabled;
        cmdCustom[n]=customShader;
        stats.queued++;
    }

    private void ensureCommandCapacity() {
        if (commandCount < cmdVertex.length) return;
        int cap = cmdVertex.length * 2;
        cmdVertex = Arrays.copyOf(cmdVertex, cap); cmdCount = Arrays.copyOf(cmdCount, cap);
        cmdShader = Arrays.copyOf(cmdShader, cap); cmdBlend = Arrays.copyOf(cmdBlend, cap);
        cmdLayer = Arrays.copyOf(cmdLayer, cap); cmdImage = Arrays.copyOf(cmdImage, cap);
        cmdSamplerKey = Arrays.copyOf(cmdSamplerKey, cap); cmdClip = Arrays.copyOf(cmdClip, cap*5);
        cmdClipEnabled = Arrays.copyOf(cmdClipEnabled, cap);
        cmdCustom = Arrays.copyOf(cmdCustom, cap);
        order = Arrays.copyOf(order, cap); scratch = Arrays.copyOf(scratch, cap);
        batches = Arrays.copyOf(batches, cap);
    }

    private void ensureVertexCapacity(int needed) {
        if (vertexCount + needed <= vertices.length) return;
        int cap = Math.max(vertices.length * 2, (vertexCount + needed) * 2);
        vertices = Arrays.copyOf(vertices, cap);
        ordered = Arrays.copyOf(ordered, cap);
        upload = ByteBuffer.allocateDirect(cap * 4).order(ByteOrder.LITTLE_ENDIAN);
    }

    /** Sorts by layer stably and merges compatible adjacent commands. */
    public void prepare(VkCommandBuffer cmd) {
        for (int i = 0; i < commandCount; i++) order[i] = i;
        if (commandCount > 1) stableLayerSort(0, commandCount);
        orderedCount = 0;
        batchCount = 0;
        int prevLayer = Integer.MIN_VALUE;
        for (int i = 0; i < commandCount; i++) {
            int c = order[i];
            if (cmdLayer[c] != prevLayer) {
                if (prevLayer != Integer.MIN_VALUE) stats.layer++;
                prevLayer = cmdLayer[c];
            }
            Batch b = batchCount > 0 ? batches[batchCount-1] : null;
            boolean same = b != null && sameBatch(b, c);
            if (!same) {
                if (b != null) {
                    if (b.shader != cmdShader[c]) stats.shader++;
                    else if (b.blend != cmdBlend[c]) stats.blend++;
                    else if (b.image != cmdImage[c] || b.samplerKey != cmdSamplerKey[c]) stats.texture++;
                    else stats.clip++;
                }
                if (batchCount >= batches.length) batches = Arrays.copyOf(batches, batches.length * 2);
                if (batches[batchCount] == null) batches[batchCount] = new Batch();
                b = batches[batchCount];
                b.start = orderedCount; b.count = 0;
                b.shader = cmdShader[c]; b.blend = cmdBlend[c];
                b.image = cmdImage[c] == null ? white : cmdImage[c]; b.samplerKey = cmdSamplerKey[c];
                int ci = c*5;
                b.clipX0=cmdClip[ci]*scaleX; b.clipY0=cmdClip[ci+1]*scaleY;
                b.clipX1=cmdClip[ci+2]*scaleX; b.clipY1=cmdClip[ci+3]*scaleY;
                b.clipRadius=cmdClip[ci+4]*(scaleX+scaleY)*0.5f; b.clipEnabled=cmdClipEnabled[c];
                b.customShader = cmdCustom[c];
                b.customSet = null;
                b.paramOffset = 0;
                if (b.customShader != null) {
                    ensureCustomPipeline(b.customShader);
                    b.customSet = customDescriptor(b);
                    paramDescriptor();
                    b.paramOffset = nextParamSlot() * paramStride;
                    uploadParams(b.customShader, b.paramOffset);
                }
                b.set = descriptor(b);
                batchCount++;
            }
            Batch target = batches[batchCount-1];
            int src = cmdVertex[c];
            int vertexCount = cmdCount[c];
            int floatCount = vertexCount * VERTEX_FLOATS;
            System.arraycopy(vertices, src, ordered, orderedCount, floatCount);
            if (scaleX != 1f || scaleY != 1f) {
                float radiusScale = (scaleX + scaleY) * 0.5f;
                for (int v = 0; v < floatCount; v += VERTEX_FLOATS) {
                    int o = orderedCount + v;
                    ordered[o] *= scaleX;
                    ordered[o + 1] *= scaleY;
                    ordered[o + 13] *= scaleX;
                    ordered[o + 14] *= scaleY;
                    ordered[o + 15] *= scaleX;
                    ordered[o + 16] *= scaleY;
                    ordered[o + 17] *= radiusScale;
                }
            }
            orderedCount += floatCount;
            target.count += vertexCount;
        }
        stats.batches = batchCount;
        stats.draws = batchCount;
        frameId++;
        if (orderedCount == 0) return;
        upload.clear();
        for (int i = 0; i < orderedCount; i++) upload.putFloat(ordered[i]);
        upload.flip();
        staging.uploadBufferImmediate(vertexBuffer.buffer, 0, upload, "canvas2d-vertices");
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkBufferMemoryBarrier.Buffer barrier = VkBufferMemoryBarrier.calloc(1, stack)
                    .sType(VK_STRUCTURE_TYPE_BUFFER_MEMORY_BARRIER)
                    .srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
                    .dstAccessMask(VK_ACCESS_VERTEX_ATTRIBUTE_READ_BIT)
                    .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .buffer(vertexBuffer.buffer).offset(0).size((long) orderedCount * 4);
            vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT,
                    VK_PIPELINE_STAGE_VERTEX_INPUT_BIT, 0, null, barrier, null);
        }
    }

    private boolean sameBatch(Batch b, int c) {
        int ci = c*5;
        return b.shader == cmdShader[c] && b.blend == cmdBlend[c]
                && b.image == cmdImage[c] && b.samplerKey == cmdSamplerKey[c]
                && b.customShader == cmdCustom[c]
                && b.clipEnabled == cmdClipEnabled[c]
                && b.clipX0 == cmdClip[ci] && b.clipY0 == cmdClip[ci+1]
                && b.clipX1 == cmdClip[ci+2] && b.clipY1 == cmdClip[ci+3]
                && b.clipRadius == cmdClip[ci+4];
    }

    /** Called inside the composite or RenderTexture render pass. */
    public void draw(VkCommandBuffer cmd) {
        if (batchCount == 0 || orderedCount == 0) return;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            for (int i = 0; i < batchCount; i++) {
                Batch b = batches[i];
                if (b.count <= 0) continue;
                GraphicsPipeline gp = pipelines[b.shader][b.blend];
                long set0 = b.set.set;
                boolean custom = false;
                if (b.customShader instanceof CanvasShader && b.customSet != null && paramSet != null) {
                    CustomPipelines entry = customPipelines.get(((CanvasShader) b.customShader).source());
                    GraphicsPipeline customGp = null;
                    if (entry != null) {
                        synchronized (entry) { customGp = entry.byBlend[b.blend]; }
                    }
                    if (customGp != null) {
                        gp = customGp;
                        set0 = b.customSet.set;
                        custom = true;
                    }
                }
                vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, gp.pipeline);
                ByteBuffer pc = stack.malloc(48);
                pc.putFloat(width).putFloat(height).putFloat((float)(frameId / 60.0)).putFloat(0f);
                pc.putFloat(0).putFloat(0).putFloat(0).putFloat(0);
                pc.putFloat(0).putFloat(0).putFloat(0).putFloat(0);
                pc.flip();
                vkCmdPushConstants(cmd, gp.layout,
                        VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT, 0, pc);
                if (custom) {
                    vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, gp.layout, 0,
                            stack.longs(set0, paramSet.set), stack.ints(b.paramOffset));
                } else {
                    vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, gp.layout, 0,
                            stack.longs(set0), null);
                }
                try (MemoryStack sc = MemoryStack.stackPush()) {
                    org.lwjgl.vulkan.VkViewport.Buffer vp = org.lwjgl.vulkan.VkViewport.calloc(1, sc);
                    vp.get(0).set(0f, 0f, width, height, 0f, 1f);
                    org.lwjgl.vulkan.VkRect2D.Buffer scissors = org.lwjgl.vulkan.VkRect2D.calloc(1, sc);
                    if (b.clipEnabled && b.clipRadius <= 0f) {
                        int x0 = Math.max(0, (int)Math.floor(b.clipX0));
                        int y0 = Math.max(0, (int)Math.floor(b.clipY0));
                        int x1 = Math.min(width, (int)Math.ceil(b.clipX1));
                        int y1 = Math.min(height, (int)Math.ceil(b.clipY1));
                        scissors.get(0).offset(o -> o.x(x0).y(y0))
                                .extent(e -> e.width(Math.max(0,x1-x0)).height(Math.max(0,y1-y0)));
                    } else {
                        scissors.get(0).offset(o -> o.x(0).y(0)).extent(e -> e.width(width).height(height));
                    }
                    vkCmdSetViewport(cmd, 0, vp);
                    vkCmdSetScissor(cmd, 0, scissors);
                }
                vkCmdBindVertexBuffers(cmd, 0, stack.longs(vertexBuffer.buffer),
                        stack.longs((long) b.start * 4));
                vkCmdDraw(cmd, b.count, 1, 0, 0);
            }
        }
    }

    private DescriptorSet descriptor(Batch b) {
        GpuImage image = (b.image == null || b.image.isDestroyed()) ? white : b.image;
        b.image = image;
        descriptorKey.set(image, b.samplerKey);
        DescriptorSet existing = descriptors.get(descriptorKey);
        if (existing != null) return existing;
        int filterOrd = (int)(b.samplerKey & 3);
        int wrapOrd = (int)((b.samplerKey >>> 2) & 3);
        float aniso = Float.intBitsToFloat((int)((b.samplerKey >>> 16) & 0xffffffffL));
        boolean mips = ((b.samplerKey >>> 48) & 1) != 0;
        long sampler = samplers.sampler(
                filterOrd == 1 ? TextureOptions.Filter.NEAREST : TextureOptions.Filter.LINEAR,
                TextureOptions.Wrap.values()[Math.min(2, wrapOrd)], aniso, mips);
        DescriptorSet set = allocateDescriptor(descriptors, descriptorPools,
                descriptorLayout.layout, MAX_DESCRIPTORS, false);
        set.updateCombinedImageSampler(device, 0, sampler, image.view,
                VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        descriptors.put(new Key(descriptorKey), set);
        return set;
    }

    private void stableLayerSort(int lo, int hi) {
        if (hi - lo < 2) return;
        int mid = (lo + hi) >>> 1;
        stableLayerSort(lo, mid); stableLayerSort(mid, hi);
        int i=lo,j=mid,k=lo;
        while (i<mid && j<hi) scratch[k++] = cmdLayer[order[i]] <= cmdLayer[order[j]] ? order[i++] : order[j++];
        while (i<mid) scratch[k++] = order[i++];
        while (j<hi) scratch[k++] = order[j++];
        System.arraycopy(scratch, lo, order, lo, hi-lo);
    }

    public FlushStats stats(){ return stats; }
    public int vertexCount(){ return orderedCount; }
    public GpuImage white(){ return white; }

    public void destroy() {
        destroyed = true;
        pipelineExecutor.shutdownNow();
        try {
            pipelineExecutor.awaitTermination(1, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        for (CustomPipelines entry : customPipelines.values()) destroyCustomPipelines(entry);
        customPipelines.clear();
        customDescriptors.clear();
        paramSet = null;
        paramMapped = null;
        paramUploads.clear();
        for (PoolState p : customDescriptorPools) vkDestroyDescriptorPool(device, p.pool, null);
        customDescriptorPools.clear();
        customDescriptorLayout.destroy(device);

        for (GraphicsPipeline[] row : pipelines) for (GraphicsPipeline gp : row) gp.destroy(device);
        descriptors.clear();
        for (PoolState p : descriptorPools) vkDestroyDescriptorPool(device, p.pool, null);
        descriptorPools.clear();
        descriptorLayout.destroy(device);
        vertexBuffer.destroy();
        white.destroy();
    }
}
