package onestep.core;

import onestep.internal.CameraState;
import onestep.math.Ray;
import onestep.math.Vec2;
import onestep.math.Vec3;
import onestep.world.RayHit;
import onestep.world.World;
import java.util.*;

public final class Input {
    public enum Key {
        A(65), B(66), C(67), D(68), E(69), F(70), G(71), H(72), I(73), J(74), K(75), L(76), M(77),
        N(78), O(79), P(80), Q(81), R(82), S(83), T(84), U(85), V(86), W(87), X(88), Y(89), Z(90),
        SPACE(32), ENTER(257), ESCAPE(256), TAB(258), BACKSPACE(259), SHIFT(340), CONTROL(341), ALT(342),
        UP(265), DOWN(264), LEFT(263), RIGHT(262), F1(290), F5(294), F9(300), F11(302),
        NUM_0(48), NUM_1(49), NUM_2(50), NUM_3(51), NUM_4(52), NUM_5(53), NUM_6(54), NUM_7(55), NUM_8(56), NUM_9(57);
        public final int code;
        Key(int c){ code=c; }
    }
    public enum Button { LEFT, RIGHT, MIDDLE }
    public enum Axis { LEFT_X, LEFT_Y, RIGHT_X, RIGHT_Y, TRIGGER_LEFT, TRIGGER_RIGHT }
    public enum Stick { LEFT, RIGHT }

    private static InputSource source;
    private static final Map<String, Action> actions = new LinkedHashMap<>();
    private static final Map<String, Float> bufferWindow = new HashMap<>();
    private static final Map<String, Float> bufferExpiry = new HashMap<>();
    private static final Set<String> pressedThisFrame = new HashSet<>();
    private static final Set<String> releasedThisFrame = new HashSet<>();
    private static final Set<String> downThisFrame = new HashSet<>();

    public static void init(InputSource s){ source=s; prevDown.clear(); pressedThisFrame.clear(); releasedThisFrame.clear(); downThisFrame.clear(); bufferExpiry.clear(); }

    public static Action action(String name){ return actions.computeIfAbsent(name, Action::new); }

    public static class Action {
        public final String name;
        public final List<Key> keys = new ArrayList<>();
        public final List<Button> buttons = new ArrayList<>();
        public Key axisUp, axisDown, axisLeft, axisRight;
        public Stick stick;
        public Action(String n){ name=n; }
        public Action bind(Key k){ keys.add(k); return this; }
        public Action bind(Button b){ buttons.add(b); return this; }
        public Action bindAxis2D(Key up, Key down, Key left, Key right){ axisUp=up; axisDown=down; axisLeft=left; axisRight=right; return this; }
        public Action bindStick(Stick s){ stick=s; return this; }
    }

    public static void endFrame(){
        if (source == null) return;
        // compute action states
        pressedThisFrame.clear(); releasedThisFrame.clear(); downThisFrame.clear();
        for (Map.Entry<String, Action> e : actions.entrySet()) {
            String name = e.getKey();
            Action a = e.getValue();
            boolean wasDown = downThisFrame.contains(name); // placeholder not tracked previous; recompute
            // We'll track previous down in a map
        }
        // buffering expiry decrement
        // update buffer expiry
        Iterator<Map.Entry<String, Float>> expiry = bufferExpiry.entrySet().iterator();
        while (expiry.hasNext()) {
            Map.Entry<String, Float> e = expiry.next();
            float remaining = e.getValue() - (float) Time.unscaledDelta();
            if (remaining <= 0f) expiry.remove();
            else e.setValue(remaining);
        }
        // typed chars handled by source
    }

    // previous down state
    private static final Set<String> prevDown = new HashSet<>();

    static {
        // re-init endFrame logic placeholder
    }

    // We need proper state; redo endFrame below via static method replace? Instead implement methods.

