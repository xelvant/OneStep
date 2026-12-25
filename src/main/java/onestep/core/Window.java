package onestep.core;

// fully qualified core.Window

public final class Window {
    private Window(){}

    private static core.Window cw(){ return Game.current().coreWindow(); }

    public static onestep.math.Vec2i size(){ return new onestep.math.Vec2i(cw().width,cw().height); }
    public static int width(){ return cw().width; }
    public static int height(){ return cw().height; }
    public static onestep.math.Vec2i framebufferSize(){
        int[] w=new int[1],h=new int[1]; cw().getFramebufferSize(w,h); return new onestep.math.Vec2i(w[0],h[0]);
    }
    public static float dpiScale(){ return 1.0f; }
    /** GLFW-reported refresh rate of the current monitor in Hz, or 0 when unknown. */
    public static int refreshRate(){ return cw().refreshRate(); }
    public static void setTitle(String s){ org.lwjgl.glfw.GLFW.glfwSetWindowTitle(cw().handle, s); }
    public static void setIcon(onestep.assets.Texture t){ }
    public static void setFullscreen(boolean b){
        if (b != cw().fullscreen) cw().toggleFullscreen();
    }
    public static void toggleFullscreen(){ cw().toggleFullscreen(); }
    public static void setBorderless(boolean b){ }
    public static void setResizable(boolean b){ }
    public static void setCursor(Cursor c){ }
    public static void setCursorMode(CursorMode m){
        if (m == CursorMode.LOCKED) {
            Input.cursorLocked(true);
        } else if (m == CursorMode.HIDDEN) {
            Input.cursorVisible(false);
            Input.cursorLocked(false);
        } else {
            Input.cursorVisible(true);
        }
    }
    public static java.util.List<Monitor> monitors(){ return java.util.List.of(); }
    public static void moveToMonitor(int i){ }
    public static void setVideoMode(VideoMode m){ }
    public static String clipboardText(){ return ""; }
    public static void setClipboardText(String s){ org.lwjgl.glfw.GLFW.glfwSetClipboardString(cw().handle, s); }

    private static final java.util.List<java.util.function.Consumer<java.util.List<java.nio.file.Path>>> fileDropCallbacks =
            new java.util.concurrent.CopyOnWriteArrayList<>();

    /**
     * Adds a file-drop listener. The legacy renderer installs the single GLFW drop callback and
     * queues paths in {@code core.Input}; listeners are notified when those queued paths are
     * consumed through {@link #pollDroppedFiles()}, so existing import behaviour stays intact.
     */
    public static void onFileDrop(java.util.function.Consumer<java.util.List<java.nio.file.Path>> callback){
        if (callback == null) return;
        fileDropCallbacks.add(callback);
    }

    /** Replaces all file-drop listeners with {@code callback} (or clears them when null). */
    public static void setFileDropCallback(java.util.function.Consumer<java.util.List<java.nio.file.Path>> callback){
        fileDropCallbacks.clear();
        onFileDrop(callback);
    }

    /**
     * Drains dropped paths from the existing GLFW-backed {@code core.Input} queue.
     * Returns an empty list when no game/window is present. Draining consumes the events,
     * so the legacy importer will not see paths taken by this call.
     */
    public static java.util.List<java.nio.file.Path> pollDroppedFiles(){
        core.Input legacy = legacyInput();
        if (legacy == null) return java.util.List.of();
        java.util.List<String> raw;
        try { raw = legacy.pollDroppedFiles(); } catch (Throwable ignored) { return java.util.List.of(); }
        if (raw == null || raw.isEmpty()) return java.util.List.of();
        java.util.List<java.nio.file.Path> paths = new java.util.ArrayList<>(raw.size());
        for (String value : raw) {
            if (value == null || value.isBlank()) continue;
            try { paths.add(java.nio.file.Path.of(value)); }
            catch (RuntimeException ignored) { /* skip malformed paths */ }
        }
        if (paths.isEmpty()) return java.util.List.of();
        java.util.List<java.nio.file.Path> snapshot = java.util.List.copyOf(paths);
        for (java.util.function.Consumer<java.util.List<java.nio.file.Path>> callback : fileDropCallbacks) {
            try { callback.accept(snapshot); } catch (Throwable ignored) { /* user callback */ }
        }
        return snapshot;
    }

    /** Alias for {@link #pollDroppedFiles()}. */
    public static java.util.List<java.nio.file.Path> consumeDroppedFiles(){ return pollDroppedFiles(); }

    private static core.Input legacyInput(){
        try {
            Game game = Game.current();
            return game == null ? null : game.oldInput();
        } catch (Throwable ignored) {
            return null;
        }
    }

    public enum CursorMode { NORMAL, HIDDEN, LOCKED }
    public static final class Monitor { }
    public static final class VideoMode { }
    public static final class Cursor { }
}