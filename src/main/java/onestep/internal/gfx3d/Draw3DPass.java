package onestep.internal.gfx3d;

import core.Renderer;
import game.ecs.Vec3f;
import onestep.assets.Texture;
import onestep.assets.TextureRegion;
import onestep.core.Log;
import onestep.internal.CameraState;
import onestep.internal.ShadowCaster;
import onestep.internal.ShadowCasters;
import onestep.internal.gfx2d.Canvas2DBatcher;
import onestep.internal.gpu.FrameGpu;
import onestep.internal.gpu.GpuAllocator;
import onestep.internal.gpu.GpuBuffer;
import onestep.internal.gpu.TextureBinding;
import onestep.internal.shader.ParamLayout;
import onestep.math.Color;
import onestep.shader.Shader;
import org.joml.Matrix4f;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDescriptorPoolCreateInfo;
import org.lwjgl.vulkan.VkDescriptorPoolSize;
import org.lwjgl.vulkan.VkDescriptorImageInfo;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkWriteDescriptorSet;
import vulkan.Buffer;
import vulkan.DescriptorSet;
import vulkan.DescriptorSetsLayout;
import vulkan.GraphicsPipeline;
import vulkan.ShaderManager;
import vulkan.VulkanContext;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.Map;

import static org.lwjgl.vulkan.VK10.*;

/** HDR render pass for the M3x immediate queue. All GPU objects are owned here. */
public final class Draw3DPass implements ShadowCaster {
    private static final int MAX_FRAMES = VulkanContext.MAX_FRAMES_IN_FLIGHT;
    private static final int LINE_VERTEX_FLOATS = 7; // pos3 + color4
    private static final int LINE_STRIDE = LINE_VERTEX_FLOATS;
    /** Faceted tube resolution for every Draw3D line; text glyph pixels stay flat quads. */
    private static final int CYLINDER_SIDES = 8;
    private static final int CYLINDER_RING_VERTICES = CYLINDER_SIDES * 2;
    private static final int CYLINDER_VERTEX_COUNT = CYLINDER_RING_VERTICES + 2;
    /** Six side indices plus one triangle from each end cap per side. */
    private static final int CYLINDER_INDEX_COUNT = CYLINDER_SIDES * 12;
    private static final float[] CYLINDER_COS = new float[CYLINDER_SIDES];
    private static final float[] CYLINDER_SIN = new float[CYLINDER_SIDES];
    /** Fixed world-space light used to bake subtle shading into the unlit line colour. */
    private static final float LIGHT_X = 0.33f, LIGHT_Y = 0.86f, LIGHT_Z = 0.39f;
    /** Cached atlas descriptor sets for mesh-attached textured faces. */
    private static final int MAX_FACE_TEXTURES = 128;
    /** One sampler per PBR map, in {@link Draw3DQueue#MAP_ALBEDO} order. */
    private static final int FACE_MAP_COUNT = Draw3DQueue.MAP_COUNT;

    static {
        for (int i = 0; i < CYLINDER_SIDES; i++) {
            float angle = (float) (i * 2.0 * Math.PI / CYLINDER_SIDES);
            CYLINDER_COS[i] = (float) Math.cos(angle);
            CYLINDER_SIN[i] = (float) Math.sin(angle);
        }
    }

    private final VkDevice device;
    private final long hdrRenderPass;
    private final long glassRenderPass;
    private final long descriptorLayout;
    private final long sceneDescriptorSet;
    private final long glassSceneLayout;
    private final long glassSceneSet;

    /** Set-1 sampler contract shared by all lit solid draws, textured or not. */
    private final DescriptorSetsLayout faceTextureLayout;
    private final long faceTexturePool;
    /** Distinct map-set descriptor sets; each entry is keyed by the six requested maps. */
    private final ArrayList<CachedFaceSet> faceSets = new ArrayList<>();
    /** Neutral 1x1 maps substituted for any binding a command does not provide. */
    private final Texture[] neutralMaps = new Texture[FACE_MAP_COUNT];
    /** Reused lookup key and resolved bindings; no allocation on the command path. */
    private final Texture[] faceKey = new Texture[FACE_MAP_COUNT];
    private final TextureBinding[] faceEffBindings = new TextureBinding[FACE_MAP_COUNT];
    private final long[] faceEffSamplers = new long[FACE_MAP_COUNT];
    private long neutralSet;
    private boolean neutralPrepared;
    private boolean warnedFacePool;

    /** M5 custom surface path. All references are acquired once at construction. */
    private final long m5ParamLayout;
    private final Buffer m5ParamBuffer;
    private final DescriptorSet m5ParamSet;
    private final ByteBuffer m5ParamMapped;
    private final ByteBuffer m5Scratch;
    private final int m5ParamStride = Math.max(1, Renderer.m5ParamStride());
    private final int m5SlotCount = Math.max(1, Renderer.m5ParamSlotCount());
    private final int m5SlotsPerFrame = Math.max(1, m5SlotCount / MAX_FRAMES);
    private int m5ParamCursor;
    private final IdentityHashMap<Shader, ParamUpload> paramUploads = new IdentityHashMap<>();
    private final M5MaterialPipelineCache customPipelines;
    private boolean destroyed;

    private final GraphicsPipeline[] solidPipelines = new GraphicsPipeline[32];
    private final GraphicsPipeline[] glassPipelines = new GraphicsPipeline[4];
    private final GraphicsPipeline[] linePipelines = new GraphicsPipeline[8];
    private final GraphicsPipeline[] textPipelines = new GraphicsPipeline[8];

    private final GpuBuffer[] solidVB = new GpuBuffer[MAX_FRAMES];
    private final GpuBuffer[] solidIB = new GpuBuffer[MAX_FRAMES];
    private final GpuBuffer[] lineVB = new GpuBuffer[MAX_FRAMES];
    private final GpuBuffer[] lineIB = new GpuBuffer[MAX_FRAMES];
    private final GpuBuffer[] shadowVB = new GpuBuffer[MAX_FRAMES];
    private final GpuBuffer[] shadowIB = new GpuBuffer[MAX_FRAMES];
    private final int[] solidVBCap = new int[MAX_FRAMES];
    private final int[] solidIBCap = new int[MAX_FRAMES];
    private final int[] lineVBCap = new int[MAX_FRAMES];
    private final int[] lineIBCap = new int[MAX_FRAMES];
    private final int[] shadowVBCap = new int[MAX_FRAMES];
    private final int[] shadowIBCap = new int[MAX_FRAMES];
    /** Depth-only replay of the same world-space solid geometry into local shadow maps. */
    private GraphicsPipeline shadowPipeline;
    private long shadowUploadedSerial = -1L;

    private int lineDraws, solidDraws, lineQuads, triangles;

    public Draw3DPass(VkDevice device, GpuAllocator allocator, long hdrRenderPass,
                      long descriptorLayout, long sceneDescriptorSet) {
        this(device, allocator, hdrRenderPass, descriptorLayout, sceneDescriptorSet, null);
    }

    /** Renderer-aware overload: installs the M5 set-1 descriptor and its mapped UBO. */
    public Draw3DPass(VkDevice device, GpuAllocator allocator, long hdrRenderPass,
                      long descriptorLayout, long sceneDescriptorSet, Renderer renderer) {
        this(device, allocator, hdrRenderPass, descriptorLayout, sceneDescriptorSet,
                renderer, 0L, 0L);
    }

    /** Full constructor: also installs the depth-only Draw3D shadow caster. */
    public Draw3DPass(VkDevice device, GpuAllocator allocator, long hdrRenderPass,
                      long descriptorLayout, long sceneDescriptorSet, Renderer renderer,
                      long shadowRenderPass, long shadowDescriptorLayout) {
        this(device, allocator, hdrRenderPass, descriptorLayout, sceneDescriptorSet,
                renderer, shadowRenderPass, shadowDescriptorLayout, 0L, 0L, 0L);
    }

