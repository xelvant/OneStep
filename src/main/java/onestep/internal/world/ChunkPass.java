package onestep.internal.world;

import game.ecs.Vec3f;
import onestep.assets.TextureOptions;
import onestep.internal.CameraState;
import onestep.internal.LightFrustum;
import onestep.internal.ShadowCaster;
import onestep.internal.ShadowCasters;
import onestep.internal.gpu.BlockTextureArray;
import onestep.internal.gpu.BlockTextureTable;
import onestep.internal.gpu.FrameGpu;
import onestep.internal.gpu.GpuAllocator;
import onestep.internal.gpu.GpuBuffer;
import onestep.internal.gpu.SamplerCache;
import onestep.internal.gpu.StagingRing;
import onestep.world.BlockType;
import onestep.world.Chunk;
import onestep.world.Grid;
import onestep.world.World;
import org.joml.Matrix4f;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkBufferMemoryBarrier;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDescriptorPoolCreateInfo;
import org.lwjgl.vulkan.VkDescriptorPoolSize;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkPhysicalDevice;
import vulkan.DescriptorSet;
import vulkan.DescriptorSetsLayout;
import vulkan.GraphicsPipeline;
import vulkan.ShaderManager;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.lwjgl.vulkan.VK10.*;

/** Render-thread owner of M3b chunk meshes. Inert until a World is active. */
public final class ChunkPass implements ShadowCaster {
    private static final int DESCRIPTOR_SETS = 4;
    private static final int UBO_SIZE = 144;
    private static final int PUSH_SIZE = 64;
    private static final int RETIRE_FRAMES = 3;
    private static final int SPIRV_MAGIC = 0x07230203;

    private final VkDevice device;
    private final GpuAllocator allocator;
    private final StagingRing staging;
    private final SamplerCache samplers;
    private final BlockTextureTable textureTable;
    private final BlockTextureArray blockTextures;
    private final GpuBuffer cameraUbo;
    private final long shadowRenderPass, shadowDescriptorLayout;
    private final long descriptorLayout, descriptorPool;
    private final DescriptorSet[] descriptorSets = new DescriptorSet[DESCRIPTOR_SETS];
    private final long[] descriptorLastUsed = new long[DESCRIPTOR_SETS];
    private int activeDescriptor, activeViewVersion = -1;
    private final GraphicsPipeline opaquePipeline, transparentPipeline;
    private final GraphicsPipeline shadowPipeline;
    private final LightFrustum lightFrustum = new LightFrustum();
    private final onestep.math.Aabb shadowBounds = new onestep.math.Aabb();
    private final Map<Long, GpuChunk> chunks = new LinkedHashMap<>();
    /** Index-free view used by prepare(); updated only on mesh upload/retire. */
    private final ArrayList<GpuChunk> chunkArray = new ArrayList<>();
    private final List<Retired> retired = new ArrayList<>();
    private final List<Draw> draws = new ArrayList<>();
    private final onestep.math.Aabb scratchBounds = new onestep.math.Aabb();
    private ByteBuffer floatUpload, intUpload;
    private int drawCount, visibleChunks, visibleTriangles;
    private int shadowDrawCalls, shadowTriangles;
    private long gpuBytes, frameSerial;

