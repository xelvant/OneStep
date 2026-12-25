package core;

import java.util.ArrayList;
import java.util.List;

/**
 * Handle meshes from CryoTheatre's Mesh.GizmoMeshes, reduced to the gizmo vertex format
 * (pos3 + color4). The +X geometry is aligned onto each axis by GizmoRenderer.
 */
public final class GizmoMeshes {
    private GizmoMeshes() {}

    public record MeshData(float[] vertices, int[] indices) {}

    private static MeshData arrow;
    private static MeshData cubeTip;
    private static MeshData ring;

    public static MeshData arrow() {
        if (arrow == null) {
            List<Float> v = new ArrayList<>();
            List<Integer> idx = new ArrayList<>();
            int base = box(v, idx, 0, 0.03f, 0.80f, -0.03f, 0.03f, -0.03f, 0.03f);
            cone(v, idx, base, 8, 0.80f, 0.085f, 1.0f);
            arrow = toData(v, idx);
        }
        return arrow;
    }

    public static MeshData cubeTip() {
        if (cubeTip == null) {
            List<Float> v = new ArrayList<>();
            List<Integer> idx = new ArrayList<>();
            int base = box(v, idx, 0, 0.03f, 0.60f, -0.03f, 0.03f, -0.03f, 0.03f);
            box(v, idx, base, 0.60f, 1.0f, -0.12f, 0.12f, -0.12f, 0.12f);
            cubeTip = toData(v, idx);
        }
        return cubeTip;
    }

    public static MeshData ring() {
        if (ring == null) {
            List<Float> v = new ArrayList<>();
            List<Integer> idx = new ArrayList<>();
            annulus(v, idx, 0, 48, 0.62f, 0.90f);
            ring = toData(v, idx);
        }
        return ring;
    }

    private static void emit(List<Float> v, float x, float y, float z) {
        v.add(x); v.add(y); v.add(z);
        v.add(1f); v.add(1f); v.add(1f); v.add(1f);
    }

    private static int quad(List<Float> v, List<Integer> idx, int base,
                            float ax, float ay, float az, float bx, float by, float bz,
                            float cx, float cy, float cz, float dx, float dy, float dz) {
        emit(v, ax, ay, az);
        emit(v, bx, by, bz);
        emit(v, cx, cy, cz);
        emit(v, dx, dy, dz);
        idx.add(base); idx.add(base + 2); idx.add(base + 1);
        idx.add(base); idx.add(base + 3); idx.add(base + 2);
        return base + 4;
    }

    private static int box(List<Float> v, List<Integer> idx, int base,
                           float x0, float x1, float y0, float y1, float z0, float z1) {
        base = quad(v, idx, base, x1,y0,z1, x1,y1,z1, x1,y1,z0, x1,y0,z0);
        base = quad(v, idx, base, x0,y0,z0, x0,y1,z0, x0,y1,z1, x0,y0,z1);
        base = quad(v, idx, base, x0,y1,z1, x1,y1,z1, x1,y1,z0, x0,y1,z0);
        base = quad(v, idx, base, x0,y0,z0, x1,y0,z0, x1,y0,z1, x0,y0,z1);
        base = quad(v, idx, base, x0,y0,z1, x1,y0,z1, x1,y1,z1, x0,y1,z1);
        base = quad(v, idx, base, x0,y0,z0, x0,y1,z0, x1,y1,z0, x1,y0,z0);
        return base;
    }

    /** Cone along +X: apex at tipX, base ring at baseX. */
    private static int cone(List<Float> v, List<Integer> idx, int base, int segments,
                            float baseX, float radius, float tipX) {
        for (int i = 0; i < segments; i++) {
            float a0 = (float) i / segments * 2f * (float) Math.PI;
            float a1 = (float) (i + 1) / segments * 2f * (float) Math.PI;
            float y0 = (float) Math.cos(a0) * radius, z0 = (float) Math.sin(a0) * radius;
            float y1 = (float) Math.cos(a1) * radius, z1 = (float) Math.sin(a1) * radius;
            emit(v, tipX, 0f, 0f);
            emit(v, baseX, y0, z0);
            emit(v, baseX, y1, z1);
            idx.add(base); idx.add(base + 1); idx.add(base + 2);
            base += 3;
        }
        return base;
    }

    /** Flat annulus in the XY plane (normal +Z). */
    private static int annulus(List<Float> v, List<Integer> idx, int base, int segments,
                               float rInner, float rOuter) {
        for (int i = 0; i < segments; i++) {
            float a0 = (float) i / segments * 2f * (float) Math.PI;
            float a1 = (float) (i + 1) / segments * 2f * (float) Math.PI;
            float c0 = (float) Math.cos(a0), s0 = (float) Math.sin(a0);
            float c1 = (float) Math.cos(a1), s1 = (float) Math.sin(a1);
            emit(v, c0 * rInner, s0 * rInner, 0f);
            emit(v, c0 * rOuter, s0 * rOuter, 0f);
            emit(v, c1 * rInner, s1 * rInner, 0f);
            emit(v, c1 * rOuter, s1 * rOuter, 0f);
            idx.add(base); idx.add(base + 1); idx.add(base + 2);
            idx.add(base + 1); idx.add(base + 3); idx.add(base + 2);
            base += 4;
        }
        return base;
    }

    private static MeshData toData(List<Float> v, List<Integer> idx) {
        float[] vertices = new float[v.size()];
        for (int i = 0; i < vertices.length; i++) vertices[i] = v.get(i);
        int[] indices = new int[idx.size()];
        for (int i = 0; i < indices.length; i++) indices[i] = idx.get(i);
        return new MeshData(vertices, indices);
    }
}
