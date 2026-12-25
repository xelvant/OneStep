package onestep.physics;

import onestep.math.Aabb;
import onestep.math.Vec3;
import onestep.world.BlockType;
import onestep.world.World;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** Headless M3c physics coverage: resting, bounce, stacks, sweeps, layers, triggers and joints. */
final class M3cPhysicsTests {
    private static final int UNIT = 64;
    private static final BlockType SOLID = BlockType.create("m3c_physics_solid")
            .sizeVoxels(UNIT, UNIT, UNIT).solid(true).opaque(true).register();

    private static final float DT = 1f / 60f;

    @BeforeEach
    void setup() {
        Physics.clear();
        Physics.collideWorld(false);
        Physics.gravity(0f, -9.81f, 0f);
        Physics.solverIterations(4);
    }

    @AfterEach
    void teardown() {
        Physics.clear();
        Physics.collideWorld(false);
    }

    private static void step(int frames) {
        for (int i = 0; i < frames; i++) Physics.stepFixed(DT);
    }

    private static Body ground() {
        return Body.create(Collider.box(20f, 1f, 20f)).staticBody().position(0f, -0.5f, 0f);
    }

    @Test
    void restingBodySettlesOnStaticGround() {
        ground();
        Body box = Body.create(Collider.box(1f, 1f, 1f)).position(0f, 3f, 0f);
        step(240);
        assertEquals(0.5f, box.position().y, 0.06f);
        assertTrue(box.isGrounded());
        assertEquals(0f, box.velocity().y, 0.2f);
    }

    @Test
    void restitutionProducesAnUpwardBounce() {
        ground();
        AtomicInteger contacts = new AtomicInteger();
        Body ball = Body.create(Collider.sphere(0.5f)).position(0f, 3f, 0f)
                .restitution(0.8f).onCollision(other -> contacts.incrementAndGet());
        boolean bounced = false;
        for (int i = 0; i < 300; i++) {
            Physics.stepFixed(DT);
            if (contacts.get() > 0 && ball.velocity().y > 0.5f) { bounced = true; break; }
        }
        assertTrue(contacts.get() > 0, "collision callback must fire");
        assertTrue(bounced, "restitution must reverse vertical velocity");
    }

    @Test
    void stackOfBoxesStaysStable() {
        ground();
        Body bottom = Body.create(Collider.box(1f, 1f, 1f)).position(0f, 0.5f, 0f);
        Body middle = Body.create(Collider.box(1f, 1f, 1f)).position(0f, 1.5f, 0f);
        Body top = Body.create(Collider.box(1f, 1f, 1f)).position(0f, 2.5f, 0f);
        step(300);
        assertEquals(0.5f, bottom.position().y, 0.1f);
        assertEquals(1.5f, middle.position().y, 0.12f);
        assertEquals(2.5f, top.position().y, 0.15f);
        assertTrue(top.isGrounded());
    }

    @Test
    void fastBodyDoesNotTunnelThroughVoxelWallOrChunkSeam() {
        World w = World.create(16 * UNIT, 4 * UNIT, 16 * UNIT);
        try {
            w.fillFloor(SOLID, 0, 0, 16 * UNIT - 1, 16 * UNIT - 1, 0);
            for (int y = 1; y < 4; y++)
                for (int z = 0; z < 16; z++) w.place(SOLID, 8 * UNIT, y * UNIT, z * UNIT);
            Physics.collideWorld(true);
            Body fast = Body.create(Collider.box(1f, 1f, 1f))
                    .position(4.5f, 1.5f, 2.5f).gravityScale(0f).velocity(180f, 0f, 0f);
            step(30);
            assertTrue(fast.position().x < 8f, "swept voxel collision must stop before x=8");
            assertTrue(fast.position().x > 4.5f, "the body must still move before the wall");

            Physics.clear();
            Body seam = Body.create(Collider.box(1f, 1f, 1f))
                    .position(7f, 1.5f, 2.5f).gravityScale(0f).velocity(120f, 0f, 0f);
            step(20);
            assertTrue(seam.position().x < 8f, "the chunk seam must not leak sweep collisions");
        } finally {
            Physics.collideWorld(false);
            w.shutdownMesher();
        }
    }

