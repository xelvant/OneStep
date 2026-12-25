package onestep.internal;

import game.ecs.Vec3f;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ShadowCastersTests {
    private static final class Recorder implements ShadowCaster {
        int sun, spot, point;
        int spotLayer = -1, pointLight = -1, pointFace = -1;
        float radius = -1f;

        @Override public void recordSun(org.lwjgl.vulkan.VkCommandBuffer cmd, Matrix4f vp) { sun++; }
        @Override public void recordSpot(org.lwjgl.vulkan.VkCommandBuffer cmd, int layer, Matrix4f vp) {
            spot++; spotLayer = layer;
        }
        @Override public void recordPoint(org.lwjgl.vulkan.VkCommandBuffer cmd, int light, int face,
                                          Matrix4f vp, Vec3f pos, float r) {
            point++; pointLight = light; pointFace = face; radius = r;
        }
    }

    @Test void registrationIsIdempotentAndRecordingReachesEveryCaster() {
        Recorder a = new Recorder();
        Recorder b = new Recorder();
        ShadowCasters.register(a);
        ShadowCasters.register(a);
        ShadowCasters.register(b);

        Matrix4f vp = new Matrix4f();
        Vec3f pos = new Vec3f(1f, 2f, 3f);
        ShadowCasters.recordSun(null, vp);
        ShadowCasters.recordSpot(null, 4, vp);
        ShadowCasters.recordPoint(null, 2, 5, vp, pos, 12f);

        assertEquals(1, a.sun);
        assertEquals(1, b.sun);
        assertEquals(4, a.spotLayer);
        assertEquals(4, b.spotLayer);
        assertEquals(2, a.pointLight);
        assertEquals(5, b.pointFace);
        assertEquals(12f, a.radius);

        ShadowCasters.unregister(a);
        ShadowCasters.unregister(b);
        ShadowCasters.recordSun(null, vp);
        assertEquals(1, b.sun);
    }
}
