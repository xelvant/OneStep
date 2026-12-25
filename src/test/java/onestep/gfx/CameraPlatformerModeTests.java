package onestep.gfx;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Verifies the user-camera gate for L/platformer mode. */
class CameraPlatformerModeTests {
    private Camera originalActive;
    private Camera originalUser;

    @BeforeEach
    void saveCameraState() {
        originalActive = Camera.current();
        originalUser = Camera.userCamera();
    }

    @AfterEach
    void restoreCameraState() {
        Camera.setActive(originalActive);
        if (originalUser == null) Camera.clearUserCamera();
        else Camera.setUserCamera(originalUser);
    }

    @Test
    void logsAndDoesNotSwitchWithoutAUserCamera() {
        Camera fallback = Camera.create().position(0f, 2f, 8f).lookAt(0f, 0f, 0f);
        Camera.clearUserCamera();
        Camera.setActive(fallback);
        fallback.mode(Camera.Mode.EDITOR);

        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        PrintStream originalOut = System.out;
        boolean entered;
        System.setOut(new PrintStream(captured));
        try {
            entered = Camera.enterPlatformerMode();
        } finally {
            System.setOut(originalOut);
        }

        assertFalse(entered);
        assertSame(fallback, Camera.current());
        assertEquals(Camera.Mode.EDITOR, fallback.mode());
        assertTrue(captured.toString().contains(
                "Required User Defined Camera instance to go into Game Mode"));
    }

    @Test
    void adoptsTheUserCameraCreatedByGameCode() {
        Camera.clearUserCamera();
        Camera platformer = Camera.create()
                .position(0f, 3f, 7f)
                .lookAt(0f, 1f, 0f);

        assertSame(platformer, Camera.userCamera());
        assertTrue(Camera.enterPlatformerMode());
        assertSame(platformer, Camera.current());
        assertEquals(Camera.Mode.GAME, platformer.mode());
    }

    @Test
    void explicitUserCameraSelectionWinsOverOtherCameras() {
        Camera.create(); // would be the automatic user camera
        Camera chosen = Camera.create();
        Camera.setUserCamera(chosen);

        assertTrue(Camera.enterGameMode());
        assertSame(chosen, Camera.current());
        assertEquals(Camera.Mode.GAME, chosen.mode());
    }

    @Test
    void userCameraKeepsItsPositionInPlatformerMode() {
        Camera chosen = Camera.create()
                .position(5f, 1f, 19f)
                .lookAt(0f, 1f, 14f);
        Camera.setUserCamera(chosen);
        assertTrue(Camera.enterPlatformerMode());

        chosen.update(1f / 60f);
        assertEquals(5f, chosen.position().x, 1e-5f);
        assertEquals(1f, chosen.position().y, 1e-5f);
        assertEquals(19f, chosen.position().z, 1e-5f);
    }

    @Test
    void explicitGameplayPlaneDepthIsStillHonored() {
        Camera chosen = Camera.create().position(0f, 1f, 19f).planeDepth(0f);
        Camera.setUserCamera(chosen);
        assertTrue(Camera.enterPlatformerMode());

        chosen.update(1f / 60f);
        assertEquals(0f, chosen.position().z, 1e-5f);
    }
}