    public ChunkPass(VkDevice device, VkPhysicalDevice physicalDevice, GpuAllocator allocator,
                     StagingRing staging, SamplerCache samplers, long hdrRenderPass,
                     long shadowRenderPass, long shadowDescriptorLayout, int blockTextureSize) {
        this.device = device;
        this.allocator = allocator;
        this.staging = staging;
        this.samplers = samplers;
        this.textureTable = BlockTextureTable.INSTANCE;
        this.blockTextures = new BlockTextureArray(device, physicalDevice, allocator, staging,
                textureTable, blockTextureSize);
        this.shadowRenderPass = shadowRenderPass;
        this.shadowDescriptorLayout = shadowDescriptorLayout;

        cameraUbo = GpuBuffer.create(device, allocator, UBO_SIZE,
                VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT, true, "m3b-camera-ubo");
        descriptorLayout = DescriptorSetsLayout.create(device,
                new int[]{
                        VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER,
                        VK_DESCRIPTOR_TYPE_STORAGE_BUFFER,
                        VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,
                        VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,
                        VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER
                },
                new int[]{
                        VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT,
                        VK_SHADER_STAGE_FRAGMENT_BIT,
                        VK_SHADER_STAGE_FRAGMENT_BIT,
                        VK_SHADER_STAGE_FRAGMENT_BIT,
                        VK_SHADER_STAGE_FRAGMENT_BIT
                }).layout;
        descriptorPool = createPool();
        for (int i = 0; i < DESCRIPTOR_SETS; i++) {
            descriptorSets[i] = DescriptorSet.allocate(device, descriptorPool, descriptorLayout);
            updateDescriptor(i);
        }
        activeViewVersion = blockTextures.viewVersion();

        ByteBuffer vertSpv = loadShader("shaders/chunk_vert.spv", "chunk.vert", true);
        ByteBuffer fragSpv = loadShader("shaders/chunk_frag.spv", "chunk.frag", false);
        opaquePipeline = GraphicsPipeline.create(device, hdrRenderPass, descriptorLayout,
                vertSpv, fragSpv, GraphicsPipeline.VertexFormat.CHUNK, true, true, false,
                VK_COMPARE_OP_LESS, VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST, 1, PUSH_SIZE);
        transparentPipeline = GraphicsPipeline.create(device, hdrRenderPass, descriptorLayout,
                vertSpv, fragSpv, GraphicsPipeline.VertexFormat.CHUNK, true, false, true,
                VK_COMPARE_OP_LESS, VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST, 1, PUSH_SIZE);

        ByteBuffer shadowVertSpv = loadShader("shaders/chunk_shadow_vert.spv", "chunk_shadow.vert", true);
        ByteBuffer shadowFragSpv = loadShader("shaders/shadow_frag.spv", "shadow.frag", false);
        shadowPipeline = GraphicsPipeline.create(device, shadowRenderPass, shadowDescriptorLayout,
                shadowVertSpv, shadowFragSpv, GraphicsPipeline.VertexFormat.CHUNK_SHADOW, true, true, false,
                VK_COMPARE_OP_LESS, VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST, 1, PUSH_SIZE);
        // Debug-only opt-out for the Step 0.5 shadow proof; normal builds always register.
        if (!Boolean.getBoolean("onestep.sample.disableChunkCaster")) ShadowCasters.register(this);

        World world = World.current();
        if (world != null) world.setMeshSink(this::upload);
    }

    /**
     * Falls back to compiling the authoritative GLSL with shaderc when the checked-in
     * SPIR-V is stale or missing. Keeps GLSL as the source of truth without requiring
     * glslc at runtime.
     */
    private static ByteBuffer loadShader(String spvName, String glslName, boolean vertex) {
        ByteBuffer spv = null;
        try {
            spv = ShaderManager.loadSpv(spvName);
        } catch (RuntimeException ignored) { /* compile from source below */ }
        if (spv != null && spv.remaining() >= 4
                && spv.order(ByteOrder.LITTLE_ENDIAN).getInt(spv.position()) == SPIRV_MAGIC) {
            return spv;
        }
        try {
            Path source = Path.of("shaders_src", glslName);
            String glsl = Files.readString(source);
            int kind = vertex ? org.lwjgl.util.shaderc.Shaderc.shaderc_vertex_shader
                    : org.lwjgl.util.shaderc.Shaderc.shaderc_fragment_shader;
            return ShaderManager.compileGlsl(glsl, kind);
        } catch (Exception e) {
            throw new IllegalStateException("Cannot load chunk shader " + glslName
                    + ": SPIR-V is stale/missing and GLSL compilation failed", e);
        }
    }

