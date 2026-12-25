package onestep.core;

import onestep.math.Color;

import java.util.ArrayList;
import java.util.List;

public class Config {
    public enum Backend { VULKAN }

    /** Host OS. Use {@link #os()}, {@link #isWindows()} etc. for platform-gated features. */
    public enum OS { WINDOWS, MACOS, LINUX, UNKNOWN }

    /** How the renderer initialises its scene. BLANK is the default for new games. */
    public enum SceneMode { BLANK, IMPORTED, EDITOR }

    /** Default edge length of one block-texture-array layer. */
    public static final int DEFAULT_BLOCK_TEXTURE_SIZE = 128;

    public String title = "OneStep";
    public int width = 1280, height = 720;
    /**
     * Logical (game-space) canvas resolution. When 0 (default) it follows {@code width/height}.
     * Set this to a fixed low res (e.g. 320x180) and keep {@code width/height} as the window
     * size to get automatic, crisp upscaling that fills the window.
     */
    public int logicalWidth = 0, logicalHeight = 0;
    public boolean fullscreen = false;
    public boolean vsync = true;
    public int msaa = 1;
    /** Per-frame GPU upload budget in MiB. Excess uploads are queued for the next frame. */
    public int uploadBudgetMB = 8;
    /** Edge length (px) of albedo/normal/roughness array layers used by chunk rendering. */
    public int blockTextureSize = DEFAULT_BLOCK_TEXTURE_SIZE;
    public float renderScale = 1.0f;
    public int targetFps = 0;
    public Backend backend = Backend.VULKAN;
    public boolean validation = true;
    public String assetRoot = "src/main/resources";
    /** Null disables audio entirely. Otherwise Audio.init() receives this config or defaults. */
    public onestep.audio.AudioConfig audio;
    public boolean audioEnabled = true;

    // ----------------------------------------------------------------- window
    // GLFW-backed equivalents of the useful JFrame window settings. Features that
    // GLFW cannot express (Swing components, LayoutManagers, etc.) are deliberately
    // not part of this config.

    /** Window position in screen pixels. Null means the platform default. */
    public Integer x, y;
    /** True exclusive fullscreen on {@link #fullscreenMonitor}; false keeps borderless windowed fullscreen. */
    public boolean exclusiveFullscreen = false;
    /** Zero-based monitor index for exclusive fullscreen. */
    public int fullscreenMonitor = 0;
    /** -1 keeps the monitor's current refresh rate. */
    public int fullscreenRefreshRate = -1;

    public boolean resizable = true;
    public boolean decorated = true;
    public boolean alwaysOnTop = false;
    public boolean visible = true;
    public boolean focused = true;
    public boolean focusOnShow = true;
    public boolean autoIconify = true;
    public boolean maximized = false;
    public boolean iconified = false;
    public boolean transparentFramebuffer = false;
    public boolean mousePassthrough = false;
    /** GLFW only supports window opacity on macOS; other platforms ignore it. */
    public float opacity = 1f;

    /** -1 means "don't care", matching GLFW_DONT_CARE. */
    public int minWidth = -1, minHeight = -1;
    public int maxWidth = -1, maxHeight = -1;
    /** 0/0 means unconstrained. */
    public int aspectX = 0, aspectY = 0;

    /** PNG/JPEG icons applied with glfwSetWindowIcon (classpath path or file path). */
    public final List<String> windowIcons = new ArrayList<>();

    /** Windows-only DWM caption/border colour. Null leaves the OS default. */
    public Color titleBarColor;
    /** Windows-only system taskbar/Start accent. Null never touches the registry. */
    public Color taskbarAccentColor;

    // Platform-specific GLFW hints, guarded by Config.isWindows()/isMacOS()/isLinux().
    public boolean cocoaRetinaFramebuffer = true;
    public boolean cocoaGraphicsSwitching = true;
    public boolean win32KeyboardMenu = false;
    public boolean win32ShowDefault = false;
    public String x11ClassName = "OneStep";
    public String x11InstanceName = "OneStep";

    // ------------------------------------------------------------------ scene
    /** Scene startup mode. Defaults to a truly empty scene; the editor opts in explicitly. */
    public SceneMode sceneMode = SceneMode.BLANK;
    /** Path used only when {@link #sceneMode} is IMPORTED. */
    public String scenePath;
    /** Name of the scene created for BLANK/IMPORTED modes. */
    public String sceneName = "scratch_scene";
    /** The OS cursor stays visible unless a game explicitly hides it. */
    public boolean cursorVisible = true;

    public static Config defaults() { return new Config(); }

    // --------------------------------------------------------------- os checks

    /** Detects the host OS from {@code os.name}. */
    public static OS os() { return os(System.getProperty("os.name", "")); }

    /** Pure OS-name classifier, useful for tests and user-gated feature choices. */
    public static OS os(String osName) {
        if (osName == null) return OS.UNKNOWN;
        String n = osName.toLowerCase(java.util.Locale.ROOT);
        // Darwin contains "win", so check macOS before Windows.
        if (n.contains("mac") || n.contains("darwin")) return OS.MACOS;
        if (n.contains("win")) return OS.WINDOWS;
        if (n.contains("linux")) return OS.LINUX;
        return OS.UNKNOWN;
    }

    public static boolean isWindows() { return os() == OS.WINDOWS; }
    public static boolean isMacOS() { return os() == OS.MACOS; }
    public static boolean isLinux() { return os() == OS.LINUX; }

