package onestep.io;

import onestep.gfx.Camera;
import onestep.math.Aabb;
import onestep.world.World;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Verifies that world exports preserve the gameplay camera in a sibling JSON file. */
class WorldIoCameraExportTests {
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
    @SuppressWarnings("unchecked")
    void statsExportWritesCameraSidecar() throws Exception {
        Camera cam = Camera.create().position(7f, 3f, 11f).rotation(15f, 25f, 0f)
                .mode(Camera.Mode.GAME);
        Camera.setActive(cam);
        Path dir = java.nio.file.Files.createTempDirectory("onestep-world-camera");
        try {
            World world = World.create(64, 64, 64);
            Aabb bounds = new Aabb(0f, 0f, 0f, 16f, 16f, 16f);
            Path stats = dir.resolve("region.txt");
            WorldIO.exportStats(bounds, world, stats);
            WorldIO.exportHeightmap(bounds, world, dir.resolve("height.hmap"), 4);
            WorldIO.exportSlices(bounds, world, dir.resolve("slices"), 4, 8);

            Path sidecar = dir.resolve("region.camera.json");
            assertTrue(java.nio.file.Files.exists(sidecar));
            assertTrue(java.nio.file.Files.exists(dir.resolve("height.camera.json")));
            assertTrue(java.nio.file.Files.exists(dir.resolve("slices").resolve("camera.json")));
            Map<String, Object> state = (Map<String, Object>) Json.parse(java.nio.file.Files.readString(sidecar));
            List<?> position = (List<?>) state.get("position");
            assertEquals(7.0, ((Number) position.get(0)).doubleValue(), 1e-6);
            assertEquals(3.0, ((Number) position.get(1)).doubleValue(), 1e-6);
            assertEquals(11.0, ((Number) position.get(2)).doubleValue(), 1e-6);
            assertEquals("GAME", state.get("mode"));
        } finally {
            try (var files = java.nio.file.Files.walk(dir)) {
                files.sorted((a, b) -> b.getNameCount() - a.getNameCount())
                        .forEach(p -> {
                            try { java.nio.file.Files.deleteIfExists(p); }
                            catch (Exception ignored) { }
                        });
            }
        }
    }
}
