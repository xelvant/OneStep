package onestep.gfx;

import onestep.internal.gfx3d.Draw3DQueue;
import onestep.math.Aabb;
import onestep.math.Color;
import onestep.math.Vec3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Headless regression checks for the M4 scene and effect hot paths. */
final class M4RuntimeSmokeTests {

    @Test
    void singleColorParticleGradientDrawsAndRestoresUnlit() {
        Draw3DQueue.active().clear();
        Draw3D.setUnlit(true);
        try {
            Particles particles = Particles.create("single_color").burst(1).size(0.1f);
            assertDoesNotThrow(() -> particles.draw(null));
            assertTrue(Draw3DQueue.active().unlit(), "particles must restore the caller's unlit state");
            assertTrue(Draw3DQueue.active().lineCount > 0, "particle point must reach the HDR line batch");
        } finally {
            Draw3DQueue.active().clear();
        }
    }

    @Test
    void lightningWithMaximumSegmentsStaysInsideItsBuffer() {
        Draw3DQueue.active().clear();
        try {
            Lightning bolt = Lightning.bolt(new Vec3(0f, 0f, 0f), new Vec3(4f, 2f, 1f), 32, 0.3f);
            assertDoesNotThrow(bolt::draw);
            assertEquals(32, Draw3DQueue.active().lineCount, "32 segments produce 32 line commands");
        } finally {
            Draw3DQueue.active().clear();
        }
    }

    @Test
    void decalDrawsWithoutMutatingItsPosition() {
        Draw3DQueue.active().clear();
        try {
            Vec3 position = new Vec3(1f, 2f, 3f);
            Decal decal = Decal.create(null, position, new Vec3(2f, 2f, 1f), new Vec3(0f, 1f, 0f));
            decal.draw();
            assertEquals(position, decal.position());
            assertTrue(Draw3DQueue.active().solidIndexCount > 0, "decal must queue a solid quad");
        } finally {
            Draw3DQueue.active().clear();
        }
    }

    @Test
    void immediateSolidUsesNeutralAmbientOcclusion() {
        Draw3DQueue.active().clear();
        try {
            Draw3D.box(new Aabb(0f, 0f, 0f, 1f, 1f, 1f), Color.WHITE);
            float ao = Draw3DQueue.active().solidMaterial[2];
            assertEquals(1f, ao, 1e-6f,
                    "immediate solid primitives must not multiply all diffuse light by zero");
        } finally {
            Draw3DQueue.active().clear();
        }
    }

    @Test
    void boxMaterialOverrideQueuesPbrParameters() {
        Draw3DQueue.active().clear();
        try {
            Material chrome = Material.create("chrome")
                    .albedo(Color.WHITE)
                    .metallic(1f)
                    .roughness(0.05f);
            Draw3D.box(new Aabb(-1f, -1f, -1f, 1f, 1f, 1f), chrome);

            assertEquals(1, Draw3DQueue.active().solidCommands);
            assertEquals(0.05f, Draw3DQueue.active().solidMaterial[0], 1e-6f,
                    "material roughness must reach the solid command");
            assertEquals(1f, Draw3DQueue.active().solidMaterial[1], 1e-6f,
                    "material metallic must reach the solid command");
        } finally {
            Draw3DQueue.active().clear();
        }
    }

    @Test
    void gameSceneRendererStartsWithNoSun() {
        core.Renderer renderer = new core.Renderer();
        assertEquals(0f, renderer.sunIntensity(), 1e-6f,
                "game scenes must not start with an implicit default sun light");
    }

    @Test
    void lightBackendFollowsTheSceneThatOwnsIt() {
        Scene previous = Scene.current();
        Scene first = Scene.create("first");
        Scene second = Scene.create("second");
        try {
            Scene.setActive(first);
            Light light = Light.point(new Vec3(0f, 1f, 0f), Color.rgb(1f, 1f, 1f), 1f, 8f);
            assertNotNull(light.backend());
            assertEquals(1, first.backend().getAllLights().size());

            second.add(light);
            assertEquals(0, first.backend().getAllLights().size(), "old scene must release the backend light");
            assertEquals(1, second.backend().getAllLights().size());

            second.remove(light);
            assertEquals(0, second.backend().getAllLights().size());
            assertNull(light.backend());
        } finally {
            Scene.setActive(previous);
        }
    }

