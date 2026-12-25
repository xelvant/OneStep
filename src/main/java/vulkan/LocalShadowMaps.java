package vulkan;

import game.ecs.LightEntity;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.*;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import java.util.List;

import static org.lwjgl.vulkan.VK10.*;

/**
 * Shadow resources for local lights.
 *
 * <p>Spotlights use one layer in a 2D depth array; point lights use one cube in a
 * cube-array depth image. Each shadow-casting light owns a 256-byte UBO slice so
 * all light matrices can be uploaded before command recording and then bound by
 * swapping descriptor sets between render passes.</p>
 */
public final class LocalShadowMaps {
    public static final int MAX_POINT = 8;
    public static final int MAX_SPOT = 16;
    public static final int POINT_SIZE = 512;
    public static final int SPOT_SIZE = 1024;

    private static final int UBO_SLICE = 256;
    private static final int TOTAL_PASSES = MAX_SPOT + MAX_POINT * 6;

    public long spotImage;
    public long spotMemory;
    public long spotArrayView;
    public long spotSampler;
    public final long[] spotLayerViews = new long[MAX_SPOT];
    public final long[] spotFramebuffers = new long[MAX_SPOT];
    public final DescriptorSet[] spotSets = new DescriptorSet[MAX_SPOT];

    public long pointImage;
    public long pointMemory;
    public long pointCubeArrayView;
    public long pointSampler;
    /** Indexed as [light][face], 0..5 = +X,-X,+Y,-Y,+Z,-Z. */
    public final long[][] pointFaceViews = new long[MAX_POINT][6];
    public final long[][] pointFramebuffers = new long[MAX_POINT][6];
    public final DescriptorSet[][] pointSets = new DescriptorSet[MAX_POINT][6];

    public Buffer matrixUbo;
    public DescriptorSetsLayout descLayout;
    public long descPool;

    /** Last uploaded view-projection matrices, reused when packing light data. */
    public final Matrix4f[] spotMatrices = new Matrix4f[MAX_SPOT];
    public final Matrix4f[][] pointFaceMatrices = new Matrix4f[MAX_POINT][6];

    private static final Vector3f[] POINT_DIRS = {
            new Vector3f(1, 0, 0), new Vector3f(-1, 0, 0),
            new Vector3f(0, 1, 0), new Vector3f(0, -1, 0),
            new Vector3f(0, 0, 1), new Vector3f(0, 0, -1)
    };
    // Cube faces are sampled with the cube-map convention, not a human upright
    // camera. These are the standard GL cube up vectors; combined with the
    // unflipped point projection they make clip XY match (sc, tc) per face.
    private static final Vector3f[] POINT_UPS = {
            new Vector3f(0, -1, 0), new Vector3f(0, -1, 0),
            new Vector3f(0, 0, 1), new Vector3f(0, 0, -1),
            new Vector3f(0, -1, 0), new Vector3f(0, -1, 0)
    };

    private final Vector3f scratchEye = new Vector3f();
    private final Vector3f scratchDir = new Vector3f();
    private final Vector3f scratchTarget = new Vector3f();
    private final Vector3f scratchUp = new Vector3f();
    private final Matrix4f scratchView = new Matrix4f();
    private final Matrix4f scratchProj = new Matrix4f();

    private static final class ImageRes {
        long image;
        long memory;
    }

