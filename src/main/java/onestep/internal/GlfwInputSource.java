package onestep.internal;

import onestep.core.InputSource;
// fully qualified
import java.util.*;

public class GlfwInputSource implements InputSource {
    private final core.Window w;
    private final core.Input old;
    private final List<Integer> typed = new ArrayList<>();
    public GlfwInputSource(core.Window w, core.Input old){ this.w=w; this.old=old; }

    public boolean isKeyDown(int code){ return old.isKeyDown(code); }
    public boolean wasKeyPressed(int code){ return old.wasKeyPressed(code); }
    public boolean wasKeyReleased(int code){ return old.wasKeyReleased(code); }
    public boolean isMouseDown(int btn){ return old.isMouseDown(btn); }
    public boolean wasMousePressed(int btn){ return old.wasClicked(btn); }
    public boolean wasMouseReleased(int btn){ return old.wasReleased(btn); }
    // Mouse events arrive in framebuffer pixels; expose them in logical canvas space
    // so UI hit-testing matches the auto-scaled canvas at any window size.
    public double mouseX(){ return old.mouseX / onestep.internal.gfx2d.CanvasEngine.scaleX(); }
    public double mouseY(){ return old.mouseY / onestep.internal.gfx2d.CanvasEngine.scaleY(); }
    public double mouseDX(){ return old.mouseDeltaX() / onestep.internal.gfx2d.CanvasEngine.scaleX(); }
    public double mouseDY(){ return old.mouseDeltaY() / onestep.internal.gfx2d.CanvasEngine.scaleY(); }
    public double scroll(){ return old.scrollY; }
    public double scrollX(){ return 0; }
    public List<Integer> typedChars(){
        typed.clear();
        for (String s : old.typedChars()) {
            for (int i = 0; i < s.length(); ) {
                int cp = s.codePointAt(i);
                typed.add(cp);
                i += Character.charCount(cp);
            }
        }
        return typed;
    }
    public List<String> gamepads(){ return List.of(); }
    public float padAxis(String pad, int axis){ return 0f; }
    public boolean padDown(String pad, int btn){ return false; }
    public boolean padPressed(String pad, int btn){ return false; }
    public boolean padReleased(String pad, int btn){ return false; }
    public void cursorVisible(boolean visible){ old.showCursor(visible); }
    public boolean cursorVisible(){ return old.cursorVisible(); }
    public void cursorLocked(boolean locked){ old.setCursorLocked(locked); }
    public boolean cursorLocked(){ return old.cursorLocked(); }
}