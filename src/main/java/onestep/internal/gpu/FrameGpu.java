package onestep.internal.gpu;

import onestep.assets.Texture;
import onestep.core.Log;
import onestep.gfx2d.Canvas;
import onestep.internal.CameraState;
import onestep.internal.gfx2d.CanvasEngine;
import onestep.internal.gfx2d.SpritePass;
import onestep.internal.gfx3d.Draw3DPass;
import onestep.internal.gfx3d.Draw3DQueue;
import onestep.internal.world.ChunkPass;
import onestep.world.World;
import onestep.gfx2d.RenderTexture;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.vulkan.VkCommandBuffer;
import vulkan.VulkanContext;

import java.nio.ByteBuffer;
import java.util.concurrent.CompletableFuture;

import static org.lwjgl.vulkan.VK10.vkDeviceWaitIdle;
import static org.lwjgl.vulkan.VK10.vkResetCommandPool;

/**
 * Render-thread owner of the new GPU layer. Initialized from {@code Game.run()} after the
 * legacy Renderer is ready; the only Renderer changes are the three one-line hooks that
 * call {@link #beginFrame(VkCommandBuffer, int)}, {@link Overlay#record} and {@link #endFrame()}.
 */
public final class FrameGpu {
    private static FrameGpu instance;

    private final VulkanContext context;
    private final GpuAllocator allocator;
    private final StagingRing staging;
    private final SamplerCache samplers;
    private final TextureManager textures;
    private final SpritePass sprites;
    private final ChunkPass chunks;
    private final Draw3DPass draw3d;

    private static VkCommandBuffer currentCmd;
    private static int currentFrameIndex = -1;
    private static final onestep.math.Vec3 CAMERA_RIGHT = new onestep.math.Vec3();
    private static final onestep.math.Vec3 CAMERA_UP = new onestep.math.Vec3();

    private FrameGpu(core.Renderer renderer, int uploadBudgetMB, int blockTextureSize) {
        this.context = renderer.getContext();
        this.allocator = new GpuAllocator(new GpuAllocator.VulkanBackend(context.device, context.physicalDevice));
        this.staging = new StagingRing(context.device, allocator, VulkanContext.MAX_FRAMES_IN_FLIGHT,
                Math.max(1L, uploadBudgetMB) * 1024L * 1024L);
        this.samplers = new SamplerCache(context.device, context.physicalDevice, context.anisotropyAvailable);
        this.textures = new TextureManager(context, allocator, staging, samplers);
        CanvasEngine.initialize(context.device, context.physicalDevice, allocator, staging, samplers,
                renderer.getCompositeRenderPass());
        this.sprites = new SpritePass((onestep.internal.gfx2d.SpriteQueue) onestep.sprite.SpriteBatch.queue(), context.device,
                context.physicalDevice, allocator, staging, samplers, renderer.getHdrRenderPass());
        this.chunks = new ChunkPass(context.device, context.physicalDevice, allocator, staging, samplers,
                renderer.getHdrRenderPass(), renderer.getShadowRenderPass(),
                renderer.getShadowDescriptorLayout(), blockTextureSize);
        this.draw3d = new Draw3DPass(context.device, allocator, renderer.getHdrRenderPass(),
                renderer.getHdrDescriptorLayout(), renderer.getHdrDescriptorSet(), renderer,
                renderer.getShadowRenderPass(), renderer.getShadowDescriptorLayout(),
                renderer.getGlassRenderPass(), renderer.getGlassDescriptorLayout(),
                renderer.getGlassDescriptorSet());
    }

    /** Called once from Game.run() after renderer.init(); uses Config's default array size. */
    public static synchronized void initialize(core.Renderer renderer, int uploadBudgetMB) {
        initialize(renderer, uploadBudgetMB, onestep.core.Config.DEFAULT_BLOCK_TEXTURE_SIZE);
    }

    /** Overload used by hosts that carry a Config; keeps the old two-argument signature intact. */
    public static synchronized void initialize(core.Renderer renderer, int uploadBudgetMB,
                                               onestep.core.Config config) {
        initialize(renderer, uploadBudgetMB,
                config == null ? onestep.core.Config.DEFAULT_BLOCK_TEXTURE_SIZE : config.blockTextureSize);
    }

    /** Explicit array size overload (clamped by Config bounds). */
    public static synchronized void initialize(core.Renderer renderer, int uploadBudgetMB,
                                               int blockTextureSize) {
        if (instance != null) return;
        instance = new FrameGpu(renderer, uploadBudgetMB,
                Math.max(16, Math.min(2048, blockTextureSize)));
    }

    public static boolean isInitialized(){ return instance != null; }
    public static FrameGpu instance(){ return instance; }

    /** Called right after ctx.beginFrame() and before the first render pass. */
    public static void beginFrame(VkCommandBuffer cmd, int frameIndex, int width, int height) {
        FrameGpu gpu = instance();
        if (gpu == null) return;
        currentCmd = cmd;
        currentFrameIndex = frameIndex;
        Draw3DQueue.swap();
        gpu.staging.beginFrame(cmd, frameIndex);
        gpu.draw3d.prepare();
        // Shadow passes run after this hook in Renderer.render(); copy the submitted
        // Draw3D solids now so they can cast point/spot/sun shadows without allocating.
        gpu.draw3d.uploadShadowFrame(Draw3DQueue.renderData());
        gpu.chunks.tick(frameIndex);
        onestep.world.World world = onestep.world.World.current();
        if (world != null) world.processMeshes(world.meshBudgetPerFrame());
        gpu.textures.processDirty(frameIndex);
        FontManager.process(cmd);
        Overlay.flushToCanvas(CanvasEngine.screenQueue());
        Overlay.clear();
        CanvasEngine.prepareScreen(cmd, width, height);
    }

