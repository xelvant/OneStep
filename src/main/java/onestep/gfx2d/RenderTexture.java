package onestep.gfx2d;

import onestep.assets.Texture;
import onestep.assets.TextureOptions;
import onestep.internal.gpu.TextureBinding;
import onestep.core.Log;
import onestep.internal.gfx2d.Canvas2DBatcher;
import onestep.internal.gfx2d.CanvasQueue;
import onestep.internal.gpu.FrameGpu;
import onestep.internal.gpu.GpuAllocator;
import onestep.internal.gpu.GpuBuffer;
import onestep.internal.gpu.GpuImage;
import onestep.internal.gpu.StagingRing;
import onestep.math.Color;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkExtent2D;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkRenderPassBeginInfo;
import org.lwjgl.vulkan.VkViewport;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

import static org.lwjgl.vulkan.VK10.*;

/**
 * Offscreen Canvas target. Its render pass is recorded by {@link #recordAll(Object)}
 * before the main HDR pass, so a RenderTexture can be sampled by the screen Canvas in the
 * same frame. All Vulkan resources stay behind this public, Vulkan-free API.
 */
public final class RenderTexture implements AutoCloseable {
    private static final List<RenderTexture> ACTIVE = new ArrayList<>();
    private static final int COLOR_FORMAT = VK_FORMAT_R8G8B8A8_SRGB;
    private static final int DEPTH_FORMAT = VK_FORMAT_D32_SFLOAT;

    private int width, height;
    private final boolean withDepth;
    private GpuImage color;
    private GpuImage depth;
    private long renderPass;
    private long framebuffer;
    private CanvasQueue queue;
    private Canvas canvas;
    private Canvas2DBatcher batcher;
    private Texture asTexture;
    private final float[] blitXY = {0,0, 0,0, 0,0, 0,0};
    private final float[] blitUV = {0,0, 1,0, 0,1, 1,1};
    private final int[] blitColors = {0xffffffff, 0xffffffff, 0xffffffff, 0xffffffff};
    private final float[] blitZero = {0,0,0,0};
    private float clearR, clearG, clearB, clearA = 1f;
    private boolean mipmapsRequested;
    private boolean destroyed;

    private RenderTexture(int width, int height, boolean withDepth) {
        this.width = Math.max(1, width);
        this.height = Math.max(1, height);
        this.withDepth = withDepth;
        createResources();
        synchronized (ACTIVE) { ACTIVE.add(this); }
    }

    public static RenderTexture create(int w, int h) {
        return new RenderTexture(w, h, false);
    }

    public static RenderTexture createDepth(int w, int h) {
        return new RenderTexture(w, h, true);
    }

    public Canvas canvas() {
        if (destroyed) throw new IllegalStateException("RenderTexture was closed");
        return canvas;
    }

    public RenderTexture clear(Color color) {
        Color c = color == null ? new Color(0, 0, 0, 0) : color;
        clearR = c.r; clearG = c.g; clearB = c.b; clearA = c.a;
        return this;
    }

    public RenderTexture resize(int w, int h) {
        int nw = Math.max(1, w), nh = Math.max(1, h);
        if (nw == width && nh == height) return this;
        destroyResources();
        width = nw; height = nh;
        createResources();
        return this;
    }

    public Texture asTexture() {
        return asTexture;
    }

    /** Same one-shot readback as {@link #readPixels()}. */
    public ByteBuffer screenshot() {
        return readPixels();
    }