    public static boolean isKeyDown(Key k){ return source != null && source.isKeyDown(k.code); }
    public static boolean wasKeyPressed(Key k){ return source != null && source.wasKeyPressed(k.code); }
    public static boolean wasKeyReleased(Key k){ return source != null && source.wasKeyReleased(k.code); }
    public static float heldTime(Key k){ return 0f; }

    public static List<Integer> typedChars(){ return source==null? List.of() : source.typedChars(); }
    public static void textInput(boolean on){ }

    /** Shows or hides the OS cursor. Mouse X/Y remain available for custom cursors. */
    public static void cursorVisible(boolean visible){ if (source != null) source.cursorVisible(visible); }
    public static boolean cursorVisible(){ return source == null || source.cursorVisible(); }

    /** Locks the cursor to the window for relative mouse look, as used by FPS mode. */
    public static void cursorLocked(boolean locked){ if (source != null) source.cursorLocked(locked); }
    public static boolean cursorLocked(){ return source != null && source.cursorLocked(); }

    public static double mouseX(){ return source==null?0:source.mouseX(); }
    public static double mouseY(){ return source==null?0:source.mouseY(); }
    public static double mouseDX(){ return source==null?0:source.mouseDX(); }
    public static double mouseDY(){ return source==null?0:source.mouseDY(); }
    public static double scroll(){ return source==null?0:source.scroll(); }
    public static double scrollX(){ return source==null?0:source.scrollX(); }

    public static boolean isMouseDown(Button b){ return source != null && source.isMouseDown(b.ordinal()); }
    public static boolean wasMousePressed(Button b){ return source != null && source.wasMousePressed(b.ordinal()); }
    public static boolean wasMouseReleased(Button b){ return source != null && source.wasMouseReleased(b.ordinal()); }

    // gamepads
    public static List<Gamepad> gamepads(){ if (source==null) return List.of(); List<Gamepad> res=new ArrayList<>(); for (String id : source.gamepads()) res.add(new Gamepad(id)); return res; }
    public static final class Gamepad {
        public final String id;
        public Gamepad(String id){ this.id=id; }
        public float axis(Axis a){ return source==null?0f:source.padAxis(id, a.ordinal()); }
        public boolean isDown(int btn){ return source!=null && source.padDown(id, btn); }
        public void rumble(float strength, int ms){ }
        public void deadzone(float f){ }
    }
    public static Gamepad pad(String id){ return new Gamepad(id); }
    public static float padAxis(String id, Axis a){ return source==null?0f:source.padAxis(id,a.ordinal()); }
    public static boolean padDown(String id, int btn){ return source!=null && source.padDown(id,btn); }

    public static boolean down(String name){ return downThisFrame.contains(name) || isActionDown(name); }
    public static boolean pressed(String name){
        if (bufferWindow.containsKey(name) && bufferExpiry.containsKey(name)) return true;
        return pressedThisFrame.contains(name);
    }
    public static boolean released(String name){ return releasedThisFrame.contains(name); }
    public static Object value(String name){
        Action a = actions.get(name);
        if (a == null) return 0f;
        // 2D axis?
        if (a.axisUp != null) {
            float x=0,y=0;
            if (isKeyDown(a.axisRight)) x += 1;
            if (isKeyDown(a.axisLeft)) x -= 1;
            if (isKeyDown(a.axisUp)) y += 1;
            if (isKeyDown(a.axisDown)) y -= 1;
            // normalize-ish
            return new Vec2(x,y);
        }
        if (a.stick != null) return new Vec2(0,0);
        // scalar
        for (Key k : a.keys) if (isKeyDown(k)) return 1f;
        for (Button b : a.buttons) if (isMouseDown(b)) return 1f;
        return 0f;
    }

    public static void buffer(String name, float seconds){ bufferWindow.put(name, seconds); }
    public static void coyote(String name, float seconds){ }

    public static void saveBindings(String path){ }
    public static void loadBindings(String path){ }
    public static void rebind(String name, Runnable listener){ }

