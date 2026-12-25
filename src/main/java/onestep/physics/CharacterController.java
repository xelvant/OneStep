package onestep.physics;

import onestep.math.Aabb;
import onestep.math.Mathf;
import onestep.math.Vec2;
import onestep.math.Vec3;
import onestep.world.RayHit;
import onestep.world.SweepResult;
import onestep.world.World;

import java.util.function.Consumer;

/**
 * Minimal voxel-aware character controller.
 *
 * <p>The position is the centre of the character's feet. Collision is an AABB
 * approximation of the supplied capsule, swept against solid blocks through
 * {@link World#sweepAabb}. The controller owns reusable scratch objects, so
 * {@link #move} does not allocate after construction.</p>
 */
public final class CharacterController {
    private final Collider capsule;
    private final Vec3 position = new Vec3();
    private final Vec3 velocity = new Vec3();
    private final Vec3 dashDirection = new Vec3();
    private final Vec3 groundOrigin = new Vec3();
    private final Vec3 inputVec = new Vec3();
    private final Vec2 input2 = new Vec2();
    private final Aabb body = new Aabb();
    private final Aabb original = new Aabb();
    private final Aabb stepped = new Aabb();
    private final Vec3 motion = new Vec3();
    private final SweepResult sweep = new SweepResult();
    private final SweepResult stepSweep = new SweepResult();
    private final RayHit groundHit = new RayHit();

    private float speed = 4f;
    private float acceleration = 28f;
    private float airControl = 0.35f;
    private float jumpHeight = 1.25f;
    private float gravity = 20f;
    private float stepHeight = 0.30f;
    private float slopeLimit = 50f;
    private float coyoteTime = 0.10f;
    private float jumpBuffer = 0.12f;
    private float fallMultiplier = 1f;
    private float terminalVelocity = 42f;
    private float dashSpeed, dashTime;
    private float coyoteLeft, jumpBufferLeft;
    private boolean grounded, wallSliding, crouching, swimming, climbing;
    private boolean variableJump, snapToGround = true, ledgeGrab, ceilingStick;
    private boolean platformCarry;
    private final Vec3 carry = new Vec3();
    private Consumer<CharacterController> onLand, onJump, onWallHit;

    private CharacterController(Collider capsule) {
        if (capsule == null) throw new IllegalArgumentException("capsule");
        this.capsule = capsule;
        syncBody();
    }

    public static CharacterController create(Collider capsule) { return new CharacterController(capsule); }

    public static CharacterController create(float radius, float height) {
        return new CharacterController(Collider.capsule(radius, height));
    }

    // ---------------------------------------------------------------- tuning

    public CharacterController speed(float v) { speed = Math.max(0f, v); return this; }
    public CharacterController acceleration(float v) { acceleration = Math.max(0f, v); return this; }
    public CharacterController airControl(float v) { airControl = Mathf.clamp(v, 0f, 1f); return this; }
    public CharacterController jumpHeight(float v) { jumpHeight = Math.max(0f, v); return this; }
    public CharacterController gravity(float v) { gravity = Math.max(0f, v); return this; }
    public CharacterController stepHeight(float v) { stepHeight = Math.max(0f, v); return this; }
    public CharacterController slopeLimit(float degrees) { slopeLimit = Mathf.clamp(degrees, 0f, 89f); return this; }
    public CharacterController coyoteTime(float v) { coyoteTime = Math.max(0f, v); return this; }
    public CharacterController jumpBuffer(float v) { jumpBuffer = Math.max(0f, v); return this; }
    public CharacterController variableJump(boolean v) { variableJump = v; return this; }
    public CharacterController fallMultiplier(float v) { fallMultiplier = Math.max(0f, v); return this; }
    public CharacterController terminalVelocity(float v) { terminalVelocity = Math.max(0f, v); return this; }
    /** Applies the last delta of a kinematic/dynamic body under the character's feet. */
    public CharacterController platformCarry(boolean v) { platformCarry = v; return this; }
    public CharacterController snapToGround(boolean v) { snapToGround = v; return this; }
    public CharacterController ledgeGrab(boolean v) { ledgeGrab = v; return this; }
    public CharacterController ceilingStick(boolean v) { ceilingStick = v; return this; }

