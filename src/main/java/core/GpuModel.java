package core;

import game.ecs.Model;
import game.ecs.ModelPart;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkQueue;
import vulkan.Buffer;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.List;

import static org.lwjgl.vulkan.VK10.VK_BUFFER_USAGE_INDEX_BUFFER_BIT;
import static org.lwjgl.vulkan.VK10.VK_BUFFER_USAGE_TRANSFER_DST_BIT;
import static org.lwjgl.vulkan.VK10.VK_BUFFER_USAGE_VERTEX_BUFFER_BIT;
import static org.lwjgl.vulkan.VK10.VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT;

/** One drawable asset: a single vertex/index buffer pair shared by all its entities. */
public final class GpuModel {
    public final String id;
    public Buffer vertexBuffer;
    public Buffer indexBuffer;
    public int indexCount;
    /** Filled by Renderer each frame for instanced drawing. */
    public int instanceBase;
    public int instanceCount;
    /** True when any material slot uses alpha blending; drawn in the sorted transparent pass. */
    public boolean transparent;

    private GpuModel(String id) {
        this.id = id;
    }

    public static GpuModel fromMesh(VkDevice device, VkPhysicalDevice phys, long pool, VkQueue queue,
                                    String id, Mesh mesh) {
        GpuModel m = new GpuModel(id);
        m.upload(device, phys, pool, queue, mesh.vertices, mesh.indices);
        return m;
    }

    /** Uploads an already-flattened mesh, optionally remapping per-vertex material slots. */
    public static GpuModel fromArrays(VkDevice device, VkPhysicalDevice phys, long pool, VkQueue queue,
                                      String id, float[] vertices, int[] indices, int[] materialRemap) {
        if (materialRemap != null && materialRemap.length > 0) {
            vertices = vertices.clone();
            for (int i = Mesh.FLOATS_PER_VERTEX - 1; i < vertices.length; i += Mesh.FLOATS_PER_VERTEX) {
                int local = Math.max(0, Math.min(materialRemap.length - 1, (int) vertices[i]));
                vertices[i] = materialRemap[local];
            }
        }
        GpuModel m = new GpuModel(id);
        m.upload(device, phys, pool, queue, vertices, indices);
        return m;
    }

    /**
     * Uploads imported geometry held in direct buffers. No heap copy is made; the
     * buffers are consumed in place and freed by the caller once this returns.
     */
    public static GpuModel fromBuffers(VkDevice device, VkPhysicalDevice phys, long pool, VkQueue queue,
                                       String id, FloatBuffer vertices, IntBuffer indices, int[] materialRemap) {
        vertices.position(0);
        indices.position(0);
        if (materialRemap != null && materialRemap.length > 0) {
            int count = vertices.remaining() / Mesh.FLOATS_PER_VERTEX;
            for (int i = 0; i < count; i++) {
                int slotOffset = i * Mesh.FLOATS_PER_VERTEX + (Mesh.FLOATS_PER_VERTEX - 1);
                int local = Math.max(0, Math.min(materialRemap.length - 1, (int) vertices.get(slotOffset)));
                vertices.put(slotOffset, materialRemap[local]);
            }
        }
        GpuModel m = new GpuModel(id);
        m.uploadDirect(device, phys, pool, queue, vertices, indices);
        return m;
    }

    /** Combines all BlockBench parts into one mesh; remaps texture variables to material slots. */
    public static GpuModel fromModel(VkDevice device, VkPhysicalDevice phys, long pool, VkQueue queue,
                                     String id, Model model, int[] varToSlot) {
        List<Float> vertices = new ArrayList<>();
        List<Integer> indices = new ArrayList<>();
        for (ModelPart part : model.parts) {
            if (part.vertices == null || part.indices == null) continue;
            int base = vertices.size() / Mesh.FLOATS_PER_VERTEX;
            int var = Math.max(0, part.materialIndex);
            int slot = var < varToSlot.length ? varToSlot[var] : 0;
            for (int i = 0; i < part.vertices.length; i++) {
                vertices.add((i % Mesh.FLOATS_PER_VERTEX == Mesh.FLOATS_PER_VERTEX - 1)
                        ? (float) slot : part.vertices[i]);
            }
            for (int idx : part.indices) indices.add(base + idx);
        }
        float[] v = new float[vertices.size()];
        int[] idx = new int[indices.size()];
        for (int i = 0; i < v.length; i++) v[i] = vertices.get(i);
        for (int i = 0; i < idx.length; i++) idx[i] = indices.get(i);

        GpuModel m = new GpuModel(id);
        m.upload(device, phys, pool, queue, v, idx);
        return m;
    }

    private void upload(VkDevice device, VkPhysicalDevice phys, long pool, VkQueue queue,
                        float[] vertices, int[] indices) {
        this.indexCount = indices.length;
        ByteBuffer vb = MemoryUtil.memAlloc(vertices.length * Float.BYTES);
        vb.asFloatBuffer().put(vertices);
        vb.position(0).limit(vertices.length * Float.BYTES);
        vertexBuffer = Buffer.create(device, phys, vb.remaining(),
                VK_BUFFER_USAGE_VERTEX_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT,
                VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);
        Buffer.upload(device, phys, pool, queue, vertexBuffer, vb);
        MemoryUtil.memFree(vb);

        ByteBuffer ib = MemoryUtil.memAlloc(indices.length * Integer.BYTES);
        ib.asIntBuffer().put(indices);
        ib.position(0).limit(indices.length * Integer.BYTES);
        indexBuffer = Buffer.create(device, phys, ib.remaining(),
                VK_BUFFER_USAGE_INDEX_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT,
                VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);
        Buffer.upload(device, phys, pool, queue, indexBuffer, ib);
        MemoryUtil.memFree(ib);
    }

    private void uploadDirect(VkDevice device, VkPhysicalDevice phys, long pool, VkQueue queue,
                              FloatBuffer vertices, IntBuffer indices) {
        this.indexCount = indices.remaining();

        int vertexBytes = vertices.remaining() * Float.BYTES;
        ByteBuffer vb = MemoryUtil.memByteBuffer(MemoryUtil.memAddress(vertices), vertexBytes);
        vertexBuffer = Buffer.create(device, phys, vertexBytes,
                VK_BUFFER_USAGE_VERTEX_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT,
                VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);
        Buffer.upload(device, phys, pool, queue, vertexBuffer, vb);

        int indexBytes = indices.remaining() * Integer.BYTES;
        ByteBuffer ib = MemoryUtil.memByteBuffer(MemoryUtil.memAddress(indices), indexBytes);
        indexBuffer = Buffer.create(device, phys, indexBytes,
                VK_BUFFER_USAGE_INDEX_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT,
                VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);
        Buffer.upload(device, phys, pool, queue, indexBuffer, ib);
    }

    public void destroy(VkDevice device) {
        if (vertexBuffer != null) vertexBuffer.destroy(device);
        if (indexBuffer != null) indexBuffer.destroy(device);
    }
}
