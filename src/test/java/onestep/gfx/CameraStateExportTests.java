package onestep.gfx;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Verifies that camera state survives scene exports. */
class CameraStateExportTests {
    private Camera original;
    private Camera originalUser;

    @BeforeEach
    void save() {
        original = Camera.current();
        originalUser = Camera.userCamera();
    }

    @AfterEach
    void restore() {
        Camera.setActive(original);
        if (originalUser == null) Camera.clearUserCamera();
        else Camera.setUserCamera(originalUser);
    }

    @Test
    void cameraStateRoundTripKeepsPositionAndProjection() {
        Camera source = Camera.create()
                .position(5f, 2f, 19f)
                .lookAt(0f, 1f, 14f)
                .rotation(37f, -12f, 4f)
                .fov(63f)
                .near(0.25f)
                .far(500f)
                .ortho(7f)
                .layerMask(0x00FF);
        Map<String, Object> state = new LinkedHashMap<>();
        source.writeState(state);

        Camera target = Camera.create().position(0f, 0f, 0f);
        target.readState(state);

        assertEquals(5f, target.position().x, 1e-5f);
        assertEquals(2f, target.position().y, 1e-5f);
        assertEquals(19f, target.position().z, 1e-5f);
        assertEquals(37f, target.rotationEuler().x, 1e-4f);
        assertEquals(-12f, target.rotationEuler().y, 1e-4f);
        assertEquals(4f, target.rotationEuler().z, 1e-4f);
        assertEquals(63f, target.fov(), 1e-5f);
        assertEquals(0.25f, target.near(), 1e-5f);
        assertEquals(500f, target.far(), 1e-5f);
        assertEquals(Camera.Projection.ORTHO, target.projection());
        assertEquals(7f, target.orthoSize(), 1e-5f);
        assertEquals(0x00FF, target.layerMask());
    }

    @Test
    void sceneSaveAndLoadPreserveCameraState() throws Exception {
        Camera cam = Camera.create()
                .position(3f, 4f, 23f)
                .rotation(12f, 8f, 0f)
                .fov(72f)
                .planeDepth(23f);
        Camera.setActive(cam);
        Path file = Files.createTempFile("onestep-camera-state", ".json");
        try {
            Scene.create().save(file.toString());

            cam.position(0f, 0f, 0f).rotation(0f, 0f, 0f).fov(45f).planeDepth(0f);
            Scene.create().load(file.toString());

            assertEquals(3f, cam.position().x, 1e-5f);
            assertEquals(4f, cam.position().y, 1e-5f);
            assertEquals(23f, cam.position().z, 1e-5f);
            assertEquals(12f, cam.rotationEuler().x, 1e-4f);
            assertEquals(8f, cam.rotationEuler().y, 1e-4f);
            assertEquals(72f, cam.fov(), 1e-5f);
            assertEquals(23f, cam.planeDepth(), 1e-5f);
        } finally {
            Files.deleteIfExists(file);
        }
    }
}
