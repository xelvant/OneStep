package onestep.math;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MathTests {
    @Test void vecAdd() {
        Vec3 a = new Vec3(1,2,3);
        Vec3 b = new Vec3(4,5,6);
        Vec3 c = a.add(b);
        assertEquals(new Vec3(5,7,9), c);
    }
    @Test void vecNorm() {
        Vec3 v = new Vec3(3,0,0).norm();
        assertEquals(new Vec3(1,0,0), v);
    }
    @Test void matMulIdentity() {
        Mat4 m = new Mat4();
        Mat4 r = m.mul(new Mat4());
        assertEquals(m, r);
    }
    @Test void quatSlerpEndpoints() {
        Quat a = new Quat(0,0,0,1);
        Quat b = new Quat(0,0,0,1);
        assertEquals(a, a.slerp(b, 0f));
        assertEquals(b, a.slerp(b, 1f));
    }
    @Test void aabbIntersect() {
        Aabb a = new Aabb(0,0,0,1,1,1);
        Aabb b = new Aabb(0.5f,0.5f,0.5f,2,2,2);
        assertTrue(a.intersects(b));
    }
    @Test void rayAabb() {
        Ray r = new Ray(new Vec3(-1,0.5f,0.5f), new Vec3(1,0,0));
        Aabb b = new Aabb(0,0,0,1,1,1);
        float[] t = new float[1];
        assertTrue(r.hitAabb(b, t));
    }
    @Test void easingEndpoints() {
        assertEquals(0f, Easing.inQuad(0f), 1e-6f);
        assertEquals(1f, Easing.inQuad(1f), 1e-6f);
        assertEquals(0f, Easing.outBounce(0f), 1e-6f);
        assertEquals(1f, Easing.outBounce(1f), 1e-6f);
    }
    @Test void randomDeterminism() {
        Random r1 = Random.create(42);
        Random r2 = Random.create(42);
        assertEquals(r1.next(), r2.next(), 1e-9f);
        assertEquals(r1.range(0,10), r2.range(0,10), 1e-9f);
    }
    @Test void noiseDeterminism() {
        Noise.seed(7);
        float a = Noise.perlin(1.2f,3.4f,5.6f);
        Noise.seed(7);
        float b = Noise.perlin(1.2f,3.4f,5.6f);
        assertEquals(a, b, 1e-9f);
    }
    @Test void coordsRoundTrip() {
        Vec3 v = new Vec3(1,2,3);
        assertEquals(v, Coords.engineToGame(Coords.gameToEngine(v)));
    }
    @Test void mathfDamp() {
        float r = Mathf.damp(0, 10, 5, 0.1f);
        assertTrue(r > 0 && r < 10);
    }
}