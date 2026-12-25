package core;

import onestep.core.Config;
import onestep.core.Log;
import onestep.internal.WindowsNative;
import onestep.math.Color;
import org.lwjgl.PointerBuffer;
import org.lwjgl.glfw.GLFWImage;
import org.lwjgl.glfw.GLFWNativeWin32;
import org.lwjgl.glfw.GLFWVidMode;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import java.util.ArrayList;
import java.util.List;

import static org.lwjgl.glfw.GLFW.*;

public class Window {
    public long handle;
    public int width = 1280;
    public int height = 720;
    public boolean resized = false;
    public boolean fullscreen = true;

    private Config config;
    private long monitor;
    private GLFWVidMode videoMode;
    private int windowedX = 80, windowedY = 80, windowedW = 1280, windowedH = 720;

    /** Legacy path keeps the historical borderless-fullscreen editor window. */
    public void init() {
        init(Config.defaults().fullscreen(true));
    }

    public void init(Config cfg) {
        Config config = cfg == null ? Config.defaults().fullscreen(true) : cfg;
        this.config = config;
        if (!glfwInit()) throw new RuntimeException("Failed to init GLFW");

        monitor = selectMonitor(config);
        videoMode = glfwGetVideoMode(monitor);
        Log.info("Monitor refresh rate: %d Hz (config.fullscreen=%b)",
                videoMode == null ? 0 : videoMode.refreshRate(), config.fullscreen);
        fullscreen = config.fullscreen;
        windowedW = Math.max(1, config.width);
        windowedH = Math.max(1, config.height);
        windowedX = config.x == null ? 80 : config.x;
        windowedY = config.y == null ? 80 : config.y;

        applyHints(config);

        int windowWidth = windowedW, windowHeight = windowedH;
        long windowMonitor = MemoryUtil.NULL;
        if (fullscreen) {
            windowWidth = videoMode == null ? windowedW : videoMode.width();
            windowHeight = videoMode == null ? windowedH : videoMode.height();
            if (config.exclusiveFullscreen) windowMonitor = monitor;
        }

        handle = glfwCreateWindow(windowWidth, windowHeight,
                config.title == null ? "OneStep" : config.title, windowMonitor, MemoryUtil.NULL);
        if (handle == MemoryUtil.NULL) throw new RuntimeException("Failed to create window");
        width = windowWidth;
        height = windowHeight;

        glfwSetFramebufferSizeCallback(handle, (w, fw, fh) -> {
            this.width = fw;
            this.height = fh;
            this.resized = true;
        });
        // F11 toggle; the renderer's Input replaces this callback but forwards F11.
        glfwSetKeyCallback(handle, (w, key, scancode, action, mods) -> {
            if (key == GLFW_KEY_F11 && action == GLFW_PRESS) toggleFullscreen();
        });

        applyIcons(config.windowIcons);
        setSizeLimits(config.minWidth, config.minHeight, config.maxWidth, config.maxHeight);
        setAspectRatio(config.aspectX, config.aspectY);
        setAlwaysOnTop(config.alwaysOnTop);
        setMousePassthrough(config.mousePassthrough);
        setOpacity(config.opacity);

        if (!config.visible) glfwHideWindow(handle);
        if (!fullscreen && config.maximized) glfwMaximizeWindow(handle);
        if (!fullscreen && config.iconified) glfwIconifyWindow(handle);
        if (config.focused && config.visible && !fullscreen) glfwFocusWindow(handle);
        applyWindowColors(config);
    }

    /** GLFW-reported refresh rate of the selected monitor in Hz, or 0 when unknown. */
    public int refreshRate() { return videoMode == null ? 0 : videoMode.refreshRate(); }

