package vulkan;

import core.RenderSettings;
import org.joml.Matrix4f;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkPhysicalDevice;

import java.nio.ByteBuffer;

import static org.lwjgl.vulkan.VK10.*;

/** Translucent wave-disturbed water plane with reflection-probe sampling. */
public final class WaterPass {
    private static final int GRID = 96;

    public GraphicsPipeline pipeline;
    public Buffer vertexBuffer;
    public Buffer indexBuffer;
    public Buffer settingsUbo;
    public int indexCount;

    public void create(VkDevice device, VkPhysicalDevice physDevice,
                       long descSetLayout, long hdrRenderPass) {
        int verts = (GRID + 1) * (GRID + 1);
        int hostProps = VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT;

        vertexBuffer = Buffer.create(device, physDevice, (long) verts * 12,
                VK_BUFFER_USAGE_VERTEX_BUFFER_BIT, hostProps);
        indexBuffer = Buffer.create(device, physDevice, (long) GRID * GRID * 6 * 4,
                VK_BUFFER_USAGE_INDEX_BUFFER_BIT, hostProps);
        settingsUbo = Buffer.create(device, physDevice, 128,
                VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT, hostProps);

        try (MemoryStack stack = MemoryStack.stackPush()) {
            org.lwjgl.PointerBuffer pp = stack.mallocPointer(1);

            vkMapMemory(device, vertexBuffer.memory, 0, vertexBuffer.size, 0, pp);
            ByteBuffer vb = MemoryUtil.memByteBuffer(pp.get(0), (int) vertexBuffer.size);
            for (int z = 0; z <= GRID; z++) {
                for (int x = 0; x <= GRID; x++) {
                    // Relative puts advance by the element size (4 bytes), not by one byte.
                    vb.putFloat(x / (float) GRID - 0.5f);
                    vb.putFloat(0f);
                    vb.putFloat(z / (float) GRID - 0.5f);
                }
            }
            vkUnmapMemory(device, vertexBuffer.memory);

            vkMapMemory(device, indexBuffer.memory, 0, indexBuffer.size, 0, pp);
            ByteBuffer ib = MemoryUtil.memByteBuffer(pp.get(0), (int) indexBuffer.size);
            for (int z = 0; z < GRID; z++) {
                for (int x = 0; x < GRID; x++) {
                    int a = z * (GRID + 1) + x;
                    int b = a + 1;
                    int c = a + GRID + 1;
                    int d = c + 1;
                    ib.putInt(a).putInt(c).putInt(b);
                    ib.putInt(b).putInt(c).putInt(d);
                }
            }
            vkUnmapMemory(device, indexBuffer.memory);
        }
        indexCount = GRID * GRID * 6;

        pipeline = GraphicsPipeline.create(device, hdrRenderPass, descSetLayout,
                ShaderManager.loadSpv("shaders/water_vert.spv"),
                ShaderManager.loadSpv("shaders/water_frag.spv"),
                GraphicsPipeline.VertexFormat.WATER,
                true, false, true, VK_COMPARE_OP_LESS, VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST);
    }

    /** Writes the 128-byte WaterUBO: colour, waves, placement, params, mirror view-projection. */
    public void writeSettings(VkDevice device, RenderSettings.Water w, float time,
                              Matrix4f reflectionViewProj) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            org.lwjgl.PointerBuffer pp = stack.mallocPointer(1);
            vkMapMemory(device, settingsUbo.memory, 0, settingsUbo.size, 0, pp);
            ByteBuffer buf = MemoryUtil.memByteBuffer(pp.get(0), (int) settingsUbo.size);
            buf.putFloat(0, w.color[0]).putFloat(4, w.color[1])
                    .putFloat(8, w.color[2]).putFloat(12, w.opacity);
            buf.putFloat(16, w.amplitude).putFloat(20, w.frequency)
                    .putFloat(24, w.speed).putFloat(28, w.steepness);
            buf.putFloat(32, w.centerX).putFloat(36, w.level)
                    .putFloat(40, w.centerZ).putFloat(44, w.size);
            buf.putFloat(48, w.roughness).putFloat(52, w.specular)
                    // z: 0 = off, 1 = shaded mirror, 2 = raw mirror, 3 = UVs
                    .putFloat(56, w.planarReflection ? (w.reflectionDebug + 1) : 0f)
                    .putFloat(60, time);
            if (reflectionViewProj != null) reflectionViewProj.get(64, buf);
            else new Matrix4f().get(64, buf);
            vkUnmapMemory(device, settingsUbo.memory);
        }
    }

    public void destroy(VkDevice device) {
        if (pipeline != null) { pipeline.destroy(device); pipeline = null; }
        if (vertexBuffer != null) { vertexBuffer.destroy(device); vertexBuffer = null; }
        if (indexBuffer != null) { indexBuffer.destroy(device); indexBuffer = null; }
        if (settingsUbo != null) { settingsUbo.destroy(device); settingsUbo = null; }
    }
}
