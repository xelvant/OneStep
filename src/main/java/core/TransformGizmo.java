package core;

import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

import static org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_G;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_R;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_S;
import static org.lwjgl.glfw.GLFW.GLFW_MOUSE_BUTTON_LEFT;
import static org.lwjgl.glfw.GLFW.GLFW_MOUSE_BUTTON_RIGHT;

/**
 * Blender-style transform gizmo, ported from CryoTheatre's TransformGizmo.
 *
 * <p>Host-side only: computes hover/drag state against the viewport mouse and applies
 * position/rotation/scale edits through {@link Target}. The renderer reads {@link #origin},
 * {@link #size}, {@link #mode}, {@link #hoveredAxis} and {@link #activeAxis} to draw handles.
 *
 * <p>Hotkeys: G = translate, R = rotate, S = scale. Drag a handle with the left mouse button;
 * right-click or ESC cancels a drag and restores the transform it started from.
 */
public class TransformGizmo {

    public enum Mode { TRANSLATE, ROTATE, SCALE }
    public enum Axis { X, Y, Z }

    /**
     * The thing being edited. Entity and spotlight/locator targets adapt their own storage;
     * beginEdit/endEdit let the host record undo history around a drag.
     */
    public interface Target {
        Vector3f position();
        Vector3f rotation();
        Vector3f scale();
        void setPosition(Vector3f value);
        void setRotation(Vector3f value);
        void setScale(Vector3f value);
        boolean allowRotateScale();
        void beginEdit();
        void endEdit();
    }

    public Mode mode = Mode.TRANSLATE;
    public Axis hoveredAxis = null;
    public Axis activeAxis = null;
    public boolean dragging = false;

    /** World-space gizmo placement, computed every update for the renderer and hit-testing. */
    public final Vector3f origin = new Vector3f();
    public float size = 1f;

    private boolean gWasPressed, rWasPressed, sWasPressed;
    private TransformState dragStart = null;
    private final Vector3f axisWorld = new Vector3f(1f, 0f, 0f);
    private final Vector3f dragStartOrigin = new Vector3f();
    private float dragStartAxisOffset = 0f;
    private float dragStartAngle = 0f;

    private static final float HANDLE_SCREEN_RADIUS = 12f;
    private static final float RING_RADIUS = 0.82f;
    private static final float ROTATE_SENSITIVITY = 1f;

    public void update(Input input, Camera camera, int width, int height,
                       Target target, boolean overUI) {
        if (target == null) {
            dragging = false;
            hoveredAxis = null;
            activeAxis = null;
            gWasPressed = input.isKeyDown(GLFW_KEY_G);
            rWasPressed = input.isKeyDown(GLFW_KEY_R);
            sWasPressed = input.isKeyDown(GLFW_KEY_S);
            return;
        }

        boolean locatorLike = !target.allowRotateScale();
        if (locatorLike && mode != Mode.TRANSLATE) mode = Mode.TRANSLATE;

        if (!dragging) {
            boolean g = input.isKeyDown(GLFW_KEY_G);
            boolean r = input.isKeyDown(GLFW_KEY_R);
            boolean s = input.isKeyDown(GLFW_KEY_S);
            if (g && !gWasPressed) mode = Mode.TRANSLATE;
            if (target.allowRotateScale() && r && !rWasPressed) mode = Mode.ROTATE;
            if (target.allowRotateScale() && s && !sWasPressed) mode = Mode.SCALE;
            gWasPressed = g;
            rWasPressed = r;
            sWasPressed = s;
        }

        origin.set(target.position());
        size = gizmoSize(camera);

        if (dragging) {
            boolean cancelled = input.wasClicked(GLFW_MOUSE_BUTTON_RIGHT)
                    || input.wasKeyPressed(GLFW_KEY_ESCAPE);
            boolean released = !input.isMouseDown(GLFW_MOUSE_BUTTON_LEFT);
            if (cancelled || released) {
                if (cancelled && dragStart != null) {
                    target.setPosition(dragStart.position);
                    target.setRotation(dragStart.rotation);
                    target.setScale(dragStart.scale);
                }
                dragging = false;
                activeAxis = null;
                dragStart = null;
                target.endEdit();
                return;
            }
            applyDrag(input, camera, width, height, target);
            return;
        }

        if (overUI) {
            hoveredAxis = null;
            return;
        }

        hoveredAxis = pickHandle(input, camera, width, height);

        if (input.wasClicked(GLFW_MOUSE_BUTTON_LEFT) && hoveredAxis != null) {
            input.consumeClick(GLFW_MOUSE_BUTTON_LEFT);
            dragging = true;
            activeAxis = hoveredAxis;
            dragStart = new TransformState(target.position(), target.rotation(), target.scale());
            dragStartOrigin.set(origin);
            axisWorld.set(axisVector(activeAxis));
            dragStartAxisOffset = axisIntersectionOffset(input, camera, width, height, axisWorld);
            if (mode == Mode.ROTATE) {
                float[] gs = worldToScreen(camera, width, height, origin);
                dragStartAngle = gs == null ? 0f : (float) Math.atan2(
                        input.mouseY - gs[1], input.mouseX - gs[0]);
            }
            target.beginEdit();
        }
    }

