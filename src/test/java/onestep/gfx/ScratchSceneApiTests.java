package onestep.gfx;

import onestep.core.Config;
import onestep.math.Color;
import onestep.math.Vec3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** CPU-side checks for the blank scene, cursor and camera API contracts. */
class ScratchSceneApiTests {

    @Test
    void defaultsCreateBlankVisibleCursorScene() {
        Config cfg = Config.defaults();
        assertEquals(Config.SceneMode.BLANK, cfg.sceneMode);
        assertEquals("scratch_scene", cfg.sceneName);
        assertTrue(cfg.cursorVisible);
        assertTrue(Config.defaults().cursorVisible(false).editorScene().sceneMode
                == Config.SceneMode.EDITOR);
        assertEquals(Config.SceneMode.IMPORTED, Config.defaults().scene("scenes/demo.json").sceneMode);
    }

    @Test
    void newSceneHasNoImplicitContent() {
        Scene scene = Scene.create("unit_scene");
        assertEquals("unit_scene", scene.name());
        assertEquals(0, scene.entityCount());
        assertEquals(0, scene.lightCount());

        int box = scene.addBox(new Vec3(1f, 2f, 3f), new Vec3(2f, 2f, 2f));
        assertTrue(box > 0);
        assertEquals(1, scene.entityCount());
        scene.pointLight(new Vec3(), Color.WHITE);
        assertEquals(1, scene.lightCount());

        scene.clear();
        assertEquals(0, scene.entityCount());
        assertEquals(0, scene.lightCount());
    }

    @Test
    void gameModeLocksTheChosenPlane() {
        Camera camera = Camera.create()
                .mode(Camera.Mode.GAME)
                .plane(Camera.Plane.XY)
                .planeDepth(7f)
                .position(1f, 2f, 3f)
                .follow(new Vec3(0f, 0f, 0f), 0f);
        camera.update(1f / 60f);
        Vec3 p = camera.position();
        assertEquals(7f, p.z, 1e-6f, "XY game mode must lock Z");

        camera.plane(Camera.Plane.ZY).planeDepth(-4f);
        camera.update(1f / 60f);
        assertEquals(-4f, camera.position().x, 1e-6f, "ZY game mode must lock X");

        camera.plane(Camera.Plane.XZ).planeDepth(2.5f);
        camera.update(1f / 60f);
        assertEquals(2.5f, camera.position().y, 1e-6f, "XZ game mode must lock Y");
        assertFalse(camera.boundTo(null));
    }

    @Test
    void cameraAxesMatchTheRendererConvention() {
        Camera camera = Camera.create().rotation(0f, 0f);
        Vec3 forward = new Vec3(), right = new Vec3(), up = new Vec3();
        camera.forward(forward);
        camera.right(right);
        camera.up(up);
        assertEquals(0f, forward.x, 1e-6f);
        assertEquals(0f, forward.y, 1e-6f);
        assertEquals(-1f, forward.z, 1e-6f);
        assertEquals(1f, right.x, 1e-6f);
        assertEquals(1f, up.y, 1e-6f);
    }
}
