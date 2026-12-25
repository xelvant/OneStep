package onestep.internal.shader;

import core.Renderer;
import onestep.core.Log;
import onestep.math.Color;
import onestep.shader.PostChain;
import onestep.shader.Shader;
import org.joml.Vector2f;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkAttachmentDescription;
import org.lwjgl.vulkan.VkAttachmentReference;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDescriptorBufferInfo;
import org.lwjgl.vulkan.VkDescriptorImageInfo;
import org.lwjgl.vulkan.VkDescriptorPoolCreateInfo;
import org.lwjgl.vulkan.VkDescriptorPoolSize;
import org.lwjgl.vulkan.VkDescriptorSetLayoutBinding;
import org.lwjgl.vulkan.VkDescriptorSetLayoutCreateInfo;
import org.lwjgl.vulkan.VkFramebufferCreateInfo;
import org.lwjgl.vulkan.VkRenderPassCreateInfo;
import org.lwjgl.vulkan.VkSamplerCreateInfo;
import org.lwjgl.vulkan.VkSubpassDependency;
import org.lwjgl.vulkan.VkSubpassDescription;
import org.lwjgl.vulkan.VkWriteDescriptorSet;
import vulkan.Buffer;
import vulkan.DescriptorSet;
import vulkan.DescriptorSetsLayout;
import vulkan.GraphicsPipeline;
import vulkan.ImageBarrier;
import vulkan.RenderTarget;
import vulkan.ShaderManager;
import vulkan.VulkanContext;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.lwjgl.vulkan.VK10.*;

/**
 * Executes an {@link PostChain} of custom fragment shaders between the scene's
 * temporal passes and the final composite. All Vulkan work is internal; the
 * public shader API only sees {@code Shader} and {@code PostChain} values.
 *
 * <p>Set 0 carries colour/depth samplers and frame uniforms (binding 18); the
 * dynamic M5 parameter UBO is bound as set 1 binding 0 using the layout and
 * descriptor set supplied by {@link Renderer}. Pipelines are compiled on a
 * daemon executor, so a new effect never blocks the render thread. Until a
 * pipeline is ready the chain is skipped, which is a legal pass-through.</p>
 */
public final class PostChainRuntime {
    private static final int TARGET_FORMAT = VK_FORMAT_R16G16B16A16_SFLOAT;
    private static final int MAX_STAGES = 16;
    private static final int FRAME_UNIFORM_BINDING = 18;

    private final VulkanContext ctx;
    private final ExecutorService pipelineExecutor;
    private final ByteBuffer fullscreenVertexSpv;
    private final Map<String, Stage> stages = new LinkedHashMap<>();
    private final RenderTarget[] targets = new RenderTarget[2];
    private final long[] framebuffers = new long[2];
    private final List<DescriptorSet> sceneSets = new ArrayList<>();
    private final AtomicBoolean destroyed = new AtomicBoolean();

    private DescriptorSetsLayout sceneLayout;
    private DescriptorSet paramSet;
    private long paramLayoutHandle;
    private long sceneDescPool;
    private long sampler;
    private long renderPass;
    private int width, height;
    private int currentOutput = -1;
    private boolean descriptorsDirty = true;
    private long cachedSourceView = -1L;
    private long cachedDepthView = -1L;