    /** Screen-space handle the mouse is over, or null. */
    private Axis pickHandle(Input input, Camera camera, int width, int height) {
        float best = HANDLE_SCREEN_RADIUS;
        Axis bestAxis = null;
        for (Axis axis : Axis.values()) {
            Vector3f tip = handleTipWorld(input, camera, width, height, axis);
            if (tip == null) continue;
            float[] screen = worldToScreen(camera, width, height, tip);
            if (screen == null) continue;
            float d = distance((float) input.mouseX, (float) input.mouseY, screen[0], screen[1]);
            if (d < best) {
                best = d;
                bestAxis = axis;
            }
        }
        return bestAxis;
    }

    private Vector3f handleTipWorld(Input input, Camera camera, int width, int height, Axis axis) {
        Vector3f axisDir = axisVector(axis);
        if (mode == Mode.ROTATE) {
            Vector3f best = null;
            float bestD = Float.POSITIVE_INFINITY;
            for (int i = 0; i < 8; i++) {
                float angle = (float) (i * Math.PI / 4.0);
                Vector3f p = ringPoint(axisDir, angle);
                float[] screen = worldToScreen(camera, width, height, p);
                if (screen == null) continue;
                float d = distance(screen[0], screen[1], (float) input.mouseX, (float) input.mouseY);
                if (d < bestD) {
                    bestD = d;
                    best = p;
                }
            }
            return best;
        }
        return new Vector3f(axisDir).mul(size).add(origin);
    }

    private Vector3f ringPoint(Vector3f axis, float angle) {
        Vector3f tangent = new Vector3f(1f, 0f, 0f);
        Vector3f normal = new Vector3f(axis).normalize();
        if (Math.abs(normal.dot(tangent)) > 0.9f) tangent.set(0f, 1f, 0f);
        Vector3f u = new Vector3f(tangent).cross(normal).normalize();
        if (u.lengthSquared() < 1e-6f) u.set(0f, 1f, 0f).cross(normal).normalize();
        Vector3f v = new Vector3f(normal).cross(u).normalize();
        float r = size * RING_RADIUS;
        return new Vector3f(u).mul((float) Math.cos(angle) * r)
                .add(new Vector3f(v).mul((float) Math.sin(angle) * r))
                .add(origin);
    }

