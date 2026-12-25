package onestep.gfx;

import onestep.math.Aabb;
import onestep.math.Ray;

/** Result returned by {@link Scene#raycast(Ray, float)}. */
public final class SceneQuery {
    public Entity entity;
    public float distance;
    public final onestep.math.Vec3 point = new onestep.math.Vec3();
    public final onestep.math.Vec3 normal = new onestep.math.Vec3();

    void reset() {
        entity = null;
        distance = Float.POSITIVE_INFINITY;
        point.set(0f, 0f, 0f);
        normal.set(0f, 0f, 0f);
    }

    public boolean hit() { return entity != null; }

    /** Fills a temporary AABB for a mesh/model entity; returns false when no bounds exist. */
    public boolean bounds(Aabb out) {
        if (entity == null) return false;
        Mesh mesh = entity.mesh();
        if (mesh == null) return false;
        Aabb local = mesh.bounds();
        out.set(local.minX, local.minY, local.minZ, local.maxX, local.maxY, local.maxZ);
        return true;
    }
}
