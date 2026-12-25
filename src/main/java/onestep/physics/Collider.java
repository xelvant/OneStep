package onestep.physics;

import onestep.math.Aabb;
import onestep.math.Vec3;

/**
 * Shape descriptor shared by the voxel-aware controller and the dynamic body solver.
 * Compound colliders are unions of part AABBs; no rotated boxes are supported in M3c.
 * Positions are feet-based for capsules and centre-based for boxes/spheres/voxels.
 */
public final class Collider {
    public enum Kind { CAPSULE, BOX, SPHERE, VOXEL, COMPOUND, MESH }

    private final Kind kind;
    private final float x, y, z;
    private final Collider[] parts;
    private final Vec3 offset = new Vec3();
    private final Vec3 oneWayDir = new Vec3(0f, 1f, 0f);
    private final Object mesh;
    private float friction = 0.6f;
    private float restitution;
    private boolean trigger, oneWay, continuous;

    private Collider(Kind kind, float x, float y, float z, Collider[] parts, Object mesh) {
        this.kind = kind;
        this.x = x; this.y = y; this.z = z;
        this.parts = parts;
        this.mesh = mesh;
    }

    public static Collider capsule(float radius, float height) {
        if (radius <= 0f || height <= 0f) throw new IllegalArgumentException("capsule size must be positive");
        return new Collider(Kind.CAPSULE, radius, height, 0f, null, null);
    }

    public static Collider box(float sx, float sy, float sz) {
        if (sx <= 0f || sy <= 0f || sz <= 0f) throw new IllegalArgumentException("box size must be positive");
        return new Collider(Kind.BOX, sx, sy, sz, null, null);
    }

    public static Collider box(Vec3 size) { return box(size.x, size.y, size.z); }
    public static Collider sphere(float radius) {
        if (radius <= 0f) throw new IllegalArgumentException("sphere radius must be positive");
        return new Collider(Kind.SPHERE, radius, radius, radius, null, null);
    }
    public static Collider voxel() { return new Collider(Kind.VOXEL, 1f, 1f, 1f, null, null); }
    public static Collider compound(Collider... colliders) {
        if (colliders == null || colliders.length == 0) throw new IllegalArgumentException("compound needs parts");
        Collider[] copy = colliders.clone();
        for (Collider c : copy) if (c == null) throw new IllegalArgumentException("compound part is null");
        return new Collider(Kind.COMPOUND, 0f, 0f, 0f, copy, null);
    }

    /** M3c accepts a mesh handle but solves its conservative unit AABB proxy. */
    public static Collider mesh(Object meshHandle) {
        return new Collider(Kind.MESH, 1f, 1f, 1f, null, meshHandle);
    }

    // ---------------------------------------------------------------- tuning

    public Collider at(float px, float py, float pz) { offset.set(px, py, pz); return this; }
    public Collider at(Vec3 p) { return at(p.x, p.y, p.z); }
    public Collider friction(float value) { friction = Math.max(0f, value); return this; }
    public Collider restitution(float value) { restitution = Math.max(0f, Math.min(1f, value)); return this; }
    public Collider trigger(boolean value) { trigger = value; return this; }
    public Collider oneWay(boolean value) { oneWay = value; return this; }
    public Collider oneWay(boolean value, Vec3 dir) {
        oneWay = value;
        if (dir != null) oneWayDir.set(dir);
        return this;
    }
    public Collider continuous(boolean value) { continuous = value; return this; }

    // ---------------------------------------------------------------- queries

    public Kind kind() { return kind; }
    public float radius() { return kind == Kind.CAPSULE || kind == Kind.SPHERE ? x : x * 0.5f; }
    public float height() { return y; }
    public float sizeX() { return x; }
    public float sizeY() { return y; }
    public float sizeZ() { return z; }
    public Collider[] parts() { return parts == null ? null : parts.clone(); }
    public Collider[] partsUnsafe() { return parts; }
    public Vec3 offset() { return offset; }
    public Vec3 oneWayDir() { return oneWayDir; }
    public Object mesh() { return mesh; }
    public float friction() { return friction; }
    public float restitution() { return restitution; }
    public boolean isTrigger() { return trigger; }
    public boolean isOneWay() { return oneWay; }
    public boolean isContinuous() { return continuous; }