    private void applyHints(Config config) {
        glfwDefaultWindowHints();
        glfwWindowHint(GLFW_CLIENT_API, GLFW_NO_API);
        boolean decorated = config.decorated && !(fullscreen && !config.exclusiveFullscreen);
        boolean resizable = config.resizable && !(fullscreen && !config.exclusiveFullscreen);
        glfwWindowHint(GLFW_DECORATED, gl(decorated));
        glfwWindowHint(GLFW_RESIZABLE, gl(resizable));
        glfwWindowHint(GLFW_VISIBLE, gl(config.visible));
        glfwWindowHint(GLFW_FOCUSED, gl(config.focused));
        glfwWindowHint(GLFW_FOCUS_ON_SHOW, gl(config.focusOnShow));
        glfwWindowHint(GLFW_AUTO_ICONIFY, gl(config.autoIconify));
        glfwWindowHint(GLFW_FLOATING, gl(config.alwaysOnTop));
        glfwWindowHint(GLFW_TRANSPARENT_FRAMEBUFFER, gl(config.transparentFramebuffer));
        glfwWindowHint(GLFW_MOUSE_PASSTHROUGH, gl(config.mousePassthrough));
        glfwWindowHint(GLFW_ICONIFIED, fullscreen ? GLFW_FALSE : gl(config.iconified));
        glfwWindowHint(GLFW_MAXIMIZED, fullscreen ? GLFW_FALSE : gl(config.maximized));
        if (config.exclusiveFullscreen && fullscreen && config.fullscreenRefreshRate > 0) {
            glfwWindowHint(GLFW_REFRESH_RATE, config.fullscreenRefreshRate);
        }

        // Platform-specific hints are never applied on the wrong OS.
        if (Config.isMacOS()) {
            glfwWindowHint(GLFW_COCOA_RETINA_FRAMEBUFFER, gl(config.cocoaRetinaFramebuffer));
            glfwWindowHint(GLFW_COCOA_GRAPHICS_SWITCHING, gl(config.cocoaGraphicsSwitching));
        } else if (Config.isWindows()) {
            glfwWindowHint(GLFW_WIN32_KEYBOARD_MENU, gl(config.win32KeyboardMenu));
            glfwWindowHint(GLFW_WIN32_SHOWDEFAULT, gl(config.win32ShowDefault));
        } else if (Config.isLinux()) {
            if (config.x11ClassName != null) glfwWindowHintString(GLFW_X11_CLASS_NAME, config.x11ClassName);
            if (config.x11InstanceName != null) glfwWindowHintString(GLFW_X11_INSTANCE_NAME, config.x11InstanceName);
        }
    }

    private long selectMonitor(Config config) {
        long primary = glfwGetPrimaryMonitor();
        PointerBuffer monitors = glfwGetMonitors();
        if (monitors == null || monitors.remaining() == 0) return primary;
        int index = Math.max(0, Math.min(config.fullscreenMonitor, monitors.remaining() - 1));
        return monitors.get(index);
    }

