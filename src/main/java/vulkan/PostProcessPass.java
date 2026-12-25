package vulkan;

import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkAttachmentDescription;
import org.lwjgl.vulkan.VkAttachmentReference;
import org.lwjgl.vulkan.VkClearColorValue;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDescriptorPoolCreateInfo;
import org.lwjgl.vulkan.VkDescriptorPoolSize;
import org.lwjgl.vulkan.VkFramebufferCreateInfo;
import org.lwjgl.vulkan.VkImageCreateInfo;
import org.lwjgl.vulkan.VkImageViewCreateInfo;
import org.lwjgl.vulkan.VkImageSubresourceRange;
import org.lwjgl.vulkan.VkMemoryAllocateInfo;
import org.lwjgl.vulkan.VkMemoryRequirements;
import org.lwjgl.vulkan.VkRenderPassCreateInfo;
import org.lwjgl.vulkan.VkSamplerCreateInfo;
import org.lwjgl.vulkan.VkSubpassDependency;
import org.lwjgl.vulkan.VkSubpassDescription;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;

import static org.lwjgl.vulkan.VK10.*;

/**
 * CryoTheatre SSAO / velocity / TAA infrastructure adapted to OneStep's forward renderer.
 *
 * <p>Everything is allocated up front but inactive unless the matching RenderSettings toggle is
 * enabled. OneStep has no geometry G-buffer, so SSAO reconstructs world position/normal from the
 * HDR depth attachment. Motion vectors are camera-only until per-object history is stored. The
 * pass keeps a single command-buffer frame graph: render passes write targets, barriers expose
 * them to compute dispatches, and the composite pass consumes the final textures.</p>
 */
public final class PostProcessPass implements AutoCloseable {
    public static final int VELOCITY_FORMAT = VK_FORMAT_R16G16B16A16_SFLOAT;
    public static final int AUX_FORMAT = VK_FORMAT_R16G16B16A16_SFLOAT;

    @FunctionalInterface
    public interface VelocityDraw {
        void draw(VkCommandBuffer cmd, GraphicsPipeline pipeline, long descriptorSet);
    }

    public static final class Params {
        public boolean ssao;
        public boolean motionBlur;
        public boolean taa;
        public float ssaoRadius = 0.5f;
        public float ssaoBias = 0.025f;
        public float ssaoStrength = 1.0f;
        public float tanHalfFovY = 0.57735f;
        public float aspect = 1.0f;
        public float nearPlane = 0.1f;
        public float farPlane = 100f;
    }

    private final VulkanContext ctx;

    private int width;
    private int height;
    private long depthImage;
    private long depthView;
    private Buffer instanceBuffer;

    private long sampler;
    private Buffer velocityCameraUbo;
    private Buffer gbufferUbo;

    private RenderTarget velocityRaw;
    private RenderTarget velocityReconstructed;
    private RenderTarget velocityDilated;
    private RenderTarget tileMax;
    private RenderTarget gPosition;
    private RenderTarget gNormal;
    private RenderTarget ssaoRaw;
    private RenderTarget ssaoBlurA;
    private RenderTarget ssaoBlurB;
    private RenderTarget taaOutput;
    private final RenderTarget[] taaHistory = new RenderTarget[2];

    private long velocityDepthImage;
    private long velocityDepthMemory;
    private long velocityDepthView;

    private long velocityRenderPass;
    private long velocityFramebuffer;
    private long taaRenderPass;
    private final long[] taaFramebuffers = new long[2];

    private DescriptorSetsLayout velocityLayout;
    private DescriptorSetsLayout gbufferLayout;
    private DescriptorSetsLayout ssaoLayout;
    private DescriptorSetsLayout ssaoBlurLayout;
    private DescriptorSetsLayout reconstructLayout;
    private DescriptorSetsLayout tileLayout;
    private DescriptorSetsLayout dilateLayout;
    private DescriptorSetsLayout taaLayout;

    private long velocityPool;
    private long gbufferPool;
    private long ssaoPool;
    private long ssaoBlurPool;
    private long reconstructPool;
    private long tilePool;
    private long dilatePool;
    private long taaPool;

    private DescriptorSet velocitySet;
    private DescriptorSet gbufferSet;
    private DescriptorSet ssaoSet;
    private DescriptorSet ssaoBlurH;
    private DescriptorSet ssaoBlurV;
    private DescriptorSet reconstructSet;
    private DescriptorSet tileSet;
    private DescriptorSet dilateSet;
    private final DescriptorSet[] taaSets = new DescriptorSet[VulkanContext.MAX_FRAMES_IN_FLIGHT];

    private GraphicsPipeline velocityPipeline;
    private GraphicsPipeline taaPipeline;
    private ComputePipeline gbufferPipeline;
    private ComputePipeline ssaoPipeline;
    private ComputePipeline ssaoBlurPipeline;
    private ComputePipeline reconstructPipeline;
    private ComputePipeline tilePipeline;
    private ComputePipeline dilatePipeline;

    private final Matrix4f currView = new Matrix4f();
    private final Matrix4f currProj = new Matrix4f();
    private final Matrix4f prevView = new Matrix4f();
    private final Matrix4f prevProj = new Matrix4f();
    private final float[] jitter = new float[2];
    private boolean historyInitialized;
    private int frameIndex;
    private int historyBank;

    public PostProcessPass(VulkanContext ctx) {
        this.ctx = ctx;
    }