    @Test
    void pointLightIntensityDoesNotFlickerByDefault() {
        Scene previous = Scene.current();
        Scene scratch = Scene.create("stable_light");
        try {
            Scene.setActive(scratch);
            Light light = Light.point(new Vec3(0f, 0f, 0f), Color.WHITE, 7f, 10f);
            for (int i = 0; i < 12; i++) {
                light.update(1f / 60f, i / 60f);
                assertEquals(7f, light.backend().intensity, 1e-6f,
                        "point lights must stay at a constant intensity unless flicker/animate is set");
            }
            assertEquals(7f, light.intensity(), 1e-6f);
        } finally {
            Scene.setActive(previous);
        }
    }

    @Test
    void lightCreatedBeforeRendererBindMovesToLiveScene() {
        Scene previous = Scene.current();
        Scene scratch = Scene.create("pre_run");
        try {
            Scene.setActive(scratch);
            Light point = Light.point(new Vec3(0f, 4f, 0f), Color.RED, 10f, 12f);
            assertNotNull(point.backend());

            game.ecs.Scene liveBackend = new game.ecs.Scene();
            Scene bound = Scene.bind(liveBackend, "live");
            assertEquals(1, liveBackend.getAllLights().size(),
                    "pre-run lights must be rehomed when the renderer binds its scene");
            assertSame(bound, point.owner());
            bound.remove(point);
        } finally {
            Scene.setActive(previous);
        }
    }

    @Test
    void gamePlaneLockAppliesAfterCameraShake() {
        Camera camera = Camera.create()
                .mode(Camera.Mode.GAME)
                .plane(Camera.Plane.XZ)
                .planeDepth(0f)
                .position(0f, 6f, 0f)
                .shake(2f, 1f);
        camera.update(0.1f);
        assertEquals(0f, camera.position().y, 1e-6f,
                "shake must not push a GAME camera off its locked plane");
    }

    @Test
    void spotlightConeTracksMutableDirection() {
        Scene previous = Scene.current();
        Scene scene = Scene.create("spot_test");
        try {
            Scene.setActive(scene);
            Light light = Light.spot(new Vec3(0f, 4f, 0f), new Vec3(0f, -1f, 0f),
                    10f, 40f, Color.rgb(1f, 1f, 1f), 1f, 16f);
            assertNotNull(light.backend());
            float coneCos = light.backend().coneCos;
            assertEquals((float) Math.cos(Math.toRadians(40f)), coneCos, 1e-5f,
                    "outerDeg must drive the backend cone angle");

            light.direction().set(1f, -0.2f, 0f);
            light.update(0.016f, 0f);
            assertTrue(light.backend().direction.x > 0.9f,
                    "mutable Light.direction() must update the backend spot axis");
        } finally {
            Scene.setActive(previous);
        }
    }

    @Test
    void editorLightDragSurvivesPublicSceneUpdate() {
        Scene previous = Scene.current();
        Scene scene = Scene.create("editor_light_drag");
        try {
            Scene.setActive(scene);
            Light light = Light.point(new Vec3(0f, 1f, 0f), Color.WHITE, 2f, 8f);
            light.backend().position.set(9f, 2f, -3f);
            light.backend().colorR = 0.25f;
            light.syncFromBackend();

            scene.update(0.016f);

            assertEquals(9f, light.backend().position.x, 1e-6f,
                    "editor position must not be restored from stale public fields");
            assertEquals(-3f, light.backend().position.z, 1e-6f);
            assertEquals(9f, light.position().x, 1e-6f);
            assertEquals(0.25f, light.backend().colorR, 1e-6f,
                    "RGB picker edits must survive back into the public descriptor");
        } finally {
            Scene.setActive(previous);
        }
    }

    @Test
    void editorSpotlightFocusDragKeepsItsDistanceAndRadius() {
        Scene previous = Scene.current();
        Scene scene = Scene.create("editor_spot_focus_drag");
        try {
            Scene.setActive(scene);
            Light light = Light.spot(new Vec3(0f, 4f, 0f), new Vec3(0f, -1f, 0f),
                    10f, 40f, Color.WHITE, 2f, 16f);
            light.backend().locator.set(6f, -4f, 0f);
            light.backend().locatorRadius = 4f;
            light.syncFromBackend();

            scene.update(0.016f);

            assertEquals(6f, light.backend().locator.x, 1e-4f,
                    "focus drag distance must not snap back to the default throw");
            assertEquals(-4f, light.backend().locator.y, 1e-4f);
            assertEquals(4f, light.backend().locatorRadius, 1e-4f,
                    "cone ring radius must stay in world units after a focus drag");
        } finally {
            Scene.setActive(previous);
        }
    }
}
