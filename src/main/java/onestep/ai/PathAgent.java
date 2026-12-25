package onestep.ai;

import onestep.math.Vec3;

/** Minimal adapter implemented by entities that a {@link PathFollower} can move. */
public interface PathAgent {
    Vec3 position();
    void position(Vec3 p);
    default void velocity(Vec3 v) { }
}
