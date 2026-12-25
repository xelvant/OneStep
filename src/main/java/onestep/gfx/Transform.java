package onestep.gfx;

import onestep.math.Mat4;
import onestep.math.Quat;
import onestep.math.Vec3;

import java.util.ArrayList;
import java.util.List;

/**
 * Scene-graph transform with cached world matrix and dirty propagation.
 *
 * <p>The cached matrices and the quaternion scratch values are reused, so updating a
 * transform never allocates. Row-major matrices match {@link onestep.math.Mat4}.</p>
 */
public final class Transform {
    private final Vec3 position = new Vec3();
    private final Quat rotation = new Quat();
    private final Vec3 scale = new Vec3(1f, 1f, 1f);
    private final Mat4 local = new Mat4();
    private final Mat4 world = new Mat4();
    private final float[] inverseScratch = new float[16];
    private final float[] inverseOut = new float[16];
    private final float[] inverseWork = new float[32];

    private Transform parent;
    private final List<Transform> children = new ArrayList<>();
    private boolean dirty = true;
    private Object owner;

    public Vec3 position() { return position; }
    public Transform position(Vec3 value) {
        if (value != null) { position.set(value); markDirty(); }
        return this;
    }
    public Transform position(float x, float y, float z) {
        position.set(x, y, z);
        return markDirty();
    }

    public Quat rotation() { return rotation; }
    public Transform rotation(Quat value) {
        if (value != null) { rotation.x = value.x; rotation.y = value.y; rotation.z = value.z; rotation.w = value.w; markDirty(); }
        return this;
    }
    public Transform rotation(float pitch, float yaw, float roll) {
        Quat q = Quat.fromEuler(pitch, yaw, roll);
        return rotation(q);
    }

    public Vec3 scale() { return scale; }
    public Transform scale(Vec3 value) {
        if (value != null) { scale.set(value); markDirty(); }
        return this;
    }
    public Transform scale(float x, float y, float z) {
        scale.set(x, y, z);
        return markDirty();
    }

    public Transform parent() { return parent; }
    public List<Transform> children() { return children; }
    public Object owner() { return owner; }
    void owner(Object value) { owner = value; }

    /** Reparents without changing the local transform. */
    public Transform parent(Transform value) { return parent(value, false); }

    /** Reparents; when keepWorld is true the local transform is adjusted to preserve world pose. */
    public Transform parent(Transform value, boolean keepWorld) {
        if (value == this || (value != null && isDescendant(value))) return this;
        Mat4 oldWorld = null;
        if (keepWorld) {
            oldWorld = new Mat4();
            oldWorld.set(worldMatrix());
        }
        if (parent != null) parent.children.remove(this);
        parent = value;
        if (parent != null) parent.children.add(this);
        if (keepWorld && oldWorld != null) setWorldMatrix(oldWorld);
        markDirty();
        return this;
    }

    private boolean isDescendant(Transform candidate) {
        for (Transform t = parent; t != null; t = t.parent) if (t == candidate) return true;
        return false;
    }

    /** Marks this transform and all descendants for recomputation. */
    public Transform markDirty() {
        dirty = true;
        for (int i = 0; i < children.size(); i++) children.get(i).markDirty();
        return this;
    }

    /** Cached local matrix; callers must not mutate it. */
    public Mat4 localMatrix() {
        rebuildLocalIfNeeded();
        return local;
    }

    /** Cached world matrix; callers must not mutate it. */
    public Mat4 worldMatrix() {
        if (!dirty) return world;
        rebuildLocalIfNeeded();
        if (parent == null) {
            System.arraycopy(local.m, 0, world.m, 0, 16);
        } else {
            multiply(parent.worldMatrix().m, local.m, world.m);
        }
        dirty = false;
        return world;
    }

    public void worldMatrix(Mat4 out) {
        System.arraycopy(worldMatrix().m, 0, out.m, 0, 16);
    }

