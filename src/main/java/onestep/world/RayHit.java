package onestep.world;

import onestep.math.Vec3;
import onestep.math.Vec3i;

/** Result of a voxel-world raycast. Reusable through World.raycast(..., RayHit out). */
public final class RayHit {
    public PlacedBlock block = new PlacedBlock();
    /** Face index: 0=+X, 1=-X, 2=+Y, 3=-Y, 4=+Z, 5=-Z. */
    public int face;
    public final Vec3 point = new Vec3();
    public final Vec3 normal = new Vec3();
    public float distance = Float.POSITIVE_INFINITY;
    public final Vec3i cell = new Vec3i();
    public boolean hit;

    public RayHit copyFrom(RayHit o) {
        block.copyFrom(o.block);
        face = o.face;
        point.set(o.point); normal.set(o.normal);
        distance = o.distance; cell.set(o.cell); hit = o.hit;
        return this;
    }

    public void clear() {
        hit = false;
        distance = Float.POSITIVE_INFINITY;
        face = 0;
        point.set(0f, 0f, 0f);
        normal.set(0f, 0f, 0f);
        cell.set(0, 0, 0);
    }
}
