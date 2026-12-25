package vulkan;

import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Guards the cube-face projection convention shared by LocalShadowMaps and lighting.glsl. */
class PointShadowMathTests {
    private static final float NEAR = 0.1f;

    /** Vulkan cube face selection: z wins ties, then y, then x. */
    private static int cubeFace(Vector3f dir) {
        float ax = Math.abs(dir.x), ay = Math.abs(dir.y), az = Math.abs(dir.z);
        if (az >= ax && az >= ay) return dir.z >= 0f ? 4 : 5;
        if (ay >= ax) return dir.y >= 0f ? 2 : 3;
        return dir.x >= 0f ? 0 : 1;
    }

    /** (sc, tc, rc) from the Vulkan cube map face table. */
    private static Vector3f cubeCoords(int face, Vector3f dir) {
        switch (face) {
            case 0: return new Vector3f(-dir.z, -dir.y, dir.x);
            case 1: return new Vector3f(dir.z, -dir.y, -dir.x);
            case 2: return new Vector3f(dir.x, dir.z, dir.y);
            case 3: return new Vector3f(dir.x, -dir.z, -dir.y);
            case 4: return new Vector3f(dir.x, -dir.y, dir.z);
            default: return new Vector3f(-dir.x, -dir.y, -dir.z);
        }
    }

    /** Matches the GLSL pointShadow()/pointVisibility() depth expression. */
    private static float shaderDepth(Vector3f lightToFrag, float radius) {
        float farPlane = Math.max(1f, radius);
        float axis = Math.max(Math.abs(lightToFrag.x),
                Math.max(Math.abs(lightToFrag.y), Math.abs(lightToFrag.z)));
        return farPlane / (farPlane - NEAR)
                * (1f - NEAR / Math.max(axis, NEAR));
    }

    @Test void cubeFacesMatchVulkanSamplerOrientationAndDepth() {
        float radius = 10f;
        float[][] directions = {
                {1f, 0f, 0f}, {-1f, 0f, 0f}, {0f, 1f, 0f},
                {0f, -1f, 0f}, {0f, 0f, 1f}, {0f, 0f, -1f},
                {0.7f, 0.2f, 0.68f}, {-0.3f, 0.9f, 0.32f},
                {0.2f, -0.7f, 0.68f}, {0.4f, 0.5f, -0.77f}
        };
        LocalShadowMaps maps = new LocalShadowMaps();
        Matrix4f vp = new Matrix4f();
        boolean sawOffAxisMismatch = false;
        for (float[] values : directions) {
            Vector3f dir = new Vector3f(values[0], values[1], values[2]).normalize();
            Vector3f point = dir.mul(3.25f, new Vector3f());
            int face = cubeFace(dir);
            maps.pointFaceMatrix(0f, 0f, 0f, radius, face, vp);
            Vector3f clip = vp.transformProject(point, new Vector3f());

            Vector3f coords = cubeCoords(face, dir);
            float majorAxis = Math.abs(coords.z);
            assertEquals(coords.x / majorAxis, clip.x, 1e-4f,
                    "face " + face + " cube s for " + dir);
            assertEquals(coords.y / majorAxis, clip.y, 1e-4f,
                    "face " + face + " cube t for " + dir);
            assertEquals(shaderDepth(point, radius), clip.z, 1e-5f,
                    "face " + face + " depth for " + dir);

            float radial = radius / (radius - NEAR)
                    * (1f - NEAR / point.length());
            if (Math.abs(radial - clip.z) > 1e-3f) sawOffAxisMismatch = true;
        }
        assertTrue(sawOffAxisMismatch, "off-axis samples must expose the old radial-depth bug");
    }
}