    private void rebuildLocalIfNeeded() {
        if (!dirty) return;
        float x = rotation.x, y = rotation.y, z = rotation.z, w = rotation.w;
        float n = (float) Math.sqrt(x * x + y * y + z * z + w * w);
        if (n > 1e-8f) { x /= n; y /= n; z /= n; w /= n; }
        else { x = y = z = 0f; w = 1f; }
        float xx = x * x, yy = y * y, zz = z * z;
        float xy = x * y, xz = x * z, yz = y * z;
        float wx = w * x, wy = w * y, wz = w * z;
        float[] m = local.m;
        m[0] = (1f - 2f * (yy + zz)) * scale.x;
        m[1] = (2f * (xy + wz)) * scale.x;
        m[2] = (2f * (xz - wy)) * scale.x;
        m[3] = 0f;
        m[4] = (2f * (xy - wz)) * scale.y;
        m[5] = (1f - 2f * (xx + zz)) * scale.y;
        m[6] = (2f * (yz + wx)) * scale.y;
        m[7] = 0f;
        m[8] = (2f * (xz + wy)) * scale.z;
        m[9] = (2f * (yz - wx)) * scale.z;
        m[10] = (1f - 2f * (xx + yy)) * scale.z;
        m[11] = 0f;
        m[12] = position.x;
        m[13] = position.y;
        m[14] = position.z;
        m[15] = 1f;
    }

    /** Sets local position/rotation/scale from a world matrix and the current parent. */
    public Transform setWorldMatrix(Mat4 value) {
        if (value == null) return this;
        float[] localM = inverseScratch;
        if (parent == null) {
            System.arraycopy(value.m, 0, localM, 0, 16);
        } else {
            invert(parent.worldMatrix().m, inverseOut);
            multiply(inverseOut, value.m, localM);
        }
        position.set(localM[12], localM[13], localM[14]);
        float sx = (float) Math.sqrt(localM[0] * localM[0] + localM[1] * localM[1] + localM[2] * localM[2]);
        float sy = (float) Math.sqrt(localM[4] * localM[4] + localM[5] * localM[5] + localM[6] * localM[6]);
        float sz = (float) Math.sqrt(localM[8] * localM[8] + localM[9] * localM[9] + localM[10] * localM[10]);
        scale.set(sx == 0f ? 1f : sx, sy == 0f ? 1f : sy, sz == 0f ? 1f : sz);
        float r00 = localM[0] / scale.x, r10 = localM[1] / scale.x, r20 = localM[2] / scale.x;
        float r01 = localM[4] / scale.y, r11 = localM[5] / scale.y, r21 = localM[6] / scale.y;
        float r02 = localM[8] / scale.z, r12 = localM[9] / scale.z, r22 = localM[10] / scale.z;
        float trace = r00 + r11 + r22;
        if (trace > 0f) {
            float s = (float) Math.sqrt(trace + 1f) * 2f;
            rotation.w = 0.25f * s;
            rotation.x = (r21 - r12) / s;
            rotation.y = (r02 - r20) / s;
            rotation.z = (r10 - r01) / s;
        } else if (r00 > r11 && r00 > r22) {
            float s = (float) Math.sqrt(1f + r00 - r11 - r22) * 2f;
            rotation.w = (r21 - r12) / s;
            rotation.x = 0.25f * s;
            rotation.y = (r01 + r10) / s;
            rotation.z = (r02 + r20) / s;
        } else if (r11 > r22) {
            float s = (float) Math.sqrt(1f + r11 - r00 - r22) * 2f;
            rotation.w = (r02 - r20) / s;
            rotation.x = (r01 + r10) / s;
            rotation.y = 0.25f * s;
            rotation.z = (r12 + r21) / s;
        } else {
            float s = (float) Math.sqrt(1f + r22 - r00 - r11) * 2f;
            rotation.w = (r10 - r01) / s;
            rotation.x = (r02 + r20) / s;
            rotation.y = (r12 + r21) / s;
            rotation.z = 0.25f * s;
        }
        return markDirty();
    }