    private void applyIcons(List<String> paths) {
        if (paths == null || paths.isEmpty()) return;
        List<Loader.ImageData> loaded = new ArrayList<>();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            GLFWImage.Buffer images = GLFWImage.malloc(paths.size(), stack);
            int count = 0;
            for (String path : paths) {
                try {
                    Loader.ImageData image = Loader.loadImage(path, 4);
                    loaded.add(image);
                    images.get(count).set(image.width, image.height, image.pixels);
                    count++;
                } catch (Throwable t) {
                    Log.warn("Could not load window icon %s", path, t);
                }
            }
            if (count > 0) {
                images.limit(count);
                glfwSetWindowIcon(handle, images);
            }
        } finally {
            for (Loader.ImageData image : loaded) Loader.freeImage(image);
        }
    }

    private void applyWindowColors(Config cfg) {
        if (!Config.isWindows()) return;
        long hwnd = GLFWNativeWin32.glfwGetWin32Window(handle);
        if (hwnd == 0) return;
        if (cfg.titleBarColor != null) WindowsNative.applyTitleBarColor(hwnd, cfg.titleBarColor);
        if (cfg.taskbarAccentColor != null) WindowsNative.applyTaskbarAccent(cfg.taskbarAccentColor);
    }

    public void toggleFullscreen() {
        if (handle == 0) return;
        Config cfg = config == null ? Config.defaults() : config;
        if (fullscreen) {
            glfwSetWindowAttrib(handle, GLFW_DECORATED, gl(cfg.decorated));
            glfwSetWindowAttrib(handle, GLFW_RESIZABLE, gl(cfg.resizable));
            glfwSetWindowAttrib(handle, GLFW_FLOATING, gl(cfg.alwaysOnTop));
            glfwSetWindowMonitor(handle, MemoryUtil.NULL, windowedX, windowedY,
                    windowedW, windowedH, GLFW_DONT_CARE);
            width = windowedW;
            height = windowedH;
            fullscreen = false;
        } else {
            if (cfg.exclusiveFullscreen && monitor != 0) {
                int refresh = cfg.fullscreenRefreshRate > 0
                        ? cfg.fullscreenRefreshRate
                        : (videoMode == null ? GLFW_DONT_CARE : videoMode.refreshRate());
                glfwSetWindowMonitor(handle, monitor, 0, 0,
                        videoMode == null ? windowedW : videoMode.width(),
                        videoMode == null ? windowedH : videoMode.height(), refresh);
            } else {
                glfwSetWindowAttrib(handle, GLFW_DECORATED, GLFW_FALSE);
                glfwSetWindowAttrib(handle, GLFW_RESIZABLE, GLFW_FALSE);
                glfwSetWindowAttrib(handle, GLFW_FLOATING, GLFW_FALSE);
                glfwSetWindowMonitor(handle, MemoryUtil.NULL, 0, 0,
                        videoMode == null ? windowedW : videoMode.width(),
                        videoMode == null ? windowedH : videoMode.height(), GLFW_DONT_CARE);
            }
            width = videoMode == null ? windowedW : videoMode.width();
            height = videoMode == null ? windowedH : videoMode.height();
            fullscreen = true;
        }
        resized = true;
    }

    // -------------------------------------------------------------- runtime api

    public void setTitle(String title){ glfwSetWindowTitle(handle, title == null ? "" : title); }
    public void setResizable(boolean b){ glfwSetWindowAttrib(handle, GLFW_RESIZABLE, gl(b)); }
    public void setDecorated(boolean b){ glfwSetWindowAttrib(handle, GLFW_DECORATED, gl(b)); }
    public void setAlwaysOnTop(boolean b){ glfwSetWindowAttrib(handle, GLFW_FLOATING, gl(b)); }
    public void setMousePassthrough(boolean b){ glfwSetWindowAttrib(handle, GLFW_MOUSE_PASSTHROUGH, gl(b)); }
    public void setAutoIconify(boolean b){ glfwSetWindowAttrib(handle, GLFW_AUTO_ICONIFY, gl(b)); }
    public void setVisible(boolean b){ if (b) glfwShowWindow(handle); else glfwHideWindow(handle); }
    public void requestFocus(){ glfwFocusWindow(handle); }
    public void maximize(){ glfwMaximizeWindow(handle); }
    public void iconify(){ glfwIconifyWindow(handle); }

    /** GLFW supports window opacity on macOS only; other platforms keep the default. */
    public void setOpacity(float opacity) {
        if (!Config.isMacOS()) return;
        glfwSetWindowOpacity(handle, Math.max(0f, Math.min(1f, opacity)));
    }

    public void setSizeLimits(int minW, int minH, int maxW, int maxH) {
        glfwSetWindowSizeLimits(handle, minW, minH, maxW, maxH);
    }

    public void setAspectRatio(int xRatio, int yRatio) {
        if (xRatio > 0 && yRatio > 0) glfwSetWindowAspectRatio(handle, xRatio, yRatio);
    }

    /** Changes this window's DWM caption/border colour; Windows only. */
    public void setTitleBarColor(Color color) {
        if (!Config.isWindows()) return;
        WindowsNative.applyTitleBarColor(GLFWNativeWin32.glfwGetWin32Window(handle), color);
    }

    /** Changes the current user's Windows taskbar/Start accent; Windows only. */
    public void setTaskbarAccentColor(Color color) {
        WindowsNative.applyTaskbarAccent(color);
    }

    public Config config(){ return config; }
    public boolean isFullscreen(){ return fullscreen; }

    // ------------------------------------------------------------------ loop api

    public boolean shouldClose() { return glfwWindowShouldClose(handle); }
    public void pollEvents() { glfwPollEvents(); }

    public boolean isKeyPressed(int key) {
        return glfwGetKey(handle, key) == GLFW_PRESS;
    }

    /** Test/debug helper for the M3a minimize/restore validation scenario. */
    public void minimize() { glfwIconifyWindow(handle); }

    /** Test/debug helper for the M3a minimize/restore validation scenario. */
    public void restore() { glfwRestoreWindow(handle); glfwFocusWindow(handle); }

    /** Returns true if the framebuffer has zero size (minimized). */
    public boolean isMinimized() {
        int[] w = new int[1], h = new int[1];
        glfwGetFramebufferSize(handle, w, h);
        return w[0] == 0 || h[0] == 0;
    }

    public void getFramebufferSize(int[] w, int[] h) {
        glfwGetFramebufferSize(handle, w, h);
    }

    public void destroy() {
        if (handle != 0) {
            glfwDestroyWindow(handle);
            handle = 0;
        }
        glfwTerminate();
    }

    private static int gl(boolean b) { return b ? GLFW_TRUE : GLFW_FALSE; }
}