    /** Called when a World is created after the GPU layer already exists. */
    public void attach(World world) {
        if (world != null) world.setMeshSink(this::upload);
    }

    private long createPool() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorPoolSize.Buffer sizes = VkDescriptorPoolSize.calloc(3, stack);
            sizes.get(0).type(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).descriptorCount(DESCRIPTOR_SETS);
            sizes.get(1).type(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).descriptorCount(DESCRIPTOR_SETS);
            sizes.get(2).type(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(DESCRIPTOR_SETS * 3);
            VkDescriptorPoolCreateInfo info = VkDescriptorPoolCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO)
                    .flags(VK_DESCRIPTOR_POOL_CREATE_FREE_DESCRIPTOR_SET_BIT)
                    .pPoolSizes(sizes)
                    .maxSets(DESCRIPTOR_SETS);
            java.nio.LongBuffer p = stack.mallocLong(1);
            if (vkCreateDescriptorPool(device, info, null, p) != VK_SUCCESS) {
                throw new IllegalStateException("vkCreateDescriptorPool failed for M3b chunks");
            }
            return p.get(0);
        }
    }

    private void updateDescriptor(int index) {
        long sampler = samplers.sampler(TextureOptions.Filter.LINEAR, TextureOptions.Wrap.REPEAT,
                1f, true);
        DescriptorSet set = descriptorSets[index];
        set.updateUniform(device, 0, cameraUbo.buffer, UBO_SIZE);
        set.updateStorageBuffer(device, 1, blockTextures.materialBuffer(), blockTextures.materialBytes());
        set.updateCombinedImageSampler(device, 2, sampler, blockTextures.albedoView(),
                VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        set.updateCombinedImageSampler(device, 3, sampler, blockTextures.normalView(),
                VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        set.updateCombinedImageSampler(device, 4, sampler, blockTextures.roughnessView(),
                VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
    }

    /**
     * Called from FrameGpu.beginFrame; retires GPU buffers and array images only after
     * the in-flight frames are done. frameIndex cycles 0..N-1, so a monotonic serial
     * is required.
     */
    public void tick(int frameIndex) {
        frameSerial++;
        shadowDrawCalls = 0;
        shadowTriangles = 0;
        for (int i = retired.size() - 1; i >= 0; i--) {
            Retired r = retired.get(i);
            if (frameSerial - r.frame >= RETIRE_FRAMES) {
                r.buffer.destroy();
                gpuBytes -= r.buffer.size;
                retired.remove(i);
            }
        }
        blockTextures.tick(frameSerial);
        switchDescriptorIfNeeded();
    }

    private void switchDescriptorIfNeeded() {
        int version = blockTextures.viewVersion();
        if (version == activeViewVersion) return;
        int candidate = -1;
        for (int i = 0; i < DESCRIPTOR_SETS; i++) {
            if (i == activeDescriptor) continue;
            if (descriptorLastUsed[i] == 0 || frameSerial - descriptorLastUsed[i] >= RETIRE_FRAMES) {
                candidate = i;
                break;
            }
        }
        if (candidate < 0) return; // keep old views alive until a slot is safe to update
        updateDescriptor(candidate);
        activeDescriptor = candidate;
        activeViewVersion = version;
        blockTextures.retirePending(frameSerial);
    }

    /** Records the exact camera matrices into the M3b UBO. Called outside a render pass. */
    public void setCamera(Matrix4f view, Matrix4f proj) {
        ByteBuffer dst = cameraUbo.mapped().duplicate();
        dst.position(0);
        view.get(0, dst);
        proj.get(64, dst);
        dst.putFloat(128, 0f).putFloat(132, 0f).putFloat(136, 0f).putFloat(140, 1f);
    }

    /** Uploads one worker-built mesh. Render thread only. */
    public void upload(ChunkMesh mesh) {
        if (mesh == null || mesh.opaque == null) return;
        long key = chunkKey(mesh.cx, mesh.cy, mesh.cz);
        GpuChunk old = chunks.get(key);
        if (old != null) retire(old);

        GpuChunk gpu = new GpuChunk();
        gpu.cx = mesh.cx; gpu.cy = mesh.cy; gpu.cz = mesh.cz;
        gpu.opaque = uploadData(mesh.opaque, "m3b-chunk-opaque");
        if (mesh.transparent != null && mesh.transparent.parts.length > 0) {
            gpu.transparent = uploadData(mesh.transparent, "m3b-chunk-transparent");
        }
        chunks.put(key, gpu);
        chunkArray.add(gpu);
    }

    private GpuData uploadData(ChunkMesh.Data data, String label) {
        if (data.parts.length == 0) return null;
        long vSize = Math.max(4L, (long) data.vertices.length * Float.BYTES);
        long iSize = Math.max(4L, (long) data.indices.length * Integer.BYTES);
        GpuBuffer vb = GpuBuffer.create(device, allocator, vSize,
                VK_BUFFER_USAGE_VERTEX_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT, false, label + "-vb");
        GpuBuffer ib = GpuBuffer.create(device, allocator, iSize,
                VK_BUFFER_USAGE_INDEX_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT, false, label + "-ib");
        gpuBytes += vb.size + ib.size;

        staging.uploadBufferImmediate(vb.buffer, 0, toBuffer(data.vertices), label + "-vb");
        staging.uploadBufferImmediate(ib.buffer, 0, toBuffer(data.indices), label + "-ib");
        bufferBarrier(vb.buffer, vb.size);
        bufferBarrier(ib.buffer, ib.size);

        GpuData out = new GpuData();
        out.vertexBuffer = vb; out.indexBuffer = ib; out.parts = data.parts;
        return out;
    }

    private ByteBuffer toBuffer(float[] src) {
        int bytes = Math.max(4, src.length * Float.BYTES);
        if (floatUpload == null || floatUpload.capacity() < bytes) {
            floatUpload = ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder());
        }
        floatUpload.clear();
        floatUpload.asFloatBuffer().put(src);
        floatUpload.position(0).limit(src.length * Float.BYTES);
        return floatUpload;
    }

    private ByteBuffer toBuffer(int[] src) {
        int bytes = Math.max(4, src.length * Integer.BYTES);
        if (intUpload == null || intUpload.capacity() < bytes) {
            intUpload = ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder());
        }
        intUpload.clear();
        intUpload.asIntBuffer().put(src);
        intUpload.position(0).limit(src.length * Integer.BYTES);
        return intUpload;
    }

    private void bufferBarrier(long buffer, long size) {
        VkCommandBuffer cmd = FrameGpu.currentCommandBuffer();
        if (cmd == null) return;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkBufferMemoryBarrier.Buffer barrier = VkBufferMemoryBarrier.calloc(1, stack)
                    .sType(VK_STRUCTURE_TYPE_BUFFER_MEMORY_BARRIER)
                    .srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
                    .dstAccessMask(VK_ACCESS_VERTEX_ATTRIBUTE_READ_BIT | VK_ACCESS_INDEX_READ_BIT)
                    .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .buffer(buffer).offset(0).size(size);
            vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT,
                    VK_PIPELINE_STAGE_VERTEX_INPUT_BIT, 0, null, barrier, null);
        }
    }

    /** Builds this frame's visible draw list. No allocation after the first frame. */
    public void prepare(CameraState camera) {
        drawCount = 0;
        visibleChunks = 0;
        visibleTriangles = 0;
        if (World.current() == null) return;
        for (int i = 0; i < chunkArray.size(); i++) {
            GpuChunk chunk = chunkArray.get(i);
            scratchBounds.set(
                    chunk.cx * Grid.CHUNK_UNITS, chunk.cy * Grid.CHUNK_UNITS, chunk.cz * Grid.CHUNK_UNITS,
                    (chunk.cx + 1) * Grid.CHUNK_UNITS, (chunk.cy + 1) * Grid.CHUNK_UNITS,
                    (chunk.cz + 1) * Grid.CHUNK_UNITS);
            if (!camera.containsAabb(scratchBounds)) continue;
            visibleChunks++;
            if (chunk.opaque != null) collect(chunk, chunk.opaque, camera, false);
            if (chunk.transparent != null) collect(chunk, chunk.transparent, camera, true);
        }
    }

    private void collect(GpuChunk chunk, GpuData data, CameraState camera, boolean transparent) {
        for (int i = 0; i < data.parts.length; i++) {
            ChunkMesh.Part part = data.parts[i];
            Draw draw = draw(drawCount++);
            draw.chunk = chunk;
            draw.data = data;
            draw.part = part;
            draw.transparent = transparent || part.transparent;
            float dx = (chunk.cx + 0.5f) * Grid.CHUNK_UNITS - camera.cameraPos.x;
            float dy = (chunk.cy + 0.5f) * Grid.CHUNK_UNITS - camera.cameraPos.y;
            float dz = (chunk.cz + 0.5f) * Grid.CHUNK_UNITS - camera.cameraPos.z;
            draw.distanceSq = dx * dx + dy * dy + dz * dz;
            visibleTriangles += part.indexCount / 3;
        }
    }

    private Draw draw(int index) {
        while (draws.size() <= index) draws.add(new Draw());
        return draws.get(index);
    }

    /** Records all visible chunks. Must be called inside the HDR render pass. */
    public void record(VkCommandBuffer cmd) {
        if (drawCount == 0) return;
        long descriptor = descriptorSets[activeDescriptor].set;
        descriptorLastUsed[activeDescriptor] = frameSerial;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer pc = stack.malloc(PUSH_SIZE);
            GpuData boundData = null;
            for (int pass = 0; pass < 2; pass++) {
                boolean transparent = pass == 1;
                GraphicsPipeline target = transparent ? transparentPipeline : opaquePipeline;
                int count = 0;
                for (int i = 0; i < drawCount; i++) if (draws.get(i).transparent == transparent) count++;
                if (count == 0) continue;
                sortTransparent(transparent);
                vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, target.pipeline);
                vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, target.layout, 0,
                        stack.longs(descriptor), null);
                boundData = null;
                for (int i = 0; i < drawCount; i++) {
                    Draw d = draws.get(i);
                    if (d.transparent != transparent) continue;
                    if (boundData != d.data) {
                        vkCmdBindVertexBuffers(cmd, 0, stack.longs(d.data.vertexBuffer.buffer), stack.longs(0));
                        vkCmdBindIndexBuffer(cmd, d.data.indexBuffer.buffer, 0, VK_INDEX_TYPE_UINT32);
                        boundData = d.data;
                    }
                    pc.clear();
                    float ox = Grid.toUnit(d.chunk.cx * Grid.CHUNK_VOXELS);
                    float oy = Grid.toUnit(d.chunk.cy * Grid.CHUNK_VOXELS);
                    float oz = Grid.toUnit(d.chunk.cz * Grid.CHUNK_VOXELS);
                    pc.putFloat(ox).putFloat(0f).putFloat(0f).putFloat(0f);
                    pc.putFloat(0f).putFloat(oy).putFloat(0f).putFloat(0f);
                    pc.putFloat(0f).putFloat(0f).putFloat(oz).putFloat(0f);
                    pc.putFloat(0f).putFloat(0f).putFloat(0f).putFloat(1f);
                    pc.flip();
                    vkCmdPushConstants(cmd, target.layout,
                            VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT, 0, pc);
                    vkCmdDrawIndexed(cmd, d.part.indexCount, 1, d.part.indexOffset, 0, 0);
                }
            }
        }
    }

    @Override
    public void recordSun(VkCommandBuffer cmd, Matrix4f lightViewProj) {
        recordShadow(cmd, lightViewProj, null, 0f);
    }

    @Override
    public void recordSpot(VkCommandBuffer cmd, int layerIndex, Matrix4f lightViewProj) {
        recordShadow(cmd, lightViewProj, null, 0f);
    }

    @Override
    public void recordPoint(VkCommandBuffer cmd, int lightIndex, int faceIndex,
                            Matrix4f lightViewProj, Vec3f lightPos, float lightRadius) {
        recordShadow(cmd, lightViewProj, lightPos, lightRadius);
    }

    /** Records chunks that intersect a light frustum into the already-bound shadow pass. */
    private void recordShadow(VkCommandBuffer cmd, Matrix4f lightViewProj,
                              Vec3f lightPos, float lightRadius) {
        long descriptor = ShadowCasters.currentDescriptorSet();
        if (descriptor == 0L || World.current() == null) return;
        lightFrustum.update(lightViewProj);

        float radius = Math.max(1f, lightRadius) + Grid.CHUNK_UNITS * 0.8660254f;
        float radiusSq = radius * radius;

        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer pc = stack.malloc(PUSH_SIZE);
            boolean pipelineBound = false;
            GpuData boundData = null;

            for (int c = 0; c < chunkArray.size(); c++) {
                GpuChunk chunk = chunkArray.get(c);
                shadowBounds.set(
                        chunk.cx * Grid.CHUNK_UNITS, chunk.cy * Grid.CHUNK_UNITS, chunk.cz * Grid.CHUNK_UNITS,
                        (chunk.cx + 1) * Grid.CHUNK_UNITS, (chunk.cy + 1) * Grid.CHUNK_UNITS,
                        (chunk.cz + 1) * Grid.CHUNK_UNITS);
                if (lightPos != null) {
                    float dx = (chunk.cx + 0.5f) * Grid.CHUNK_UNITS - lightPos.x;
                    float dy = (chunk.cy + 0.5f) * Grid.CHUNK_UNITS - lightPos.y;
                    float dz = (chunk.cz + 0.5f) * Grid.CHUNK_UNITS - lightPos.z;
                    if (dx * dx + dy * dy + dz * dz > radiusSq) continue;
                }
                if (!lightFrustum.containsAabb(shadowBounds)) continue;

                for (int phase = 0; phase < 2; phase++) {
                    GpuData data = phase == 0 ? chunk.opaque : chunk.transparent;
                    if (data == null) continue;
                    for (int i = 0; i < data.parts.length; i++) {
                        ChunkMesh.Part part = data.parts[i];
                        if (phase == 1) {
                            BlockType type = textureTable.materialType(part.material);
                            if (type == null || !type.castsShadow()) continue;
                        }
                        if (!pipelineBound) {
                            vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS,
                                    shadowPipeline.pipeline);
                            vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS,
                                    shadowPipeline.layout, 0, stack.longs(descriptor), null);
                            pipelineBound = true;
                        }
                        if (boundData != data) {
                            vkCmdBindVertexBuffers(cmd, 0,
                                    stack.longs(data.vertexBuffer.buffer), stack.longs(0));
                            vkCmdBindIndexBuffer(cmd, data.indexBuffer.buffer, 0,
                                    VK_INDEX_TYPE_UINT32);
                            boundData = data;
                        }
                        pc.clear();
                        float ox = Grid.toUnit(chunk.cx * Grid.CHUNK_VOXELS);
                        float oy = Grid.toUnit(chunk.cy * Grid.CHUNK_VOXELS);
                        float oz = Grid.toUnit(chunk.cz * Grid.CHUNK_VOXELS);
                        pc.putFloat(ox).putFloat(0f).putFloat(0f).putFloat(0f);
                        pc.putFloat(0f).putFloat(oy).putFloat(0f).putFloat(0f);
                        pc.putFloat(0f).putFloat(0f).putFloat(oz).putFloat(0f);
                        pc.putFloat(0f).putFloat(0f).putFloat(0f).putFloat(1f);
                        pc.flip();
                        vkCmdPushConstants(cmd, shadowPipeline.layout,
                                VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT, 0, pc);
                        vkCmdDrawIndexed(cmd, part.indexCount, 1, part.indexOffset, 0, 0);
                        shadowDrawCalls++;
                        shadowTriangles += part.indexCount / 3;
                    }
                }
            }
        }
    }

    private void sortTransparent(boolean transparent) {
        if (!transparent) return;
        // Stable insertion sort keeps the first frame allocation-free and preserves order
        // for equal depths. Transparent chunk counts are small in M3b.
        for (int i = 1; i < drawCount; i++) {
            Draw key = draws.get(i);
            if (!key.transparent) continue;
            int j = i - 1;
            while (j >= 0 && draws.get(j).transparent && draws.get(j).distanceSq < key.distanceSq) {
                draws.set(j + 1, draws.get(j));
                j--;
            }
            draws.set(j + 1, key);
        }
    }

    private void retire(GpuChunk chunk) {
        if (chunk.opaque != null) retireData(chunk.opaque);
        if (chunk.transparent != null) retireData(chunk.transparent);
        chunks.remove(chunkKey(chunk.cx, chunk.cy, chunk.cz));
        chunkArray.remove(chunk);
    }

    private void retireData(GpuData data) {
        long frame = frameSerial;
        retired.add(new Retired(data.vertexBuffer, frame));
        retired.add(new Retired(data.indexBuffer, frame));
    }

    public void clearWorld() {
        for (GpuChunk chunk : new ArrayList<>(chunks.values())) retire(chunk);
    }

    public int drawCalls() { return drawCount; }
    public int triangles() { return visibleTriangles; }
    public int visibleChunks() { return visibleChunks; }
    public long gpuBytes() { return gpuBytes; }
    public int chunkCount() { return chunks.size(); }

    public String stats() {
        return String.format("chunks=%d visible=%d draws=%d tris=%d shadowDraws=%d shadowTris=%d gpu=%d bytes",
                chunks.size(), visibleChunks, drawCount, visibleTriangles,
                shadowDrawCalls, shadowTriangles, gpuBytes)
                + " " + blockTextures.stats();
    }

    public void destroy() {
        ShadowCasters.unregister(this);
        World world = World.current();
        if (world != null) world.setMeshSink(null);
        for (int i = 0; i < chunkArray.size(); i++) {
            GpuChunk chunk = chunkArray.get(i);
            if (chunk.opaque != null) { chunk.opaque.vertexBuffer.destroy(); chunk.opaque.indexBuffer.destroy(); }
            if (chunk.transparent != null) { chunk.transparent.vertexBuffer.destroy(); chunk.transparent.indexBuffer.destroy(); }
        }
        chunks.clear();
        chunkArray.clear();
        for (Retired r : retired) r.buffer.destroy();
        retired.clear();
        cameraUbo.destroy();
        blockTextures.destroy();
        opaquePipeline.destroy(device);
        transparentPipeline.destroy(device);
        shadowPipeline.destroy(device);
        vkDestroyDescriptorPool(device, descriptorPool, null);
        vkDestroyDescriptorSetLayout(device, descriptorLayout, null);
    }

    private static long chunkKey(int x, int y, int z) {
        return (((long) x & 0x1FFFFFL) << 42) | (((long) y & 0x1FFFFFL) << 21) | ((long) z & 0x1FFFFFL);
    }

    private static final class GpuChunk {
        int cx, cy, cz;
        GpuData opaque, transparent;
    }

    private static final class GpuData {
        GpuBuffer vertexBuffer, indexBuffer;
        ChunkMesh.Part[] parts;
    }

    private static final class Draw {
        GpuChunk chunk;
        GpuData data;
        ChunkMesh.Part part;
        boolean transparent;
        float distanceSq;
    }

    private static final class Retired {
        final GpuBuffer buffer;
        final long frame;
        Retired(GpuBuffer buffer, long frame) { this.buffer = buffer; this.frame = frame; }
    }
}