    /** Records offscreen Canvas targets before the main HDR pass. */
    public static void recordOffscreen(VkCommandBuffer cmd){
        RenderTexture.recordAll(cmd);
    }

    /** Records world-space sprites into the HDR pass; call outside any render pass. */
    public static void prepareSprites(VkCommandBuffer cmd, Matrix4f view, Matrix4f proj,
                                      Vector3f right, Vector3f up, int width, int height){
        FrameGpu gpu = instance();
        if (gpu == null) return;
        CAMERA_RIGHT.set(right.x, right.y, right.z);
        CAMERA_UP.set(up.x, up.y, up.z);
        gpu.sprites.setCamera(view, proj, CAMERA_RIGHT, CAMERA_UP, width, height);
        gpu.sprites.prepare(cmd);
    }

    /** Uploads camera matrices and culls chunk draws; call outside the HDR render pass. */
    public static void prepareChunks(VkCommandBuffer cmd, Matrix4f view, Matrix4f proj, CameraState camera) {
        FrameGpu gpu = instance();
        if (gpu == null || World.current() == null) return;
        gpu.chunks.setCamera(view, proj);
        gpu.chunks.prepare(camera);
    }

    /** Records chunk meshes inside the HDR render pass. */
    public static void recordChunks(VkCommandBuffer cmd) {
        FrameGpu gpu = instance();
        if (gpu != null) gpu.chunks.record(cmd);
    }

    /** Records M3x immediate geometry inside the HDR render pass. */
    public static void recordDraw3D(VkCommandBuffer cmd) {
        FrameGpu gpu = instance();
        if (gpu != null) gpu.draw3d.record(cmd, currentFrameIndex, Draw3DQueue.renderData());
    }

    /** True when the current snapshot contains deferred frosted-glass geometry. */
    public static boolean hasGlass() {
        FrameGpu gpu = instance();
        return gpu != null && gpu.draw3d.hasGlass(Draw3DQueue.renderData());
    }

    /** Records deferred frosted-glass geometry inside the second HDR pass. */
    public static void recordDraw3DGlass(VkCommandBuffer cmd) {
        FrameGpu gpu = instance();
        if (gpu != null) gpu.draw3d.recordGlass(cmd, currentFrameIndex, Draw3DQueue.renderData());
    }

    public static void attachWorld(World world) {
        FrameGpu gpu = instance();
        if (gpu != null) gpu.chunks.attach(world);
    }

    /** Called inside the HDR render pass, after the scene's transparent geometry. */
    public static void recordSprites(VkCommandBuffer cmd){
        FrameGpu gpu = instance();
        if (gpu != null) gpu.sprites.record(cmd);
    }

    /** Called after the last render pass, before ctx.endFrame(). */
    public static void endFrame() {
        if (instance() == null) return;
        instance().staging.endFrame();
        currentCmd = null;
        currentFrameIndex = -1;
    }

    public void markTextureDirty(Texture texture){ textures.markDirty(texture); }
    public ByteBuffer readPixelsBlocking(Texture texture){ return textures.readPixelsBlocking(texture); }
    public CompletableFuture<ByteBuffer> readPixelsAsync(Texture texture){
        return textures.readPixelsAsync(texture, currentFrameIndex >= 0 ? currentFrameIndex : 0);
    }

    public static VkCommandBuffer currentCommandBuffer(){ return currentCmd; }
    public static int currentFrameIndex(){ return currentFrameIndex; }
    public static StagingRing staging(){ return instance().staging; }
    public static TextureManager textures(){ return instance().textures; }
    public static SamplerCache samplers(){ return instance().samplers; }
    public static VulkanContext context(){ return instance().context; }
    public static GpuAllocator gpuAllocator(){ return instance().allocator; }
    public static Canvas canvas(){ return CanvasEngine.screenCanvas(); }

    public String stats(){
        return allocator.stats() + " | " + staging.stats() + " | " + textures.stats()
                + " | fontAtlases=" + FontManager.atlasCount()
                + " | canvas " + CanvasEngine.screenStats()
                + " | sprites " + sprites.batcher().stats()
                + " | chunks " + chunks.stats()
                + " | " + draw3d.stats();
    }

    public GpuAllocator allocator(){ return allocator; }
    public StagingRing stagingRing(){ return staging; }
    public TextureManager textureManager(){ return textures; }

    /** Called from Game.run() before renderer.cleanup() destroys the device. */
    public static synchronized void shutdown() {
        FrameGpu gpu = instance;
        if (gpu == null) return;
        vkDeviceWaitIdle(gpu.context.device);
        // Reset recorded command buffers before destroying M2 resources so validation does not
        // report them as still in use by the final submitted frame.
        vkResetCommandPool(gpu.context.device, gpu.context.commandPool, 0);
        RenderTexture.shutdownAll();
        CanvasEngine.shutdown();
        gpu.chunks.destroy();
        gpu.draw3d.destroy();
        gpu.sprites.destroy();
        FontManager.shutdown();
        gpu.textures.shutdown();
        gpu.staging.shutdown();
        gpu.allocator.assertClean();
        Log.info("FrameGpu shutdown: 0 leaks");
        instance = null;
        currentCmd = null;
        currentFrameIndex = -1;
        Overlay.clear();
    }

    /** Alias for hosts that use dispose() terminology; routes through the single shutdown path. */
    public static void dispose() { shutdown(); }
}
