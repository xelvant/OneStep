package onestep.internal.gpu;

import onestep.core.Log;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkBufferMemoryBarrier;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkPhysicalDevice;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

import static org.lwjgl.vulkan.VK10.*;

/**
 * Render-thread owner of the block texture arrays (albedo/normal/roughness) and
 * the material SSBO. Layer indices are assigned by {@link BlockTextureTable} on
 * worker threads; this class grows the arrays by doubling and re-uploads layers
 * through the staging ring. Retired images are kept for three frames.
 */
public final class BlockTextureArray {
    private static final int FORMAT = VK_FORMAT_R8G8B8A8_UNORM;
    private static final int RETIRE_FRAMES = 3;

    private final VkDevice device;
    private final VkPhysicalDevice physicalDevice;
    private final GpuAllocator allocator;
    private final StagingRing staging;
    private final BlockTextureTable table;
    private final int size;

    private ArrayTextureImage albedo, normal, roughness;
    private int capacity;
    private final GpuBuffer materialBuffer;
    private final ByteBuffer materialUpload;
    private final ByteBuffer normalPixels, roughnessPixels;
    private final int[] layerW, layerH;
    private final byte[] layerState; // 0 = none, 1 = uploaded
    private int lastMaterialVersion = -1;
    private int viewVersion;

    private final List<ArrayTextureImage[]> pendingOld = new ArrayList<>();
    private final List<Retired> retired = new ArrayList<>();

    public BlockTextureArray(VkDevice device, VkPhysicalDevice physicalDevice, GpuAllocator allocator,
                             StagingRing staging, BlockTextureTable table, int requestedSize) {
        this.device = device;
        this.physicalDevice = physicalDevice;
        this.allocator = allocator;
        this.staging = staging;
        this.table = table;
        this.size = Math.max(16, Math.min(2048, requestedSize));
        this.capacity = Math.max(16, nextPow2(Math.max(16, table.layerCount())));

        albedo = create(capacity, "m3b-albedo");
        normal = create(capacity, "m3b-normal");
        roughness = create(capacity, "m3b-roughness");
        int materialBytes = BlockTextureTable.MAX_MATERIALS * BlockTextureTable.MATERIAL_FLOATS * 4;
        materialBuffer = GpuBuffer.create(device, allocator, materialBytes,
                VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT,
                false, "m3b-material-ssbo");
        materialUpload = ByteBuffer.allocateDirect(materialBytes).order(ByteOrder.nativeOrder());
        normalPixels = solidPixels(size, (byte) 128, (byte) 128, (byte) 255, (byte) 255);
        roughnessPixels = solidPixels(size, (byte) 204, (byte) 204, (byte) 204, (byte) 255);
        layerW = new int[BlockTextureTable.MAX_LAYERS];
        layerH = new int[BlockTextureTable.MAX_LAYERS];
        layerState = new byte[BlockTextureTable.MAX_LAYERS];
        // Upload every layer in the array view, including reserved empty layers: sampling
        // an UNDEFINED subresource is invalid even when no block references that layer.
        uploadLayers(0, capacity);
    }

    private ArrayTextureImage create(int layers, String label) {
        return ArrayTextureImage.create(device, physicalDevice, allocator, size, layers, FORMAT, label);
    }

    private static ByteBuffer solidPixels(int size, byte r, byte g, byte b, byte a) {
        int bytes = size * size * 4;
        ByteBuffer px = ByteBuffer.allocate(Math.max(bytes, 4));
        while (px.hasRemaining()) px.put(r).put(g).put(b).put(a);
        px.flip();
        return px;
    }

    private static int nextPow2(int n) {
        int p = 1;
        while (p < n && p < 1 << 14) p <<= 1;
        return p;
    }

    /** Called from ChunkPass.tick once per frame; no blocking calls, no per-frame allocation. */
    public void tick(long frameSerial) {
        int needed = Math.min(BlockTextureTable.MAX_LAYERS, table.layerCount());
        if (needed > capacity) {
            int newCapacity = Math.min(BlockTextureTable.MAX_LAYERS, Math.max(needed, capacity * 2));
            ArrayTextureImage[] old = {albedo, normal, roughness};
            albedo = create(newCapacity, "m3b-albedo");
            normal = create(newCapacity, "m3b-normal");
            roughness = create(newCapacity, "m3b-roughness");
            capacity = newCapacity;
            // A doubled array has fresh images: force a re-upload of every live layer.
            java.util.Arrays.fill(layerState, (byte) 0);
            pendingOld.add(old);
            viewVersion++;
            Log.info("BlockTextureArray grew to %d layers (%d registered)", capacity, needed);
        }
        uploadLayers(0, capacity);
        if (lastMaterialVersion != table.version()) flushMaterials();
        for (int i = retired.size() - 1; i >= 0; i--) {
            Retired r = retired.get(i);
            if (frameSerial - r.frame >= RETIRE_FRAMES) {
                destroyAll(r.images);
                retired.remove(i);
            }
        }
    }