    private void applyDrag(Input input, Camera camera, int width, int height, Target target) {
        switch (mode) {
            case TRANSLATE -> {
                float newOffset = axisIntersectionOffset(input, camera, width, height, axisWorld);
                if (Float.isNaN(newOffset)) return;
                float delta = newOffset - dragStartAxisOffset;
                Vector3f pos = new Vector3f(axisWorld).mul(delta).add(dragStart.position);
                target.setPosition(pos);
            }
            case SCALE -> {
                float newOffset = axisIntersectionOffset(input, camera, width, height, axisWorld);
                if (Float.isNaN(newOffset)) return;
                float delta = newOffset - dragStartAxisOffset;
                float factor = Math.max(0.01f, 1f + delta / Math.max(0.001f, size));
                Vector3f s = new Vector3f(dragStart.scale);
                switch (activeAxis) {
                    case X -> s.x *= factor;
                    case Y -> s.y *= factor;
                    case Z -> s.z *= factor;
                }
                target.setScale(s);
            }
            case ROTATE -> {
                float[] gs = worldToScreen(camera, width, height, origin);
                if (gs == null) return;
                float angle = (float) Math.atan2(input.mouseY - gs[1], input.mouseX - gs[0]);
                float delta = (angle - dragStartAngle) * ROTATE_SENSITIVITY;
                Vector3f rot = new Vector3f(dragStart.rotation);
                switch (activeAxis) {
                    case X -> rot.x += delta;
                    case Y -> rot.y += delta;
                    case Z -> rot.z += delta;
                }
                target.setRotation(rot);
            }
        }
    }

    /**
     * Offset of the point on the drag axis closest to the mouse ray, measured along the axis
     * from the frozen drag-start origin. Uses line-line closest approach so drags starting on
     * the axis line do not degenerate.
     */
    private float axisIntersectionOffset(Input input, Camera camera, int width, int height,
                                         Vector3f axis) {
        Camera.Ray ray = camera.ray((float) input.mouseX, (float) input.mouseY, width, height);
        Vector3f rayDir = new Vector3f(ray.direction.x, ray.direction.y, ray.direction.z);
        Vector3f axisDir = new Vector3f(axis).normalize();
        Vector3f w0 = new Vector3f(camera.position.x, camera.position.y, camera.position.z)
                .sub(dragStartOrigin);

        float a = rayDir.dot(rayDir);
        float b = rayDir.dot(axisDir);
        float c = axisDir.dot(axisDir);
        float d = rayDir.dot(w0);
        float e = axisDir.dot(w0);
        float denom = a * c - b * b;
        if (Math.abs(denom) < 1e-8f) return Float.NaN;
        return (a * e - b * d) / denom;
    }

    private float[] worldToScreen(Camera camera, int width, int height, Vector3f world) {
        // JOML vectors multiply on the right (v * M), so apply view then projection separately.
        Matrix4f view = camera.view(new Matrix4f());
        Matrix4f proj = camera.projection(new Matrix4f(), (float) width / Math.max(1, height));
        Vector4f clip = new Vector4f(world.x, world.y, world.z, 1f).mul(view).mul(proj);
        if (clip.w <= 1e-6f) return null;
        float ndcX = clip.x / clip.w;
        float ndcY = clip.y / clip.w;
        float ndcZ = clip.z / clip.w;
        if (ndcZ < 0f || ndcZ > 1f) return null;
        if (ndcX < -1.05f || ndcX > 1.05f || ndcY < -1.05f || ndcY > 1.05f) return null;
        return new float[]{(ndcX * 0.5f + 0.5f) * width, (ndcY * 0.5f + 0.5f) * height};
    }

    private float gizmoSize(Camera camera) {
        float dx = origin.x - camera.position.x;
        float dy = origin.y - camera.position.y;
        float dz = origin.z - camera.position.z;
        return Math.max(0.5f, (float) Math.sqrt(dx * dx + dy * dy + dz * dz) * 0.14f);
    }

    public static Vector3f axisVector(Axis axis) {
        return switch (axis) {
            case X -> new Vector3f(1f, 0f, 0f);
            case Y -> new Vector3f(0f, 1f, 0f);
            case Z -> new Vector3f(0f, 0f, 1f);
        };
    }

    private static float distance(float ax, float ay, float bx, float by) {
        float dx = ax - bx, dy = ay - by;
        return (float) Math.sqrt(dx * dx + dy * dy);
    }

    private static final class TransformState {
        final Vector3f position;
        final Vector3f rotation;
        final Vector3f scale;

        TransformState(Vector3f position, Vector3f rotation, Vector3f scale) {
            this.position = new Vector3f(position);
            this.rotation = new Vector3f(rotation);
            this.scale = new Vector3f(scale);
        }
    }
}
