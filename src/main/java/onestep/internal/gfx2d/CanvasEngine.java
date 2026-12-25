package onestep.internal.gfx2d;

import onestep.gfx2d.Canvas;
import onestep.internal.gpu.GpuAllocator;
import onestep.internal.gpu.SamplerCache;
import onestep.internal.gpu.StagingRing;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkPhysicalDevice;

/** Render-thread owner of the screen-space Canvas batcher and its input queue. */
public final class CanvasEngine {
    private static final CanvasQueue SCREEN_QUEUE = new CanvasQueue();
    private static Canvas2DBatcher screen;
    private static Canvas screenCanvas;
    /** Logical (window-independent) canvas size from Config; scaled to the framebuffer each frame. */
    private static int logicalWidth = 1280, logicalHeight = 720;
    private static int width = 1, height = 1;
    private static float scaleX = 1f, scaleY = 1f;

    private CanvasEngine() { }

    public static void initialize(VkDevice device, VkPhysicalDevice physicalDevice,
                                  GpuAllocator allocator, StagingRing staging,
                                  SamplerCache samplers, long compositeRenderPass) {
        if (screen != null) return;
        onestep.core.Game game = onestep.core.Game.current();
        onestep.core.Config cfg = game == null ? null : game.config();
        if (cfg != null) {
            int lw = cfg.logicalWidth > 0 ? cfg.logicalWidth : cfg.width;
            int lh = cfg.logicalHeight > 0 ? cfg.logicalHeight : cfg.height;
            logicalWidth = Math.max(1, lw);
            logicalHeight = Math.max(1, lh);
        }
        screen = new Canvas2DBatcher(device, physicalDevice, allocator, staging, samplers,
                compositeRenderPass, false);
        screenCanvas = Canvas.screen();
    }

    public static Canvas screenCanvas(){ return screenCanvas; }
    public static CanvasQueue screenQueue(){ return SCREEN_QUEUE; }
    /** Logical canvas coordinates; drawing in this space always fills the window. */
    public static int width(){ return logicalWidth; }
    public static int height(){ return logicalHeight; }
    /** Framebuffer size in physical pixels. */
    public static int pixelWidth(){ return width; }
    public static int pixelHeight(){ return height; }
    public static float scaleX(){ return scaleX; }
    public static float scaleY(){ return scaleY; }

    /** Called in FrameGpu.beginFrame; collects the previous game-loop commands. */
    public static void prepareScreen(VkCommandBuffer cmd, int w, int h) {
        width = Math.max(1, w);
        height = Math.max(1, h);
        scaleX = (float) width / Math.max(1, logicalWidth);
        scaleY = (float) height / Math.max(1, logicalHeight);
        if (screen == null) return;
        screen.begin(width, height, scaleX, scaleY);
        SCREEN_QUEUE.flush(screen);
        screen.prepare(cmd);
    }

    /** Called from the composite pass hook. */
    public static void recordScreen(VkCommandBuffer cmd) {
        if (screen != null) screen.draw(cmd);
    }

    public static Canvas2DBatcher.FlushStats screenStats(){
        return screen == null ? new Canvas2DBatcher.FlushStats() : screen.stats();
    }

    public static void shutdown() {
        if (screen != null) screen.destroy();
        screen = null;
        screenCanvas = null;
        SCREEN_QUEUE.clear();
    }
}