    private void uploadLayers(int from, int to) {
        for (int layer = from; layer < to; layer++) {
            ByteBuffer src = table.pixels(layer, size);
            if (src == null) continue;
            onestep.assets.Texture texture = table.texture(layer);
            int w = texture == null ? 0 : texture.width();
            int h = texture == null ? 0 : texture.height();
            byte loaded = texture != null && texture.loaded() ? (byte) 1 : 0;
            if (layerState[layer] == 1 && layerW[layer] == w && layerH[layer] == h
                    && (texture == null || loaded == 1)) continue;
            staging.uploadArrayLayer(albedo, layer, src.duplicate(), "m3b-albedo-" + layer);
            staging.uploadArrayLayer(normal, layer, normalPixels.duplicate(), "m3b-normal-" + layer);
            staging.uploadArrayLayer(roughness, layer, roughnessPixels.duplicate(), "m3b-rough-" + layer);
            layerState[layer] = 1;
            layerW[layer] = w;
            layerH[layer] = h;
        }
    }

    private void flushMaterials() {
        materialUpload.clear();
        int count = Math.min(table.materialCount(), BlockTextureTable.MAX_MATERIALS);
        for (int i = 0; i < count; i++) table.writeMaterial(i, materialUpload);
        materialUpload.flip();
        if (materialUpload.remaining() > 0) {
            staging.uploadBufferImmediate(materialBuffer.buffer, 0, materialUpload, "m3b-materials");
            shaderReadBarrier();
        }
        lastMaterialVersion = table.version();
    }

    private void shaderReadBarrier() {
        VkCommandBuffer cmd = FrameGpu.currentCommandBuffer();
        if (cmd == null) return;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkBufferMemoryBarrier.Buffer barrier = VkBufferMemoryBarrier.calloc(1, stack)
                    .sType(VK_STRUCTURE_TYPE_BUFFER_MEMORY_BARRIER)
                    .srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
                    .dstAccessMask(VK_ACCESS_SHADER_READ_BIT)
                    .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .buffer(materialBuffer.buffer).offset(0).size(materialBuffer.size);
            vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT,
                    VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, 0, null, barrier, null);
        }
    }

    /** Called by ChunkPass after a descriptor switch so old views are no longer in flight. */
    public void retirePending(long frameSerial) {
        if (pendingOld.isEmpty()) return;
        for (int i = pendingOld.size() - 1; i >= 0; i--) {
            ArrayTextureImage[] set = pendingOld.get(i);
            // A deferred staging upload still holds this image; keep it alive.
            if (staging.isQueued(set[0])) continue;
            retired.add(new Retired(set, frameSerial));
            pendingOld.remove(i);
        }
    }

    public long albedoView() { return albedo.view; }
    public long normalView() { return normal.view; }
    public long roughnessView() { return roughness.view; }
    public long materialBuffer() { return materialBuffer.buffer; }
    public long materialBytes() { return materialBuffer.size; }
    public int capacity() { return capacity; }
    public int viewVersion() { return viewVersion; }

    public String stats() {
        int liveSets = 1 + pendingOld.size() + retired.size();
        return "arrayLayers=" + table.layerCount() + "/" + capacity
                + " arrayImages=" + (liveSets * 3)
                + " arrayRetired=" + (retired.size() * 3)
                + " arrayMips=" + albedo.mipLevels
                + " materials=" + Math.min(table.materialCount(), BlockTextureTable.MAX_MATERIALS);
    }

    public void destroy() {
        destroyAll(new ArrayTextureImage[]{albedo, normal, roughness});
        albedo = normal = roughness = null;
        for (ArrayTextureImage[] set : pendingOld) destroyAll(set);
        pendingOld.clear();
        for (Retired r : retired) destroyAll(r.images);
        retired.clear();
        materialBuffer.destroy();
    }

    private static void destroyAll(ArrayTextureImage[] images) {
        if (images == null) return;
        for (ArrayTextureImage image : images) if (image != null) image.destroy();
    }

    private static final class Retired {
        final ArrayTextureImage[] images;
        final long frame;
        Retired(ArrayTextureImage[] images, long frame) { this.images = images; this.frame = frame; }
    }
}
