package onestep.ai;

import onestep.math.Vec3;
import onestep.world.World;

/** Convenience wrapper for {@link FlowField}; tracks the most recently baked field. */
public final class Flow {
    private static volatile FlowField current;

    private Flow() { }

    public static FlowField build(World world, Vec3 goal) {
        current = FlowField.build(world, goal);
        return current;
    }

    public static FlowField current() { return current; }

    /** Direction toward the goal for the active field, or a zero vector when idle. */
    public static Vec3 query(Vec3 pos) {
        FlowField field = current;
        return field == null ? new Vec3() : field.query(pos);
    }
}
