package core;

import org.lwjgl.glfw.GLFW;

public class Iteration {
    private Window window;
    private Renderer renderer;
    private boolean running = true;

    public Iteration(Window window, Renderer renderer) {
        this.window = window;
        this.renderer = renderer;
    }

    public void run() {
        long lastTime = System.nanoTime();
        while (running && !renderer.shouldClose()) {
            long now = System.nanoTime();
            float dt = (now - lastTime) / 1_000_000_000.0f;
            lastTime = now;
            if (dt > 0.1f) dt = 0.1f;

            window.pollEvents();
            renderer.update(dt);
            renderer.render();
            renderer.endFrame();

            // ESC to close
            if (window.isKeyPressed(GLFW.GLFW_KEY_ESCAPE)) running = false;
        }
    }

    public void stop() { running = false; }
}