    public void create(int w, int h, Buffer instanceBuffer, long depthImage, long depthView) {
        this.instanceBuffer = instanceBuffer;
        this.depthImage = depthImage;
        createSampler();
        velocityCameraUbo = Buffer.create(ctx.device, ctx.physicalDevice, 272,
                VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT,
                VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT);
        gbufferUbo = Buffer.create(ctx.device, ctx.physicalDevice, 160,
                VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT,
                VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT);

        createVelocityRenderPass();
        createTaaRenderPass();
        createDescriptors();
        createPipelines();
        createSizeDependent(w, h, depthView);
        resetHistory();
    }

    private void createSampler() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkSamplerCreateInfo info = VkSamplerCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO)
                    .magFilter(VK_FILTER_LINEAR).minFilter(VK_FILTER_LINEAR)
                    .addressModeU(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .addressModeV(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .addressModeW(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .mipmapMode(VK_SAMPLER_MIPMAP_MODE_LINEAR)
                    .anisotropyEnable(false).maxAnisotropy(1f)
                    .borderColor(VK_BORDER_COLOR_INT_OPAQUE_BLACK)
                    .unnormalizedCoordinates(false).compareEnable(false)
                    .minLod(0f).maxLod(0f);
            LongBuffer p = stack.mallocLong(1);
            if (vkCreateSampler(ctx.device, info, null, p) != VK_SUCCESS) {
                throw new RuntimeException("Failed to create post-process sampler");
            }
            sampler = p.get(0);
        }
    }

    // ------------------------------------------------------------- render passes

    private void createVelocityRenderPass() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkAttachmentDescription.Buffer attachments = VkAttachmentDescription.calloc(2, stack);
            attachments.get(0)
                    .format(VELOCITY_FORMAT).samples(VK_SAMPLE_COUNT_1_BIT)
                    .loadOp(VK_ATTACHMENT_LOAD_OP_CLEAR).storeOp(VK_ATTACHMENT_STORE_OP_STORE)
                    .stencilLoadOp(VK_ATTACHMENT_LOAD_OP_DONT_CARE)
                    .stencilStoreOp(VK_ATTACHMENT_STORE_OP_DONT_CARE)
                    .initialLayout(VK_IMAGE_LAYOUT_GENERAL).finalLayout(VK_IMAGE_LAYOUT_GENERAL);
            attachments.get(1)
                    .format(VK_FORMAT_D32_SFLOAT).samples(VK_SAMPLE_COUNT_1_BIT)
                    .loadOp(VK_ATTACHMENT_LOAD_OP_CLEAR).storeOp(VK_ATTACHMENT_STORE_OP_DONT_CARE)
                    .stencilLoadOp(VK_ATTACHMENT_LOAD_OP_DONT_CARE)
                    .stencilStoreOp(VK_ATTACHMENT_STORE_OP_DONT_CARE)
                    .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED)
                    .finalLayout(VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL);

            VkAttachmentReference.Buffer colors = VkAttachmentReference.calloc(1, stack)
                    .attachment(0).layout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
            VkAttachmentReference depth = VkAttachmentReference.calloc(stack)
                    .attachment(1).layout(VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL);

            VkSubpassDescription.Buffer subpasses = VkSubpassDescription.calloc(1, stack);
            subpasses.get(0).pipelineBindPoint(VK_PIPELINE_BIND_POINT_GRAPHICS)
                    .colorAttachmentCount(1).pColorAttachments(colors).pDepthStencilAttachment(depth);

            VkSubpassDependency.Buffer deps = VkSubpassDependency.calloc(1, stack);
            deps.get(0).srcSubpass(VK_SUBPASS_EXTERNAL).dstSubpass(0)
                    .srcStageMask(VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT)
                    .srcAccessMask(0)
                    .dstStageMask(VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT
                            | VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT)
                    .dstAccessMask(VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT
                            | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT);

            VkRenderPassCreateInfo info = VkRenderPassCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_RENDER_PASS_CREATE_INFO)
                    .pAttachments(attachments).pSubpasses(subpasses).pDependencies(deps);
            LongBuffer p = stack.mallocLong(1);
            if (vkCreateRenderPass(ctx.device, info, null, p) != VK_SUCCESS) {
                throw new RuntimeException("Failed to create velocity render pass");
            }
            velocityRenderPass = p.get(0);
        }
    }

    private void createTaaRenderPass() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkAttachmentDescription.Buffer attachments = VkAttachmentDescription.calloc(2, stack);
            for (int i = 0; i < 2; i++) {
                attachments.get(i)
                        .format(AUX_FORMAT).samples(VK_SAMPLE_COUNT_1_BIT)
                        .loadOp(VK_ATTACHMENT_LOAD_OP_DONT_CARE).storeOp(VK_ATTACHMENT_STORE_OP_STORE)
                        .stencilLoadOp(VK_ATTACHMENT_LOAD_OP_DONT_CARE)
                        .stencilStoreOp(VK_ATTACHMENT_STORE_OP_DONT_CARE)
                        .initialLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
                        .finalLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            }

            VkAttachmentReference.Buffer colors = VkAttachmentReference.calloc(2, stack);
            colors.get(0).attachment(0).layout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
            colors.get(1).attachment(1).layout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);

            VkSubpassDescription.Buffer subpasses = VkSubpassDescription.calloc(1, stack);
            subpasses.get(0).pipelineBindPoint(VK_PIPELINE_BIND_POINT_GRAPHICS)
                    .colorAttachmentCount(2).pColorAttachments(colors);

            VkRenderPassCreateInfo info = VkRenderPassCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_RENDER_PASS_CREATE_INFO)
                    .pAttachments(attachments).pSubpasses(subpasses);
            LongBuffer p = stack.mallocLong(1);
            if (vkCreateRenderPass(ctx.device, info, null, p) != VK_SUCCESS) {
                throw new RuntimeException("Failed to create TAA render pass");
            }
            taaRenderPass = p.get(0);
        }
    }

    // --------------------------------------------------------------- descriptors

    private long createPool(int uniform, int storage, int storageImage, int combined, int maxSets) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            int count = (uniform > 0 ? 1 : 0) + (storage > 0 ? 1 : 0)
                    + (storageImage > 0 ? 1 : 0) + (combined > 0 ? 1 : 0);
            VkDescriptorPoolSize.Buffer sizes = VkDescriptorPoolSize.calloc(count, stack);
            int i = 0;
            if (uniform > 0) sizes.get(i++).type(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).descriptorCount(uniform);
            if (storage > 0) sizes.get(i++).type(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).descriptorCount(storage);
            if (storageImage > 0) sizes.get(i++).type(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE).descriptorCount(storageImage);
            if (combined > 0) sizes.get(i).type(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(combined);

            VkDescriptorPoolCreateInfo info = VkDescriptorPoolCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO)
                    .pPoolSizes(sizes).maxSets(maxSets);
            LongBuffer p = stack.mallocLong(1);
            if (vkCreateDescriptorPool(ctx.device, info, null, p) != VK_SUCCESS) {
                throw new RuntimeException("Failed to create post-process descriptor pool");
            }
            return p.get(0);
        }
    }

    private void createDescriptors() {
        int compute = VK_SHADER_STAGE_COMPUTE_BIT;
        int vertex = VK_SHADER_STAGE_VERTEX_BIT;
        int fragment = VK_SHADER_STAGE_FRAGMENT_BIT;

        // The velocity camera block is declared in both shader stages.
        velocityLayout = DescriptorSetsLayout.create(ctx.device,
                new int[]{VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER},
                new int[]{vertex | fragment, vertex});
        velocityPool = createPool(1, 1, 0, 0, 1);
        velocitySet = DescriptorSet.allocate(ctx.device, velocityPool, velocityLayout.layout);
        velocitySet.updateUniformBuffer(ctx.device, 0, velocityCameraUbo.buffer, velocityCameraUbo.size);
        velocitySet.updateStorageBuffer(ctx.device, 1, instanceBuffer.buffer, instanceBuffer.size);

        gbufferLayout = DescriptorSetsLayout.create(ctx.device,
                new int[]{VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,
                        VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER},
                new int[]{compute, compute, compute, compute});
        gbufferPool = createPool(1, 0, 2, 1, 1);
        gbufferSet = DescriptorSet.allocate(ctx.device, gbufferPool, gbufferLayout.layout);

        ssaoLayout = DescriptorSetsLayout.create(ctx.device,
                new int[]{VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,
                        VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,
                        VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER},
                new int[]{compute, compute, compute});
        ssaoPool = createPool(0, 0, 1, 2, 1);
        ssaoSet = DescriptorSet.allocate(ctx.device, ssaoPool, ssaoLayout.layout);

        ssaoBlurLayout = DescriptorSetsLayout.create(ctx.device,
                new int[]{VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,
                        VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,
                        VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER},
                new int[]{compute, compute, compute});
        ssaoBlurPool = createPool(0, 0, 2, 4, 2);
        ssaoBlurH = DescriptorSet.allocate(ctx.device, ssaoBlurPool, ssaoBlurLayout.layout);
        ssaoBlurV = DescriptorSet.allocate(ctx.device, ssaoBlurPool, ssaoBlurLayout.layout);

        reconstructLayout = DescriptorSetsLayout.create(ctx.device,
                new int[]{VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,
                        VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,
                        VK_DESCRIPTOR_TYPE_STORAGE_IMAGE},
                new int[]{compute, compute, compute});
        reconstructPool = createPool(0, 0, 2, 1, 1);
        reconstructSet = DescriptorSet.allocate(ctx.device, reconstructPool, reconstructLayout.layout);

        tileLayout = DescriptorSetsLayout.create(ctx.device,
                new int[]{VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE},
                new int[]{compute, compute});
        tilePool = createPool(0, 0, 2, 0, 1);
        tileSet = DescriptorSet.allocate(ctx.device, tilePool, tileLayout.layout);

        dilateLayout = DescriptorSetsLayout.create(ctx.device,
                new int[]{VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,
                        VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,
                        VK_DESCRIPTOR_TYPE_STORAGE_IMAGE},
                new int[]{compute, compute, compute});
        dilatePool = createPool(0, 0, 2, 1, 1);
        dilateSet = DescriptorSet.allocate(ctx.device, dilatePool, dilateLayout.layout);

        taaLayout = DescriptorSetsLayout.create(ctx.device,
                new int[]{VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,
                        VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,
                        VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER},
                new int[]{fragment, fragment, fragment});
        // TAA inputs change every frame, so each in-flight frame needs its own set.
        taaPool = createPool(0, 0, 0, 3 * taaSets.length, taaSets.length);
        for (int i = 0; i < taaSets.length; i++) {
            taaSets[i] = DescriptorSet.allocate(ctx.device, taaPool, taaLayout.layout);
        }
    }

    private void updateDescriptors() {
        int general = VK_IMAGE_LAYOUT_GENERAL;
        int shaderRead = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;

        gbufferSet.updateStorageImage(ctx.device, 0, gPosition.imageView);
        gbufferSet.updateStorageImage(ctx.device, 1, gNormal.imageView);
        gbufferSet.updateCombinedImageSampler(ctx.device, 2, sampler, depthView, shaderRead);
        gbufferSet.updateUniformBuffer(ctx.device, 3, gbufferUbo.buffer, gbufferUbo.size);

        ssaoSet.updateStorageImage(ctx.device, 0, ssaoRaw.imageView);
        ssaoSet.updateCombinedImageSampler(ctx.device, 1, sampler, gPosition.imageView, general);
        ssaoSet.updateCombinedImageSampler(ctx.device, 2, sampler, gNormal.imageView, general);

        ssaoBlurH.updateStorageImage(ctx.device, 0, ssaoBlurA.imageView);
        ssaoBlurH.updateCombinedImageSampler(ctx.device, 1, sampler, ssaoRaw.imageView, general);
        ssaoBlurH.updateCombinedImageSampler(ctx.device, 2, sampler, gPosition.imageView, general);
        ssaoBlurV.updateStorageImage(ctx.device, 0, ssaoBlurB.imageView);
        ssaoBlurV.updateCombinedImageSampler(ctx.device, 1, sampler, ssaoBlurA.imageView, general);
        ssaoBlurV.updateCombinedImageSampler(ctx.device, 2, sampler, gPosition.imageView, general);

        reconstructSet.updateStorageImage(ctx.device, 0, velocityRaw.imageView);
        reconstructSet.updateCombinedImageSampler(ctx.device, 1, sampler, depthView, shaderRead);
        reconstructSet.updateStorageImage(ctx.device, 2, velocityReconstructed.imageView);

        tileSet.updateStorageImage(ctx.device, 0, velocityReconstructed.imageView);
        tileSet.updateStorageImage(ctx.device, 1, tileMax.imageView);

        dilateSet.updateStorageImage(ctx.device, 0, velocityReconstructed.imageView);
        dilateSet.updateCombinedImageSampler(ctx.device, 1, sampler, depthView, shaderRead);
        dilateSet.updateStorageImage(ctx.device, 2, velocityDilated.imageView);
    }

    // ----------------------------------------------------------------- pipelines

    private void createPipelines() {
        velocityPipeline = GraphicsPipeline.create(ctx.device, velocityRenderPass, velocityLayout.layout,
                ShaderManager.loadSpv("shaders/velocity_vert.spv"),
                ShaderManager.loadSpv("shaders/velocity_frag.spv"),
                GraphicsPipeline.VertexFormat.PBR, true, true, false,
                VK_COMPARE_OP_LESS, VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST);

        gbufferPipeline = ComputePipeline.create(ctx.device, gbufferLayout.layout,
                ShaderManager.loadSpv("shaders/depth_to_gbuffer_comp.spv"), 0);
        ssaoPipeline = ComputePipeline.create(ctx.device, ssaoLayout.layout,
                ShaderManager.loadSpv("shaders/ssao_comp.spv"), 96);
        ssaoBlurPipeline = ComputePipeline.create(ctx.device, ssaoBlurLayout.layout,
                ShaderManager.loadSpv("shaders/ssao_blur_comp.spv"), 80);
        reconstructPipeline = ComputePipeline.create(ctx.device, reconstructLayout.layout,
                ShaderManager.loadSpv("shaders/neighbourhood_reconstruct_comp.spv"), 8);
        tilePipeline = ComputePipeline.create(ctx.device, tileLayout.layout,
                ShaderManager.loadSpv("shaders/velocity_tile_comp.spv"), 0);
        dilatePipeline = ComputePipeline.create(ctx.device, dilateLayout.layout,
                ShaderManager.loadSpv("shaders/velocity_dilate_comp.spv"), 8);

        taaPipeline = GraphicsPipeline.create(ctx.device, taaRenderPass, taaLayout.layout,
                ShaderManager.loadSpv("shaders/taa_vert.spv"),
                ShaderManager.loadSpv("shaders/taa_frag.spv"),
                null, false, false, false,
                VK_COMPARE_OP_ALWAYS, VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST, 2, 32);
    }

    // ------------------------------------------------------------ size-dependent

    private RenderTarget storageTarget(int w, int h, boolean colorAttachment) {
        int usage = VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_SAMPLED_BIT;
        if (colorAttachment) usage |= VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT;
        return RenderTarget.create(ctx.device, ctx.physicalDevice, AUX_FORMAT, w, h, usage);
    }

    public void resize(int w, int h, long depthImage, long depthView) {
        if (w <= 0 || h <= 0) return;
        destroySizeDependent();
        this.depthImage = depthImage;
        createSizeDependent(w, h, depthView);
        resetHistory();
    }

    private void createSizeDependent(int w, int h, long depthView) {
        this.width = w;
        this.height = h;
        this.depthView = depthView;

        velocityRaw = storageTarget(w, h, true);
        velocityReconstructed = storageTarget(w, h, false);
        velocityDilated = storageTarget(w, h, false);
        tileMax = storageTarget(Math.max(1, (w + 15) / 16), Math.max(1, (h + 15) / 16), false);

        int halfW = Math.max(1, w / 2);
        int halfH = Math.max(1, h / 2);
        gPosition = storageTarget(w, h, false);
        gNormal = storageTarget(w, h, false);
        ssaoRaw = storageTarget(halfW, halfH, false);
        ssaoBlurA = storageTarget(halfW, halfH, false);
        ssaoBlurB = storageTarget(halfW, halfH, false);

        taaOutput = RenderTarget.create(ctx.device, ctx.physicalDevice, AUX_FORMAT, w, h,
                VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT);
        for (int i = 0; i < 2; i++) {
            taaHistory[i] = RenderTarget.create(ctx.device, ctx.physicalDevice, AUX_FORMAT, w, h,
                    VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT
                            | VK_IMAGE_USAGE_TRANSFER_DST_BIT);
        }

        createVelocityDepth(w, h);
        createFramebuffers();
        initializeImageLayouts();
        updateDescriptors();
    }

    private void createVelocityDepth(int w, int h) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageCreateInfo info = VkImageCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO)
                    .imageType(VK_IMAGE_TYPE_2D)
                    .format(VK_FORMAT_D32_SFLOAT)
                    .mipLevels(1).arrayLayers(1)
                    .samples(VK_SAMPLE_COUNT_1_BIT)
                    .tiling(VK_IMAGE_TILING_OPTIMAL)
                    .usage(VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT)
                    .sharingMode(VK_SHARING_MODE_EXCLUSIVE)
                    .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED);
            info.extent().width(w).height(h).depth(1);
            LongBuffer pImage = stack.mallocLong(1);
            if (vkCreateImage(ctx.device, info, null, pImage) != VK_SUCCESS) {
                throw new RuntimeException("Failed to create velocity depth image");
            }
            velocityDepthImage = pImage.get(0);

            VkMemoryRequirements req = VkMemoryRequirements.malloc(stack);
            vkGetImageMemoryRequirements(ctx.device, velocityDepthImage, req);
            VkMemoryAllocateInfo alloc = VkMemoryAllocateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO)
                    .allocationSize(req.size())
                    .memoryTypeIndex(Buffer.findMemoryType(ctx.physicalDevice, req.memoryTypeBits(),
                            VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT));
            LongBuffer pMem = stack.mallocLong(1);
            vkAllocateMemory(ctx.device, alloc, null, pMem);
            velocityDepthMemory = pMem.get(0);
            vkBindImageMemory(ctx.device, velocityDepthImage, velocityDepthMemory, 0);

            VkImageViewCreateInfo view = VkImageViewCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO)
                    .image(velocityDepthImage).viewType(VK_IMAGE_VIEW_TYPE_2D)
                    .format(VK_FORMAT_D32_SFLOAT);
            view.subresourceRange(r -> r.aspectMask(VK_IMAGE_ASPECT_DEPTH_BIT)
                    .baseMipLevel(0).levelCount(1).baseArrayLayer(0).layerCount(1));
            LongBuffer pView = stack.mallocLong(1);
            vkCreateImageView(ctx.device, view, null, pView);
            velocityDepthView = pView.get(0);
        }
    }

    private void createFramebuffers() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkFramebufferCreateInfo velocityFb = VkFramebufferCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_FRAMEBUFFER_CREATE_INFO)
                    .renderPass(velocityRenderPass)
                    .pAttachments(stack.longs(velocityRaw.imageView, velocityDepthView))
                    .width(width).height(height).layers(1);
            LongBuffer pFb = stack.mallocLong(1);
            if (vkCreateFramebuffer(ctx.device, velocityFb, null, pFb) != VK_SUCCESS) {
                throw new RuntimeException("Failed to create velocity framebuffer");
            }
            velocityFramebuffer = pFb.get(0);

            for (int bank = 0; bank < 2; bank++) {
                VkFramebufferCreateInfo taaFb = VkFramebufferCreateInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_FRAMEBUFFER_CREATE_INFO)
                        .renderPass(taaRenderPass)
                        .pAttachments(stack.longs(taaOutput.imageView, taaHistory[bank].imageView))
                        .width(width).height(height).layers(1);
                LongBuffer pTaa = stack.mallocLong(1);
                if (vkCreateFramebuffer(ctx.device, taaFb, null, pTaa) != VK_SUCCESS) {
                    throw new RuntimeException("Failed to create TAA framebuffer");
                }
                taaFramebuffers[bank] = pTaa.get(0);
            }
        }
    }

    private void initializeImageLayouts() {
        VkCommandBuffer cmd = ctx.beginSingleTimeCommands();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            RenderTarget[] computeImages = {
                    velocityRaw, velocityReconstructed, velocityDilated, tileMax,
                    gPosition, gNormal, ssaoRaw, ssaoBlurA, ssaoBlurB
            };
            for (RenderTarget rt : computeImages) {
                ImageBarrier.undefinedToComputeWrite(cmd, rt.image);
            }

            VkClearColorValue clear = VkClearColorValue.calloc(stack)
                    .float32(stack.floats(0f, 0f, 0f, 0f));
            VkImageSubresourceRange.Buffer range = VkImageSubresourceRange.calloc(1, stack)
                    .aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                    .baseMipLevel(0).levelCount(1)
                    .baseArrayLayer(0).layerCount(1);
            // taaOutput is fully overwritten by the TAA render pass; it only needs a
            // legal initial layout for the pass's initial attachment reference.
            ImageBarrier.transition(cmd, taaOutput.image,
                    VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                    VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, 0,
                    VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, VK_ACCESS_SHADER_READ_BIT);

            for (RenderTarget rt : taaHistory) {
                ImageBarrier.transition(cmd, rt.image,
                        VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                        VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, 0,
                        VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT);
                vkCmdClearColorImage(cmd, rt.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, clear, range);
                ImageBarrier.transition(cmd, rt.image,
                        VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                        VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT,
                        VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, VK_ACCESS_SHADER_READ_BIT);
            }
        }
        ctx.endSingleTimeCommands(cmd);
    }

    // ------------------------------------------------------------- frame updates

    /** Call before applying jitter; returns Halton jitter in pixels, in [-0.5, 0.5). */
    public float[] beginFrame(Matrix4f view, Matrix4f unjitteredProjection, boolean taaEnabled,
                              int w, int h) {
        if (!historyInitialized) {
            prevView.set(view);
            prevProj.set(unjitteredProjection);
            historyInitialized = true;
        }
        currView.set(view);
        currProj.set(unjitteredProjection);

        float x = 0f;
        float y = 0f;
        if (taaEnabled) {
            int cycle = frameIndex % 8;
            // Full +/- half-pixel offsets. The old 0.03 multiplier produced only
            // 0.015 px of movement, so the temporal resolve never saw sub-pixel
            // coverage changes and edges stayed aliased.
            x = halton(cycle, 2) - 0.5f;
            y = halton(cycle, 3) - 0.5f;
        }
        jitter[0] = x;
        jitter[1] = y;
        frameIndex++;

        writeVelocityCamera(w, h);
        return jitter;
    }

    private static float halton(int index, int base) {
        float result = 0f;
        float f = 1f / base;
        int i = index + 1;
        while (i > 0) {
            result += f * (i % base);
            i /= base;
            f /= base;
        }
        return result;
    }

    private void writeVelocityCamera(int w, int h) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer pp = stack.mallocPointer(1);
            vkMapMemory(ctx.device, velocityCameraUbo.memory, 0, velocityCameraUbo.size, 0, pp);
            ByteBuffer buf = MemoryUtil.memByteBuffer(pp.get(0), (int) velocityCameraUbo.size);
            currView.get(0, buf);
            currProj.get(64, buf);
            prevView.get(128, buf);
            prevProj.get(192, buf);
            buf.putFloat(256, w).putFloat(260, h).putFloat(264, 0f).putFloat(268, 0f);
            vkUnmapMemory(ctx.device, velocityCameraUbo.memory);
        }
    }

    /** Supplies the jittered inverse view-projection used by depth reconstruction. */
    public void setDepthMatrices(Matrix4f view, Matrix4f invViewProj, Vector3f cameraPosition,
                                 int w, int h, float near) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer pp = stack.mallocPointer(1);
            vkMapMemory(ctx.device, gbufferUbo.memory, 0, gbufferUbo.size, 0, pp);
            ByteBuffer buf = MemoryUtil.memByteBuffer(pp.get(0), (int) gbufferUbo.size);
            invViewProj.get(0, buf);
            view.get(64, buf);
            buf.putFloat(128, cameraPosition.x).putFloat(132, cameraPosition.y)
                    .putFloat(136, cameraPosition.z).putFloat(140, 1f);
            buf.putFloat(144, w).putFloat(148, h).putFloat(152, near).putFloat(156, 0f);
            vkUnmapMemory(ctx.device, gbufferUbo.memory);
        }
    }

    /** Copies the unjittered previous-frame matrices into caller-owned scratch matrices. */
    public void previousMatrices(Matrix4f prevViewOut, Matrix4f prevProjOut) {
        if (prevViewOut != null) prevViewOut.set(prevView);
        if (prevProjOut != null) prevProjOut.set(prevProj);
    }

    public void endFrame() {
        prevView.set(currView);
        prevProj.set(currProj);
    }

    // ------------------------------------------------------------------ recording

    public void recordVelocity(VkCommandBuffer cmd, VelocityDraw draw) {
        if (width <= 0 || height <= 0) return;
        ctx.beginRenderPass(cmd, velocityRenderPass, velocityFramebuffer, width, height, 0f, 0f, 0f, true);
        draw.draw(cmd, velocityPipeline, velocitySet.set);
        vkCmdEndRenderPass(cmd);
    }

    public void recordCompute(VkCommandBuffer cmd, Params params) {
        if (width <= 0 || height <= 0) return;
        boolean motionChain = params.motionBlur || params.taa;
        boolean useCompute = motionChain || params.ssao;

        // The HDR pass leaves depth in shader-read for fragment sampling. Hand it
        // to compute before reconstruction, then back before composite sampling.
        if (useCompute && depthImage != VK_NULL_HANDLE) {
            depthFragmentToCompute(cmd);
        }

        if (motionChain) {
            // Velocity target was a color attachment; expose it to compute reads.
            ImageBarrier.transition(cmd, velocityRaw.image,
                    VK_IMAGE_LAYOUT_GENERAL, VK_IMAGE_LAYOUT_GENERAL,
                    VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT, VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT,
                    VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_ACCESS_SHADER_READ_BIT);
            dispatch(cmd, reconstructPipeline, reconstructSet.set,
                    pushVec2(width, height), ceil(width, 8), ceil(height, 8));
            computeWriteToRead(cmd, velocityReconstructed.image);

            int tileWidth = Math.max(1, (width + 15) / 16);
            int tileHeight = Math.max(1, (height + 15) / 16);
            dispatch(cmd, tilePipeline, tileSet.set, null,
                    ceil(tileWidth, 16), ceil(tileHeight, 16));
            computeWriteToRead(cmd, tileMax.image);

            dispatch(cmd, dilatePipeline, dilateSet.set,
                    pushVec2(width, height), ceil(width, 8), ceil(height, 8));
            computeToFragment(cmd, velocityDilated.image);
            computeToFragment(cmd, tileMax.image);
            computeToFragment(cmd, velocityReconstructed.image);
        }

        if (params.ssao) {
            dispatch(cmd, gbufferPipeline, gbufferSet.set, null, ceil(width, 8), ceil(height, 8));
            computeWriteToRead(cmd, gPosition.image);
            computeWriteToRead(cmd, gNormal.image);

            dispatch(cmd, ssaoPipeline, ssaoSet.set,
                    ssaoPush(params), ceil(width / 2, 8), ceil(height / 2, 8));
            computeWriteToRead(cmd, ssaoRaw.image);

            dispatch(cmd, ssaoBlurPipeline, ssaoBlurH.set,
                    blurPush(1f, 0f), ceil(width / 2, 8), ceil(height / 2, 8));
            computeWriteToRead(cmd, ssaoBlurA.image);

            dispatch(cmd, ssaoBlurPipeline, ssaoBlurV.set,
                    blurPush(0f, 1f), ceil(width / 2, 8), ceil(height / 2, 8));
            computeToFragment(cmd, ssaoBlurB.image);
        }

        if (useCompute && depthImage != VK_NULL_HANDLE) {
            depthComputeToFragment(cmd);
        }
    }

    public void recordTaa(VkCommandBuffer cmd, long currentColorView, float blend) {
        if (width <= 0 || height <= 0) return;
        int readBank = historyBank;
        int writeBank = 1 - historyBank;
        DescriptorSet taaSet = taaSets[ctx.currentFrame % taaSets.length];
        taaSet.updateCombinedImageSampler(ctx.device, 0, sampler, currentColorView,
                VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        taaSet.updateCombinedImageSampler(ctx.device, 1, sampler, velocityDilated.imageView,
                VK_IMAGE_LAYOUT_GENERAL);
        taaSet.updateCombinedImageSampler(ctx.device, 2, sampler, taaHistory[readBank].imageView,
                VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);

        ctx.beginRenderPass(cmd, taaRenderPass, taaFramebuffers[writeBank], width, height, 0f, 0f, 0f, false);
        vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, taaPipeline.pipeline);
        vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, taaPipeline.layout, 0,
                new long[]{taaSet.set}, null);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer pc = stack.malloc(32);
            pc.putFloat(1f / width).putFloat(1f / height)
                    .putFloat(jitter[0]).putFloat(jitter[1])
                    .putFloat(blend).putFloat(0.35f).putFloat(1f).putFloat(0f).flip();
            vkCmdPushConstants(cmd, taaPipeline.layout,
                    VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT, 0, pc);
        }
        vkCmdDraw(cmd, 3, 1, 0, 0);
        vkCmdEndRenderPass(cmd);
        historyBank = writeBank;
    }

    private ByteBuffer pushVec2(float x, float y) {
        ByteBuffer buf = MemoryUtil.memAlloc(8);
        buf.putFloat(x).putFloat(y).flip();
        return buf;
    }

    private ByteBuffer ssaoPush(Params p) {
        ByteBuffer buf = MemoryUtil.memAlloc(96);
        currView.get(0, buf);
        buf.putFloat(64, p.tanHalfFovY)
                .putFloat(68, p.aspect)
                .putFloat(72, p.nearPlane)
                .putFloat(76, p.ssaoRadius)
                .putFloat(80, p.ssaoBias)
                .putFloat(84, p.ssaoStrength)
                .putFloat(88, 1.4f)
                .putFloat(92, 0f);
        // Absolute puts do not advance position; make the whole block readable.
        buf.position(buf.capacity()).flip();
        return buf;
    }

    private ByteBuffer blurPush(float dx, float dy) {
        ByteBuffer buf = MemoryUtil.memAlloc(80);
        currView.get(0, buf);
        buf.putFloat(64, dx).putFloat(68, dy).putFloat(72, 4f).putFloat(76, 0f);
        buf.position(buf.capacity()).flip();
        return buf;
    }

    private void dispatch(VkCommandBuffer cmd, ComputePipeline pipeline, long set, ByteBuffer push,
                          int groupsX, int groupsY) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, pipeline.pipeline);
            vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, pipeline.layout, 0,
                    stack.longs(set), null);
            if (push != null) {
                // Callers hand over an already-flipped, ready-to-read buffer.
                vkCmdPushConstants(cmd, pipeline.layout, VK_SHADER_STAGE_COMPUTE_BIT, 0, push);
                MemoryUtil.memFree(push);
            }
            vkCmdDispatch(cmd, groupsX, groupsY, 1);
        }
    }

    private static int ceil(int value, int divisor) {
        return Math.max(1, (value + divisor - 1) / divisor);
    }

    private static void computeWriteToRead(VkCommandBuffer cmd, long image) {
        ImageBarrier.transition(cmd, image, VK_IMAGE_LAYOUT_GENERAL, VK_IMAGE_LAYOUT_GENERAL,
                VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_ACCESS_SHADER_WRITE_BIT,
                VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_ACCESS_SHADER_READ_BIT);
    }

    private static void computeToFragment(VkCommandBuffer cmd, long image) {
        ImageBarrier.transition(cmd, image, VK_IMAGE_LAYOUT_GENERAL, VK_IMAGE_LAYOUT_GENERAL,
                VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_ACCESS_SHADER_WRITE_BIT,
                VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, VK_ACCESS_SHADER_READ_BIT);
    }

    private void depthFragmentToCompute(VkCommandBuffer cmd) {
        ImageBarrier.transition(cmd, depthImage,
                VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT | VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
                VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT | VK_ACCESS_SHADER_READ_BIT,
                VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_ACCESS_SHADER_READ_BIT,
                VK_IMAGE_ASPECT_DEPTH_BIT, 0, 1, 0, 1);
    }

    private void depthComputeToFragment(VkCommandBuffer cmd) {
        ImageBarrier.transition(cmd, depthImage,
                VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_ACCESS_SHADER_READ_BIT,
                VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, VK_ACCESS_SHADER_READ_BIT,
                VK_IMAGE_ASPECT_DEPTH_BIT, 0, 1, 0, 1);
    }

    // ------------------------------------------------------------------ accessors

    public long ssaoView() { return ssaoBlurB != null ? ssaoBlurB.imageView : VK_NULL_HANDLE; }
    public long dilatedVelocityView() { return velocityDilated != null ? velocityDilated.imageView : VK_NULL_HANDLE; }
    public long tileMaxView() { return tileMax != null ? tileMax.imageView : VK_NULL_HANDLE; }
    public long reconstructedVelocityView() {
        return velocityReconstructed != null ? velocityReconstructed.imageView : VK_NULL_HANDLE;
    }
    public long taaOutputView() { return taaOutput != null ? taaOutput.imageView : VK_NULL_HANDLE; }
    public long depthView() { return depthView; }
    public float[] jitter() { return jitter; }

    public void resetHistory() {
        historyBank = 0;
        frameIndex = 0;
        historyInitialized = false;
        if (taaHistory[0] == null || taaHistory[1] == null) return;
        VkCommandBuffer cmd = ctx.beginSingleTimeCommands();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkClearColorValue clear = VkClearColorValue.calloc(stack)
                    .float32(stack.floats(0f, 0f, 0f, 0f));
            VkImageSubresourceRange.Buffer range = VkImageSubresourceRange.calloc(1, stack)
                    .aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                    .baseMipLevel(0).levelCount(1).baseArrayLayer(0).layerCount(1);
            for (RenderTarget rt : taaHistory) {
                ImageBarrier.transition(cmd, rt.image,
                        VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                        VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, VK_ACCESS_SHADER_READ_BIT,
                        VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT);
                vkCmdClearColorImage(cmd, rt.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, clear, range);
                ImageBarrier.transition(cmd, rt.image,
                        VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                        VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT,
                        VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, VK_ACCESS_SHADER_READ_BIT);
            }
        }
        ctx.endSingleTimeCommands(cmd);
    }

    // ------------------------------------------------------------------- cleanup

    private void destroySizeDependent() {
        if (velocityFramebuffer != VK_NULL_HANDLE) {
            vkDestroyFramebuffer(ctx.device, velocityFramebuffer, null);
            velocityFramebuffer = VK_NULL_HANDLE;
        }
        for (int i = 0; i < 2; i++) {
            if (taaFramebuffers[i] != VK_NULL_HANDLE) {
                vkDestroyFramebuffer(ctx.device, taaFramebuffers[i], null);
                taaFramebuffers[i] = VK_NULL_HANDLE;
            }
        }
        if (velocityDepthView != VK_NULL_HANDLE) {
            vkDestroyImageView(ctx.device, velocityDepthView, null);
            velocityDepthView = VK_NULL_HANDLE;
        }
        if (velocityDepthImage != VK_NULL_HANDLE) {
            vkDestroyImage(ctx.device, velocityDepthImage, null);
            velocityDepthImage = VK_NULL_HANDLE;
        }
        if (velocityDepthMemory != VK_NULL_HANDLE) {
            vkFreeMemory(ctx.device, velocityDepthMemory, null);
            velocityDepthMemory = VK_NULL_HANDLE;
        }

        RenderTarget[] targets = {
                velocityRaw, velocityReconstructed, velocityDilated, tileMax,
                gPosition, gNormal, ssaoRaw, ssaoBlurA, ssaoBlurB,
                taaOutput, taaHistory[0], taaHistory[1]
        };
        for (RenderTarget target : targets) {
            if (target != null) target.destroy(ctx.device);
        }
        velocityRaw = velocityReconstructed = velocityDilated = tileMax = null;
        gPosition = gNormal = ssaoRaw = ssaoBlurA = ssaoBlurB = null;
        taaOutput = null;
        taaHistory[0] = taaHistory[1] = null;
    }

    @Override
    public void close() {
        destroySizeDependent();
        if (velocityPipeline != null) velocityPipeline.destroy(ctx.device);
        if (taaPipeline != null) taaPipeline.destroy(ctx.device);
        if (gbufferPipeline != null) gbufferPipeline.destroy(ctx.device);
        if (ssaoPipeline != null) ssaoPipeline.destroy(ctx.device);
        if (ssaoBlurPipeline != null) ssaoBlurPipeline.destroy(ctx.device);
        if (reconstructPipeline != null) reconstructPipeline.destroy(ctx.device);
        if (tilePipeline != null) tilePipeline.destroy(ctx.device);
        if (dilatePipeline != null) dilatePipeline.destroy(ctx.device);

        destroyPool(velocityPool);
        destroyPool(gbufferPool);
        destroyPool(ssaoPool);
        destroyPool(ssaoBlurPool);
        destroyPool(reconstructPool);
        destroyPool(tilePool);
        destroyPool(dilatePool);
        destroyPool(taaPool);
        if (velocityLayout != null) velocityLayout.destroy(ctx.device);
        if (gbufferLayout != null) gbufferLayout.destroy(ctx.device);
        if (ssaoLayout != null) ssaoLayout.destroy(ctx.device);
        if (ssaoBlurLayout != null) ssaoBlurLayout.destroy(ctx.device);
        if (reconstructLayout != null) reconstructLayout.destroy(ctx.device);
        if (tileLayout != null) tileLayout.destroy(ctx.device);
        if (dilateLayout != null) dilateLayout.destroy(ctx.device);
        if (taaLayout != null) taaLayout.destroy(ctx.device);

        if (velocityRenderPass != VK_NULL_HANDLE) vkDestroyRenderPass(ctx.device, velocityRenderPass, null);
        if (taaRenderPass != VK_NULL_HANDLE) vkDestroyRenderPass(ctx.device, taaRenderPass, null);
        if (sampler != VK_NULL_HANDLE) vkDestroySampler(ctx.device, sampler, null);
        if (velocityCameraUbo != null) velocityCameraUbo.destroy(ctx.device);
        if (gbufferUbo != null) gbufferUbo.destroy(ctx.device);
    }

    private void destroyPool(long pool) {
        if (pool != VK_NULL_HANDLE) vkDestroyDescriptorPool(ctx.device, pool, null);
    }
}