    /** Full constructor with the deferred frosted-glass pass and its scene-colour sampler. */
    public Draw3DPass(VkDevice device, GpuAllocator allocator, long hdrRenderPass,
                      long descriptorLayout, long sceneDescriptorSet, Renderer renderer,
                      long shadowRenderPass, long shadowDescriptorLayout,
                      long glassRenderPass, long glassSceneLayout, long glassSceneSet) {
        this.device = device;
        this.allocator = allocator;
        this.hdrRenderPass = hdrRenderPass;
        this.glassRenderPass = glassRenderPass;
        this.descriptorLayout = descriptorLayout;
        this.sceneDescriptorSet = sceneDescriptorSet;
        this.glassSceneLayout = glassSceneLayout;
        this.glassSceneSet = glassSceneSet;
        solidVert = ShaderManager.loadSpv("shaders/draw3d_vert.spv");
        solidFrag = ShaderManager.loadSpv("shaders/draw3d_frag.spv");
        glassFrag = glassRenderPass != 0L
                ? ShaderManager.loadSpv("shaders/draw3d_glass_frag.spv") : null;
        lineVert = ShaderManager.loadSpv("shaders/line_vert.spv");
        lineFrag = ShaderManager.loadSpv("shaders/line_frag.spv");

        DescriptorSetsLayout faceLayout = null;
        long facePool = 0L;
        if (device != null) {
            int[] types = new int[FACE_MAP_COUNT];
            int[] stages = new int[FACE_MAP_COUNT];
            for (int i = 0; i < FACE_MAP_COUNT; i++) {
                types[i] = VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
                stages[i] = VK_SHADER_STAGE_FRAGMENT_BIT;
            }
            faceLayout = DescriptorSetsLayout.create(device, types, stages);
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkDescriptorPoolSize.Buffer sizes = VkDescriptorPoolSize.calloc(1, stack)
                        .type(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                        .descriptorCount(MAX_FACE_TEXTURES * FACE_MAP_COUNT);
                VkDescriptorPoolCreateInfo info = VkDescriptorPoolCreateInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO)
                        .pPoolSizes(sizes).maxSets(MAX_FACE_TEXTURES);
                LongBuffer pPool = stack.mallocLong(1);
                if (vkCreateDescriptorPool(device, info, null, pPool) != VK_SUCCESS) {
                    throw new IllegalStateException("Draw3D face descriptor pool");
                }
                facePool = pPool.get(0);
            }
        }
        this.faceTextureLayout = faceLayout;
        this.faceTexturePool = facePool;

        initNeutralMaps();

        long paramLayout = 0L;
        Buffer paramBuffer = null;
        DescriptorSet paramSet = null;
        ByteBuffer mapped = null;
        if (renderer != null && device != null) {
            try {
                paramLayout = renderer.m5ParamLayout();
                paramBuffer = renderer.m5ParamBuffer();
                if (paramLayout != 0L && paramBuffer != null
                        && paramBuffer.buffer != 0L && paramBuffer.memory != 0L
                        && paramBuffer.size >= m5ParamStride) {
                    paramSet = renderer.allocateM5ParamSet();
                    mapped = paramSet == null || paramSet.set == 0L
                            ? null : renderer.m5ParamMapped();
                }
            } catch (Throwable t) {
                Log.warn("[M5] Draw3D custom parameter buffer unavailable: %s", t.getMessage());
                paramLayout = 0L;
                paramSet = null;
                mapped = null;
            }
        }
        if (mapped == null) paramBuffer = null;
        this.m5ParamLayout = paramLayout;
        this.m5ParamBuffer = paramBuffer;
        this.m5ParamSet = paramSet == null || mapped == null ? null : paramSet;
        this.m5ParamMapped = mapped;
        this.m5Scratch = mapped == null ? null
                : ByteBuffer.allocateDirect(m5ParamStride).order(ByteOrder.LITTLE_ENDIAN);
        this.customPipelines = new M5MaterialPipelineCache(device, this::createCustomPipeline);