    public ByteBuffer readPixels() {
        if (destroyed || color == null || !FrameGpu.isInitialized()) return null;
        VkDevice device = FrameGpu.context().device;
        GpuAllocator allocator = FrameGpu.gpuAllocator();
        GpuBuffer readback = GpuBuffer.create(device, allocator,
                Math.max(4L, (long) width * height * 4L),
                VK_BUFFER_USAGE_TRANSFER_DST_BIT, true, "rt-readback");
        try {
            VkCommandBuffer cmd = FrameGpu.context().beginSingleTimeCommands();
            color.recordReadback(cmd, readback.buffer, 0);
            FrameGpu.context().endSingleTimeCommands(cmd);
            ByteBuffer pixels = ByteBuffer.allocate(width * height * 4).order(ByteOrder.LITTLE_ENDIAN);
            ByteBuffer src = readback.mapped().duplicate().order(ByteOrder.LITTLE_ENDIAN);
            src.limit(Math.min(src.limit(), pixels.capacity()));
            pixels.put(src).flip();
            return pixels;
        } finally {
            readback.destroy();
        }
    }

    public boolean save(String path) {
        if (path == null) return false;
        ByteBuffer pixels = readPixels();
        if (pixels == null) return false;
        try {
            BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    int i = (y * width + x) * 4;
                    int r = pixels.get(i) & 255, g = pixels.get(i + 1) & 255;
                    int b = pixels.get(i + 2) & 255, a = pixels.get(i + 3) & 255;
                    image.setRGB(x, height - 1 - y, (a << 24) | (r << 16) | (g << 8) | b);
                }
            }
            return ImageIO.write(image, "png", new File(path));
        } catch (Exception e) {
            Log.warn("RenderTexture.save failed: %s", e);
            return false;
        }
    }

    public RenderTexture generateMipmaps() {
        mipmapsRequested = true;
        return this;
    }

    /** Copies another RenderTexture into this target through the Canvas batcher. */
    public RenderTexture blit(RenderTexture source) {
        if (source == null || source.color == null) return this;
        blitXY[2]=blitXY[6]=width; blitXY[5]=blitXY[7]=height;
        queue.add(Canvas2DBatcher.SHADER_TEXTURED, BlendMode.NONE, 0, source.color,
                0,0,1,1, blitXY, blitUV, blitColors, blitZero, blitZero,
                0,0,width,height,0,false);
        return this;
    }

    GpuImage colorImage() { return color; }
    public int width(){ return width; }
    public int height(){ return height; }
    public boolean ready(){ return !destroyed && color != null && framebuffer != 0; }
    public boolean hasDepth(){ return withDepth; }

    /** Internal render-thread hook. {@code cmd} is the renderer's opaque command-buffer token. */
    public static void recordAll(Object cmd) {
        if (!(cmd instanceof VkCommandBuffer vkCmd)) {
            throw new IllegalArgumentException("recordAll requires a VkCommandBuffer token");
        }
        synchronized (ACTIVE) {
            for (int i = 0; i < ACTIVE.size(); i++) {
                RenderTexture rt = ACTIVE.get(i);
                if (!rt.destroyed) rt.record(vkCmd);
            }
        }
    }

    private void record(VkCommandBuffer cmd) {
        if (!ready()) return;
        color.setLayout(VK_IMAGE_LAYOUT_UNDEFINED, 0, 1);
        if (depth != null) depth.setLayout(VK_IMAGE_LAYOUT_UNDEFINED, 0, 1);
        batcher.begin(width, height);
        queue.flush(batcher);
        // Vertex upload/copy barriers must be recorded outside the render pass.
        batcher.prepare(cmd);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkRenderPassBeginInfo begin = VkRenderPassBeginInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_RENDER_PASS_BEGIN_INFO)
                    .renderPass(renderPass).framebuffer(framebuffer)
                    .renderArea(a -> a.offset(o -> o.x(0).y(0))
                            .extent(e -> e.width(width).height(height)));
            org.lwjgl.vulkan.VkClearValue.Buffer clear =
                    org.lwjgl.vulkan.VkClearValue.calloc(withDepth ? 2 : 1, stack);
            clear.get(0).color().float32(0, clearR).float32(1, clearG)
                    .float32(2, clearB).float32(3, clearA);
            if (withDepth) clear.get(1).depthStencil().depth(1f).stencil(0);
            begin.pClearValues(clear);
            vkCmdBeginRenderPass(cmd, begin, VK_SUBPASS_CONTENTS_INLINE);
            VkViewport.Buffer vp = VkViewport.calloc(1, stack);
            vp.get(0).set(0f, 0f, width, height, 0f, 1f);
            org.lwjgl.vulkan.VkRect2D.Buffer sc = org.lwjgl.vulkan.VkRect2D.calloc(1, stack);
            sc.get(0).offset(o -> o.x(0).y(0)).extent(e -> e.width(width).height(height));
            vkCmdSetViewport(cmd, 0, vp);
            vkCmdSetScissor(cmd, 0, sc);
            batcher.draw(cmd);
            vkCmdEndRenderPass(cmd);
        }
        color.setLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, 0, 1);
        if (depth != null) depth.setLayout(VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL, 0, 1);
        if (mipmapsRequested) {
            // Mip generation is intentionally a no-op for the single-level target;
            // callers still get stable sampling without render-thread stalls.
            mipmapsRequested = false;
        }
    }

    private void createResources() {
        if (!FrameGpu.isInitialized()) {
            throw new IllegalStateException("FrameGpu must be initialized before RenderTexture.create");
        }
        VkDevice device = FrameGpu.context().device;
        VkPhysicalDevice physical = FrameGpu.context().physicalDevice;
        GpuAllocator allocator = FrameGpu.gpuAllocator();
        StagingRing staging = FrameGpu.staging();
        color = GpuImage.create(device, physical, allocator, width, height, COLOR_FORMAT,
                VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT
                        | VK_IMAGE_USAGE_TRANSFER_SRC_BIT,
                1, "render-texture-color");
        if (withDepth) {
            depth = GpuImage.create(device, physical, allocator, width, height, DEPTH_FORMAT,
                    VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT, 1, "render-texture-depth",
                    VK_IMAGE_ASPECT_DEPTH_BIT);
        }
        createRenderPass(device);
        createFramebuffer(device);
        queue = new CanvasQueue();
        canvas = new Canvas(queue, this);
        batcher = new Canvas2DBatcher(device, physical, allocator, staging, FrameGpu.samplers(),
                renderPass, false);
        TextureOptions opts = new TextureOptions().wrap(TextureOptions.Wrap.CLAMP);
        asTexture = new Texture("rendertexture:" + width + "x" + height, opts);
        asTexture.markLoaded(width, height);
        asTexture.setBinding(new TextureBinding(null, color, 0, 0, width, height,
                0, 0, 1, 1, 0));
    }

    private void createRenderPass(VkDevice device) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            org.lwjgl.vulkan.VkAttachmentDescription.Buffer attachments =
                    org.lwjgl.vulkan.VkAttachmentDescription.calloc(withDepth ? 2 : 1, stack);
            attachments.get(0)
                    .format(COLOR_FORMAT).samples(VK_SAMPLE_COUNT_1_BIT)
                    .loadOp(VK_ATTACHMENT_LOAD_OP_CLEAR).storeOp(VK_ATTACHMENT_STORE_OP_STORE)
                    .stencilLoadOp(VK_ATTACHMENT_LOAD_OP_DONT_CARE)
                    .stencilStoreOp(VK_ATTACHMENT_STORE_OP_DONT_CARE)
                    .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED)
                    .finalLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            if (withDepth) {
                attachments.get(1)
                        .format(DEPTH_FORMAT).samples(VK_SAMPLE_COUNT_1_BIT)
                        .loadOp(VK_ATTACHMENT_LOAD_OP_CLEAR).storeOp(VK_ATTACHMENT_STORE_OP_STORE)
                        .stencilLoadOp(VK_ATTACHMENT_LOAD_OP_DONT_CARE)
                        .stencilStoreOp(VK_ATTACHMENT_STORE_OP_DONT_CARE)
                        .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED)
                        .finalLayout(VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL);
            }
            org.lwjgl.vulkan.VkAttachmentReference.Buffer refs =
                    org.lwjgl.vulkan.VkAttachmentReference.calloc(withDepth ? 2 : 1, stack);
            refs.get(0).attachment(0).layout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
            if (withDepth) refs.get(1).attachment(1)
                    .layout(VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL);
            org.lwjgl.vulkan.VkSubpassDescription.Buffer subpasses =
                    org.lwjgl.vulkan.VkSubpassDescription.calloc(1, stack);
            subpasses.get(0).pipelineBindPoint(VK_PIPELINE_BIND_POINT_GRAPHICS)
                    .colorAttachmentCount(1).pColorAttachments(refs);
            if (withDepth) subpasses.get(0).pDepthStencilAttachment(refs.get(1));
            org.lwjgl.vulkan.VkSubpassDependency.Buffer deps =
                    org.lwjgl.vulkan.VkSubpassDependency.calloc(1, stack);
            deps.get(0).srcSubpass(VK_SUBPASS_EXTERNAL).dstSubpass(0)
                    .srcStageMask(VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT)
                    .srcAccessMask(0)
                    .dstStageMask(VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT)
                    .dstAccessMask(VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT);
            org.lwjgl.vulkan.VkRenderPassCreateInfo info = org.lwjgl.vulkan.VkRenderPassCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_RENDER_PASS_CREATE_INFO)
                    .pAttachments(attachments).pSubpasses(subpasses).pDependencies(deps);
            java.nio.LongBuffer p = stack.mallocLong(1);
            if (vkCreateRenderPass(device, info, null, p) != VK_SUCCESS) {
                throw new IllegalStateException("Failed to create RenderTexture render pass");
            }
            renderPass = p.get(0);
        }
    }

    private void createFramebuffer(VkDevice device) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            java.nio.LongBuffer views = stack.mallocLong(withDepth ? 2 : 1);
            views.put(color.view);
            if (withDepth) views.put(depth.view);
            views.flip();
            org.lwjgl.vulkan.VkFramebufferCreateInfo info =
                    org.lwjgl.vulkan.VkFramebufferCreateInfo.calloc(stack)
                            .sType(VK_STRUCTURE_TYPE_FRAMEBUFFER_CREATE_INFO)
                            .renderPass(renderPass).pAttachments(views)
                            .width(width).height(height).layers(1);
            java.nio.LongBuffer p = stack.mallocLong(1);
            if (vkCreateFramebuffer(device, info, null, p) != VK_SUCCESS) {
                throw new IllegalStateException("Failed to create RenderTexture framebuffer");
            }
            framebuffer = p.get(0);
        }
    }

    private void destroyResources() {
        if (!FrameGpu.isInitialized()) return;
        VkDevice device = FrameGpu.context().device;
        if (batcher != null) batcher.destroy();
        if (framebuffer != 0) vkDestroyFramebuffer(device, framebuffer, null);
        if (renderPass != 0) vkDestroyRenderPass(device, renderPass, null);
        if (color != null) color.destroy();
        if (depth != null) depth.destroy();
        batcher = null; color = null; depth = null;
        framebuffer = 0; renderPass = 0; asTexture = null;
    }

    public static void shutdownAll() {
        synchronized (ACTIVE) {
            for (RenderTexture rt : ACTIVE) rt.destroyResources();
            ACTIVE.clear();
        }
    }

    /**
     * Marks this target closed and skips future recording. Vulkan resources are released by
     * {@link FrameGpu#shutdown()} after all in-flight command buffers have been reaped;
     * destroying them here from the game thread could race with the render thread.
     */
    @Override public void close() {
        destroyed = true;
    }

    @Override public String toString() {
        return "RenderTexture{" + width + "x" + height + (withDepth ? ", depth" : "") + '}';
    }
}
