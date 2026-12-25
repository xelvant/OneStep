package onestep.gfx;

import onestep.math.Spline;
import onestep.math.Vec2;
import onestep.math.Vec3;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Headless checks for the M4 camera math and composable controllers. */
class CameraMathTests {

    @Test
    void worldToScreenScreenToWorldRoundTrip() {
        Camera camera = Camera.create()
                .position(0f, 2f, 8f)
                .lookAt(0f, 0f, 0f)
                .fov(60f)
                .viewportSize(800f, 600f);

        Vec3 point = new Vec3(1f, 0.5f, -1f);
        Vec2 screen = camera.worldToScreen(point);
        float depth = camera.position().distance(point);
        Vec3 recovered = camera.screenToWorld(screen.x, screen.y, depth);

        assertTrue(recovered.distance(point) < 0.02f,
                "expected " + point + " but got " + recovered + " from " + screen);
    }

    @Test
    void deadzoneKeepsCameraStillUntilTargetLeavesRect() {
        Camera camera = Camera.create()
                .position(0f, 0f, 0f)
                .follow(new Vec3(0f, 0f, 0f), 12f)
                .followOffset(0f, 0f, 0f)
                .deadzone(2f, 2f);
        camera.update(1f / 60f);
        Vec3 initial = camera.position();

        camera.follow(new Vec3(0.5f, 0f, 0f), 12f);
        for (int i = 0; i < 30; i++) camera.update(1f / 60f);
        assertEquals(initial.x, camera.position().x, 1e-5f);
        assertEquals(initial.y, camera.position().y, 1e-5f);

        camera.follow(new Vec3(4f, 0f, 0f), 12f);
        for (int i = 0; i < 60; i++) camera.update(1f / 60f);
        assertTrue(camera.position().x > 2f, "camera should follow once target exits deadzone");
    }

    @Test
    void followIsFrameRateIndependent() {
        Camera coarse = Camera.create().position(0f, 0f, 0f)
                .follow(new Vec3(10f, 0f, 0f), 4f).followOffset(0f, 0f, 0f);
        Camera fine = Camera.create().position(0f, 0f, 0f)
                .follow(new Vec3(10f, 0f, 0f), 4f).followOffset(0f, 0f, 0f);

        coarse.update(0.1f);
        for (int i = 0; i < 10; i++) fine.update(0.01f);

        Vec3 a = coarse.position(), b = fine.position();
        assertEquals(a.x, b.x, 1e-5f);
        assertEquals(a.y, b.y, 1e-5f);
        assertEquals(a.z, b.z, 1e-5f);
    }

    @Test
    void seededShakeIsDeterministicAcrossDtSequences() {
        Camera coarse = Camera.create().position(0f, 0f, 0f)
                .shakeSeed(0x12345678).shake(2f, 1f);
        Camera fine = Camera.create().position(0f, 0f, 0f)
                .shakeSeed(0x12345678).shake(2f, 1f);

        coarse.update(0.25f);
        fine.update(0.1f);
        fine.update(0.1f);
        fine.update(0.05f);

        Vec3 a = coarse.shakeOffset(), b = fine.shakeOffset();
        assertEquals(a.x, b.x, 1e-6f);
        assertEquals(a.y, b.y, 1e-6f);
        assertEquals(a.z, b.z, 1e-6f);
        assertTrue(a.len() > 0f, "shake should displace the camera while trauma is active");
    }

    @Test
    void transitionHitsBothEndpointsExactly() {
        Camera from = Camera.create().position(0f, 0f, 0f).fov(60f);
        Camera to = Camera.create().position(10f, 5f, -3f).fov(30f);
        from.transitionTo(to, 1f, t -> t);

        from.update(0.5f);
        Vec3 middle = from.position();
        assertTrue(middle.x > 0f && middle.x < 10f);

        from.update(0.5f);
        assertEquals(to.position(), from.position());
        assertEquals(to.fov(), from.fov(), 1e-6f);
        assertEquals(false, from.transitioning());
    }

    @Test
    void railTrackUsesArcLengthForConstantSpeed() {
        Spline spline = Spline.catmullRom(List.of(
                new Vec3(0f, 0f, 0f),
                new Vec3(2f, 0f, 0f),
                new Vec3(4f, 0f, 0f),
                new Vec3(4f, 4f, 0f)));
        Camera camera = Camera.create().position(0f, 0f, 0f).railTrack(spline, 1f);

        Vec3 p0 = camera.position();
        camera.update(1f);
        Vec3 p1 = camera.position();
        camera.update(1f);
        Vec3 p2 = camera.position();

        assertEquals(1f, p0.distance(p1), 0.08f);
        assertEquals(1f, p1.distance(p2), 0.08f);
    }
}
