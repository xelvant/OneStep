package onestep.internal;

import onestep.math.Aabb;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LightFrustumTests {
    @Test void extractsVulkanLightClipPlanesAndCullsAabbs() {
        Matrix4f view = new Matrix4f().setLookAt(0f, 0f, 0f, 0f, 0f, -1f, 0f, 1f, 0f);
        Matrix4f proj = new Matrix4f().setPerspective(1.57f, 1f, 0.1f, 20f, true)
                .scale(1f, -1f, 1f);
        Matrix4f viewProj = proj.mul(view);

        LightFrustum frustum = new LightFrustum();
        frustum.update(viewProj);

        assertTrue(frustum.containsAabb(new Aabb(-0.1f, -0.1f, -2f, 0.1f, 0.1f, -1.8f)));
        assertFalse(frustum.containsAabb(new Aabb(20f, 20f, -2f, 21f, 21f, -1.8f)));
        assertFalse(frustum.containsAabb(new Aabb(-0.1f, -0.1f, -30f, 0.1f, 0.1f, -29f)));
    }
}
