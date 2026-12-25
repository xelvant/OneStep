package core;

import org.lwjgl.glfw.GLFWCharCallback;
import org.lwjgl.glfw.GLFWDropCallback;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;

import static org.lwjgl.glfw.GLFW.*;

/** GLFW mouse/keyboard state with per-frame edge flags. */
public final class Input {
    private final Window window;

    public double mouseX, mouseY;
    public double lastMouseX, lastMouseY;
    public double scrollY;

    private final boolean[] down = new boolean[3];
    private final boolean[] clicked = new boolean[3];
    private final boolean[] released = new boolean[3];
    private final Set<Integer> keysDown = new HashSet<>();
    private final Set<Integer> keysPressed = new HashSet<>();
    private final Set<Integer> keysReleased = new HashSet<>();
    private final List<String> typed = new ArrayList<>();
    private final Queue<String> droppedFiles = new ConcurrentLinkedQueue<>();
    private GLFWDropCallback dropCallback;
    private GLFWCharCallback charCallback;
    private boolean cursorVisible = true;
    private boolean cursorLocked;

    public Input(Window window) {
        this.window = window;
        long handle = window.handle;

        glfwSetCursorPosCallback(handle, (w, x, y) -> {
            mouseX = x;
            mouseY = y;
        });

        glfwSetMouseButtonCallback(handle, (w, button, action, mods) -> {
            if (button < 0 || button >= down.length) return;
            if (action == GLFW_PRESS) {
                down[button] = true;
                clicked[button] = true;
            } else if (action == GLFW_RELEASE) {
                down[button] = false;
                released[button] = true;
            }
        });

        glfwSetKeyCallback(handle, (w, key, scancode, action, mods) -> {
            if (action == GLFW_PRESS) {
                if (!keysDown.contains(key)) keysPressed.add(key);
                keysDown.add(key);
            } else if (action == GLFW_RELEASE) {
                keysDown.remove(key);
                keysReleased.add(key);
            }
            if (key == GLFW_KEY_F11 && action == GLFW_PRESS) window.toggleFullscreen();
        });

        charCallback = GLFWCharCallback.create((w, codepoint) -> typed.add(
                new String(Character.toChars(codepoint))));
        glfwSetCharCallback(handle, charCallback);
        glfwSetScrollCallback(handle, (w, xOffset, yOffset) -> scrollY += yOffset);

        dropCallback = GLFWDropCallback.create((w, count, names) -> {
            for (int i = 0; i < count; i++) {
                droppedFiles.add(GLFWDropCallback.getName(names, i));
            }
        });
        glfwSetDropCallback(handle, dropCallback);
    }

    /** Releases the native drop callback during shutdown. */
    public void destroy() {
        if (dropCallback != null) {
            glfwSetDropCallback(window.handle, null);
            dropCallback.free();
            dropCallback = null;
        }
        if (charCallback != null) {
            glfwSetCharCallback(window.handle, null);
            charCallback.free();
            charCallback = null;
        }
    }

    /** Shows or hides the OS cursor. Cursor position is reported in both cases. */
    public void showCursor(boolean visible) {
        cursorVisible = visible;
        if (cursorLocked && visible) {
            setCursorLocked(false);
        } else if (!cursorLocked) {
            applyCursorMode();
        }
    }

    public boolean cursorVisible() { return cursorVisible && !cursorLocked; }

    /**
     * Locks the cursor to the window for relative mouse look. This is distinct from
     * {@link #showCursor(boolean)}: hidden cursors are still clip-plane limited, while
     * a locked cursor keeps reporting movement and is used by FPS mode.
     */
    public void setCursorLocked(boolean locked) {
        if (cursorLocked == locked) return;
        cursorLocked = locked;
        if (locked) {
            glfwSetInputMode(window.handle, GLFW_CURSOR, GLFW_CURSOR_DISABLED);
            if (glfwRawMouseMotionSupported()) {
                glfwSetInputMode(window.handle, GLFW_RAW_MOUSE_MOTION, GLFW_TRUE);
            }
        } else {
            if (glfwRawMouseMotionSupported()) {
                glfwSetInputMode(window.handle, GLFW_RAW_MOUSE_MOTION, GLFW_FALSE);
            }
            applyCursorMode();
        }
        resetMouseDelta();
    }

    public boolean cursorLocked() { return cursorLocked; }

    private void applyCursorMode() {
        glfwSetInputMode(window.handle, GLFW_CURSOR,
                cursorVisible ? GLFW_CURSOR_NORMAL : GLFW_CURSOR_HIDDEN);
    }

    /** Suppresses the synthetic delta produced by entering or leaving pointer lock. */
    public void resetMouseDelta() {
        lastMouseX = mouseX;
        lastMouseY = mouseY;
    }

    /** Drains OS file-drop events delivered by GLFW. */
    public List<String> pollDroppedFiles() {
        List<String> result = new ArrayList<>();
        drainDroppedFilesInto(result);
        return result;
    }

    /** Render-thread variant that reuses the caller's list. Package-private by design. */
    void drainDroppedFilesInto(List<String> out) {
        out.clear();
        String path;
        while ((path = droppedFiles.poll()) != null) out.add(path);
    }

    public boolean isMouseDown(int button) {
        return button >= 0 && button < down.length && down[button];
    }

    public boolean wasClicked(int button) {
        return button >= 0 && button < clicked.length && clicked[button];
    }

    public boolean wasReleased(int button) {
        return button >= 0 && button < released.length && released[button];
    }

    public boolean isKeyDown(int key) {
        return keysDown.contains(key);
    }

    public boolean wasKeyPressed(int key) {
        return keysPressed.contains(key);
    }

    public boolean wasKeyReleased(int key) {
        return keysReleased.contains(key);
    }

    public List<String> typedChars() { return typed; }

    public boolean isControlDown() {
        return isKeyDown(GLFW_KEY_LEFT_CONTROL) || isKeyDown(GLFW_KEY_RIGHT_CONTROL);
    }

    /** Marks a mouse click as handled so lower-priority pickers ignore it. */
    public void consumeClick(int button) {
        if (button >= 0 && button < clicked.length) clicked[button] = false;
    }

    public float mouseDeltaX() {
        return (float) (mouseX - lastMouseX);
    }

    public float mouseDeltaY() {
        return (float) (mouseY - lastMouseY);
    }

    /** Clears edge-triggered state; call once after rendering each frame. */
    public void endFrame() {
        java.util.Arrays.fill(clicked, false);
        java.util.Arrays.fill(released, false);
        keysPressed.clear();
        keysReleased.clear();
        typed.clear();
        scrollY = 0;
        lastMouseX = mouseX;
        lastMouseY = mouseY;
    }
}