        if (device != null && shadowRenderPass != 0L && shadowDescriptorLayout != 0L) {
            shadowPipeline = GraphicsPipeline.create(device, shadowRenderPass,
                    shadowDescriptorLayout,
                    ShaderManager.loadSpv("shaders/draw3d_shadow_vert.spv"),
                    ShaderManager.loadSpv("shaders/shadow_frag.spv"),
                    GraphicsPipeline.VertexFormat.DRAW3D,
                    true, true, false, VK_COMPARE_OP_LESS,
                    VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST, 0, 96,
                    VK_BLEND_FACTOR_ONE, VK_BLEND_FACTOR_ZERO, VK_BLEND_OP_ADD,
                    VK_BLEND_FACTOR_ONE, VK_BLEND_FACTOR_ZERO, VK_BLEND_OP_ADD,
                    VK_CULL_MODE_NONE);
            ShadowCasters.register(this);
        }
    }

    private final GpuAllocator allocator;
    private final ByteBuffer solidVert, solidFrag, glassFrag, lineVert, lineFrag;

    /** Called before texture processing so the neutral PBR set is ready on frame one. */
    public void prepare() {
        if (destroyed || neutralPrepared || !FrameGpu.isInitialized()) return;
        for (Texture t : neutralMaps) FrameGpu.textures().markDirty(t);
        boolean ready = true;
        for (Texture t : neutralMaps) if (FrameGpu.textures().binding(t) == null) { ready = false; break; }
        if (ready) neutralPrepared = true;
    }

    /** Records the render-frame snapshot into the active HDR render pass. */
    public void record(VkCommandBuffer cmd, int frameIndex, Draw3DQueue.FrameData frame) {
        lineDraws = 0; solidDraws = 0; lineQuads = 0; triangles = 0;
        m5ParamCursor = 0;
        // Single non-blocking readiness check for the frame; custom draws read volatile fields.
        customPipelines.pollReady();
        if (sceneDescriptorSet == 0L || descriptorLayout == 0L) return;
        int textSegments = countTextPixels(frame);
        int segments = frame.lineCount + textSegments;
        if (segments == 0 && frame.solidIndexCount == 0) return;

        int lineVertices = frame.lineCount * CYLINDER_VERTEX_COUNT + textSegments * 4;
        int lineIndices = frame.lineCount * CYLINDER_INDEX_COUNT + textSegments * 6;
        int slot = Math.max(0, frameIndex) % MAX_FRAMES;
        ensureBuffers(slot, frame.solidVertexCount, frame.solidIndexCount, lineVertices, lineIndices);

        if (segments > 0 && !expandLines(frame, slot, lineVertices, lineIndices)) {
            throw new IllegalStateException("M3x line expansion overflow");
        }
        // Resolve atlas UVs before the mapped vertex buffer copy below. Changing
        // frame.solidVertices after vb.put would not reach the GPU-visible buffer.
        if (frame.solidIndexCount > 0) {
            for (int i = 0; i < frame.solidCommands; i++) {
                TextureRegion region = frame.solidRegion[i];
                if (region == null || region.texture == null) continue;
                TextureBinding binding = FrameGpu.textures().binding(region.texture);
                if (binding != null && binding.image() != null) {
                    remapFaceUv(frame, i, binding, region);
                }
            }
        }
        if (frame.solidVertexCount > 0) {
            FloatBuffer vb = solidVB[slot].mapped().asFloatBuffer();
            vb.clear();
            vb.put(frame.solidVertices, 0, frame.solidVertexCount * Draw3DQueue.SOLID_VERTEX_FLOATS);
            IntBuffer ib = solidIB[slot].mapped().asIntBuffer();
            ib.clear();
            ib.put(frame.solidIndices, 0, frame.solidIndexCount);
        }

        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer sets = stack.longs(sceneDescriptorSet);
            LongBuffer offsets = stack.longs(0L);
            ByteBuffer pushConstants = stack.malloc(96);
            if (segments > 0) {
                vkCmdBindVertexBuffers(cmd, 0, stack.longs(lineVB[slot].buffer), offsets);
                vkCmdBindIndexBuffer(cmd, lineIB[slot].buffer, 0L, VK_INDEX_TYPE_UINT32);
                for (int i = 0; i < frame.lineCount; i++) {
                    int variant = frame.lineVariant[i];
                    GraphicsPipeline gp = linePipeline(variant);
                    bindPipeline(cmd, stack, gp, sets);
                    push(cmd, pushConstants, gp.layout, 80, variant, frame.lineLayer[i], true);
                    vkCmdDrawIndexed(cmd, CYLINDER_INDEX_COUNT, 1, i * CYLINDER_INDEX_COUNT, 0, 0);
                    lineDraws++;
                    lineQuads += CYLINDER_SIDES;
                }
                int firstTextIndex = frame.lineCount * CYLINDER_INDEX_COUNT;
                for (int t = 0; t < frame.textCount; t++) {
                    int variant = frame.textVariant[t];
                    GraphicsPipeline gp = textPipeline(variant);
                    bindPipeline(cmd, stack, gp, sets);
                    push(cmd, pushConstants, gp.layout, 80, variant, frame.textLayer[t], true);
                    int count = textPixelCount(frame, t);
                    vkCmdDrawIndexed(cmd, count * 6, 1, firstTextIndex * 6, 0, 0);
                    firstTextIndex += count;
                    lineDraws++;
                    lineQuads += count;
                }
            }
            if (frame.solidIndexCount > 0) {
                vkCmdBindVertexBuffers(cmd, 0, stack.longs(solidVB[slot].buffer), offsets);
                vkCmdBindIndexBuffer(cmd, solidIB[slot].buffer, 0L, VK_INDEX_TYPE_UINT32);
                long neutral = neutralSet();
                // The default pipeline requires set 1 even for untextured solids. If the
                // neutral PBR set is not ready, defer this frame rather than draw unbound.
                if (neutral != 0L) for (int i = 0; i < frame.solidCommands; i++) {
                    if (frame.solidFxMode[i] == Draw3DQueue.FX_FROSTED_GLASS) continue;
                    int variant = frame.solidVariant[i];
                    TextureRegion region = frame.solidRegion[i];
                    boolean textured = region != null;
                    long faceSet = neutral;
                    if (textured) {
                        faceSet = faceSetFor(frame, i, region);
                        if (faceSet == 0L) continue;
                    }
                    Shader shader = textured ? null : frame.solidShader[i];
                    String materialName = frame.solidMaterialName[i];
                    GraphicsPipeline gp = null;
                    boolean customBound = false;
                    int dynamicOffset = 0;
                    if (shader != null && customDescriptorsReady()) {
                        try {
                            customPipelines.request(shader, variant, materialName);
                            GraphicsPipeline ready = customPipelines.get(shader, variant);
                            if (ready != null && ready.pipeline != 0L) {
                                dynamicOffset = uploadParams(shader, materialName, frameIndex);
                                if (dynamicOffset >= 0) {
                                    bindCustomPipeline(cmd, stack, ready, dynamicOffset);
                                    gp = ready;
                                    customBound = true;
                                }
                            }
                        } catch (Throwable t) {
                            Log.error("[M5] custom draw3d shader '%s' on material '%s' failed; "
                                            + "using default pipeline: %s",
                                    shader.name(), materialName == null ? "?" : materialName, t.getMessage());
                            gp = null;
                            customBound = false;
                        }
                    }
                    if (!customBound) {
                        if (gp == null) gp = solidPipeline(variant);
                        // Rebind after a failed custom bind so no stale set-1 state survives.
                        bindSolidPipeline(cmd, stack, gp, faceSet == 0L ? neutral : faceSet, textured);
                    }
                    push(cmd, pushConstants, gp.layout, 96, variant, frame.solidLayer[i], false,
                            textured, frame.solidMaterial[i * 4], frame.solidMaterial[i * 4 + 1],
                            frame.solidMaterial[i * 4 + 2], frame.solidMaterial[i * 4 + 3],
                            frame.solidCutoff[i], frame.solidAlphaMode[i]);
                    vkCmdDrawIndexed(cmd, frame.solidCount[i], 1, frame.solidStart[i], 0, 0);
                    solidDraws++;
                    triangles += frame.solidCount[i] / 3;
                }
            }
        }
    }

    /** True when this frame has deferred glass and the dedicated pass is fully wired. */
    public boolean hasGlass(Draw3DQueue.FrameData frame) {
        return !destroyed && frame != null && frame.glassCommands > 0
                && glassRenderPass != 0L && glassSceneLayout != 0L && glassSceneSet != 0L
                && descriptorLayout != 0L && sceneDescriptorSet != 0L
                && faceTextureLayout != null && faceTexturePool != 0L;
    }

    /** Records only frosted-glass commands into the LOAD-based second HDR pass. */
    public void recordGlass(VkCommandBuffer cmd, int frameIndex, Draw3DQueue.FrameData frame) {
        if (!hasGlass(frame)) return;
        prepareGlassOrder(frame);
        int slot = Math.max(0, frameIndex) % MAX_FRAMES;
        long neutral = neutralSet();
        if (neutral == 0L || solidVB[slot] == null || solidIB[slot] == null) return;

        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer offsets = stack.longs(0L);
            ByteBuffer pushConstants = stack.malloc(96);
            vkCmdBindVertexBuffers(cmd, 0, stack.longs(solidVB[slot].buffer), offsets);
            vkCmdBindIndexBuffer(cmd, solidIB[slot].buffer, 0L, VK_INDEX_TYPE_UINT32);
            for (int k = 0; k < frame.glassCommands; k++) {
                int i = frame.glassOrder[k];
                if (i < 0 || i >= frame.solidCommands || frame.solidCount[i] <= 0) continue;
                Texture frost = frame.solidFxTexture[i];
                long faceSet = frost == null ? neutral : faceSetForSingle(frost);
                if (faceSet == 0L) continue;
                GraphicsPipeline gp = glassPipeline(frame.solidVariant[i]);
                if (gp == null) continue;
                vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, gp.pipeline);
                vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, gp.layout, 0,
                        stack.longs(sceneDescriptorSet), null);
                vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, gp.layout, 1,
                        stack.longs(faceSet), null);
                vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, gp.layout, 2,
                        stack.longs(glassSceneSet), null);
                pushGlass(cmd, pushConstants, gp.layout, frame.solidVariant[i],
                        frame.solidFx[i * 2], frame.solidFx[i * 2 + 1],
                        frame.solidMaterial[i * 4], frame.solidMaterial[i * 4 + 1],
                        frame.solidMaterial[i * 4 + 2], frame.solidMaterial[i * 4 + 3]);
                vkCmdDrawIndexed(cmd, frame.solidCount[i], 1, frame.solidStart[i], 0, 0);
            }
        }
    }

    /** Builds a stable far-to-near draw order from the already-transformed CPU vertices. */
    private static void prepareGlassOrder(Draw3DQueue.FrameData frame) {
        CameraState cam = CameraState.current();
        int n = 0;
        for (int i = 0; i < frame.solidCommands && n < frame.glassOrder.length; i++) {
            if (frame.solidFxMode[i] != Draw3DQueue.FX_FROSTED_GLASS) continue;
            frame.glassOrder[n] = i;
            frame.glassDistance[n] = commandDistance(frame, i, cam);
            n++;
        }
        for (int a = 1; a < n; a++) {
            int command = frame.glassOrder[a];
            float distance = frame.glassDistance[a];
            int b = a - 1;
            while (b >= 0 && frame.glassDistance[b] < distance) {
                frame.glassOrder[b + 1] = frame.glassOrder[b];
                frame.glassDistance[b + 1] = frame.glassDistance[b];
                b--;
            }
            frame.glassOrder[b + 1] = command;
            frame.glassDistance[b + 1] = distance;
        }
    }

    private static float commandDistance(Draw3DQueue.FrameData frame, int command, CameraState cam) {
        int start = frame.solidStart[command];
        int count = frame.solidCount[command];
        if (start < 0 || count <= 0 || start + count > frame.solidIndexCount) return 0f;
        int minVertex = Integer.MAX_VALUE, maxVertex = -1;
        for (int j = start; j < start + count; j++) {
            int vertex = frame.solidIndices[j];
            if (vertex < minVertex) minVertex = vertex;
            if (vertex > maxVertex) maxVertex = vertex;
        }
        if (maxVertex < 0) return 0f;
        float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, minZ = Float.MAX_VALUE;
        float maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE, maxZ = -Float.MAX_VALUE;
        for (int v = minVertex; v <= maxVertex; v++) {
            int o = v * Draw3DQueue.SOLID_VERTEX_FLOATS;
            if (o + 2 >= frame.solidVertices.length) break;
            float x = frame.solidVertices[o], y = frame.solidVertices[o + 1], z = frame.solidVertices[o + 2];
            if (x < minX) minX = x;
            if (y < minY) minY = y;
            if (z < minZ) minZ = z;
            if (x > maxX) maxX = x;
            if (y > maxY) maxY = y;
            if (z > maxZ) maxZ = z;
        }
        float dx = (minX + maxX) * 0.5f - cam.cameraPos.x;
        float dy = (minY + maxY) * 0.5f - cam.cameraPos.y;
        float dz = (minZ + maxZ) * 0.5f - cam.cameraPos.z;
        return dx * dx + dy * dy + dz * dz;
    }

    /**
     * Uploads the render snapshot once per frame into dedicated shadow buffers. Called from
     * {@link FrameGpu#beginFrame}, before the renderer records any shadow passes.
     */
    public void uploadShadowFrame(Draw3DQueue.FrameData frame) {
        if (destroyed || shadowPipeline == null || frame == null) return;
        int slot = Math.max(0, FrameGpu.currentFrameIndex()) % MAX_FRAMES;
        int vertices = Math.max(512, frame.solidVertexCount);
        int indices = Math.max(1024, frame.solidIndexCount);
        if (vertices > shadowVBCap[slot]) {
            vkDeviceWaitIdle(device);
            destroy(shadowVB, slot);
            shadowVB[slot] = GpuBuffer.create(device, allocator,
                    (long) vertices * Draw3DQueue.SOLID_VERTEX_FLOATS * Float.BYTES,
                    VK_BUFFER_USAGE_VERTEX_BUFFER_BIT, true, "m3x-shadow-vb-" + slot);
            shadowVBCap[slot] = vertices;
        }
        if (indices > shadowIBCap[slot]) {
            vkDeviceWaitIdle(device);
            destroy(shadowIB, slot);
            shadowIB[slot] = GpuBuffer.create(device, allocator,
                    (long) indices * Integer.BYTES,
                    VK_BUFFER_USAGE_INDEX_BUFFER_BIT, true, "m3x-shadow-ib-" + slot);
            shadowIBCap[slot] = indices;
        }
        if (frame.solidVertexCount > 0) {
            FloatBuffer vb = shadowVB[slot].mapped().asFloatBuffer();
            vb.clear();
            vb.put(frame.solidVertices, 0,
                    frame.solidVertexCount * Draw3DQueue.SOLID_VERTEX_FLOATS);
        }
        if (frame.solidIndexCount > 0) {
            IntBuffer ib = shadowIB[slot].mapped().asIntBuffer();
            ib.clear();
            ib.put(frame.solidIndices, 0, frame.solidIndexCount);
        }
        shadowUploadedSerial = Draw3DQueue.frameSerial();
    }

    @Override public void recordSun(VkCommandBuffer cmd, Matrix4f lightViewProj) { recordShadow(cmd); }

    @Override public void recordSpot(VkCommandBuffer cmd, int layerIndex, Matrix4f lightViewProj) {
        recordShadow(cmd);
    }

    @Override public void recordPoint(VkCommandBuffer cmd, int lightIndex, int faceIndex,
                                      Matrix4f lightViewProj, Vec3f lightPos, float lightRadius) {
        recordShadow(cmd);
    }

    /** Replays the uploaded world-space solids into whichever shadow pass is active. */
    private void recordShadow(VkCommandBuffer cmd) {
        if (destroyed || shadowPipeline == null || cmd == null) return;
        if (shadowUploadedSerial != Draw3DQueue.frameSerial()) return;
        Draw3DQueue.FrameData frame = Draw3DQueue.renderData();
        if (frame == null || frame.solidIndexCount == 0) return;
        long set = ShadowCasters.currentDescriptorSet();
        if (set == 0L) return;
        int slot = Math.max(0, FrameGpu.currentFrameIndex()) % MAX_FRAMES;
        if (shadowVB[slot] == null || shadowIB[slot] == null) return;

        try (MemoryStack stack = MemoryStack.stackPush()) {
            vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, shadowPipeline.pipeline);
            vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, shadowPipeline.layout,
                    0, stack.longs(set), null);
            vkCmdBindVertexBuffers(cmd, 0, stack.longs(shadowVB[slot].buffer), stack.longs(0L));
            vkCmdBindIndexBuffer(cmd, shadowIB[slot].buffer, 0L, VK_INDEX_TYPE_UINT32);
            ByteBuffer pushConstants = stack.malloc(96);
            for (int i = 0; i < frame.solidCommands; i++) {
                if (frame.solidCount[i] <= 0) continue;
                // Glass and other blended surfaces are not opaque shadow casters.
                if (frame.solidFxMode[i] == Draw3DQueue.FX_FROSTED_GLASS
                        || ((frame.solidVariant[i] >>> 1) & 3) != Draw3DQueue.BLEND_NONE) continue;
                push(cmd, pushConstants, shadowPipeline.layout, 96,
                        frame.solidVariant[i], frame.solidLayer[i], false);
                vkCmdDrawIndexed(cmd, frame.solidCount[i], 1, frame.solidStart[i], 0, 0);
            }
        }
    }

    private void bindPipeline(VkCommandBuffer cmd, MemoryStack stack, GraphicsPipeline gp, LongBuffer sets) {
        vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, gp.pipeline);
        vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, gp.layout, 0, sets, null);
    }

    /** Lit solids always bind the scene set at 0 and the atlas sampler at 1. */
    private void bindSolidPipeline(VkCommandBuffer cmd, MemoryStack stack, GraphicsPipeline gp,
                                   long faceSet, boolean textured) {
        vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, gp.pipeline);
        vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, gp.layout, 0,
                stack.longs(sceneDescriptorSet), null);
        if (faceSet != 0L) {
            vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, gp.layout, 1,
                    stack.longs(faceSet), null);
        } else if (textured) {
            // Unbound face textures are skipped before this call; keep set 1 from
            // carrying a stale image by binding the neutral sampler when possible.
        }
    }

    /** Neutral map set used for untextured commands and as a fallback for missing bindings. */
    private long neutralSet() {
        for (int m = 0; m < FACE_MAP_COUNT; m++) faceKey[m] = neutralMaps[m];
        return faceSetForKeys();
    }

    /** Single-texture compatibility helper for the glass pass (albedo only, others neutral). */
    private long faceSetForSingle(Texture texture) {
        faceKey[Draw3DQueue.MAP_ALBEDO] = texture == null ? neutralMaps[Draw3DQueue.MAP_ALBEDO] : texture;
        for (int m = 1; m < FACE_MAP_COUNT; m++) faceKey[m] = neutralMaps[m];
        return faceSetForKeys();
    }

    /** Resolves the command's six PBR maps to a cached descriptor set. */
    private long faceSetFor(Draw3DQueue.FrameData frame, int command, TextureRegion region) {
        if (faceTextureLayout == null || faceTexturePool == 0L || !FrameGpu.isInitialized()) return 0L;
        for (int m = 0; m < FACE_MAP_COUNT; m++) {
            Texture t = frame.solidMaps[command * Draw3DQueue.MAP_COUNT + m];
            if (t == null && m == Draw3DQueue.MAP_ALBEDO && region != null) t = region.texture;
            if (t == null) t = neutralMaps[m];
            faceKey[m] = t;
        }
        // Albedo must be ready for a textured draw; other maps can safely fall back.
        TextureBinding albedo = FrameGpu.textures().binding(faceKey[Draw3DQueue.MAP_ALBEDO]);
        if (albedo == null || albedo.image() == null) return 0L;
        return faceSetForKeys();
    }

    private long faceSetForKeys() {
        if (faceTextureLayout == null || faceTexturePool == 0L || !FrameGpu.isInitialized()) return 0L;
        CachedFaceSet cached = null;
        for (int i = 0, n = faceSets.size(); i < n; i++) {
            CachedFaceSet c = faceSets.get(i);
            if (c.matches(faceKey)) { cached = c; break; }
        }
        if (cached == null && faceSets.size() >= MAX_FACE_TEXTURES) {
            if (!warnedFacePool) {
                Log.warn("[Draw3D] face texture descriptor cache full (%d); new material sets skipped",
                        MAX_FACE_TEXTURES);
                warnedFacePool = true;
            }
            return 0L;
        }

        boolean dirty = cached == null;
        for (int m = 0; m < FACE_MAP_COUNT; m++) {
            Texture t = faceKey[m];
            TextureBinding b = FrameGpu.textures().binding(t);
            if (b == null || b.image() == null) {
                t = neutralMaps[m];
                b = FrameGpu.textures().binding(t);
            }
            if (b == null || b.image() == null) return 0L;
            var options = t.options();
            long sampler = FrameGpu.samplers().sampler(options.filter, options.wrap,
                    options.anisotropy, options.mipmaps);
            faceEffBindings[m] = b;
            faceEffSamplers[m] = sampler;
            if (cached != null && (cached.bindings[m] != b || cached.samplerKeys[m] != sampler)) dirty = true;
        }

        if (cached == null) {
            DescriptorSet set = DescriptorSet.allocate(device, faceTexturePool, faceTextureLayout.layout);
            cached = new CachedFaceSet(set.set, faceKey);
            faceSets.add(cached);
            dirty = true;
        }
        if (dirty) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkDescriptorImageInfo.Buffer infos = VkDescriptorImageInfo.calloc(FACE_MAP_COUNT, stack);
                VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(FACE_MAP_COUNT, stack);
                for (int m = 0; m < FACE_MAP_COUNT; m++) {
                    infos.position(m);
                    infos.sampler(faceEffSamplers[m])
                            .imageView(faceEffBindings[m].image().view)
                            .imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                    VkDescriptorImageInfo.Buffer info = infos.slice(m, 1);
                    writes.get(m).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                            .dstSet(cached.set).dstBinding(m).dstArrayElement(0).descriptorCount(1)
                            .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                            .pImageInfo(info);
                    cached.bindings[m] = faceEffBindings[m];
                    cached.samplerKeys[m] = faceEffSamplers[m];
                }
                vkUpdateDescriptorSets(device, writes, null);
            }
        }
        return cached.set;
    }

    /** Converts canonical UVs into the atlas rectangle for this frame's binding. */
    private void remapFaceUv(Draw3DQueue.FrameData frame, int command,
                             TextureBinding binding, TextureRegion region) {
        if (binding == null || region == null) return;
        int indexStart = frame.solidStart[command];
        if (indexStart < 0 || indexStart >= frame.solidIndexCount) return;
        float bu0 = binding.u0(), bu1 = binding.u1();
        float bv0 = binding.v0(), bv1 = binding.v1();
        float atlasU = bu1 - bu0, atlasV = bv1 - bv0;
        float u0 = bu0 + region.u0 * atlasU, u1 = bu0 + region.u1 * atlasU;
        float v0 = bv0 + region.v0 * atlasV, v1 = bv0 + region.v1 * atlasV;
        if (region.flipX) { float t = u0; u0 = u1; u1 = t; }
        if (region.flipY) { float t = v0; v0 = v1; v1 = t; }
        float du = u1 - u0, dv = v1 - v0;
        if (frame.solidUvMode[command] == Draw3DQueue.UV_MESH) {
            // Imported meshes own a contiguous vertex block. Their UVs already span
            // the whole texture, so map each vertex from 0..1 into the atlas rect.
            int vertexStart = frame.solidVertexStart[command];
            int vertexCount = frame.solidVertexCounts[command];
            if (vertexStart < 0 || vertexCount <= 0) return;
            int end = Math.min(vertexStart + vertexCount, frame.solidVertexCount);
            for (int v = vertexStart; v < end; v++) {
                int o = v * Draw3DQueue.SOLID_VERTEX_FLOATS;
                float su = frame.solidVertices[o + 6];
                float sv = frame.solidVertices[o + 7];
                frame.solidVertices[o + 6] = u0 + su * du;
                frame.solidVertices[o + 7] = v0 + sv * dv;
            }
            return;
        }
        int vertexBase = frame.solidIndices[indexStart];
        for (int v = 0; v < 4; v++) {
            int c = command * 8 + v * 2;
            int o = (vertexBase + v) * Draw3DQueue.SOLID_VERTEX_FLOATS;
            frame.solidVertices[o + 6] = u0 + frame.solidFaceUv[c] * du;
            frame.solidVertices[o + 7] = v0 + frame.solidFaceUv[c + 1] * dv;
        }
    }

    private static final class CachedFaceSet {
        final long set;
        final Texture[] keys = new Texture[FACE_MAP_COUNT];
        final TextureBinding[] bindings = new TextureBinding[FACE_MAP_COUNT];
        final long[] samplerKeys = new long[FACE_MAP_COUNT];

        CachedFaceSet(long set, Texture[] key) {
            this.set = set;
            System.arraycopy(key, 0, keys, 0, FACE_MAP_COUNT);
            for (int i = 0; i < FACE_MAP_COUNT; i++) samplerKeys[i] = -1L;
        }

        boolean matches(Texture[] key) {
            for (int i = 0; i < FACE_MAP_COUNT; i++) if (keys[i] != key[i]) return false;
            return true;
        }
    }

    /** Custom surface draws bind set 0 normally and set 1 with one dynamic 256-byte offset. */
    private void bindCustomPipeline(VkCommandBuffer cmd, MemoryStack stack, GraphicsPipeline gp,
                                    int dynamicOffset) {
        vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, gp.pipeline);
        vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, gp.layout, 0,
                stack.longs(sceneDescriptorSet), null);
        vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, gp.layout, 1,
                stack.longs(m5ParamSet.set), stack.ints(dynamicOffset));
    }

    private boolean customDescriptorsReady() {
        return !destroyed && m5ParamLayout != 0L && m5ParamSet != null && m5ParamMapped != null;
    }

    /** Builds a custom pipeline with the exact state mapping used by {@link #solidPipeline(int)}. */
    private GraphicsPipeline createCustomPipeline(Shader shader, int variant) {
        if (!customDescriptorsReady()) throw new IllegalStateException("M5 descriptors unavailable");
        ByteBuffer fragment = shader.spirvDirect();
        if (fragment == null || fragment.remaining() == 0) {
            throw new IllegalStateException("shader has no SPIR-V");
        }
        int key = variant & 31;
        boolean depth = (key & 1) != 0;
        int blendMode = (key >>> 1) & 3;
        int cull = (key >>> 3) & 3;
        int cullMode = cull == 1 ? VK_CULL_MODE_BACK_BIT : cull == 2 ? VK_CULL_MODE_FRONT_BIT : VK_CULL_MODE_NONE;
        boolean blend = blendMode != Draw3DQueue.BLEND_NONE;
        int srcColor = blendMode == Draw3DQueue.BLEND_ADD ? VK_BLEND_FACTOR_SRC_ALPHA : VK_BLEND_FACTOR_SRC_ALPHA;
        int dstColor = blendMode == Draw3DQueue.BLEND_ADD ? VK_BLEND_FACTOR_ONE : VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA;
        int srcAlpha = blendMode == Draw3DQueue.BLEND_ADD ? VK_BLEND_FACTOR_ONE : VK_BLEND_FACTOR_ONE;
        int dstAlpha = VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA;
        return GraphicsPipeline.create(device, hdrRenderPass,
                new long[]{descriptorLayout, m5ParamLayout},
                solidVert.duplicate(), fragment, GraphicsPipeline.VertexFormat.DRAW3D,
                depth, depth && !blend, blend, VK_COMPARE_OP_LESS,
                VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST, 1, 96,
                srcColor, dstColor, VK_BLEND_OP_ADD, srcAlpha, dstAlpha, VK_BLEND_OP_ADD, cullMode);
    }

    /**
     * Writes current shader parameter values into the next free slot of the shared UBO.
     * Returns the dynamic offset ({@code slot * stride}) or -1 when the upload is unusable.
     */
    private int uploadParams(Shader shader, String materialName, int frameIndex) {
        if (!customDescriptorsReady()) {
            Log.error("[M5] custom draw3d shader '%s' on material '%s': parameter buffer unmapped",
                    shader.name(), materialName == null ? "?" : materialName);
            return -1;
        }
        ParamUpload upload = paramUploads.get(shader);
        if (upload == null) {
            upload = new ParamUpload(shader.layout());
            paramUploads.put(shader, upload);
        }
        int frame = Math.max(0, frameIndex) % MAX_FRAMES;
        int slot = frame * m5SlotsPerFrame + m5ParamCursor;
        m5ParamCursor++;
        if (m5ParamCursor >= m5SlotsPerFrame) m5ParamCursor = 0;
        int byteOffset = slot * m5ParamStride;
        if (byteOffset < 0 || byteOffset + m5ParamStride > m5ParamMapped.capacity()) {
            Log.error("[M5] custom draw3d shader '%s' on material '%s': parameter slot %d out of range",
                    shader.name(), materialName == null ? "?" : materialName, slot);
            return -1;
        }
        for (int i = 0; i < m5ParamStride; i += 4) m5Scratch.putInt(i, 0);
        for (int i = 0; i < upload.count; i++) {
            int at = upload.offsets[i];
            int size = upload.sizes[i];
            if (at < 0 || at + size > m5ParamStride) continue;
            writeValue(m5Scratch, at, shader.paramValue(upload.keys[i]), size);
        }
        MemoryUtil.memCopy(MemoryUtil.memAddress(m5Scratch),
                MemoryUtil.memAddress(m5ParamMapped, byteOffset), m5ParamStride);
        return byteOffset;
    }

    /** Precomputed, non-descriptor parameter entries for one shader (built once). */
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

    /** Absolute-offset writer; unknown value shapes remain zero-filled (std140 padding included). */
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

    private static void push(VkCommandBuffer cmd, ByteBuffer pc, long layout, int size,
                             int variant, int layer, boolean line) {
        push(cmd, pc, layout, size, variant, layer, line, false, 0.7f, 0f, 1f, 0f, 0.5f, 0);
    }

    private static void push(VkCommandBuffer cmd, ByteBuffer pc, long layout, int size,
                             int variant, int layer, boolean line,
                             float roughness, float metallic, float ao, float emissive) {
        push(cmd, pc, layout, size, variant, layer, line, false,
                roughness, metallic, ao, emissive, 0.5f, 0);
    }

    private static void push(VkCommandBuffer cmd, ByteBuffer pc, long layout, int size,
                             int variant, int layer, boolean line, boolean textured,
                             float roughness, float metallic, float ao, float emissive) {
        push(cmd, pc, layout, size, variant, layer, line, textured,
                roughness, metallic, ao, emissive, 0.5f, 0);
    }

    private static void push(VkCommandBuffer cmd, ByteBuffer pc, long layout, int size,
                             int variant, int layer, boolean line, boolean textured,
                             float roughness, float metallic, float ao, float emissive,
                             float alphaCutoff, int alphaMode) {
        pc.clear();
        for (int i = 0; i < 24; i++) pc.putFloat(0f);
        pc.putFloat(0, 1f);
        pc.putFloat(20, 1f);
        pc.putFloat(40, 1f);
        pc.putFloat(60, 1f);
        if (line) {
            pc.putFloat(64, 1f);
            pc.putFloat(68, 1f);
            pc.putFloat(72, 1f);
            pc.putFloat(76, 1f);
        } else {
            pc.putFloat(64, roughness);
            pc.putFloat(68, metallic);
            pc.putFloat(72, ao);
            pc.putFloat(76, emissive);
            pc.putFloat(80, (variant & 32) != 0 ? 1f : 0f); // options.x: unlit
            pc.putFloat(84, textured ? 1f : 0f);            // options.y: sample face atlas
            pc.putFloat(88, alphaCutoff);                   // options.z: alpha cutoff
            pc.putFloat(92, (float) alphaMode);             // options.w: alpha mode (0/1/2)
        }
        pc.position(0).limit(size);
        vkCmdPushConstants(cmd, layout, VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT,
                0, pc);
    }

    /** Same 96-byte layout as {@link #push}, with the free option slots carrying glass tuning. */
    private static void pushGlass(VkCommandBuffer cmd, ByteBuffer pc, long layout, int variant,
                                  float refraction, float frost,
                                  float roughness, float metallic, float ao, float emissive) {
        pc.clear();
        for (int i = 0; i < 24; i++) pc.putFloat(0f);
        pc.putFloat(0, 1f).putFloat(20, 1f).putFloat(40, 1f).putFloat(60, 1f);
        pc.putFloat(64, roughness).putFloat(68, metallic)
                .putFloat(72, ao).putFloat(76, emissive);
        pc.putFloat(80, (variant & 32) != 0 ? 1f : 0f);
        pc.putFloat(84, 1f);
        pc.putFloat(88, refraction);
        pc.putFloat(92, frost);
        pc.position(0).limit(96);
        vkCmdPushConstants(cmd, layout, VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT,
                0, pc);
    }

    /** Expands line segments into shaded, capped cylinders and text pixels into flat quads. */
    private boolean expandLines(Draw3DQueue.FrameData frame, int slot,
                                int expectedVertices, int expectedIndices) {
        CameraState cam = CameraState.current();
        FloatBuffer vb = lineVB[slot].mapped().asFloatBuffer();
        vb.clear();
        IntBuffer ib = lineIB[slot].mapped().asIntBuffer();
        ib.clear();
        int vertexBase = 0;
        for (int i = 0; i < frame.lineCount; i++) {
            int o = i * Draw3DQueue.LINE_FLOATS;
            vertexBase = writeCylinder(vb, ib, vertexBase,
                    frame.lines[o], frame.lines[o + 1], frame.lines[o + 2],
                    frame.lines[o + 3], frame.lines[o + 4], frame.lines[o + 5],
                    frame.lines[o + 6], frame.lines[o + 7], frame.lines[o + 8], frame.lines[o + 9],
                    frame.lines[o + 10], cam);
        }
        for (int t = 0; t < frame.textCount; t++) {
            int to = t * Draw3DQueue.TEXT_FLOATS;
            String value = frame.textValue[t];
            float px = frame.text[to], py = frame.text[to + 1], pz = frame.text[to + 2];
            float size = frame.text[to + 3], lineWidth = frame.text[to + 4];
            float r = frame.text[to + 5], g = frame.text[to + 6], b = frame.text[to + 7], a = frame.text[to + 8];
            float cell = size / 7f;
            float stroke = Math.max(lineWidth, cell * 0.8f);
            float advance = cell * 6f;
            float startX = -value.length() * advance * 0.5f;
            for (int c = 0; c < value.length(); c++) {
                short[] glyph = VectorFont.glyph(value.charAt(c));
                if (glyph == null) continue;
                for (int row = 0; row < 7; row++) {
                    int bits = glyph[row] & 0x1F;
                    for (int col = 0; col < 5; col++) {
                        if ((bits & (1 << (4 - col))) == 0) continue;
                        float cx = startX + c * advance + (col + 0.5f) * cell;
                        float cy = (6 - row + 0.5f) * cell - size * 0.5f;
                        float wx = cx - cell * 0.35f, wx2 = cx + cell * 0.35f;
                        vertexBase = writeQuad(vb, ib, vertexBase,
                                px + cam.right.x * wx + cam.up.x * cy,
                                py + cam.right.y * wx + cam.up.y * cy,
                                pz + cam.right.z * wx + cam.up.z * cy,
                                px + cam.right.x * wx2 + cam.up.x * cy,
                                py + cam.right.y * wx2 + cam.up.y * cy,
                                pz + cam.right.z * wx2 + cam.up.z * cy,
                                r, g, b, a, stroke, cam);
                    }
                }
            }
        }
        return vb.position() == expectedVertices * LINE_VERTEX_FLOATS
                && ib.position() == expectedIndices;
    }

    /** Writes one capped cylinder whose {@code width} is its diameter in world units. */
    private static int writeCylinder(FloatBuffer vb, IntBuffer ib, int vertexBase,
                                     float ax, float ay, float az, float bx, float by, float bz,
                                     float r, float g, float b, float a, float width, CameraState cam) {
        float dx = bx - ax, dy = by - ay, dz = bz - az;
        float length = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (length < 1e-7f) {
            dx = cam.forward.x; dy = cam.forward.y; dz = cam.forward.z;
            length = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
        }
        if (length < 1e-7f) {
            dx = 1f; dy = 0f; dz = 0f;
            length = 1f;
        }
        dx /= length; dy /= length; dz /= length;

        float rx, ry, rz;
        if (Math.abs(dy) < 0.92f) {
            rx = 0f; ry = 1f; rz = 0f;
        } else {
            rx = cam.right.x; ry = cam.right.y; rz = cam.right.z;
        }
        float ux = ry * dz - rz * dy;
        float uy = rz * dx - rx * dz;
        float uz = rx * dy - ry * dx;
        float uLength = (float) Math.sqrt(ux * ux + uy * uy + uz * uz);
        if (uLength < 1e-6f) {
            rx = 1f; ry = 0f; rz = 0f;
            ux = ry * dz - rz * dy;
            uy = rz * dx - rx * dz;
            uz = rx * dy - ry * dx;
            uLength = (float) Math.sqrt(ux * ux + uy * uy + uz * uz);
        }
        if (uLength < 1e-6f) {
            ux = 1f; uy = 0f; uz = 0f;
        } else {
            ux /= uLength; uy /= uLength; uz /= uLength;
        }
        float vx = dy * uz - dz * uy;
        float vy = dz * ux - dx * uz;
        float vz = dx * uy - dy * ux;

        float radius = Math.max(0.0005f, width) * 0.5f;
        for (int s = 0; s < CYLINDER_SIDES; s++) {
            float nx = CYLINDER_COS[s] * ux + CYLINDER_SIN[s] * vx;
            float ny = CYLINDER_COS[s] * uy + CYLINDER_SIN[s] * vy;
            float nz = CYLINDER_COS[s] * uz + CYLINDER_SIN[s] * vz;
            float shade = shade(nx, ny, nz);
            putLineVertex(vb, ax + nx * radius, ay + ny * radius, az + nz * radius,
                    r, g, b, a, shade);
        }
        for (int s = 0; s < CYLINDER_SIDES; s++) {
            float nx = CYLINDER_COS[s] * ux + CYLINDER_SIN[s] * vx;
            float ny = CYLINDER_COS[s] * uy + CYLINDER_SIN[s] * vy;
            float nz = CYLINDER_COS[s] * uz + CYLINDER_SIN[s] * vz;
            float shade = shade(nx, ny, nz);
            putLineVertex(vb, bx + nx * radius, by + ny * radius, bz + nz * radius,
                    r, g, b, a, shade);
        }
        int startCenter = vertexBase + CYLINDER_RING_VERTICES;
        int endCenter = startCenter + 1;
        putLineVertex(vb, ax, ay, az, r, g, b, a, shade(-dx, -dy, -dz));
        putLineVertex(vb, bx, by, bz, r, g, b, a, shade(dx, dy, dz));

        for (int s = 0; s < CYLINDER_SIDES; s++) {
            int next = (s + 1) % CYLINDER_SIDES;
            int a0 = vertexBase + s;
            int a1 = vertexBase + next;
            int b0 = vertexBase + CYLINDER_SIDES + s;
            int b1 = vertexBase + CYLINDER_SIDES + next;
            ib.put(a0).put(a1).put(b1);
            ib.put(a0).put(b1).put(b0);
            ib.put(startCenter).put(a1).put(a0);
            ib.put(endCenter).put(b0).put(b1);
        }
        return vertexBase + CYLINDER_VERTEX_COUNT;
    }

    private static float shade(float nx, float ny, float nz) {
        return 0.55f + 0.45f * Math.max(0f, nx * LIGHT_X + ny * LIGHT_Y + nz * LIGHT_Z);
    }

    private static void putLineVertex(FloatBuffer vb, float x, float y, float z,
                                      float r, float g, float b, float a, float shade) {
        vb.put(x).put(y).put(z).put(r * shade).put(g * shade).put(b * shade).put(a);
    }

    private static int writeQuad(FloatBuffer vb, IntBuffer ib, int vertexBase,
                                 float ax, float ay, float az, float bx, float by, float bz,
                                 float r, float g, float b, float a, float width, CameraState cam) {
        float dx = bx - ax, dy = by - ay, dz = bz - az;
        float vx = cam.cameraPos.x - (ax + bx) * 0.5f;
        float vy = cam.cameraPos.y - (ay + by) * 0.5f;
        float vz = cam.cameraPos.z - (az + bz) * 0.5f;
        float sx = dy * vz - dz * vy;
        float sy = dz * vx - dx * vz;
        float sz = dx * vy - dy * vx;
        float len = (float) Math.sqrt(sx * sx + sy * sy + sz * sz);
        if (len < 1e-7f) {
            sx = dy * cam.forward.z - dz * cam.forward.y;
            sy = dz * cam.forward.x - dx * cam.forward.z;
            sz = dx * cam.forward.y - dy * cam.forward.x;
            len = (float) Math.sqrt(sx * sx + sy * sy + sz * sz);
        }
        if (len < 1e-7f) {
            sx = cam.right.x; sy = cam.right.y; sz = cam.right.z;
            len = 1f;
        }
        float half = Math.max(0.0005f, width) * 0.5f / len;
        sx *= half; sy *= half; sz *= half;
        vb.put(ax + sx).put(ay + sy).put(az + sz).put(r).put(g).put(b).put(a);
        vb.put(ax - sx).put(ay - sy).put(az - sz).put(r).put(g).put(b).put(a);
        vb.put(bx - sx).put(by - sy).put(bz - sz).put(r).put(g).put(b).put(a);
        vb.put(bx + sx).put(by + sy).put(bz + sz).put(r).put(g).put(b).put(a);
        ib.put(vertexBase).put(vertexBase + 1).put(vertexBase + 2);
        ib.put(vertexBase).put(vertexBase + 2).put(vertexBase + 3);
        return vertexBase + 4;
    }

    private static int countTextPixels(Draw3DQueue.FrameData frame) {
        int total = 0;
        for (int t = 0; t < frame.textCount; t++) total += textPixelCount(frame, t);
        return total;
    }

    private static int textPixelCount(Draw3DQueue.FrameData frame, int index) {
        String value = frame.textValue[index];
        if (value == null) return 0;
        int total = 0;
        for (int i = 0; i < value.length(); i++) total += VectorFont.pixels(VectorFont.glyph(value.charAt(i)));
        return total;
    }

    private GraphicsPipeline solidPipeline(int variant) {
        int key = variant & 31;
        GraphicsPipeline existing = solidPipelines[key];
        if (existing != null) return existing;
        boolean depth = (key & 1) != 0;
        int blendMode = (key >>> 1) & 3;
        int cull = (key >>> 3) & 3;
        int cullMode = cull == 1 ? VK_CULL_MODE_BACK_BIT : cull == 2 ? VK_CULL_MODE_FRONT_BIT : VK_CULL_MODE_NONE;
        boolean blend = blendMode != Draw3DQueue.BLEND_NONE;
        int srcColor = blendMode == Draw3DQueue.BLEND_ADD ? VK_BLEND_FACTOR_SRC_ALPHA : VK_BLEND_FACTOR_SRC_ALPHA;
        int dstColor = blendMode == Draw3DQueue.BLEND_ADD ? VK_BLEND_FACTOR_ONE : VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA;
        int srcAlpha = blendMode == Draw3DQueue.BLEND_ADD ? VK_BLEND_FACTOR_ONE : VK_BLEND_FACTOR_ONE;
        int dstAlpha = VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA;
        GraphicsPipeline gp = GraphicsPipeline.create(device, hdrRenderPass,
                new long[]{descriptorLayout, faceTextureLayout.layout},
                solidVert, solidFrag, GraphicsPipeline.VertexFormat.DRAW3D,
                depth, depth && !blend, blend, VK_COMPARE_OP_LESS,
                VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST, 1, 96,
                srcColor, dstColor, VK_BLEND_OP_ADD, srcAlpha, dstAlpha, VK_BLEND_OP_ADD, cullMode);
        solidPipelines[key] = gp;
        return gp;
    }

    /** Alpha-blended glass pipeline bound to the LOAD render pass and the scene-colour snapshot. */
    private GraphicsPipeline glassPipeline(int variant) {
        int key = (variant >>> 3) & 3;
        GraphicsPipeline existing = glassPipelines[key];
        if (existing != null) return existing;
        if (glassRenderPass == 0L || glassSceneLayout == 0L || glassFrag == null) return null;
        // Glass surfaces are two-sided by design; this also keeps textured panes visible
        // regardless of which side the camera approaches from.
        int cullMode = VK_CULL_MODE_NONE;
        GraphicsPipeline gp = GraphicsPipeline.create(device, glassRenderPass,
                new long[]{descriptorLayout, faceTextureLayout.layout, glassSceneLayout},
                solidVert, glassFrag, GraphicsPipeline.VertexFormat.DRAW3D,
                true, false, true, VK_COMPARE_OP_LESS,
                VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST, 1, 96,
                VK_BLEND_FACTOR_SRC_ALPHA, VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA, VK_BLEND_OP_ADD,
                VK_BLEND_FACTOR_ONE, VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA, VK_BLEND_OP_ADD,
                cullMode);
        glassPipelines[key] = gp;
        return gp;
    }

    private GraphicsPipeline linePipeline(int variant) {
        int key = variant & 7;
        GraphicsPipeline existing = linePipelines[key];
        if (existing != null) return existing;
        GraphicsPipeline gp = createLinePipeline(key, VK_CULL_MODE_BACK_BIT);
        linePipelines[key] = gp;
        return gp;
    }

    private GraphicsPipeline textPipeline(int variant) {
        int key = variant & 7;
        GraphicsPipeline existing = textPipelines[key];
        if (existing != null) return existing;
        GraphicsPipeline gp = createLinePipeline(key, VK_CULL_MODE_NONE);
        textPipelines[key] = gp;
        return gp;
    }

    private GraphicsPipeline createLinePipeline(int key, int cullMode) {
        boolean depth = (key & 1) != 0;
        int blendMode = (key >>> 1) & 3;
        boolean blend = blendMode != Draw3DQueue.BLEND_NONE;
        int dstColor = blendMode == Draw3DQueue.BLEND_ADD ? VK_BLEND_FACTOR_ONE : VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA;
        return GraphicsPipeline.create(device, hdrRenderPass, descriptorLayout,
                lineVert, lineFrag, GraphicsPipeline.VertexFormat.LINE,
                depth, false, blend, VK_COMPARE_OP_LESS,
                VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST, 1, 80,
                VK_BLEND_FACTOR_SRC_ALPHA, dstColor, VK_BLEND_OP_ADD,
                VK_BLEND_FACTOR_ONE, VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA, VK_BLEND_OP_ADD,
                cullMode);
    }

    private void ensureBuffers(int slot, int solidVertices, int solidIndices,
                               int lineVertices, int lineIndices) {
        solidVertices = Math.max(512, solidVertices);
        solidIndices = Math.max(1024, solidIndices);
        lineVertices = Math.max(1024, lineVertices);
        lineIndices = Math.max(1536, lineIndices);
        boolean grow = solidVertices > solidVBCap[slot] || solidIndices > solidIBCap[slot]
                || lineVertices > lineVBCap[slot] || lineIndices > lineIBCap[slot];
        if (!grow) return;
        // Existing buffers may still be referenced by the previous submitted frame.
        // Wait before destroying them, never after.
        vkDeviceWaitIdle(device);
        if (solidVertices > solidVBCap[slot]) {
            destroy(solidVB, slot);
            solidVB[slot] = GpuBuffer.create(device, allocator,
                    (long) solidVertices * Draw3DQueue.SOLID_VERTEX_FLOATS * Float.BYTES,
                    VK_BUFFER_USAGE_VERTEX_BUFFER_BIT, true, "m3x-solid-vb-" + slot);
            solidVBCap[slot] = solidVertices;
        }
        if (solidIndices > solidIBCap[slot]) {
            destroy(solidIB, slot);
            solidIB[slot] = GpuBuffer.create(device, allocator, (long) solidIndices * Integer.BYTES,
                    VK_BUFFER_USAGE_INDEX_BUFFER_BIT, true, "m3x-solid-ib-" + slot);
            solidIBCap[slot] = solidIndices;
        }
        if (lineVertices > lineVBCap[slot]) {
            destroy(lineVB, slot);
            lineVB[slot] = GpuBuffer.create(device, allocator,
                    (long) lineVertices * LINE_STRIDE * Float.BYTES,
                    VK_BUFFER_USAGE_VERTEX_BUFFER_BIT, true, "m3x-line-vb-" + slot);
            lineVBCap[slot] = lineVertices;
        }
        if (lineIndices > lineIBCap[slot]) {
            destroy(lineIB, slot);
            lineIB[slot] = GpuBuffer.create(device, allocator, (long) lineIndices * Integer.BYTES,
                    VK_BUFFER_USAGE_INDEX_BUFFER_BIT, true, "m3x-line-ib-" + slot);
            lineIBCap[slot] = lineIndices;
        }
    }

    private void initNeutralMaps() {
        // Neutral PBR values. Normal is encoded in the SRGB texture page as ~0.7355 so it
        // decodes back to 0.5 in the shader (linear 0.5 -> sRGB 0.735357).
        neutralMaps[Draw3DQueue.MAP_ALBEDO] = Texture.createSolid(Color.WHITE);
        neutralMaps[Draw3DQueue.MAP_NORMAL] = Texture.createSolid(new Color(0.735357f, 0.735357f, 1f, 1f));
        neutralMaps[Draw3DQueue.MAP_ROUGHNESS] = Texture.createSolid(Color.WHITE);
        neutralMaps[Draw3DQueue.MAP_METALLIC] = Texture.createSolid(Color.WHITE);
        neutralMaps[Draw3DQueue.MAP_AO] = Texture.createSolid(Color.WHITE);
        neutralMaps[Draw3DQueue.MAP_EMISSIVE] = Texture.createSolid(Color.WHITE);
    }

    private static void destroy(GpuBuffer[] buffers, int slot) {
        if (buffers[slot] != null) {
            buffers[slot].destroy();
            buffers[slot] = null;
        }
    }

    /** Shutdown alias used by {@link onestep.internal.gpu.FrameGpu#shutdown()}. */
    public void shutdown() { destroy(); }

    public void destroy() {
        if (destroyed) return;
        destroyed = true;
        ShadowCasters.unregister(this);
        customPipelines.destroy();
        // m5ParamMapped is owned by Renderer; do not unmap it here.
        if (shadowPipeline != null) shadowPipeline.destroy(device);
        shadowPipeline = null;
        for (GraphicsPipeline gp : solidPipelines) if (gp != null) gp.destroy(device);
        for (GraphicsPipeline gp : glassPipelines) if (gp != null) gp.destroy(device);
        for (GraphicsPipeline gp : linePipelines) if (gp != null) gp.destroy(device);
        for (GraphicsPipeline gp : textPipelines) if (gp != null) gp.destroy(device);
        faceSets.clear();
        if (faceTexturePool != 0L) vkDestroyDescriptorPool(device, faceTexturePool, null);
        if (faceTextureLayout != null) faceTextureLayout.destroy(device);
        for (int i = 0; i < MAX_FRAMES; i++) {
            destroy(solidVB, i); destroy(solidIB, i);
            destroy(lineVB, i); destroy(lineIB, i);
            destroy(shadowVB, i); destroy(shadowIB, i);
        }
    }

    public String stats() {
        return String.format("m3x: lineQuads=%d lineDraws=%d tris=%d solidDraws=%d",
                lineQuads, lineDraws, triangles, solidDraws);
    }
}
