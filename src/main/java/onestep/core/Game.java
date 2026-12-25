package onestep.core;

import java.util.concurrent.*;
import java.util.function.Supplier;
import onestep.assets.Assets;
import onestep.internal.GlfwInputSource;

public final class Game {
    private static Game current;

    private final Config config;
    private core.Window coreWindow;
    private core.Renderer renderer;
    private core.Input oldInput;
    private final ExecutorService pool = Executors.newFixedThreadPool(Math.max(2, Runtime.getRuntime().availableProcessors()));
    private final ConcurrentLinkedQueue<Runnable> renderQueue = new ConcurrentLinkedQueue<>();
    private volatile boolean running = false;
    private boolean quitRequested = false;

    private FrameCallback loopCb;
    private FixedCallback fixedCb;
    private double fixedHz = 60;
    private FixedAccumulator accumulator = new FixedAccumulator(60, 5);
    // M3a: reuse one Frame view; the old per-frame allocation was outside any
    // documented callback contract and showed up in hot-path allocation audits.
    private final Frame frameState = new Frame();

    private final java.util.List<Runnable> resizeListeners = new CopyOnWriteArrayList<>();
    private final java.util.List<Runnable> focusListeners = new CopyOnWriteArrayList<>();
    private final java.util.List<Runnable> closeListeners = new CopyOnWriteArrayList<>();

    private Game(Config c){ config=c; }

    public static Game create(Config c){
        Game g = new Game(c);
        current = g;
        // Assets are often created before run(); honour the configured root now.
        if (c != null && c.assetRoot != null) Assets.root(c.assetRoot);
        return g;
    }
    public static Game current(){ return current; }

    public Config config(){ return config; }
    public core.Window coreWindow(){ return coreWindow; }
    public core.Renderer renderer(){ return renderer; }
    public core.Input oldInput(){ return oldInput; }

    public void loop(FrameCallback cb){ loopCb=cb; }
    public void fixedUpdate(double hz, FixedCallback cb){ fixedHz=hz; fixedCb=cb; accumulator = new FixedAccumulator(hz, 5); }

    public void onResize(Runnable cb){ resizeListeners.add(cb); }
    public void onFocus(Runnable cb){ focusListeners.add(cb); }
    public void onClose(Runnable cb){ closeListeners.add(cb); }

    public void runOnRenderThread(Runnable r){ renderQueue.add(r); }
    public <T> Future<T> runAsync(Supplier<T> s){ return pool.submit(s::get); }

    public void quit(){ quitRequested=true; running=false; }

    /** Toggles vsync at runtime (forces a swapchain rebuild); safe before {@link #run()}. */
    public void vsync(boolean enabled) {
        if (config != null) config.vsync = enabled;
        if (renderer != null) renderer.setVsync(enabled);
    }
    public boolean vsync(){ return config != null && config.vsync; }
    /** Present mode currently used by the swapchain: FIFO, IMMEDIATE or MAILBOX. */
    public String presentMode(){ return renderer != null ? renderer.presentModeName() : "FIFO"; }

    public void run(){
        coreWindow = new core.Window();
        coreWindow.init(config);
        core.ShaderAutoCompiler.compileAll();
        vulkan.VulkanContext.validationEnabled = config.validation;
        renderer = new core.Renderer();
        renderer.init(coreWindow, config);
        frameState.features(new onestep.gfx.RenderFeatures(renderer));
        // M1c: real GPU resources are owned by FrameGpu; the legacy Renderer only
        // calls the three one-line hooks in render().
        onestep.internal.gpu.FrameGpu.initialize(renderer, config.uploadBudgetMB);
        // Textures created before renderer.init() did not have a GPU owner when marked dirty.
        Assets.markAllDirty();
        // The renderer installs the GLFW callbacks; share that single Input owner.
        oldInput = renderer.input();

        onestep.core.Input.init(new GlfwInputSource(coreWindow, oldInput));
        Time.init();
        Assets.root(config.assetRoot);
        Resources.init();
        if (config != null && !config.audioEnabled) {
            onestep.audio.Audio.initNull(config.audio == null
                    ? onestep.audio.AudioConfig.defaults() : config.audio);
        } else {
            onestep.audio.Audio.init(config == null ? null : config.audio);
        }
        onestep.audio.Audio.focus(config == null || config.focused);

        running = true;
        long last = System.nanoTime();
        while (running && !renderer.shouldClose() && !quitRequested) {
            long now = System.nanoTime();
            float rawDt = (now-last)/1_000_000_000.0f;
            last = now;
            if (rawDt > 0.1f) rawDt = 0.1f;
            Time.update(rawDt);

            coreWindow.pollEvents();
            onestep.core.Input.computeFrameState();
            onestep.util.Scheduler.update(Time.delta());
            // drain render thread queue
            Runnable rq;
            while ((rq=renderQueue.poll()) != null) { try { rq.run(); } catch (Throwable t){ Log.error("render task", t); } }

            if (fixedCb != null) {
                accumulator.add(Time.unscaledDelta());
                accumulator.consume(dt -> {
                    onestep.gfx.Scene.current().fixedUpdate((float) dt);
                    fixedCb.fixed((float) dt);
                });
                Time.setAlpha((float)accumulator.alpha());
            } else {
                Time.setAlpha(0f);
            }

            if (loopCb != null) loopCb.frame(frameState, Time.delta());
            onestep.audio.Audio.update(Time.unscaledDelta());
            onestep.gfx.Scene.current().update(Time.delta());
            onestep.gfx.Scene.current().draw();

            renderer.update(Time.delta());
            renderer.render();
            renderer.endFrame(); // also ends the shared GLFW Input frame
            onestep.core.Input.endFrame();
            Time.endFrame();
        }

        // shutdown
        for (Runnable c : closeListeners) try { c.run(); } catch (Throwable t){}
        onestep.audio.Audio.shutdown();
        Resources.shutdownCheck();
        onestep.internal.gpu.FrameGpu.shutdown();
        renderer.cleanup();
        oldInput.destroy();
        coreWindow.destroy();
        pool.shutdownNow();
    }
}