    public PostChainRuntime(VulkanContext ctx) {
        this.ctx = ctx;
        this.pipelineExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "m5-post-pipeline");
            t.setDaemon(true);
            return t;
        });
        this.fullscreenVertexSpv = ShaderManager.loadSpv("shaders/composite_vert.spv");
    }

    /** Creates size-dependent ping-pong targets and the shared pass resources. */
    public void create(int w, int h) {
        if (destroyed.get()) return;
        this.width = Math.max(1, w);
        this.height = Math.max(1, h);
        createRenderPass();
        createSampler();
        createSceneLayout();
        createDescriptorPool();
        createTargets();
        descriptorsDirty = true;
        currentOutput = -1;
    }

    /** Reallocates only the ping-pong images; pipelines survive resize. */
    public void resize(int w, int h) {
        if (destroyed.get() || renderPass == 0) return;
        int nw = Math.max(1, w), nh = Math.max(1, h);
        if (nw == width && nh == height) return;
        destroyTargets();
        width = nw;
        height = nh;
        createTargets();
        descriptorsDirty = true;
        currentOutput = -1;
    }

    /** Returns true when every active stage has a usable pipeline on this frame. */
    public boolean ready(List<PostChain.Entry> entries) {
        if (destroyed.get() || renderPass == 0 || paramSet == null
                || entries == null || entries.isEmpty()) return false;
        ensureStages(entries);
        return resolvePipelines(entries);
    }

    /** Records the chain into {@code cmd}. Safe no-op when a pipeline is still compiling. */
    public void record(VkCommandBuffer cmd, List<PostChain.Entry> entries,
                       long sourceView, long depthView,
                       Buffer frameUbo, ByteBuffer m5ParamMapped,
                       int paramSlotCount, int paramSlotStride,
                       int frameNumber) {
        if (!ready(entries)) return;
        try {
            if (descriptorsDirty || cachedSourceView != sourceView || cachedDepthView != depthView) {
                updateSceneDescriptors(sourceView, depthView, frameUbo);
                descriptorsDirty = false;
                cachedSourceView = sourceView;
                cachedDepthView = depthView;
            }
            int slot = Math.floorMod(frameNumber, Math.max(1, paramSlotCount));
            for (int i = 0; i < entries.size(); i++) {
                Stage stage = stages.get(stageKey(entries.get(i).shader()));
                if (stage == null || stage.pipeline == null) return;
                writeParams(stage, m5ParamMapped, slot, paramSlotStride);

                int destination = i & 1;
                ctx.beginRenderPass(cmd, renderPass, framebuffers[destination],
                        width, height, 0f, 0f, 0f, false);
                vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, stage.pipeline.pipeline);
                try (MemoryStack stack = MemoryStack.stackPush()) {
                    long[] set0 = {sceneSets.get(i).set};
                    long[] set1 = {paramSet.set};
                    vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS,
                            stage.pipeline.layout, 0, stack.longs(set0), null);
                    vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS,
                            stage.pipeline.layout, 1, stack.longs(set1),
                            stack.ints(slot * paramSlotStride));
                }
                vkCmdDraw(cmd, 3, 1, 0, 0);
                vkCmdEndRenderPass(cmd);
                currentOutput = destination;
            }
        } catch (Throwable t) {
            // Rendering must never fail because a custom post shader is broken.
            Log.error("[M5] post-chain record failed: %s", t.getMessage());
            currentOutput = -1;
        }
    }

    /** Image view the composite pass should sample; 0 means "use the scene HDR view". */
    public long outputView() {
        if (destroyed.get() || currentOutput < 0 || currentOutput > 1) return 0L;
        return targets[currentOutput] == null ? 0L : targets[currentOutput].imageView;
    }

    /** Invalidates cached descriptor writes after a chain or source change. */
    public void invalidate() {
        descriptorsDirty = true;
        cachedSourceView = -1L;
        cachedDepthView = -1L;
    }

    public void destroy() {
        if (!destroyed.compareAndSet(false, true)) return;
        pipelineExecutor.shutdownNow();
        try {
            if (!pipelineExecutor.awaitTermination(2L, TimeUnit.SECONDS)) {
                Log.warn("[M5] post-chain pipeline worker did not stop in time");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        for (Stage stage : stages.values()) {
            if (stage.pipeline != null) stage.pipeline.destroy(ctx.device);
            stage.pipeline = null;
        }
        stages.clear();
        if (sceneDescPool != 0) vkDestroyDescriptorPool(ctx.device, sceneDescPool, null);
        sceneDescPool = 0;
        sceneSets.clear();
        // paramSet belongs to Renderer's m5ParamPool; never free it here.
        paramSet = null;
        if (sceneLayout != null) sceneLayout.destroy(ctx.device);
        sceneLayout = null;
        if (sampler != 0) vkDestroySampler(ctx.device, sampler, null);
        sampler = 0;
        destroyTargets();
        if (renderPass != 0) vkDestroyRenderPass(ctx.device, renderPass, null);
        renderPass = 0;
        currentOutput = -1;
    }

    // ------------------------------------------------------------ resource setup

    private void createRenderPass() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkAttachmentDescription.Buffer attachments = VkAttachmentDescription.calloc(1, stack);
            attachments.get(0)
                    .format(TARGET_FORMAT)
                    .samples(VK_SAMPLE_COUNT_1_BIT)
                    .loadOp(VK_ATTACHMENT_LOAD_OP_CLEAR)
                    .storeOp(VK_ATTACHMENT_STORE_OP_STORE)
                    .stencilLoadOp(VK_ATTACHMENT_LOAD_OP_DONT_CARE)
                    .stencilStoreOp(VK_ATTACHMENT_STORE_OP_DONT_CARE)
                    .initialLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
                    .finalLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);

            VkAttachmentReference.Buffer colorRefs = VkAttachmentReference.calloc(1, stack);
            colorRefs.get(0).attachment(0).layout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);

            VkSubpassDescription.Buffer subpasses = VkSubpassDescription.calloc(1, stack);
            subpasses.get(0).pipelineBindPoint(VK_PIPELINE_BIND_POINT_GRAPHICS)
                    .colorAttachmentCount(1).pColorAttachments(colorRefs);

            VkSubpassDependency.Buffer deps = VkSubpassDependency.calloc(2, stack);
            deps.get(0).srcSubpass(VK_SUBPASS_EXTERNAL).dstSubpass(0)
                    .srcStageMask(VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT)
                    .srcAccessMask(VK_ACCESS_SHADER_READ_BIT)
                    .dstStageMask(VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT)
                    .dstAccessMask(VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT);
            deps.get(1).srcSubpass(0).dstSubpass(VK_SUBPASS_EXTERNAL)
                    .srcStageMask(VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT)
                    .srcAccessMask(VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT)
                    .dstStageMask(VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT)
                    .dstAccessMask(VK_ACCESS_SHADER_READ_BIT);

            VkRenderPassCreateInfo info = VkRenderPassCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_RENDER_PASS_CREATE_INFO)
                    .pAttachments(attachments).pSubpasses(subpasses).pDependencies(deps);
            LongBuffer p = stack.mallocLong(1);
            if (vkCreateRenderPass(ctx.device, info, null, p) != VK_SUCCESS) {
                throw new RuntimeException("Failed to create M5 post-chain render pass");
            }
            renderPass = p.get(0);
        }
    }

    private void createSampler() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkSamplerCreateInfo info = VkSamplerCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO)
                    .magFilter(VK_FILTER_LINEAR).minFilter(VK_FILTER_LINEAR)
                    .mipmapMode(VK_SAMPLER_MIPMAP_MODE_LINEAR)
                    .addressModeU(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .addressModeV(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .addressModeW(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .anisotropyEnable(false).maxAnisotropy(1f)
                    .borderColor(VK_BORDER_COLOR_INT_OPAQUE_BLACK)
                    .unnormalizedCoordinates(false).compareEnable(false)
                    .mipLodBias(0f).minLod(0f).maxLod(0f);
            LongBuffer p = stack.mallocLong(1);
            if (vkCreateSampler(ctx.device, info, null, p) != VK_SUCCESS) {
                throw new RuntimeException("Failed to create M5 post-chain sampler");
            }
            sampler = p.get(0);
        }
    }

    /** Set 0: colour sampler, depth sampler, frame UBO at binding 18. No binding 19. */
    private void createSceneLayout() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorSetLayoutBinding.Buffer bindings = VkDescriptorSetLayoutBinding.calloc(3, stack);
            bindings.get(0).binding(0).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .descriptorCount(1).stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT);
            bindings.get(1).binding(1).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .descriptorCount(1).stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT);
            bindings.get(2).binding(FRAME_UNIFORM_BINDING).descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER)
                    .descriptorCount(1).stageFlags(VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT);
            LongBuffer p = stack.mallocLong(1);
            VkDescriptorSetLayoutCreateInfo info = VkDescriptorSetLayoutCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO).pBindings(bindings);
            if (vkCreateDescriptorSetLayout(ctx.device, info, null, p) != VK_SUCCESS) {
                throw new RuntimeException("Failed to create M5 post-chain set 0 layout");
            }
            sceneLayout = new DescriptorSetsLayout();
            sceneLayout.layout = p.get(0);
        }
    }

    private void createDescriptorPool() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorPoolSize.Buffer sizes = VkDescriptorPoolSize.calloc(2, stack);
            sizes.get(0).type(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(2 * MAX_STAGES);
            sizes.get(1).type(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).descriptorCount(MAX_STAGES);
            VkDescriptorPoolCreateInfo info = VkDescriptorPoolCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO)
                    .pPoolSizes(sizes).maxSets(MAX_STAGES);
            LongBuffer p = stack.mallocLong(1);
            if (vkCreateDescriptorPool(ctx.device, info, null, p) != VK_SUCCESS) {
                throw new RuntimeException("Failed to create M5 post-chain descriptor pool");
            }
            sceneDescPool = p.get(0);
        }
        sceneSets.clear();
        for (int i = 0; i < MAX_STAGES; i++) {
            sceneSets.add(DescriptorSet.allocate(ctx.device, sceneDescPool, sceneLayout.layout));
        }
        Renderer renderer = Renderer.current();
        paramLayoutHandle = renderer == null ? 0L : renderer.m5ParamLayout();
        paramSet = renderer == null ? null : renderer.allocateM5ParamSet();
    }

    private void createTargets() {
        for (int i = 0; i < 2; i++) {
            targets[i] = RenderTarget.create(ctx.device, ctx.physicalDevice, TARGET_FORMAT,
                    width, height, VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT);
            // The render pass declares SHADER_READ_ONLY as its initial layout.
            VkCommandBuffer transfer = ctx.beginSingleTimeCommands();
            ImageBarrier.transition(transfer, targets[i].image,
                    VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                    VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, 0,
                    VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, VK_ACCESS_SHADER_READ_BIT);
            ctx.endSingleTimeCommands(transfer);

            try (MemoryStack stack = MemoryStack.stackPush()) {
                LongBuffer attachments = stack.longs(targets[i].imageView);
                VkFramebufferCreateInfo info = VkFramebufferCreateInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_FRAMEBUFFER_CREATE_INFO)
                        .renderPass(renderPass)
                        .pAttachments(attachments).width(width).height(height).layers(1);
                LongBuffer p = stack.mallocLong(1);
                if (vkCreateFramebuffer(ctx.device, info, null, p) != VK_SUCCESS) {
                    throw new RuntimeException("Failed to create M5 post-chain framebuffer");
                }
                framebuffers[i] = p.get(0);
            }
        }
    }

    private void destroyTargets() {
        for (int i = 0; i < 2; i++) {
            if (framebuffers[i] != 0) vkDestroyFramebuffer(ctx.device, framebuffers[i], null);
            framebuffers[i] = 0;
            if (targets[i] != null) targets[i].destroy(ctx.device);
            targets[i] = null;
        }
    }

    // ------------------------------------------------------------ pipelines / descriptors

    private static String stageKey(Shader shader) {
        if (shader == null) return "null";
        String hash = shader.sourceHash();
        return (hash == null ? "id" + System.identityHashCode(shader) : hash) + "|" + shader.name();
    }

    private void ensureStages(List<PostChain.Entry> entries) {
        for (PostChain.Entry entry : entries) {
            Shader shader = entry.shader();
            if (shader == null || stages.containsKey(stageKey(shader))) continue;
            Stage stage = new Stage(shader);
            stages.put(stageKey(shader), stage);
            ByteBuffer fragment = shader.spirvDirect();
            stage.future = CompletableFuture.supplyAsync(() -> {
                try {
                    return GraphicsPipeline.create(ctx.device, renderPass,
                            new long[]{sceneLayout.layout, paramLayoutHandle},
                            fullscreenVertexSpv.duplicate(), fragment,
                            null, false, false, false,
                            VK_COMPARE_OP_ALWAYS, VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST,
                            1, 48,
                            VK_BLEND_FACTOR_ONE, VK_BLEND_FACTOR_ZERO, VK_BLEND_OP_ADD,
                            VK_BLEND_FACTOR_ONE, VK_BLEND_FACTOR_ZERO, VK_BLEND_OP_ADD,
                            VK_CULL_MODE_NONE);
                } catch (Throwable t) {
                    Log.error("[M5] post pipeline '%s' failed: %s", shader.name(), t.getMessage());
                    throw t;
                }
            }, pipelineExecutor).exceptionally(t -> null);
        }
    }

    private boolean resolvePipelines(List<PostChain.Entry> entries) {
        for (PostChain.Entry entry : entries) {
            Stage stage = stages.get(stageKey(entry.shader()));
            if (stage == null) return false;
            if (stage.pipeline == null && stage.future != null && stage.future.isDone()) {
                try {
                    stage.pipeline = stage.future.get();
                    stage.future = null;
                } catch (Exception e) {
                    stage.failed = true;
                }
            }
            if (stage.failed || stage.pipeline == null) return false;
        }
        return true;
    }

    private void updateSceneDescriptors(long sourceView, long depthView, Buffer frameUbo) {
        if (sceneDescPool == 0 || sceneSets.isEmpty()) return;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorImageInfo.Buffer color = VkDescriptorImageInfo.calloc(MAX_STAGES, stack);
            VkDescriptorImageInfo.Buffer depth = VkDescriptorImageInfo.calloc(MAX_STAGES, stack);
            VkDescriptorBufferInfo.Buffer frame = VkDescriptorBufferInfo.calloc(MAX_STAGES, stack);
            VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(MAX_STAGES * 3, stack);

            int n = 0;
            for (int i = 0; i < MAX_STAGES; i++) {
                long readView = i == 0 ? sourceView
                        : (targets[(i - 1) & 1] == null ? sourceView : targets[(i - 1) & 1].imageView);
                color.get(i).sampler(sampler).imageView(readView)
                        .imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                depth.get(i).sampler(sampler).imageView(depthView)
                        .imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                frame.get(i).buffer(frameUbo.buffer).offset(0).range(frameUbo.size);

                writes.get(n++).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                        .dstSet(sceneSets.get(i).set).dstBinding(0).descriptorCount(1)
                        .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                        .pImageInfo(color.position(i));
                writes.get(n++).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                        .dstSet(sceneSets.get(i).set).dstBinding(1).descriptorCount(1)
                        .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                        .pImageInfo(depth.position(i));
                writes.get(n++).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                        .dstSet(sceneSets.get(i).set).dstBinding(FRAME_UNIFORM_BINDING)
                        .descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER)
                        .pBufferInfo(frame.position(i));
            }
            vkUpdateDescriptorSets(ctx.device, writes, null);
        }
    }

    private void writeParams(Stage stage, ByteBuffer mapped, int slot, int stride) {
        if (mapped == null || stride <= 0) return;
        int base = slot * stride;
        if (base < 0 || base + stride > mapped.capacity()) return;
        for (int i = 0; i < stride; i += 4) mapped.putInt(base + i, 0);
        for (Map.Entry<String, Integer> e : stage.layout.offsets().entrySet()) {
            int offset = e.getValue();
            if (offset < 0) continue;
            String type = stage.layout.type(e.getKey());
            int size = ParamLayout.sizeOf(type);
            if (size == 0 || offset + size > stride) continue;
            writeValue(mapped, base + offset, stage.shader.paramValue(e.getKey()), size);
        }
    }

    private static void writeValue(ByteBuffer buf, int at, Object value, int size) {
        if (value instanceof Number number) {
            if (size >= 16 && value instanceof Vector4f v) {
                buf.putFloat(at, v.x).putFloat(at + 4, v.y)
                        .putFloat(at + 8, v.z).putFloat(at + 12, v.w);
            } else if (size >= 12 && value instanceof Vector3f v) {
                buf.putFloat(at, v.x).putFloat(at + 4, v.y).putFloat(at + 8, v.z);
            } else if (size >= 8 && value instanceof Vector2f v) {
                buf.putFloat(at, v.x).putFloat(at + 4, v.y);
            } else if (value instanceof Boolean b) {
                buf.putInt(at, b ? 1 : 0);
            } else if (value instanceof Double || value instanceof Float) {
                buf.putFloat(at, number.floatValue());
            } else {
                buf.putInt(at, number.intValue());
            }
            return;
        }
        if (value instanceof Boolean b) {
            buf.putInt(at, b ? 1 : 0);
            return;
        }
        if (value instanceof Color c) {
            buf.putFloat(at, c.r).putFloat(at + 4, c.g)
                    .putFloat(at + 8, c.b).putFloat(at + 12, c.a);
            return;
        }
        if (value instanceof float[] array) {
            for (int i = 0; i < Math.min(size / 4, array.length); i++) buf.putFloat(at + i * 4, array[i]);
            return;
        }
        if (value instanceof int[] array) {
            for (int i = 0; i < Math.min(size / 4, array.length); i++) buf.putInt(at + i * 4, array[i]);
        }
    }

    private static final class Stage {
        final Shader shader;
        final ParamLayout layout;
        CompletableFuture<GraphicsPipeline> future;
        GraphicsPipeline pipeline;
        boolean failed;

        Stage(Shader shader) {
            this.shader = shader;
            this.layout = ParamLayout.compute(shader.params());
        }
    }
}
