package game.ecs;

/** Axis-aligned bounding box used for placement validation and picking. */
public final class AABB {
    public float minX, minY, minZ;
    public float maxX, maxY, maxZ;

    public AABB() {
        setEmpty();
    }

    public AABB(float minX, float minY, float minZ, float maxX, float maxY, float maxZ) {
        this.minX = minX;
        this.minY = minY;
        this.minZ = minZ;
        this.maxX = maxX;
        this.maxY = maxY;
        this.maxZ = maxZ;
    }

    public static AABB fromCenterSize(Vec3f center, Vec3f size) {
        float hx = Math.abs(size.x) * 0.5f;
        float hy = Math.abs(size.y) * 0.5f;
        float hz = Math.abs(size.z) * 0.5f;
        return new AABB(center.x - hx, center.y - hy, center.z - hz,
                        center.x + hx, center.y + hy, center.z + hz);
    }

    public void setEmpty() {
        minX = minY = minZ = Float.POSITIVE_INFINITY;
        maxX = maxY = maxZ = Float.NEGATIVE_INFINITY;
    }

    public boolean isEmpty() {
        return minX > maxX || minY > maxY || minZ > maxZ;
    }

    public void set(AABB o) {
        minX = o.minX; minY = o.minY; minZ = o.minZ;
        maxX = o.maxX; maxY = o.maxY; maxZ = o.maxZ;
    }

    public void union(AABB o) {
        if (o.isEmpty()) return;
        if (isEmpty()) { set(o); return; }
        minX = Math.min(minX, o.minX);
        minY = Math.min(minY, o.minY);
        minZ = Math.min(minZ, o.minZ);
        maxX = Math.max(maxX, o.maxX);
        maxY = Math.max(maxY, o.maxY);
        maxZ = Math.max(maxZ, o.maxZ);
    }

    public Vec3f center() {
        return new Vec3f((minX + maxX) * 0.5f, (minY + maxY) * 0.5f, (minZ + maxZ) * 0.5f);
    }

    public Vec3f size() {
        return new Vec3f(maxX - minX, maxY - minY, maxZ - minZ);
    }

    public boolean contains(Vec3f p) {
        return p.x >= minX && p.x <= maxX && p.y >= minY && p.y <= maxY && p.z >= minZ && p.z <= maxZ;
    }

    public boolean intersects(AABB o) {
        return minX <= o.maxX && maxX >= o.minX &&
               minY <= o.maxY && maxY >= o.minY &&
               minZ <= o.maxZ && maxZ >= o.minZ;
    }

    /** Transform this box by position, Euler rotation (radians) and scale, returning a new AABB. */
    public AABB transformed(Vec3f pos, Vec3f rot, Vec3f scale) {
        if (isEmpty()) return new AABB();

        // Local geometry is scaled around its own origin before rotation. The old
        // code scaled only the half-extents, so a mesh whose vertices sat far from
        // the origin kept the same hitbox centre no matter how small it was scaled.
        float centerX = (minX + maxX) * 0.5f * scale.x;
        float centerY = (minY + maxY) * 0.5f * scale.y;
        float centerZ = (minZ + maxZ) * 0.5f * scale.z;
        float ex = (maxX - minX) * 0.5f * Math.abs(scale.x);
        float ey = (maxY - minY) * 0.5f * Math.abs(scale.y);
        float ez = (maxZ - minZ) * 0.5f * Math.abs(scale.z);

        float cr = (float) Math.cos(rot.x), sr = (float) Math.sin(rot.x);
        float cp = (float) Math.cos(rot.y), sp = (float) Math.sin(rot.y);
        float cz = (float) Math.cos(rot.z), sz = (float) Math.sin(rot.z);

        // The GPU matrix is translate * Rx * Ry * Rz * scale, so a local point is
        // rotated Z first, then Y, then X. This helper mirrors that exactly.
        Vec3f rc = rotate(centerX, centerY, centerZ, cr, sr, cp, sp, cz, sz);
        float originX = pos.x + rc.x;
        float originY = pos.y + rc.y;
        float originZ = pos.z + rc.z;

        AABB result = new AABB();
        result.minX = result.maxX = originX;
        result.minY = result.maxY = originY;
        result.minZ = result.maxZ = originZ;
        for (int i = 0; i < 8; i++) {
            float ox = ((i & 1) != 0) ? ex : -ex;
            float oy = ((i & 2) != 0) ? ey : -ey;
            float oz = ((i & 4) != 0) ? ez : -ez;
            Vec3f r = rotate(ox, oy, oz, cr, sr, cp, sp, cz, sz);
            float wx = originX + r.x;
            float wy = originY + r.y;
            float wz = originZ + r.z;
            result.minX = Math.min(result.minX, wx);
            result.minY = Math.min(result.minY, wy);
            result.minZ = Math.min(result.minZ, wz);
            result.maxX = Math.max(result.maxX, wx);
            result.maxY = Math.max(result.maxY, wy);
            result.maxZ = Math.max(result.maxZ, wz);
        }
        return result;
    }

    /** Applies Rz, then Ry, then Rx; matches JOML's rotateX().rotateY().rotateZ() order. */
    private static Vec3f rotate(float x, float y, float z,
                                float cr, float sr, float cp, float sp, float cz, float sz) {
        float x1 = x * cz - y * sz;
        float y1 = x * sz + y * cz;
        float z1 = z;

        float x2 = x1 * cp + z1 * sp;
        float y2 = y1;
        float z2 = -x1 * sp + z1 * cp;

        return new Vec3f(x2,
                         y2 * cr - z2 * sr,
                         y2 * sr + z2 * cr);
    }

    /** Lowest grid cell touched by this box (max is treated as exclusive). */
    public GridCell minCell() {
        return GridCell.of((int) Math.floor(minX), (int) Math.floor(minY), (int) Math.floor(minZ));
    }

    /** Highest grid cell touched by this box (max is treated as exclusive). */
    public GridCell maxCell() {
        float eps = 1e-5f;
        return GridCell.of((int) Math.floor(maxX - eps), (int) Math.floor(maxY - eps), (int) Math.floor(maxZ - eps));
    }

    @Override
    public String toString() {
        return "AABB[" + minX + "," + minY + "," + minZ + " -> " + maxX + "," + maxY + "," + maxZ + "]";
    }
}
