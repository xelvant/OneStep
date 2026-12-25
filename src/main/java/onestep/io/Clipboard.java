package onestep.io;

import onestep.core.Game;
import onestep.core.GameException;

import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import java.awt.datatransfer.Transferable;

/** System clipboard text access via GLFW, with a best-effort AWT fallback. */
public final class Clipboard {
    private Clipboard() { }

    /** Returns clipboard text, or an empty string when no clipboard is available. */
    public static String text() {
        long handle = windowHandle();
        if (handle != 0L) {
            try {
                String value = org.lwjgl.glfw.GLFW.glfwGetClipboardString(handle);
                if (value != null) return value;
            } catch (Throwable ignored) {
                // GLFW is not initialized or not loadable; try the JDK clipboard.
            }
        }
        try {
            Transferable contents = systemClipboard().getContents(null);
            if (contents != null && contents.isDataFlavorSupported(DataFlavor.stringFlavor)) {
                Object value = contents.getTransferData(DataFlavor.stringFlavor);
                return value instanceof String text ? text : "";
            }
        } catch (Throwable ignored) {
            // Headless or unsupported platform: fall through to the empty result.
        }
        return "";
    }

    /** Sets clipboard text; silently does nothing when no clipboard implementation works. */
    public static void setText(String value) {
        String text = value == null ? "" : value;
        long handle = windowHandle();
        if (handle != 0L) {
            try {
                org.lwjgl.glfw.GLFW.glfwSetClipboardString(handle, text);
                return;
            } catch (Throwable ignored) {
                // GLFW is not initialized or not loadable; try the JDK clipboard.
            }
        }
        try {
            systemClipboard().setContents(new StringSelection(text), null);
        } catch (Throwable ignored) {
            // Headless or unsupported platform: never crash the caller.
        }
    }

    /** Image clipboard support is not implemented. */
    public static Object image() {
        throw new GameException("Clipboard: image() is NOT DONE (image clipboard unsupported)");
    }

    /** Image clipboard support is not implemented. */
    public static void setImage(Object image) {
        throw new GameException("Clipboard: setImage() is NOT DONE (image clipboard unsupported)");
    }

    private static java.awt.datatransfer.Clipboard systemClipboard() throws Exception {
        return java.awt.Toolkit.getDefaultToolkit().getSystemClipboard();
    }

    private static long windowHandle() {
        try {
            Game game = Game.current();
            if (game == null) return 0L;
            core.Window window = game.coreWindow();
            return window == null ? 0L : window.handle;
        } catch (Throwable ignored) {
            return 0L;
        }
    }
}
