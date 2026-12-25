package onestep.core;

import onestep.math.Color;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** CPU-side checks for the GLFW-backed window options in Config. */
class ConfigWindowTests {

    @Test
    void classifiesHostOsForFeatureGates() {
        assertEquals(Config.OS.WINDOWS, Config.os("Windows 11"));
        assertEquals(Config.OS.MACOS, Config.os("Mac OS X"));
        assertEquals(Config.OS.MACOS, Config.os("Darwin"));
        assertEquals(Config.OS.LINUX, Config.os("Linux"));
        assertEquals(Config.OS.UNKNOWN, Config.os("Plan9"));
        assertEquals(Config.OS.UNKNOWN, Config.os(null));
        assertEquals(Config.isWindows(), Config.supportsWindowColors());
    }

    @Test
    void windowDefaultsMatchTheLegacyEditorWindow() {
        Config cfg = Config.defaults();
        assertEquals("OneStep", cfg.title);
        assertEquals(1280, cfg.width);
        assertEquals(720, cfg.height);
        assertTrue(cfg.fullscreen == false);
        assertTrue(cfg.resizable);
        assertTrue(cfg.decorated);
        assertTrue(cfg.visible);
        assertTrue(cfg.focused);
        assertTrue(cfg.focusOnShow);
        assertTrue(cfg.autoIconify);
        assertEquals(1f, cfg.opacity, 1e-6f);
        assertNull(cfg.x);
        assertNull(cfg.y);
        assertNull(cfg.titleBarColor);
        assertNull(cfg.taskbarAccentColor);
        assertTrue(cfg.windowIcons.isEmpty());
    }

    @Test
    void fluentWindowSettingsAreRetained() {
        Config cfg = Config.defaults()
                .title("Window test")
                .size(900, 600)
                .position(40, 60)
                .resizable(false)
                .decorated(false)
                .alwaysOnTop(true)
                .visible(false)
                .focused(false)
                .focusOnShow(false)
                .autoIconify(false)
                .maximized(true)
                .transparentFramebuffer(true)
                .mousePassthrough(true)
                .opacity(0.25f)
                .minimumSize(320, 240)
                .maximumSize(1920, 1080)
                .aspectRatio(16, 9)
                .exclusiveFullscreen(true)
                .fullscreenMonitor(2)
                .fullscreenRefreshRate(144)
                .icon("icons/game.png")
                .titleBarColor("#123456")
                .taskbarAccentColor(Color.rgb(0.2f, 0.4f, 0.6f));

        assertEquals("Window test", cfg.title);
        assertEquals(900, cfg.width);
        assertEquals(600, cfg.height);
        assertEquals(Integer.valueOf(40), cfg.x);
        assertEquals(Integer.valueOf(60), cfg.y);
        assertFalse(cfg.resizable);
        assertFalse(cfg.decorated);
        assertTrue(cfg.alwaysOnTop);
        assertFalse(cfg.visible);
        assertFalse(cfg.focused);
        assertFalse(cfg.focusOnShow);
        assertFalse(cfg.autoIconify);
        assertTrue(cfg.maximized);
        assertTrue(cfg.transparentFramebuffer);
        assertTrue(cfg.mousePassthrough);
        assertEquals(0.25f, cfg.opacity, 1e-6f);
        assertEquals(320, cfg.minWidth);
        assertEquals(240, cfg.minHeight);
        assertEquals(1920, cfg.maxWidth);
        assertEquals(1080, cfg.maxHeight);
        assertEquals(16, cfg.aspectX);
        assertEquals(9, cfg.aspectY);
        assertTrue(cfg.exclusiveFullscreen);
        assertEquals(2, cfg.fullscreenMonitor);
        assertEquals(144, cfg.fullscreenRefreshRate);
        assertEquals(1, cfg.windowIcons.size());
        assertEquals("icons/game.png", cfg.windowIcons.get(0));
        assertEquals(Color.hex("#123456"), cfg.titleBarColor);
        assertEquals(Color.rgb(0.2f, 0.4f, 0.6f), cfg.taskbarAccentColor);

        cfg.positionCentered().titleBarColor((Color) null).taskbarAccentColor((String) null);
        assertNull(cfg.x);
        assertNull(cfg.y);
        assertNull(cfg.titleBarColor);
        assertNull(cfg.taskbarAccentColor);
    }

    @Test
    void opaqueValuesAreClampedToSafeGlfwRanges() {
        Config cfg = Config.defaults()
                .opacity(-2f)
                .minimumSize(0, 0)
                .maximumSize(-3, -3)
                .aspectRatio(-1, -1)
                .fullscreenMonitor(-5)
                .fullscreenRefreshRate(0);
        assertEquals(0f, cfg.opacity, 1e-6f);
        assertEquals(-1, cfg.minWidth);
        assertEquals(-1, cfg.minHeight);
        assertEquals(-1, cfg.maxWidth);
        assertEquals(-1, cfg.maxHeight);
        assertEquals(0, cfg.aspectX);
        assertEquals(0, cfg.aspectY);
        assertEquals(0, cfg.fullscreenMonitor);
        assertEquals(-1, cfg.fullscreenRefreshRate);
    }
}