    /** Conservative full extents used by the controller's AABB sweeps. */
    public float extentX() {
        return switch (kind) {
            case CAPSULE, SPHERE -> x * 2f;
            case COMPOUND -> {
                float m = 0f;
                for (Collider p : parts) m = Math.max(m, p.extentX());
                yield m;
            }
            default -> x;
        };
    }

    public float extentY() {
        return switch (kind) {
            case CAPSULE -> y;
            case SPHERE -> x * 2f;
            case COMPOUND -> {
                float m = 0f;
                for (Collider p : parts) m = Math.max(m, p.extentY());
                yield m;
            }
            default -> y;
        };
    }

    public float extentZ() {
        return switch (kind) {
            case CAPSULE, SPHERE -> x * 2f;
            case COMPOUND -> {
                float m = 0f;
                for (Collider p : parts) m = Math.max(m, p.extentZ());
                yield m;
            }
            default -> z;
        };
    }

    /** Local conservative bounds relative to the body's origin. */
    public Aabb bounds() {
        Aabb out = new Aabb();
        addBounds(this, 0f, 0f, 0f, out, true);
        return out;
    }

    /** Accumulates this collider (and compound parts) into {@code out}. */
    public void addBounds(Aabb out) { addBounds(this, 0f, 0f, 0f, out, false); }

    /** Accumulates into {@code out}, optionally replacing its previous contents. */
    public void addBounds(Aabb out, boolean reset) { addBounds(this, 0f, 0f, 0f, out, reset); }

    private static void addBounds(Collider c, float px, float py, float pz, Aabb out, boolean reset) {
        float ox = px + c.offset.x, oy = py + c.offset.y, oz = pz + c.offset.z;
        float x0, y0, z0, x1, y1, z1;
        switch (c.kind) {
            case CAPSULE -> {
                x0 = ox - c.x; x1 = ox + c.x;
                y0 = oy; y1 = oy + c.y;
                z0 = oz - c.x; z1 = oz + c.x;
            }
            case SPHERE -> {
                x0 = ox - c.x; x1 = ox + c.x;
                y0 = oy - c.y; y1 = oy + c.y;
                z0 = oz - c.z; z1 = oz + c.z;
            }
            case BOX, MESH -> {
                x0 = ox - c.x * 0.5f; x1 = ox + c.x * 0.5f;
                y0 = oy - c.y * 0.5f; y1 = oy + c.y * 0.5f;
                z0 = oz - c.z * 0.5f; z1 = oz + c.z * 0.5f;
            }
            case VOXEL -> {
                x0 = ox - 0.5f; x1 = ox + 0.5f;
                y0 = oy - 0.5f; y1 = oy + 0.5f;
                z0 = oz - 0.5f; z1 = oz + 0.5f;
            }
            case COMPOUND -> {
                boolean first = reset;
                for (Collider part : c.parts) {
                    if (first) {
                        addBounds(part, ox, oy, oz, out, true);
                        first = false;
                    } else {
                        addBounds(part, ox, oy, oz, out, false);
                    }
                }
                return;
            }
            default -> { x0 = ox - 0.5f; x1 = ox + 0.5f; y0 = oy - 0.5f; y1 = oy + 0.5f; z0 = oz - 0.5f; z1 = oz + 0.5f; }
        }
        if (reset) out.set(x0, y0, z0, x1, y1, z1);
        else {
            out.minX = Math.min(out.minX, x0); out.minY = Math.min(out.minY, y0); out.minZ = Math.min(out.minZ, z0);
            out.maxX = Math.max(out.maxX, x1); out.maxY = Math.max(out.maxY, y1); out.maxZ = Math.max(out.maxZ, z1);
        }
    }
}