    public CharacterController onLand(Consumer<CharacterController> cb) { onLand = cb; return this; }
    public CharacterController onJump(Consumer<CharacterController> cb) { onJump = cb; return this; }
    public CharacterController onWallHit(Consumer<CharacterController> cb) { onWallHit = cb; return this; }

    // ---------------------------------------------------------------- state

    public Collider capsule() { return capsule; }
    public Vec3 position() { return position; }
    public Vec3 velocity() { return velocity; }
    public Vec3 lastWallNormal() { return sweep.normal; }
    public Aabb bounds() { return body; }
    public RayHit groundHit() { return groundHit; }

    public CharacterController setPosition(float x, float y, float z) {
        position.set(x, y, z);
        velocity.set(0f, 0f, 0f);
        syncBody();
        return this;
    }

    public CharacterController setPosition(Vec3 p) { return setPosition(p.x, p.y, p.z); }

    public boolean isGrounded() { return grounded; }
    public boolean wallSliding() { return wallSliding; }
    public boolean isCrouching() { return crouching; }
    public boolean isSwimming() { return swimming; }
    public boolean isClimbing() { return climbing; }
    public boolean ledgeGrab() { return ledgeGrab; }
    public boolean ceilingStick() { return ceilingStick; }

    public CharacterController crouch(boolean v) {
        if (crouching != v) { crouching = v; syncBody(); }
        return this;
    }

    public CharacterController swim(boolean v) { swimming = v; return this; }
    public CharacterController climb(boolean v) { climbing = v; return this; }

    public void jump() { jumpBufferLeft = jumpBuffer; }
    public void wallJump() {
        if (!wallSliding) return;
        velocity.y = jumpImpulse();
        velocity.x = -lastWallNormal().x * speed;
        velocity.z = -lastWallNormal().z * speed;
        grounded = false;
        jumpBufferLeft = 0f;
        if (onJump != null) onJump.accept(this);
    }

    public void dash(Vec3 dir, float dashSpeed, float duration) {
        float len = (float) Math.sqrt(dir.x * dir.x + dir.y * dir.y + dir.z * dir.z);
        if (len < 1e-6f || dashSpeed <= 0f || duration <= 0f) return;
        dashDirection.set(dir.x / len, dir.y / len, dir.z / len);
        this.dashSpeed = dashSpeed;
        this.dashTime = duration;
    }

    // ---------------------------------------------------------------- update

    /** {@code input.x} is strafe and {@code input.y} is forward. */
    public void move(Vec2 input, float dt) {
        inputVec.set(input.x, 0f, input.y);
        moveInternal(dt);
    }

    /** {@code input.x/z} is horizontal and {@code input.y} drives swimming/climbing. */
    public void move(Vec3 input, float dt) {
        inputVec.set(input);
        moveInternal(dt);
    }

    private void moveInternal(float dt) {
        if (dt <= 0f) return;
        World world = World.current();
        boolean wasGrounded = grounded;
        coyoteLeft = grounded ? coyoteTime : Math.max(0f, coyoteLeft - dt);
        jumpBufferLeft = Math.max(0f, jumpBufferLeft - dt);

        float inX = inputVec.x, inZ = inputVec.z;
        float inLen = (float) Math.sqrt(inX * inX + inZ * inZ);
        if (inLen > 1f) { inX /= inLen; inZ /= inLen; }
        float targetX = inX * speed;
        float targetZ = inZ * speed;

        if (dashTime > 0f) {
            targetX += dashDirection.x * dashSpeed;
            targetZ += dashDirection.z * dashSpeed;
            dashTime = Math.max(0f, dashTime - dt);
        }

        float control = grounded ? 1f : airControl;
        float maxDelta = acceleration * control * dt;
        velocity.x = approach(velocity.x, targetX, maxDelta);
        velocity.z = approach(velocity.z, targetZ, maxDelta);

        if (jumpBufferLeft > 0f && (grounded || coyoteLeft > 0f || (climbing && wallSliding))) {
            velocity.y = jumpImpulse();
            grounded = false;
            coyoteLeft = 0f;
            jumpBufferLeft = 0f;
            if (onJump != null) onJump.accept(this);
        }

        float g = gravity * (variableJump && velocity.y < 0f ? fallMultiplier : 1f);
        if (swimming) g *= 0.25f;
        velocity.y -= g * dt;
        if (swimming) velocity.y = Mathf.clamp(velocity.y + inputVec.y * speed * dt, -speed, speed);
        if (climbing && wallSliding && Math.abs(inputVec.y) > 1e-4f) velocity.y = inputVec.y * speed;
        velocity.y = Math.max(-terminalVelocity, velocity.y);

        if (platformCarry && grounded && Physics.platformDeltaFor(body, carry))
            translate(body, carry.x, carry.y, carry.z);
        syncBody();
        wallSliding = false;
        if (world != null) {
            moveHorizontal(world, dt);
            moveVertical(world, dt);
            updateGround(world, dt);
        } else {
            translate(body, velocity.x * dt, velocity.y * dt, velocity.z * dt);
        }
        position.set((body.minX + body.maxX) * 0.5f, body.minY, (body.minZ + body.maxZ) * 0.5f);

        if (grounded && !wasGrounded && onLand != null) onLand.accept(this);
    }

