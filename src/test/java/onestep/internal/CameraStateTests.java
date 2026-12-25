package onestep.internal;

import onestep.core.Input;
import onestep.core.InputSource;
import onestep.math.Ray;
import onestep.math.Vec2;
import onestep.math.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class CameraStateTests {
    @Test void projectUnprojectRoundTripAtThreeResolutions() {
        Matrix4f view = new Matrix4f().setLookAt(
                new Vector3f(3f, 4f, 6f), new Vector3f(0f, 1f, 0f), new Vector3f(0f, 1f, 0f));
        Matrix4f proj = new Matrix4f().setPerspective((float) Math.toRadians(55f), 1.6f,
                0.1f, 120f, true).scale(1f, -1f, 1f);
        Matrix4f invView = new Matrix4f(view).invert();
        int[][] resolutions = {{640, 360}, {1280, 720}, {1920, 1080}};
        Random random = new Random(0x5EEDL);
        Vec2 screen = new Vec2();
        Ray ray = new Ray();

        for (int[] size : resolutions) {
            // Same instance: changing the viewport simulates a resize.
            CameraState.current().update(view, proj, new Vector3f(3f, 4f, 6f),
                    0.1f, 120f, (float) Math.toRadians(55f), size[0], size[1]);
            float aspect = (float) size[0] / size[1];
            for (int i = 0; i < 100; i++) {
                float depth = 3f + random.nextFloat() * 17f;
                float halfH = depth * (float) Math.tan(Math.toRadians(27.5f)) * 0.6f;
                float halfW = halfH * aspect;
                Vector4f world = new Vector4f(
                        (random.nextFloat() * 2f - 1f) * halfW,
                        (random.nextFloat() * 2f - 1f) * halfH,
                        -depth, 1f).mul(invView);
                Vec3 point = new Vec3(world.x, world.y, world.z);

                CameraState.current().worldToScreen(point, screen);
                assertTrue(screen.x >= 0f && screen.x <= size[0], "screen x");
                assertTrue(screen.y >= 0f && screen.y <= size[1], "screen y");
                assertTrue(CameraState.current().screenToRay(screen.x, screen.y, ray));

                Vec3 toPoint = point.sub(ray.origin);
                float t = toPoint.dot(ray.direction);
                assertTrue(t > 0f, "point in front of ray");
                Vec3 closest = ray.origin.add(ray.direction.mul(t));
                assertTrue(closest.distance(point) < 1e-3f,
                        "pixel round trip at " + size[0] + "x" + size[1] + ": " + closest.distance(point));
            }
        }
    }

    @Test void frustumPlanesClassifyRotatedCamera() {
        Matrix4f view = new Matrix4f().setLookAt(
                new Vector3f(5f, 3f, -2f), new Vector3f(0f, 0f, 0f), new Vector3f(0f, 1f, 0f));
        Matrix4f proj = new Matrix4f().setPerspective((float) Math.toRadians(60f), 1.5f,
                0.5f, 50f, true).scale(1f, -1f, 1f);
        Matrix4f invView = new Matrix4f(view).invert();
        CameraState.current().update(view, proj, new Vector3f(5f, 3f, -2f),
                0.5f, 50f, (float) Math.toRadians(60f), 900, 600);

        assertTrue(CameraState.current().contains(viewPoint(invView, 0f, 0f, -8f)));
        assertTrue(CameraState.current().contains(viewPoint(invView, 2f, 1f, -12f)));
        assertFalse(CameraState.current().contains(viewPoint(invView, 0f, 0f, -0.1f)));
        assertFalse(CameraState.current().contains(viewPoint(invView, 0f, 0f, -80f)));
        assertFalse(CameraState.current().contains(viewPoint(invView, 60f, 0f, -8f)));
        assertFalse(CameraState.current().contains(viewPoint(invView, 0f, -30f, -8f)));
    }

    @Test void mouseWorldPointMatchesAnalyticCenterHit() {
        Matrix4f view = new Matrix4f().setLookAt(
                new Vector3f(0f, 2f, 5f), new Vector3f(0f, 0f, 0f), new Vector3f(0f, 1f, 0f));
        Matrix4f proj = new Matrix4f().setPerspective((float) Math.toRadians(50f), 4f / 3f,
                0.1f, 100f, true).scale(1f, -1f, 1f);
        CameraState.current().update(view, proj, new Vector3f(0f, 2f, 5f),
                0.1f, 100f, (float) Math.toRadians(50f), 800, 600);
        Input.init(new TestSource(400d, 300d));

        Vec3 hit = Input.mouseWorldPoint(0f);
        assertNotNull(hit);
        assertEquals(0f, hit.x, 1e-3f);
        assertEquals(0f, hit.z, 1e-3f);

        Vec3 out = new Vec3();
        assertTrue(Input.mouseWorldPoint(0f, out));
        assertEquals(hit, out);
    }

    private static Vec3 viewPoint(Matrix4f invView, float x, float y, float z) {
        Vector4f p = new Vector4f(x, y, z, 1f).mul(invView);
        return new Vec3(p.x, p.y, p.z);
    }

    private static final class TestSource implements InputSource {
        private final double x, y;
        TestSource(double x, double y) { this.x = x; this.y = y; }
        public boolean isKeyDown(int code) { return false; }
        public boolean wasKeyPressed(int code) { return false; }
        public boolean wasKeyReleased(int code) { return false; }
        public boolean isMouseDown(int btn) { return false; }
        public boolean wasMousePressed(int btn) { return false; }
        public boolean wasMouseReleased(int btn) { return false; }
        public double mouseX() { return x; }
        public double mouseY() { return y; }
        public double mouseDX() { return 0; }
        public double mouseDY() { return 0; }
        public double scroll() { return 0; }
        public double scrollX() { return 0; }
        public List<Integer> typedChars() { return List.of(); }
        public List<String> gamepads() { return List.of(); }
        public float padAxis(String pad, int axis) { return 0f; }
        public boolean padDown(String pad, int btn) { return false; }
        public boolean padPressed(String pad, int btn) { return false; }
        public boolean padReleased(String pad, int btn) { return false; }
    }
}
