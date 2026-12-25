package core;

public class Main {
    public static void main(String[] args) {
        Window window = new Window();
        window.init();

        ShaderAutoCompiler.compileAll();

        Renderer renderer = new Renderer();
        renderer.init(window);

        Iteration loop = new Iteration(window, renderer);
        loop.run();

        renderer.cleanup();
        window.destroy();
    }
}