    @Test
    void layersFilterPairsAndTriggersFireEnterAndExit() {
        Physics.layers().collide("player", "enemy");
        Body player = Body.create(Collider.box(1f, 1f, 1f)).layer("player").gravityScale(0f)
                .position(-0.4f, 5f, 0f);
        Body enemy = Body.create(Collider.box(1f, 1f, 1f)).layer("enemy").gravityScale(0f)
                .position(0.4f, 5f, 0f);
        Body ignored = Body.create(Collider.box(1f, 1f, 1f)).layer("m3c_ignored").gravityScale(0f)
                .position(0f, 5f, 0f);
        step(5);
        assertTrue(player.position().x < -0.4f, "allowed layers must separate");
        assertEquals(0f, ignored.position().x, 0f, "disabled layers must not interact");

        AtomicInteger enter = new AtomicInteger(), exit = new AtomicInteger();
        Body trigger = Body.create(Collider.box(2f, 2f, 2f)).staticBody().trigger(true)
                .position(0f, 10f, 0f)
                .onTriggerEnter(other -> enter.incrementAndGet())
                .onTriggerExit(other -> exit.incrementAndGet());
        Body visitor = Body.create(Collider.box(0.5f, 0.5f, 0.5f)).gravityScale(0f)
                .position(0f, 10f, 0f);
        step(3);
        assertTrue(enter.get() > 0);
        assertEquals(0, exit.get());
        visitor.position(20f, 10f, 0f);
        step(3);
        assertEquals(1, exit.get(), "trigger exit must fire exactly once");
        assertNotNull(trigger);
    }

    @Test
    void platformCarriesGroundedBodyAndJointsPullTogether() {
        Body platform = Body.create(Collider.box(4f, 0.5f, 4f)).kinematic().gravityScale(0f)
                .position(0f, 0f, 0f);
        Body rider = Body.create(Collider.box(0.8f, 0.8f, 0.8f))
                .position(0f, 0.9f, 0f);
        step(24);
        assertTrue(rider.isGrounded());
        platform.position(3f, 0f, 0f);
        step(1);
        assertEquals(3f, rider.position().x, 0.15f, "grounded bodies inherit platform motion");

        Physics.clear();
        Body a = Body.create(Collider.sphere(0.5f)).gravityScale(0f).position(0f, 4f, 0f);
        Body b = Body.create(Collider.sphere(0.5f)).gravityScale(0f).position(4f, 4f, 0f);
        Joint joint = Joint.create(a, b, JointType.DISTANCE).length(2f).stiffness(90f).damping(10f);
        step(360);
        float distance = a.position().distance(b.position());
        assertEquals(2f, distance, 0.25f, "distance joint must converge to its rest length");
        assertFalse(joint.isDestroyed());
    }

    @Test
    void sleepWakeAndDeterminismAreStable() {
        Body sleeper = Body.create(Collider.box(1f, 1f, 1f)).position(0f, 5f, 0f).sleep();
        assertTrue(sleeper.isSleeping());
        sleeper.wake();
        assertFalse(sleeper.isSleeping());
        sleeper.addImpulse(1f, 0f, 0f);
        assertTrue(sleeper.velocity().x > 0f);

        float[] first = runDeterministicScenario();
        float[] second = runDeterministicScenario();
        for (int i = 0; i < first.length; i++) assertEquals(first[i], second[i], 1e-5f);
    }

    private static float[] runDeterministicScenario() {
        Physics.clear();
        ground();
        Body a = Body.create(Collider.box(0.7f, 0.7f, 0.7f)).position(-1f, 2.5f, 0.2f);
        Body b = Body.create(Collider.box(0.7f, 0.7f, 0.7f)).position(0.3f, 4f, -0.2f);
        a.addImpulse(2f, 0f, 0f);
        step(180);
        return new float[]{a.position().x, a.position().y, a.position().z,
                b.position().x, b.position().y, b.position().z};
    }
}
