package onestep.internal;

import onestep.math.Aabb;
import onestep.math.Plane;
import org.joml.Matrix4f;

/**
 * Reusable frustum for a light view-projection matrix.
 *
 * <p>Shadow passes use the same Vulkan 0..1 clip space and Y convention as the camera,
 * so plane extraction matches {@link CameraState}. This class is deliberately separate
 * from the camera singleton: several light frustums can coexist during one frame.</p>
 */
public final class LightFrustum {
    private final Plane left = new Plane();
    private final Plane right = new Plane();
    private final Plane top = new Plane();
    private final Plane bottom = new Plane();
    private final Plane near = new Plane();
    private final Plane far = new Plane();

    /** Rebuilds the six planes from an already-flipped light view-projection matrix. */
    public void update(Matrix4f viewProj) {
        setPlane(left, viewProj.m03() + viewProj.m00(), viewProj.m13() + viewProj.m10(),
                viewProj.m23() + viewProj.m20(), viewProj.m33() + viewProj.m30());
        setPlane(right, viewProj.m03() - viewProj.m00(), viewProj.m13() - viewProj.m10(),
                viewProj.m23() - viewProj.m20(), viewProj.m33() - viewProj.m30());
        setPlane(top, viewProj.m03() + viewProj.m01(), viewProj.m13() + viewProj.m11(),
                viewProj.m23() + viewProj.m21(), viewProj.m33() + viewProj.m31());
        setPlane(bottom, viewProj.m03() - viewProj.m01(), viewProj.m13() - viewProj.m11(),
                viewProj.m23() - viewProj.m21(), viewProj.m33() - viewProj.m31());
        setPlane(near, viewProj.m02(), viewProj.m12(), viewProj.m22(), viewProj.m32());
        setPlane(far, viewProj.m03() - viewProj.m02(), viewProj.m13() - viewProj.m12(),
                viewProj.m23() - viewProj.m22(), viewProj.m33() - viewProj.m32());
    }

    /** Conservative AABB test using each plane's positive vertex. */
    public boolean containsAabb(Aabb box) {
        return aabbPlane(left, box) && aabbPlane(right, box)
                && aabbPlane(top, box) && aabbPlane(bottom, box)
                && aabbPlane(near, box) && aabbPlane(far, box);
    }

    private static boolean aabbPlane(Plane p, Aabb b) {
        float x = p.normal.x >= 0f ? b.maxX : b.minX;
        float y = p.normal.y >= 0f ? b.maxY : b.minY;
        float z = p.normal.z >= 0f ? b.maxZ : b.minZ;
        return p.normal.x * x + p.normal.y * y + p.normal.z * z + p.d >= 0f;
    }

    private static void setPlane(Plane plane, float a, float b, float c, float d) {
        float len = (float) Math.sqrt(a * a + b * b + c * c);
        if (len > 1e-8f) {
            a /= len; b /= len; c /= len; d /= len;
        }
        plane.normal.set(a, b, c);
        plane.d = d;
    }
}
