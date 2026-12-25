package onestep.internal;

import onestep.math.Plane;
import onestep.math.Ray;
import onestep.math.Vec2;
import onestep.math.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

/**
 * Single per-frame camera snapshot shared by rendering, picking and the 2D overlay.
 *
 * <p>Owned by the legacy {@code Renderer} and updated once per frame on the main thread.
 * It is not thread-safe: worker threads must never read it while {@link #update} runs.
 * Every matrix/vector is updated in place, so the hot path performs no heap allocation.</p>
 *
 * <p>The projection matrix is the exact Vulkan projection used by the scene (0..1 depth
 * and the renderer's Y flip). Consequently {@link #screenToRay(float, float, Ray)} treats
 * screen Y as increasing downwards and unprojects clip Z=0/1.</p>
 */
public final class CameraState {
    private static final CameraState INSTANCE = new CameraState();

    public final Matrix4f view = new Matrix4f();
    public final Matrix4f projection = new Matrix4f();
    public final Matrix4f viewProj = new Matrix4f();
    public final Matrix4f invViewProj = new Matrix4f();
    public final Vector3f cameraPos = new Vector3f();
    public final Vector3f right = new Vector3f(1f, 0f, 0f);
    public final Vector3f up = new Vector3f(0f, 1f, 0f);
    public final Vector3f forward = new Vector3f(0f, 0f, -1f);
    public float near = 0.1f;
    public float far = 100f;
    public float fovY = 1f;
    public int viewportWidth = 1;
    public int viewportHeight = 1;
    /** Window coordinates in GLFW units; used to convert mouse pixels to framebuffer pixels. */
    public int windowWidth = 1;
    public int windowHeight = 1;

    public final Plane left = new Plane();
    public final Plane rightPlane = new Plane();
    public final Plane top = new Plane();
    public final Plane bottom = new Plane();
    public final Plane nearPlane = new Plane();
    public final Plane farPlane = new Plane();

    private final Matrix4f invView = new Matrix4f();
    private final Vector4f clip = new Vector4f();

    private CameraState() { }

    public static CameraState current() { return INSTANCE; }

    /** Main-thread only. Copies the exact matrices used for the current frame. */
    public void update(Matrix4f view, Matrix4f projection, Vector3f cameraPos,
                       float near, float far, float fovY,
                       int viewportWidth, int viewportHeight,
                       int windowWidth, int windowHeight) {
        this.view.set(view);
        this.projection.set(projection);
        this.viewProj.set(projection).mul(view);
        this.invViewProj.set(viewProj).invert();
        this.cameraPos.set(cameraPos);
        this.near = near;
        this.far = far;
        this.fovY = fovY;
        this.viewportWidth = Math.max(1, viewportWidth);
        this.viewportHeight = Math.max(1, viewportHeight);
        this.windowWidth = Math.max(1, windowWidth);
        this.windowHeight = Math.max(1, windowHeight);

        invView.set(view).invert();
        right.set(invView.m00(), invView.m01(), invView.m02()).normalize();
        up.set(invView.m10(), invView.m11(), invView.m12()).normalize();
        forward.set(-invView.m20(), -invView.m21(), -invView.m22()).normalize();
        extractPlanes();
    }

    /** Convenience overload for headless tests where window and framebuffer sizes match. */
    public void update(Matrix4f view, Matrix4f projection, Vector3f cameraPos,
                       float near, float far, float fovY, int width, int height) {
        update(view, projection, cameraPos, near, far, fovY, width, height, width, height);
    }

    private void extractPlanes() {
        Matrix4f v = viewProj;
        // JOML accessors are m<column><row>. Gribb/Hartmann planes use matrix rows.
        // row0=(m00,m10,m20,m30), row1=(m01,m11,m21,m31), row2=(m02,m12,m22,m32),
        // row3=(m03,m13,m23,m33).
        setPlane(left, v.m03() + v.m00(), v.m13() + v.m10(), v.m23() + v.m20(), v.m33() + v.m30());
        setPlane(rightPlane, v.m03() - v.m00(), v.m13() - v.m10(), v.m23() - v.m20(), v.m33() - v.m30());
        // The renderer's projection flips Y, so the +row1 side is the screen top.
        setPlane(top, v.m03() + v.m01(), v.m13() + v.m11(), v.m23() + v.m21(), v.m33() + v.m31());
        setPlane(bottom, v.m03() - v.m01(), v.m13() - v.m11(), v.m23() - v.m21(), v.m33() - v.m31());
        // Vulkan depth is 0..1: near is row2, far is row3-row2.
        setPlane(nearPlane, v.m02(), v.m12(), v.m22(), v.m32());
        setPlane(farPlane, v.m03() - v.m02(), v.m13() - v.m12(), v.m23() - v.m22(), v.m33() - v.m32());
    }