    /** True when both Windows-only colour knobs can be applied on this host. */
    public static boolean supportsWindowColors() { return isWindows(); }

    // ------------------------------------------------------------ general api

    public Config title(String t){ title=t; return this; }
    public Config size(int w,int h){ width=w; height=h; return this; }
    /** Fixed logical canvas resolution (scaled to the window). 0x0 follows window size. */
    public Config logicalSize(int w,int h){ logicalWidth=Math.max(0,w); logicalHeight=Math.max(0,h); return this; }
    public Config fullscreen(boolean b){ fullscreen=b; return this; }
    public Config vsync(boolean b){ vsync=b; return this; }
    public Config msaa(int n){ msaa=n; return this; }
    public Config uploadBudgetMB(int n){ uploadBudgetMB=Math.max(1,n); return this; }
    /** Fluent setter for the block texture array edge length (clamped to 16..2048). */
    public Config blockTextureSize(int n){ blockTextureSize=Math.max(16, Math.min(2048, n)); return this; }
    public Config renderScale(float f){ renderScale=f; return this; }
    public Config targetFps(int n){ targetFps=n; return this; }
    public Config backend(Backend b){ backend=b; return this; }
    public Config validation(boolean b){ validation=b; return this; }
    public Config assetRoot(String p){ assetRoot=p; return this; }
    /** Enables audio with an explicit config. */
    public Config audio(onestep.audio.AudioConfig value){ audio=value; audioEnabled=true; return this; }
    /** Enables audio with defaults or disables it completely. */
    public Config audio(boolean enabled){ audioEnabled=enabled; return this; }

    // -------------------------------------------------------------- window api

    public Config position(int x, int y){ this.x=x; this.y=y; return this; }
    public Config positionCentered(){ x=null; y=null; return this; }
    public Config exclusiveFullscreen(boolean b){ exclusiveFullscreen=b; return this; }
    public Config fullscreenMonitor(int index){ fullscreenMonitor=Math.max(0,index); return this; }
    public Config fullscreenRefreshRate(int hz){ fullscreenRefreshRate=hz < 1 ? -1 : hz; return this; }

    public Config resizable(boolean b){ resizable=b; return this; }
    public Config decorated(boolean b){ decorated=b; return this; }
    public Config alwaysOnTop(boolean b){ alwaysOnTop=b; return this; }
    public Config visible(boolean b){ visible=b; return this; }
    public Config focused(boolean b){ focused=b; return this; }
    public Config focusOnShow(boolean b){ focusOnShow=b; return this; }
    public Config autoIconify(boolean b){ autoIconify=b; return this; }
    public Config maximized(boolean b){ maximized=b; return this; }
    public Config iconified(boolean b){ iconified=b; return this; }
    public Config transparentFramebuffer(boolean b){ transparentFramebuffer=b; return this; }
    public Config mousePassthrough(boolean b){ mousePassthrough=b; return this; }
    public Config opacity(float f){ opacity=Math.max(0f, Math.min(1f, f)); return this; }

    public Config minimumSize(int w, int h){ minWidth=limit(w); minHeight=limit(h); return this; }
    public Config maximumSize(int w, int h){ maxWidth=limit(w); maxHeight=limit(h); return this; }
    public Config aspectRatio(int x, int y){ aspectX=Math.max(0,x); aspectY=Math.max(0,y); return this; }

    public Config icon(String path){
        if (path != null && !path.isBlank() && !windowIcons.contains(path)) windowIcons.add(path);
        return this;
    }
    public Config icons(String... paths){
        if (paths != null) for (String p : paths) icon(p);
        return this;
    }

    /** Windows DWM title bar and border colour. No-op on other OSes. */
    public Config titleBarColor(Color c){ titleBarColor=c; return this; }
    public Config titleBarColor(String hex){ titleBarColor=hex == null ? null : Color.hex(hex); return this; }
    /** Windows taskbar/Start accent colour. No-op on other OSes. */
    public Config taskbarAccentColor(Color c){ taskbarAccentColor=c; return this; }
    public Config taskbarAccentColor(String hex){ taskbarAccentColor=hex == null ? null : Color.hex(hex); return this; }

    public Config cocoaRetinaFramebuffer(boolean b){ cocoaRetinaFramebuffer=b; return this; }
    public Config cocoaGraphicsSwitching(boolean b){ cocoaGraphicsSwitching=b; return this; }
    public Config win32KeyboardMenu(boolean b){ win32KeyboardMenu=b; return this; }
    public Config win32ShowDefault(boolean b){ win32ShowDefault=b; return this; }
    public Config x11Hints(String className, String instanceName){
        x11ClassName=className;
        x11InstanceName=instanceName;
        return this;
    }

    // ---------------------------------------------------------------- scene api

    public Config sceneMode(SceneMode m){ sceneMode = m == null ? SceneMode.BLANK : m; return this; }
    public Config scene(String path){
        scenePath = path;
        sceneMode = SceneMode.IMPORTED;
        return this;
    }
    public Config sceneName(String name){
        sceneName = name == null || name.isBlank() ? "scratch_scene" : name;
        return this;
    }
    public Config cursorVisible(boolean b){ cursorVisible=b; return this; }
    public Config editorScene(){ return sceneMode(SceneMode.EDITOR); }

    private static int limit(int v){ return v < 1 ? -1 : v; }
}