    private void moveHorizontal(World world, float dt) {
        motion.set(velocity.x * dt, 0f, velocity.z * dt);
        if (motion.x == 0f && motion.z == 0f) return;
        original.set(body);
        if (world.sweepAabb(body, motion, sweep)) {
            boolean steppedUp = false;
            if (grounded && stepHeight > 0f) {
                stepped.set(body);
                translate(stepped, 0f, stepHeight, 0f);
                if (!world.sweepAabb(stepped, motion, stepSweep)) {
                    body.set(stepped);
                    translate(body, motion.x, motion.y, motion.z);
                    steppedUp = true;
                }
            }
            if (!steppedUp) {
                translate(body, motion.x * sweep.time, motion.y * sweep.time, motion.z * sweep.time);
                if (Math.abs(sweep.normal.x) > 0.5f) velocity.x = 0f;
                if (Math.abs(sweep.normal.z) > 0.5f) velocity.z = 0f;
                if (Math.abs(sweep.normal.x) > 0.5f || Math.abs(sweep.normal.z) > 0.5f) {
                    wallSliding = true;
                    if (onWallHit != null) onWallHit.accept(this);
                }
            }
        } else {
            translate(body, motion.x, motion.y, motion.z);
        }
    }

    private void moveVertical(World world, float dt) {
        motion.set(0f, velocity.y * dt, 0f);
        if (motion.y == 0f) return;
        if (world.sweepAabb(body, motion, sweep)) {
            translate(body, motion.x * sweep.time, motion.y * sweep.time, motion.z * sweep.time);
            if (sweep.normal.y > 0.5f) grounded = true;
            velocity.y = 0f;
        } else {
            translate(body, motion.x, motion.y, motion.z);
        }
    }

    private void updateGround(World world, float dt) {
        if (grounded) { coyoteLeft = coyoteTime; return; }
        if (!snapToGround || velocity.y > 0f) return;
        float probe = 0.08f + Math.min(1f, -velocity.y * dt);
        groundOrigin.set(position.x, body.minY + 0.02f, position.z);
        if (world.groundBelow(groundOrigin, probe, groundHit)
                && groundHit.normal.y >= (float) Math.cos(Math.toRadians(slopeLimit))) {
            float drop = Math.max(0f, body.minY - groundHit.point.y);
            if (drop <= Math.max(stepHeight, 0.05f)) {
                translate(body, 0f, -drop, 0f);
                grounded = true;
                velocity.y = 0f;
                coyoteLeft = coyoteTime;
            }
        }
    }

    private void syncBody() {
        float h = crouching ? height() * 0.6f : height();
        float r = capsule.extentX() * 0.5f;
        float rz = capsule.extentZ() * 0.5f;
        body.set(position.x - r, position.y, position.z - rz,
                position.x + r, position.y + h, position.z + rz);
    }

    private float height() { return capsule.extentY(); }

    private float jumpImpulse() { return (float) Math.sqrt(2f * Math.max(0.001f, gravity) * jumpHeight); }

    private static float approach(float current, float target, float maxDelta) {
        if (current < target) return Math.min(current + maxDelta, target);
        return Math.max(current - maxDelta, target);
    }

    private static void translate(Aabb b, float dx, float dy, float dz) {
        b.minX += dx; b.minY += dy; b.minZ += dz;
        b.maxX += dx; b.maxY += dy; b.maxZ += dz;
    }
}
