package onestep.physics;

import onestep.math.Vec3;

/**
 * Constraint between two bodies. M3c solves joints with positional/velocity impulses and
 * ignores rotation, so a hinge behaves like a point constraint and a slider translates
 * along one fixed axis.
 */
public final class Joint {
    /** Contract-friendly alias for {@link JointType}. */
    public enum Type { DISTANCE, HINGE, SPRING, FIXED, ROPE, SLIDER }

    private final Body a, b;
    private JointType type;
    private final Vec3 axis = new Vec3(1f, 0f, 0f);
    private final Vec3 anchorA = new Vec3();
    private final Vec3 anchorB = new Vec3();
    private final Vec3 delta = new Vec3();
    private final Vec3 relative = new Vec3();
    private float length = 1f, stiffness = 40f, damping = 4f;
    private boolean enabled = true, destroyed;

    private Joint(Body a, Body b, JointType type) {
        if (a == null || b == null) throw new IllegalArgumentException("joint needs two bodies");
        this.a = a; this.b = b; this.type = type;
    }

    public static Joint create(Body a, Body b, JointType type) {
        Joint joint = new Joint(a, b, type);
        Physics.addJoint(joint);
        return joint;
    }
    public static Joint create(Body a, Body b, Type type) {
        return create(a, b, type == null ? JointType.DISTANCE : JointType.valueOf(type.name()));
    }

    public Joint length(float value) { length = Math.max(0f, value); return this; }
    public Joint distance(float value) { return length(value); }
    public Joint stiffness(float value) { stiffness = Math.max(0f, value); return this; }
    public Joint damping(float value) { damping = Math.max(0f, value); return this; }
    public Joint axis(Vec3 value) {
        if (value == null) return this;
        axis.set(value);
        float len = axis.len();
        if (len > 1e-6f) axis.set(axis.x / len, axis.y / len, axis.z / len);
        return this;
    }
    public Joint anchorA(Vec3 value) { if (value != null) anchorA.set(value); return this; }
    public Joint anchorB(Vec3 value) { if (value != null) anchorB.set(value); return this; }
    public Joint enabled(boolean value) { enabled = value; return this; }

    public Body bodyA() { return a; }
    public Body bodyB() { return b; }
    public JointType type() { return type; }
    public float length() { return length; }
    public boolean isEnabled() { return enabled; }
    public boolean isDestroyed() { return destroyed; }

    public void destroy() {
        destroyed = true;
        Physics.removeJoint(this);
    }

    /** Called by {@link Physics#step(float)} at each fixed substep. */
    public void solve(float h) {
        if (!enabled || destroyed) return;
        float invA = a.invMass(), invB = b.invMass();
        float invSum = invA + invB;
        if (invSum <= 0f) return;
        delta.set(b.position().x + anchorB.x - a.position().x - anchorA.x,
                b.position().y + anchorB.y - a.position().y - anchorA.y,
                b.position().z + anchorB.z - a.position().z - anchorA.z);
        float dist = delta.len();
        switch (type) {
            case DISTANCE, ROPE, SPRING -> {
                if (dist < 1e-6f) return;
                float error = dist - length;
                if (type == JointType.ROPE && error <= 0f) return;
                float nx = delta.x / dist, ny = delta.y / dist, nz = delta.z / dist;
                relative.set(b.velocity().x - a.velocity().x,
                        b.velocity().y - a.velocity().y,
                        b.velocity().z - a.velocity().z);
                float vn = relative.x * nx + relative.y * ny + relative.z * nz;
                float impulse = type == JointType.SPRING
                        ? (stiffness * error + damping * vn) * h
                        : stiffness * error * h;
                // applyImpulse subtracts from A and adds to B; a stretched joint must pull them together.
                applyImpulse(-nx * impulse, -ny * impulse, -nz * impulse, invA, invB);
                if (type != JointType.SPRING) {
                    float correction = error * 0.2f / invSum;
                    move(nx * correction * invA, ny * correction * invA, nz * correction * invA,
                            -nx * correction * invB, -ny * correction * invB, -nz * correction * invB,
                            invA, invB);
                }
            }
            case FIXED, HINGE -> {
                float correction = 0.5f / invSum;
                move(delta.x * correction * invA, delta.y * correction * invA, delta.z * correction * invA,
                        -delta.x * correction * invB, -delta.y * correction * invB, -delta.z * correction * invB,
                        invA, invB);
                relative.set(b.velocity().x - a.velocity().x,
                        b.velocity().y - a.velocity().y,
                        b.velocity().z - a.velocity().z);
                applyImpulse(-relative.x * invSum * 0.5f, -relative.y * invSum * 0.5f,
                        -relative.z * invSum * 0.5f, invA, invB);
            }
            case SLIDER -> {
                float along = delta.dot(axis);
                float cx = (delta.x - axis.x * along) * 0.5f / invSum;
                float cy = (delta.y - axis.y * along) * 0.5f / invSum;
                float cz = (delta.z - axis.z * along) * 0.5f / invSum;
                move(cx * invA, cy * invA, cz * invA, -cx * invB, -cy * invB, -cz * invB, invA, invB);
                relative.set(b.velocity().x - a.velocity().x,
                        b.velocity().y - a.velocity().y,
                        b.velocity().z - a.velocity().z);
                float rvAlong = relative.dot(axis);
                applyImpulse(-(relative.x - axis.x * rvAlong) * invSum * 0.5f,
                        -(relative.y - axis.y * rvAlong) * invSum * 0.5f,
                        -(relative.z - axis.z * rvAlong) * invSum * 0.5f, invA, invB);
            }
        }
    }

    private void applyImpulse(float ix, float iy, float iz, float invA, float invB) {
        a.velocity().x -= ix * invA; a.velocity().y -= iy * invA; a.velocity().z -= iz * invA;
        b.velocity().x += ix * invB; b.velocity().y += iy * invB; b.velocity().z += iz * invB;
        a.wake(); b.wake();
    }

    private void move(float ax, float ay, float az, float bx, float by, float bz,
                      float invA, float invB) {
        if (invA > 0f) { a.position().x += ax; a.position().y += ay; a.position().z += az; a.updateBounds(); }
        if (invB > 0f) { b.position().x += bx; b.position().y += by; b.position().z += bz; b.updateBounds(); }
    }
}
