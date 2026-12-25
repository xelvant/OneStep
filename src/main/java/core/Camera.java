package core;

import game.ecs.Vec3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

/** Simple yaw/pitch camera shared by rendering, gizmo ray picking and editor focus. */
public final class Camera {
    public final Vector3f position = new Vector3f(0f, 2f, 9f);
    public float yaw = 0f;
    public float pitch = -0.12f;
    public float fovDegrees = 50f;
    public float nearPlane = 0.1f;
    public float farPlane = 100f;

    // Reused by the non-allocating ray() overload; editor picking runs every frame.
    private final Matrix4f rayView = new Matrix4f();
    private final Matrix4f rayProj = new Matrix4f();
    private final Matrix4f rayViewProj = new Matrix4f();
    private final Vector4f rayNear = new Vector4f();
    private final Vector4f rayFar = new Vector4f();

    public Matrix4f view(Matrix4f out) {
        return out.identity()
                .rotateX(-pitch)
                .rotateY(-yaw)
                .translate(-position.x, -position.y, -position.z);
    }

    public Matrix4f projection(Matrix4f out, float aspect) {
        // setPerspective() REPLACES the matrix. perspective() would post-multiply
        // onto the reused out matrix every frame, compounding the projection.
        out.setPerspective((float) Math.toRadians(fovDegrees), Math.max(0.01f, aspect),
                nearPlane, farPlane, true);
        out.scale(1f, -1f, 1f); // Vulkan-style Y flip used by the existing shaders
        return out;
    }

    /** World-space view direction, derived from the same matrix the renderer uses. */
    public Vector3f forward() {
        Matrix4f inv = view(new Matrix4f()).invert();
        Vector4f f = new Vector4f(0f, 0f, -1f, 0f).mul(inv);
        return new Vector3f(f.x, f.y, f.z).normalize();
    }

    /** World-space camera-right vector. */
    public Vector3f right() {
        Matrix4f inv = view(new Matrix4f()).invert();
        Vector4f r = new Vector4f(1f, 0f, 0f, 0f).mul(inv);
        return new Vector3f(r.x, r.y, r.z).normalize();
    }

    /** World-space camera-up vector (screen-plane dragging for light markers). */
    public Vector3f up() {
        Matrix4f inv = view(new Matrix4f()).invert();
        Vector4f u = new Vector4f(0f, 1f, 0f, 0f).mul(inv);
        return new Vector3f(u.x, u.y, u.z).normalize();
    }

    public void move(float forward, float strafe, float up) {
        Vector3f f = forward(), r = right();
        position.x += f.x * forward + r.x * strafe;
        position.y += f.y * forward + r.y * strafe + up;
        position.z += f.z * forward + r.z * strafe;
    }

    public void rotate(float dYaw, float dPitch) {
        yaw += dYaw;
        pitch = Math.max(-1.5f, Math.min(1.5f, pitch + dPitch));
    }

    /**
     * Teleports directly in front of {@code target} on the world +Z axis and snaps the
     * view to that axis, so focusing always gives the same front-on framing.
     */
    public void focusOn(Vec3f target, float radius) {
        float distance = Math.max(2f, radius * 2.6f);
        yaw = 0f;
        pitch = 0f;
        position.set(target.x, target.y, target.z + distance);
    }

    public Vec3f positionVec() {
        return new Vec3f(position.x, position.y, position.z);
    }

    /** Non-allocating variant for the render loop. */
    public void positionInto(Vec3f out) {
        out.set(position.x, position.y, position.z);
    }

    /** Ray through a window-space pixel (origin at the top-left). */
    public Ray ray(float screenX, float screenY, int width, int height) {
        Ray out = new Ray(new Vec3f(), new Vec3f());
        ray(screenX, screenY, width, height, out);
        return out;
    }

    /**
     * Fills {@code out} with the ray through a window-space pixel. Used by per-frame picking
     * paths that must not allocate; the camera's scratch matrices are reused.
     */
    public void ray(float screenX, float screenY, int width, int height, Ray out) {
        if (out == null) throw new NullPointerException("out");
        view(rayView);
        projection(rayProj, (float) width / Math.max(1, height));
        rayViewProj.set(rayProj).mul(rayView).invert();

        float ndcX = 2f * screenX / Math.max(1, width) - 1f;
        float ndcY = -1f + 2f * screenY / Math.max(1, height);

        rayNear.set(ndcX, ndcY, 0f, 1f).mul(rayViewProj);
        rayNear.div(rayNear.w);
        rayFar.set(ndcX, ndcY, 1f, 1f).mul(rayViewProj);
        rayFar.div(rayFar.w);

        out.origin.set(rayNear.x, rayNear.y, rayNear.z);
        out.direction.set(rayFar.x - rayNear.x, rayFar.y - rayNear.y, rayFar.z - rayNear.z)
                .normalize();
    }

    public static final class Ray {
        public final Vec3f origin;
        public final Vec3f direction;

        public Ray(Vec3f origin, Vec3f direction) {
            this.origin = origin;
            this.direction = direction;
        }
    }
}