    private static void setPlane(Plane plane, float a, float b, float c, float d) {
        float len = (float) Math.sqrt(a * a + b * b + c * c);
        if (len > 1e-8f) {
            a /= len; b /= len; c /= len; d /= len;
        }
        plane.normal.set(a, b, c);
        plane.d = d;
    }

    /** True when the world-space point is inside every frustum plane. */
    public boolean contains(Vec3 p) {
        return contains(p.x, p.y, p.z);
    }

    public boolean contains(float x, float y, float z) {
        return signedDistance(left, x, y, z) >= 0f
                && signedDistance(rightPlane, x, y, z) >= 0f
                && signedDistance(top, x, y, z) >= 0f
                && signedDistance(bottom, x, y, z) >= 0f
                && signedDistance(nearPlane, x, y, z) >= 0f
                && signedDistance(farPlane, x, y, z) >= 0f;
    }

    private static float signedDistance(Plane p, float x, float y, float z) {
        return p.normal.x * x + p.normal.y * y + p.normal.z * z + p.d;
    }

    /** Conservative AABB/frustum test using the positive vertex of each plane. */
    public boolean containsAabb(onestep.math.Aabb box) {
        if (!aabbPlane(left, box)) return false;
        if (!aabbPlane(rightPlane, box)) return false;
        if (!aabbPlane(top, box)) return false;
        if (!aabbPlane(bottom, box)) return false;
        if (!aabbPlane(nearPlane, box)) return false;
        return aabbPlane(farPlane, box);
    }

    private static boolean aabbPlane(Plane p, onestep.math.Aabb b) {
        float x = p.normal.x >= 0f ? b.maxX : b.minX;
        float y = p.normal.y >= 0f ? b.maxY : b.minY;
        float z = p.normal.z >= 0f ? b.maxZ : b.minZ;
        return signedDistance(p, x, y, z) >= 0f;
    }

    /** Projects a world-space point to framebuffer pixels. Y is top-down. Reuses {@code out}. */
    public void worldToScreen(Vec3 world, Vec2 out) {
        clip.set(world.x, world.y, world.z, 1f).mul(viewProj);
        float w = clip.w;
        float ndcX = Math.abs(w) > 1e-8f ? clip.x / w : 0f;
        float ndcY = Math.abs(w) > 1e-8f ? clip.y / w : 0f;
        out.set((ndcX * 0.5f + 0.5f) * viewportWidth,
                (ndcY * 0.5f + 0.5f) * viewportHeight);
    }

    /**
     * Builds a ray through a framebuffer pixel. Clip Z=0 and Z=1 are unprojected with
     * the inverse view-projection matrix. Returns false for degenerate/inverted depth.
     */
    public boolean screenToRay(float x, float y, Ray out) {
        float ndcX = 2f * x / viewportWidth - 1f;
        float ndcY = 2f * y / viewportHeight - 1f;
        clip.set(ndcX, ndcY, 0f, 1f).mul(invViewProj);
        float nw = clip.w;
        if (Math.abs(nw) < 1e-8f) return false;
        float nx = clip.x / nw, ny = clip.y / nw, nz = clip.z / nw;

        clip.set(ndcX, ndcY, 1f, 1f).mul(invViewProj);
        float fw = clip.w;
        if (Math.abs(fw) < 1e-8f || nw * fw <= 0f) return false;
        float fx = clip.x / fw, fy = clip.y / fw, fz = clip.z / fw;

        out.origin.set(nx, ny, nz);
        float dx = fx - nx, dy = fy - ny, dz = fz - nz;
        float len = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (len < 1e-8f) return false;
        out.direction.set(dx / len, dy / len, dz / len);
        return true;
    }
}