    private static boolean isActionDown(String name){
        Action a = actions.get(name);
        if (a == null) return false;
        for (Key k : a.keys) if (isKeyDown(k)) return true;
        for (Button b : a.buttons) if (isMouseDown(b)) return true;
        if (a.axisUp != null) {
            return isKeyDown(a.axisUp)||isKeyDown(a.axisDown)||isKeyDown(a.axisLeft)||isKeyDown(a.axisRight);
        }
        return false;
    }

    // Proper per-frame state computation; call from Game loop before endFrame
    public static void computeFrameState(){
        pressedThisFrame.clear(); releasedThisFrame.clear(); downThisFrame.clear();
        for (Map.Entry<String, Action> e : actions.entrySet()) {
            String name = e.getKey();
            boolean now = isActionDown(name);
            boolean was = prevDown.contains(name);
            if (now) downThisFrame.add(name);
            if (now && !was) {
                pressedThisFrame.add(name);
                if (bufferWindow.containsKey(name)) bufferExpiry.put(name, bufferWindow.get(name));
            }
            if (!now && was) releasedThisFrame.add(name);
        }
        prevDown.clear();
        prevDown.addAll(downThisFrame);
    }

    // ------------------------------------------------------------ mouse world

    private static final Ray MOUSE_RAY_SCRATCH = new Ray();
    private static final RayHit MOUSE_HIT_SCRATCH = new RayHit();

    /** Ray through the current GLFW mouse position, in game/world space. */
    public static Ray mouseWorldRay() {
        Ray ray = new Ray();
        mouseWorldRay(ray);
        return ray;
    }

    /** Allocation-free variant of {@link #mouseWorldRay()}. */
    public static void mouseWorldRay(Ray out) {
        CameraState state = CameraState.current();
        double mx = mouseX();
        double my = mouseY();
        float sx = (float) (mx * state.viewportWidth / Math.max(1, state.windowWidth));
        float sy = (float) (my * state.viewportHeight / Math.max(1, state.windowHeight));
        if (!state.screenToRay(sx, sy, out)) {
            out.origin.set(0f, 0f, 0f);
            out.direction.set(0f, 0f, -1f);
        }
    }

    /** Intersection of the mouse ray with the horizontal plane {@code y = planeY}. */
    public static Vec3 mouseWorldPoint(float planeY) {
        Vec3 point = new Vec3();
        return mouseWorldPoint(planeY, point) ? point : null;
    }

    /** Allocation-free variant; returns false when parallel to the plane or behind the camera. */
    public static boolean mouseWorldPoint(float planeY, Vec3 out) {
        mouseWorldRay(MOUSE_RAY_SCRATCH);
        Ray ray = MOUSE_RAY_SCRATCH;
        if (Math.abs(ray.direction.y) < 1e-8f) return false;
        float t = (planeY - ray.origin.y) / ray.direction.y;
        if (t <= 0f) return false;
        out.set(ray.origin.x + ray.direction.x * t,
                planeY,
                ray.origin.z + ray.direction.z * t);
        return true;
    }

    /** Hit of the mouse ray against the voxel world; null when no world is active. */
    public static RayHit mouseBlock() {
        return mouseBlock(6f, MOUSE_HIT_SCRATCH) ? MOUSE_HIT_SCRATCH : null;
    }

    /** Allocation-free variant; {@code out.hit} is false when nothing was picked. */
    public static boolean mouseBlock(RayHit out) {
        return mouseBlock(6f, out);
    }

    /** Hit of the mouse ray with a custom pick distance. */
    public static RayHit mouseBlock(float maxDist) {
        return mouseBlock(maxDist, MOUSE_HIT_SCRATCH) ? MOUSE_HIT_SCRATCH : null;
    }

    /** Allocation-free variant with a custom pick distance. */
    public static boolean mouseBlock(float maxDist, RayHit out) {
        World world = World.current();
        if (world == null) { out.clear(); return false; }
        mouseWorldRay(MOUSE_RAY_SCRATCH);
        return world.raycast(MOUSE_RAY_SCRATCH.origin, MOUSE_RAY_SCRATCH.direction, maxDist, out);
    }
}
