package onestep.world;

import onestep.math.Vec3;

/** Conservative AABB sweep result against the voxel world. */
public final class SweepResult {
    public boolean hit;
    public float time;
    public final Vec3 normal = new Vec3();
    public final PlacedBlock block = new PlacedBlock();

    public void clear() {
        hit = false; time = 1f; normal.set(0f, 0f, 0f);
    }
}
