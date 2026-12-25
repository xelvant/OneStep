package onestep.core;

import java.util.List;

public interface InputSource {
    boolean isKeyDown(int code);
    boolean wasKeyPressed(int code);
    boolean wasKeyReleased(int code);
    boolean isMouseDown(int btn);
    boolean wasMousePressed(int btn);
    boolean wasMouseReleased(int btn);
    double mouseX(); double mouseY();
    double mouseDX(); double mouseDY();
    double scroll(); double scrollX();
    List<Integer> typedChars();
    List<String> gamepads();
    float padAxis(String pad, int axis);
    boolean padDown(String pad, int btn);
    boolean padPressed(String pad, int btn);
    boolean padReleased(String pad, int btn);

    /** OS cursor visibility. Defaults keep the cursor visible for custom cursor implementations. */
    default void cursorVisible(boolean visible) { }
    default boolean cursorVisible() { return true; }

    /** Pointer lock for relative mouse look. Defaults keep the cursor unlocked. */
    default void cursorLocked(boolean locked) { }
    default boolean cursorLocked() { return false; }
}