    public void create(VkDevice device, VkPhysicalDevice physDevice,
                       long depthRenderPass, Buffer instanceSsbo,
                       long commandPool, VkQueue queue) {
        matrixUbo = Buffer.create(device, physDevice, (long) UBO_SLICE * TOTAL_PASSES,
                VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT,
                VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT);

        descLayout = DescriptorSetsLayout.create(device,
                new int[]{VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER},
                new int[]{VK_SHADER_STAGE_VERTEX_BIT, VK_SHADER_STAGE_VERTEX_BIT});
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorPoolSize.Buffer sizes = VkDescriptorPoolSize.calloc(2, stack);
            sizes.get(0).type(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).descriptorCount(TOTAL_PASSES);
            sizes.get(1).type(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).descriptorCount(TOTAL_PASSES);
            VkDescriptorPoolCreateInfo poolInfo = VkDescriptorPoolCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO)
                    .pPoolSizes(sizes).maxSets(TOTAL_PASSES);
            LongBuffer pPool = stack.mallocLong(1);
            if (vkCreateDescriptorPool(device, poolInfo, null, pPool) != VK_SUCCESS) {
                throw new RuntimeException("Failed to create local shadow descriptor pool");
            }
            descPool = pPool.get(0);
        }

        for (int i = 0; i < MAX_SPOT; i++) {
            spotSets[i] = DescriptorSet.allocate(device, descPool, descLayout.layout);
            writeSet(device, spotSets[i], i, instanceSsbo);
        }
        for (int p = 0; p < MAX_POINT; p++) {
            for (int f = 0; f < 6; f++) {
                int slot = MAX_SPOT + p * 6 + f;
                pointSets[p][f] = DescriptorSet.allocate(device, descPool, descLayout.layout);
                writeSet(device, pointSets[p][f], slot, instanceSsbo);
            }
        }

        // ------------------------------------------------------------------ spots
        ImageRes spot = createDepthImage(device, physDevice, SPOT_SIZE, MAX_SPOT, false);
        spotImage = spot.image;
        spotMemory = spot.memory;
        spotArrayView = createArrayView(device, spotImage, VK_IMAGE_VIEW_TYPE_2D_ARRAY, MAX_SPOT);
        for (int i = 0; i < MAX_SPOT; i++) {
            spotLayerViews[i] = createLayerView(device, spotImage, i);
            spotFramebuffers[i] = createFramebuffer(device, depthRenderPass, spotLayerViews[i], SPOT_SIZE);
        }
        spotSampler = createComparisonSampler(device);

        // ----------------------------------------------------------------- points
        ImageRes point = createDepthImage(device, physDevice, POINT_SIZE, MAX_POINT * 6, true);
        pointImage = point.image;
        pointMemory = point.memory;
        pointCubeArrayView = createArrayView(device, pointImage, VK_IMAGE_VIEW_TYPE_CUBE_ARRAY,
                MAX_POINT * 6);
        for (int p = 0; p < MAX_POINT; p++) {
            for (int f = 0; f < 6; f++) {
                int layer = p * 6 + f;
                pointFaceViews[p][f] = createLayerView(device, pointImage, layer);
                pointFramebuffers[p][f] = createFramebuffer(device, depthRenderPass,
                        pointFaceViews[p][f], POINT_SIZE);
            }
        }
        pointSampler = createComparisonSampler(device);

        // Matrices are reused every frame; no per-frame Matrix4f allocation.
        for (int i = 0; i < MAX_SPOT; i++) spotMatrices[i] = new Matrix4f();
        for (int p = 0; p < MAX_POINT; p++) {
            for (int f = 0; f < 6; f++) pointFaceMatrices[p][f] = new Matrix4f();
        }

        // Every layer covered by a sampled image view must start in shader-read
        // layout. Layers we do not render this frame stay in that layout; active
        // layers are transitioned by their render pass and return to it.
        transitionToShaderReadOnly(device, commandPool, queue, spotImage, MAX_SPOT);
        transitionToShaderReadOnly(device, commandPool, queue, pointImage, MAX_POINT * 6);
    }

    private static void transitionToShaderReadOnly(VkDevice device, long commandPool, VkQueue queue,
                                                   long image, int layers) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkCommandBufferAllocateInfo alloc = VkCommandBufferAllocateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO)
                    .commandPool(commandPool).level(VK_COMMAND_BUFFER_LEVEL_PRIMARY)
                    .commandBufferCount(1);
            org.lwjgl.PointerBuffer pCmd = stack.mallocPointer(1);
            if (vkAllocateCommandBuffers(device, alloc, pCmd) != VK_SUCCESS) {
                throw new RuntimeException("Failed to allocate shadow layout command buffer");
            }
            VkCommandBuffer cmd = new VkCommandBuffer(pCmd.get(0), device);
            VkCommandBufferBeginInfo begin = VkCommandBufferBeginInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO)
                    .flags(VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT);
            vkBeginCommandBuffer(cmd, begin);

            VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER)
                    .srcAccessMask(0).dstAccessMask(VK_ACCESS_SHADER_READ_BIT)
                    .oldLayout(VK_IMAGE_LAYOUT_UNDEFINED)
                    .newLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
                    .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .image(image)
                    .subresourceRange(r -> r.aspectMask(VK_IMAGE_ASPECT_DEPTH_BIT)
                            .baseMipLevel(0).levelCount(1)
                            .baseArrayLayer(0).layerCount(layers));
            vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,
                    VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, 0, null, null, barrier);
            vkEndCommandBuffer(cmd);

            VkSubmitInfo submit = VkSubmitInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_SUBMIT_INFO)
                    .pCommandBuffers(stack.pointers(cmd.address()));
            if (vkQueueSubmit(queue, submit, VK_NULL_HANDLE) != VK_SUCCESS) {
                throw new RuntimeException("Failed to submit shadow layout transition");
            }
            vkQueueWaitIdle(queue);
            org.lwjgl.PointerBuffer pFree = stack.mallocPointer(1);
            pFree.put(0, cmd.address());
            vkFreeCommandBuffers(device, commandPool, pFree);
        }
    }

    private void writeSet(VkDevice device, DescriptorSet set, int slot, Buffer instanceSsbo) {
        long offset = (long) slot * UBO_SLICE;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorBufferInfo.Buffer ubo = VkDescriptorBufferInfo.calloc(1, stack)
                    .buffer(matrixUbo.buffer).offset(offset).range(64);
            VkDescriptorBufferInfo.Buffer ssbo = VkDescriptorBufferInfo.calloc(1, stack)
                    .buffer(instanceSsbo.buffer).offset(0).range(instanceSsbo.size);
            VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(2, stack);
            writes.get(0).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(set.set)
                    .dstBinding(0).descriptorCount(1)
                    .descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).pBufferInfo(ubo);
            writes.get(1).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(set.set)
                    .dstBinding(1).descriptorCount(1)
                    .descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).pBufferInfo(ssbo);
            vkUpdateDescriptorSets(device, writes, null);
        }
    }

    /** Uploads every active light view-projection matrix into its own UBO slice. */
    public void updateMatrices(VkDevice device, List<LightEntity> points, List<LightEntity> spots) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            org.lwjgl.PointerBuffer pp = stack.mallocPointer(1);
            vkMapMemory(device, matrixUbo.memory, 0, matrixUbo.size, 0, pp);
            ByteBuffer buf = MemoryUtil.memByteBuffer(pp.get(0), (int) matrixUbo.size);
            MemoryUtil.memSet(MemoryUtil.memAddress(buf), 0, (int) matrixUbo.size);

            int spotSlot = 0;
            for (LightEntity light : spots) {
                if (!light.enabled || spotSlot >= MAX_SPOT) continue;
                Matrix4f vp = spotMatrices[spotSlot];
                spotMatrix(light, vp);
                vp.get(spotSlot * UBO_SLICE, buf);
                spotSlot++;
            }

            int pointSlot = 0;
            for (LightEntity light : points) {
                if (!light.enabled || pointSlot >= MAX_POINT) continue;
                for (int f = 0; f < 6; f++) {
                    Matrix4f vp = pointFaceMatrices[pointSlot][f];
                    pointFaceMatrix(light.position.x, light.position.y, light.position.z,
                            light.radius, f, vp);
                    vp.get((MAX_SPOT + pointSlot * 6 + f) * UBO_SLICE, buf);
                }
                pointSlot++;
            }

            vkUnmapMemory(device, matrixUbo.memory);
        }
    }

    private void spotMatrix(LightEntity light, Matrix4f out) {
        scratchEye.set(light.position.x, light.position.y, light.position.z);
        scratchDir.set(light.direction.x, light.direction.y, light.direction.z);
        if (scratchDir.lengthSquared() < 1e-6f) scratchDir.set(0f, -1f, 0f);
        scratchDir.normalize();
        scratchTarget.set(scratchEye).add(scratchDir.mul(Math.max(1f, light.radius)));
        scratchUp.set(Math.abs(scratchDir.y) > 0.95f ? 1f : 0f,
                Math.abs(scratchDir.y) > 0.95f ? 0f : 1f, 0f);
        float halfAngle = (float) Math.acos(Math.max(-1f, Math.min(1f, light.coneCos)));
        float fov = Math.max(0.15f, Math.min(3.0f, halfAngle * 2.0f));
        scratchView.setLookAt(scratchEye, scratchTarget, scratchUp);
        scratchProj.setPerspective(fov, 1f, 0.1f, Math.max(1f, light.radius), true);
        out.set(scratchProj).scale(1f, -1f, 1f).mul(scratchView);
    }

    /** Writes one cube face matrix. Package-visible for the projection convention test. */
    void pointFaceMatrix(float x, float y, float z, float radius, int face, Matrix4f out) {
        scratchEye.set(x, y, z);
        scratchDir.set(POINT_DIRS[face]);
        scratchUp.set(POINT_UPS[face]);
        scratchTarget.set(scratchEye).add(scratchDir);
        scratchView.setLookAt(scratchEye, scratchTarget, scratchUp);
        scratchProj.setPerspective((float) Math.toRadians(90f), 1f,
                0.1f, Math.max(1f, radius), true);
        // No Y flip: cube faces use the cube-map (sc, tc) orientation. Flipping
        // world-up here mirrors shadows across every face and makes them track
        // the light backwards.
        out.set(scratchProj).mul(scratchView);
    }

    private static ImageRes createDepthImage(VkDevice device, VkPhysicalDevice phys,
                                             int size, int layers, boolean cubeCompatible) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageCreateInfo info = VkImageCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO)
                    .imageType(VK_IMAGE_TYPE_2D)
                    .extent(e -> e.width(size).height(size).depth(1))
                    .mipLevels(1).arrayLayers(layers)
                    .format(VK_FORMAT_D32_SFLOAT)
                    .tiling(VK_IMAGE_TILING_OPTIMAL)
                    .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED)
                    .usage(VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT)
                    .samples(VK_SAMPLE_COUNT_1_BIT)
                    .sharingMode(VK_SHARING_MODE_EXCLUSIVE);
            if (cubeCompatible) info.flags(VK_IMAGE_CREATE_CUBE_COMPATIBLE_BIT);
            LongBuffer pImage = stack.mallocLong(1);
            if (vkCreateImage(device, info, null, pImage) != VK_SUCCESS) {
                throw new RuntimeException("Failed to create local shadow image");
            }
            ImageRes res = new ImageRes();
            res.image = pImage.get(0);

            VkMemoryRequirements req = VkMemoryRequirements.malloc(stack);
            vkGetImageMemoryRequirements(device, res.image, req);
            VkMemoryAllocateInfo alloc = VkMemoryAllocateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO)
                    .allocationSize(req.size())
                    .memoryTypeIndex(Buffer.findMemoryType(phys, req.memoryTypeBits(),
                            VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT));
            LongBuffer pMem = stack.mallocLong(1);
            if (vkAllocateMemory(device, alloc, null, pMem) != VK_SUCCESS) {
                throw new RuntimeException("Failed to allocate local shadow image memory");
            }
            res.memory = pMem.get(0);
            vkBindImageMemory(device, res.image, res.memory, 0);
            return res;
        }
    }

    private static long createLayerView(VkDevice device, long image, int layer) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageViewCreateInfo info = VkImageViewCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO)
                    .image(image).viewType(VK_IMAGE_VIEW_TYPE_2D)
                    .format(VK_FORMAT_D32_SFLOAT)
                    .subresourceRange(r -> r.aspectMask(VK_IMAGE_ASPECT_DEPTH_BIT)
                            .baseMipLevel(0).levelCount(1)
                            .baseArrayLayer(layer).layerCount(1));
            LongBuffer pView = stack.mallocLong(1);
            if (vkCreateImageView(device, info, null, pView) != VK_SUCCESS) {
                throw new RuntimeException("Failed to create shadow layer view");
            }
            return pView.get(0);
        }
    }

    private static long createArrayView(VkDevice device, long image, int viewType, int layers) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageViewCreateInfo info = VkImageViewCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO)
                    .image(image).viewType(viewType)
                    .format(VK_FORMAT_D32_SFLOAT)
                    .subresourceRange(r -> r.aspectMask(VK_IMAGE_ASPECT_DEPTH_BIT)
                            .baseMipLevel(0).levelCount(1)
                            .baseArrayLayer(0).layerCount(layers));
            LongBuffer pView = stack.mallocLong(1);
            if (vkCreateImageView(device, info, null, pView) != VK_SUCCESS) {
                throw new RuntimeException("Failed to create shadow array view");
            }
            return pView.get(0);
        }
    }

    private static long createFramebuffer(VkDevice device, long renderPass, long view, int size) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer attachments = stack.longs(view);
            VkFramebufferCreateInfo info = VkFramebufferCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_FRAMEBUFFER_CREATE_INFO)
                    .renderPass(renderPass)
                    .pAttachments(attachments).width(size).height(size).layers(1);
            LongBuffer pFb = stack.mallocLong(1);
            if (vkCreateFramebuffer(device, info, null, pFb) != VK_SUCCESS) {
                throw new RuntimeException("Failed to create local shadow framebuffer");
            }
            return pFb.get(0);
        }
    }

    private static long createComparisonSampler(VkDevice device) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkSamplerCreateInfo info = VkSamplerCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO)
                    .magFilter(VK_FILTER_LINEAR).minFilter(VK_FILTER_LINEAR)
                    .addressModeU(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .addressModeV(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .addressModeW(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .anisotropyEnable(false).maxAnisotropy(1f)
                    .borderColor(VK_BORDER_COLOR_FLOAT_OPAQUE_WHITE)
                    .unnormalizedCoordinates(false)
                    .compareEnable(true).compareOp(VK_COMPARE_OP_LESS)
                    .mipmapMode(VK_SAMPLER_MIPMAP_MODE_LINEAR)
                    .mipLodBias(0f).minLod(0f).maxLod(0f);
            LongBuffer pSampler = stack.mallocLong(1);
            if (vkCreateSampler(device, info, null, pSampler) != VK_SUCCESS) {
                throw new RuntimeException("Failed to create shadow comparison sampler");
            }
            return pSampler.get(0);
        }
    }

    public void destroy(VkDevice device) {
        if (matrixUbo != null) { matrixUbo.destroy(device); matrixUbo = null; }
        for (int i = 0; i < MAX_SPOT; i++) {
            if (spotFramebuffers[i] != 0) { vkDestroyFramebuffer(device, spotFramebuffers[i], null); spotFramebuffers[i] = 0; }
            if (spotLayerViews[i] != 0) { vkDestroyImageView(device, spotLayerViews[i], null); spotLayerViews[i] = 0; }
        }
        for (int p = 0; p < MAX_POINT; p++) {
            for (int f = 0; f < 6; f++) {
                if (pointFramebuffers[p][f] != 0) { vkDestroyFramebuffer(device, pointFramebuffers[p][f], null); pointFramebuffers[p][f] = 0; }
                if (pointFaceViews[p][f] != 0) { vkDestroyImageView(device, pointFaceViews[p][f], null); pointFaceViews[p][f] = 0; }
            }
        }
        if (spotSampler != 0) { vkDestroySampler(device, spotSampler, null); spotSampler = 0; }
        if (pointSampler != 0) { vkDestroySampler(device, pointSampler, null); pointSampler = 0; }
        if (spotArrayView != 0) { vkDestroyImageView(device, spotArrayView, null); spotArrayView = 0; }
        if (pointCubeArrayView != 0) { vkDestroyImageView(device, pointCubeArrayView, null); pointCubeArrayView = 0; }
        if (spotImage != 0) { vkDestroyImage(device, spotImage, null); spotImage = 0; }
        if (spotMemory != 0) { vkFreeMemory(device, spotMemory, null); spotMemory = 0; }
        if (pointImage != 0) { vkDestroyImage(device, pointImage, null); pointImage = 0; }
        if (pointMemory != 0) { vkFreeMemory(device, pointMemory, null); pointMemory = 0; }
        if (descPool != 0) { vkDestroyDescriptorPool(device, descPool, null); descPool = 0; }
        if (descLayout != null) { descLayout.destroy(device); descLayout = null; }
    }
}