    /** Fills out with the world-space X axis. */
    public void right(Vec3 out) {
        float[] m = worldMatrix().m;
        float l = (float) Math.sqrt(m[0] * m[0] + m[1] * m[1] + m[2] * m[2]);
        out.set(l > 1e-8f ? m[0] / l : 1f, l > 1e-8f ? m[1] / l : 0f, l > 1e-8f ? m[2] / l : 0f);
    }

    /** Fills out with the world-space Y axis. */
    public void up(Vec3 out) {
        float[] m = worldMatrix().m;
        float l = (float) Math.sqrt(m[4] * m[4] + m[5] * m[5] + m[6] * m[6]);
        out.set(l > 1e-8f ? m[4] / l : 0f, l > 1e-8f ? m[5] / l : 1f, l > 1e-8f ? m[6] / l : 0f);
    }

    /** Fills out with the world-space forward axis (local -Z). */
    public void forward(Vec3 out) {
        float[] m = worldMatrix().m;
        float l = (float) Math.sqrt(m[8] * m[8] + m[9] * m[9] + m[10] * m[10]);
        out.set(l > 1e-8f ? -m[8] / l : 0f, l > 1e-8f ? -m[9] / l : 0f, l > 1e-8f ? -m[10] / l : -1f);
    }

    /** Transforms a local-space point into world space without allocating. */
    public void transformPoint(Vec3 local, Vec3 out) {
        float[] m = worldMatrix().m;
        out.set(m[0] * local.x + m[4] * local.y + m[8] * local.z + m[12],
                m[1] * local.x + m[5] * local.y + m[9] * local.z + m[13],
                m[2] * local.x + m[6] * local.y + m[10] * local.z + m[14]);
    }

    /** Column-major multiplication, matching {@link Mat4#mul(Mat4, Mat4)}. */
    private static void multiply(float[] a, float[] b, float[] out) {
        for (int col = 0; col < 4; col++) {
            for (int row = 0; row < 4; row++) {
                float sum = 0f;
                for (int k = 0; k < 4; k++) sum += a[k * 4 + row] * b[col * 4 + k];
                out[col * 4 + row] = sum;
            }
        }
    }

    /** Column-major Gauss-Jordan inverse for the small transform matrices used by the scene graph. */
    private void invert(float[] src, float[] out) {
        float[] work = inverseWork;
        // Expand logical rows from the column-major source array.
        for (int row = 0; row < 4; row++) {
            int rowBase = row * 8;
            for (int col = 0; col < 4; col++) {
                work[rowBase + col] = src[col * 4 + row];
                work[rowBase + 4 + col] = row == col ? 1f : 0f;
            }
        }
        for (int col = 0; col < 4; col++) {
            int pivot = col;
            float best = Math.abs(work[pivot * 8 + col]);
            for (int r = col + 1; r < 4; r++) {
                float v = Math.abs(work[r * 8 + col]);
                if (v > best) { best = v; pivot = r; }
            }
            if (best < 1e-8f) {
                for (int i = 0; i < 16; i++) out[i] = i % 5 == 0 ? 1f : 0f;
                return;
            }
            if (pivot != col) {
                for (int c = 0; c < 8; c++) {
                    float t = work[pivot * 8 + c];
                    work[pivot * 8 + c] = work[col * 8 + c];
                    work[col * 8 + c] = t;
                }
            }
            float d = work[col * 8 + col];
            for (int c = 0; c < 8; c++) work[col * 8 + c] /= d;
            for (int r = 0; r < 4; r++) {
                if (r == col) continue;
                float f = work[r * 8 + col];
                if (f == 0f) continue;
                for (int c = 0; c < 8; c++) work[r * 8 + c] -= f * work[col * 8 + c];
            }
        }
        for (int row = 0; row < 4; row++) {
            for (int col = 0; col < 4; col++) out[col * 4 + row] = work[row * 8 + 4 + col];
        }
    }
}
