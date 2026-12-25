package onestep.physics;

import onestep.math.Aabb;
import onestep.math.Vec3;
import onestep.sprite.Sprite;

import java.util.ArrayList;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * Rigid body created with {@link #create(Collider)} and simulated by {@link Physics}.
 * The returned vectors and AABB are live; copy them if they must survive a physics step.
 */
public final class Body {
    /** Contract-friendly alias for {@link BodyType}. */
    public enum Type { STATIC, KINEMATIC, DYNAMIC }

    private static int nextId = 1;
    private final int id = nextId++;
    private final Collider collider;
    private final Aabb bounds = new Aabb();
    private final Vec3 position = new Vec3();
    private final Vec3 velocity = new Vec3();
    private final Vec3 angularVelocity = new Vec3();
    private final Vec3 force = new Vec3();
    private final Vec3 lastDelta = new Vec3();
    private final Vec3 platformDelta = new Vec3();
    private final Aabb localBounds = new Aabb();

    private BodyType type = BodyType.DYNAMIC;
    private float mass = 1f, invMass = 1f;
    private float friction = 0.6f, restitution, gravityScale = 1f;
    private int layer, mask = -1;
    private boolean sleeping, grounded, destroyed;
    private boolean continuous, oneWay, trigger;
    private boolean lockX, lockY, lockZ, lockRotX, lockRotY, lockRotZ;
    private Sprite sprite;
    private Body platform;
    private int sleepTimer;
    private Consumer<Body> collisionCallback, triggerEnter, triggerExit;
    private BiConsumer<Body, Vec3> collisionNormalCallback;
    private final ArrayList<Body> activeTriggers = new ArrayList<>();
    private final ArrayList<Body> triggerThisStep = new ArrayList<>();

    private Body(Collider collider) {
        if (collider == null) throw new IllegalArgumentException("collider");
        this.collider = collider;
        this.friction = collider.friction();
        this.restitution = collider.restitution();
        this.continuous = collider.isContinuous();
        this.oneWay = collider.isOneWay();
        this.trigger = collider.isTrigger();
        updateBounds();
    }

    public static Body create(Collider collider) {
        Body body = new Body(collider);
        Physics.add(body);
        return body;
    }

    // ---------------------------------------------------------------- builder

    public Body type(BodyType value) {
        type = value == null ? BodyType.DYNAMIC : value;
        refreshMass();
        wake();
        return this;
    }
    public Body type(Type value) {
        return type(value == null ? BodyType.DYNAMIC : BodyType.valueOf(value.name()));
    }
    public Body staticBody() { return type(BodyType.STATIC); }
    public Body kinematic() { return type(BodyType.KINEMATIC); }
    public Body dynamic() { return type(BodyType.DYNAMIC); }

    public Body mass(float value) { mass = Math.max(0f, value); refreshMass(); return this; }
    public Body friction(float value) { friction = Math.max(0f, value); return this; }
    public Body restitution(float value) { restitution = Math.max(0f, Math.min(1f, value)); return this; }
    public Body gravityScale(float value) { gravityScale = value; return this; }
    public Body layer(int value) { layer = Math.max(0, Math.min(31, value)); return this; }
    public Body layer(String name) { return layer(Physics.layers().index(name)); }
    public Body mask(int value) { mask = value; return this; }
    public Body mask(String... names) { mask = Physics.layers().mask(names); return this; }
    public Body trigger(boolean value) { trigger = value; return this; }
    public Body oneWay(boolean value) { oneWay = value; return this; }
    public Body oneWay(boolean value, Vec3 dir) { oneWay = value; if (dir != null) collider.oneWay(value, dir); return this; }
    public Body continuous(boolean value) { continuous = value; return this; }

    public Body position(float x, float y, float z) {
        float dx = x - position.x, dy = y - position.y, dz = z - position.z;
        position.set(x, y, z);
        lastDelta.set(dx, dy, dz);
        updateBounds();
        wake();
        return this;
    }
    public Body position(Vec3 p) { return position(p.x, p.y, p.z); }
    public Body setPosition(Vec3 p) { return position(p); }
    public Body velocity(float x, float y, float z) { velocity.set(x, y, z); wake(); return this; }
    public Body velocity(Vec3 v) { return velocity(v.x, v.y, v.z); }
    public Body angularVelocity(float x, float y, float z) { angularVelocity.set(x, y, z); wake(); return this; }
    public Body angularVelocity(Vec3 v) { return angularVelocity(v.x, v.y, v.z); }
    public Body addForce(Vec3 v) { force.addInto(v, force); wake(); return this; }
    public Body addForce(float x, float y, float z) { force.x += x; force.y += y; force.z += z; wake(); return this; }
    public Body addImpulse(Vec3 v) {
        if (invMass == 0f) return this;
        velocity.x += v.x * invMass; velocity.y += v.y * invMass; velocity.z += v.z * invMass;
        wake(); return this;
    }
    public Body addImpulse(float x, float y, float z) { return addImpulse(new Vec3(x, y, z)); }
    public Body applyImpulse(Vec3 v) { return addImpulse(v); }
    public Body lockAxes(boolean x, boolean y, boolean z) { lockX = x; lockY = y; lockZ = z; return this; }
    public Body lockRotation(boolean x, boolean y, boolean z) { lockRotX = x; lockRotY = y; lockRotZ = z; return this; }

    public Body onCollision(Consumer<Body> cb) { collisionCallback = cb; return this; }
    public Body onCollision(BiConsumer<Body, Vec3> cb) { collisionNormalCallback = cb; return this; }
    public Body onTriggerEnter(Consumer<Body> cb) { triggerEnter = cb; return this; }
    public Body onTriggerExit(Consumer<Body> cb) { triggerExit = cb; return this; }

    /** Explicit body→sprite binding; call {@link Physics#syncSprites()} once per frame. */
    public Body attachSprite(Sprite value) { sprite = value; return this; }
    public Body sprite(Sprite value) { return attachSprite(value); }

    public Body sleep() { sleeping = true; velocity.set(0f, 0f, 0f); angularVelocity.set(0f, 0f, 0f); return this; }
    public Body wake() { sleeping = false; sleepTimer = 0; return this; }

    // ---------------------------------------------------------------- queries

    public int id() { return id; }
    public Collider collider() { return collider; }
    public BodyType type() { return type; }
    public Vec3 position() { return position; }
    public Vec3 velocity() { return velocity; }
    public Vec3 angularVelocity() { return angularVelocity; }
    public Vec3 force() { return force; }
    public Vec3 lastDelta() { return lastDelta; }
    public Aabb bounds() { return bounds; }
    public float mass() { return mass; }
    public float invMass() { return invMass; }
    public float friction() { return friction; }
    public float restitution() { return restitution; }
    public float gravityScale() { return gravityScale; }
    public int layer() { return layer; }
    public int mask() { return mask; }
    public boolean isStatic() { return type == BodyType.STATIC; }
    public boolean isKinematic() { return type == BodyType.KINEMATIC; }
    public boolean isDynamic() { return type == BodyType.DYNAMIC; }
    public boolean isSleeping() { return sleeping; }
    public boolean isGrounded() { return grounded; }
    public boolean isTrigger() { return trigger; }
    public boolean isOneWay() { return oneWay; }
    public boolean isContinuous() { return continuous; }
    public boolean isDestroyed() { return destroyed; }
    public Sprite sprite() { return sprite; }
    public Body platform() { return platform; }
    public Vec3 platformDelta() { return platformDelta; }
    public boolean canCollide(int otherLayer, int otherMask) {
        return (mask & (1 << otherLayer)) != 0 && (otherMask & (1 << layer)) != 0;
    }

    // ------------------------------------------------------------ solver seam

    public void updateBounds() {
        localBounds.set(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY,
                Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY);
        collider.addBounds(localBounds, true);
        bounds.set(localBounds.minX + position.x, localBounds.minY + position.y, localBounds.minZ + position.z,
                localBounds.maxX + position.x, localBounds.maxY + position.y, localBounds.maxZ + position.z);
    }

    public void setGrounded(boolean value, Body from) {
        grounded = value;
        platform = value ? from : null;
    }

    /** Clears the contact flag but keeps last step's support for platform carry. */
    void beginStepGrounding() { grounded = false; }

    /** Drops a stale support when no contact was found during the step. */
    void endStepGrounding() { if (!grounded) platform = null; }

    public void setPlatformDelta(Vec3 delta) { platformDelta.set(delta); }

    public void fireCollision(Body other, Vec3 normal) {
        if (collisionCallback != null) collisionCallback.accept(other);
        if (collisionNormalCallback != null) collisionNormalCallback.accept(other, normal);
    }
    public void fireTriggerEnter(Body other) { if (triggerEnter != null) triggerEnter.accept(other); }
    public void fireTriggerExit(Body other) { if (triggerExit != null) triggerExit.accept(other); }

    void beginTriggerStep() { triggerThisStep.clear(); }

    void observeTrigger(Body other) {
        if (triggerThisStep.contains(other)) return;
        triggerThisStep.add(other);
        if (!activeTriggers.contains(other)) {
            activeTriggers.add(other);
            fireTriggerEnter(other);
        }
    }

    void endTriggerStep() {
        for (int i = activeTriggers.size() - 1; i >= 0; i--) {
            Body other = activeTriggers.get(i);
            if (!triggerThisStep.contains(other)) {
                activeTriggers.remove(i);
                fireTriggerExit(other);
            }
        }
    }

    void integrate(float h, Vec3 gravity) {
        if (type != BodyType.DYNAMIC || sleeping) return;
        if (!lockX) velocity.x += (gravity.x * gravityScale + force.x * invMass) * h;
        if (!lockY) velocity.y += (gravity.y * gravityScale + force.y * invMass) * h;
        if (!lockZ) velocity.z += (gravity.z * gravityScale + force.z * invMass) * h;
        velocity.x *= 0.999f; velocity.y *= 0.999f; velocity.z *= 0.999f;
    }

    void clearForce() { force.set(0f, 0f, 0f); }

    void updateSleep(float h) {
        if (type != BodyType.DYNAMIC || sleeping) return;
        float speedSq = velocity.lenSq();
        if (speedSq < 0.0025f && grounded) {
            sleepTimer++;
            if (sleepTimer > 90) sleep();
        } else sleepTimer = 0;
    }

    void markDestroyed() { destroyed = true; }

    boolean axisLocked(int axis) {
        return switch (axis) {
            case 0 -> lockX;
            case 1 -> lockY;
            default -> lockZ;
        };
    }

    boolean rotationLocked(int axis) {
        return switch (axis) {
            case 0 -> lockRotX;
            case 1 -> lockRotY;
            default -> lockRotZ;
        };
    }

    private void refreshMass() {
        if (type == BodyType.DYNAMIC && mass > 0f) invMass = 1f / mass;
        else { mass = type == BodyType.DYNAMIC ? Math.max(0f, mass) : 0f; invMass = 0f; }
    }
}
