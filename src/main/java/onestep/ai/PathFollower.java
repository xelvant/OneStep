package onestep.ai;

import onestep.math.Vec3;
import onestep.physics.CharacterController;
import onestep.sprite.Sprite;

import java.util.function.Consumer;

/**
 * Allocation-free waypoint follower. The owned target position is the entity's feet/centre;
 * supported entities are {@link PathAgent}, {@link CharacterController}, {@link Sprite},
 * or a {@code Consumer<Vec3>}.
 */
public final class PathFollower {
    private final PathResult result;
    private final Object entity;
    private final Vec3 target = new Vec3();
    private final Vec3 scratch = new Vec3();
    private final float speed;
    private int waypoint;
    private float arriving = 0.08f;

    public PathFollower(PathResult result, Object entity, float speed) {
        this.result = result == null ? new PathResult(PathResult.Status.FAILED, null, 0, 0, 0, 0) : result;
        this.entity = entity;
        this.speed = Math.max(0f, speed);
    }

    public PathFollower arriveRadius(float radius) { arriving = Math.max(0.001f, radius); return this; }
    public PathResult result() { return result; }
    public int waypoint() { return waypoint; }
    public Vec3 target() { return result.point(waypoint); }
    public boolean done() { return result.length() == 0 || waypoint >= result.length(); }

    /** Advances along the path. Returns true when all waypoints are consumed. */
    public boolean update(float dt) {
        if (done() || dt <= 0f) return done();
        Vec3 goal = target();
        scratch.set(goal.x, goal.y, goal.z);
        float dx = scratch.x - currentX(), dy = scratch.y - currentY(), dz = scratch.z - currentZ();
        float dist = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (dist <= arriving) {
            waypoint++;
            return done();
        }
        float step = Math.min(dist, speed * dt);
        target.set(currentX() + dx / dist * step, currentY() + dy / dist * step,
                currentZ() + dz / dist * step);
        apply();
        return false;
    }

    public void reset() { waypoint = 0; }

    private float currentX() {
        if (entity instanceof PathAgent a) return a.position().x;
        if (entity instanceof CharacterController c) return c.position().x;
        if (entity instanceof Sprite s) return s.x();
        return 0f;
    }

    private float currentY() {
        if (entity instanceof PathAgent a) return a.position().y;
        if (entity instanceof CharacterController c) return c.position().y;
        if (entity instanceof Sprite s) return s.y();
        return 0f;
    }

    private float currentZ() {
        if (entity instanceof PathAgent a) return a.position().z;
        if (entity instanceof CharacterController c) return c.position().z;
        if (entity instanceof Sprite s) return s.z();
        return 0f;
    }

    @SuppressWarnings("unchecked")
    private void apply() {
        if (entity instanceof PathAgent a) a.position(target);
        else if (entity instanceof CharacterController c) c.setPosition(target);
        else if (entity instanceof Sprite s) s.position(target.x, target.y, target.z);
        else if (entity instanceof Consumer<?> c) ((Consumer<Vec3>) c).accept(target);
    }
}
