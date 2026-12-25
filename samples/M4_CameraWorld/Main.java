import onestep.assets.Assets;
import onestep.assets.Font;
import onestep.core.Config;
import onestep.core.Game;
import onestep.core.Input;
import onestep.core.Log;
import onestep.core.Resources;
import onestep.core.Time;
import onestep.gfx.Camera;
import onestep.gfx.Debug;
import onestep.gfx.Entity;
import onestep.gfx.Light;
import onestep.gfx.Material;
import onestep.gfx.Mesh;
import onestep.gfx.MeshBuilder;
import onestep.gfx.Primitive;
import onestep.gfx.Scene;
import onestep.gfx.SceneQuery;
import onestep.gfx2d.Canvas;
import onestep.math.Aabb;
import onestep.math.Color;
import onestep.math.Frustum;
import onestep.math.Ray;
import onestep.math.Spline;
import onestep.math.Vec2;
import onestep.math.Vec3;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * M4 camera/world sample: follows, orbits, flies and rails the public Camera while drawing
 * world helpers, screen-projected markers, frustum bounds and mouse picking. J/K/L switch
 * the renderer camera modes; 1..4 switch the code-driven camera controller.
 *
 * <p>Controls: ESC exit, J/K/L renderer mode, 1 follow, 2 orbit (drag), 3 fly,
 * 4 rail, Z zoom, X shake, T transition, H hud.</p>
 */
public class Main {
    private static final Color GRID_COLOR = Color.rgb(0.22f, 0.28f, 0.34f);
    private static final Color TARGET_COLOR = Color.rgb(1f, 0.62f, 0.2f);
    private static final Color RAIL_COLOR = Color.rgb(0.3f, 0.9f, 0.75f);
    private static final Color INSIDE_COLOR = Color.rgb(0.4f, 0.95f, 0.6f);
    private static final Color OUTSIDE_COLOR = Color.rgb(0.95f, 0.35f, 0.45f);
    private static final Color RAY_COLOR = Color.rgb(0.35f, 0.8f, 1f);
    private static final Color HIT_COLOR = Color.rgb(1f, 0.85f, 0.2f);
    private static final Color FRUSTUM_COLOR = Color.rgb(0.55f, 0.6f, 0.95f);
    private static final Color HUD_DIM = Color.rgb(0.75f, 0.84f, 0.95f);

    private static final Vec3 ORIGIN = new Vec3();
    private static final Vec3 TARGET = new Vec3();
    private static final Vec3 EYE = new Vec3();
    private static final Vec3 FORWARD = new Vec3();
    private static final Vec3 UP = new Vec3();
    private static final Vec3 RAIL_A = new Vec3();
    private static final Vec3 RAIL_B = new Vec3();
    private static final Vec2 SCREEN = new Vec2();
    private static final Aabb TARGET_BOUNDS = new Aabb();
    private static final Aabb PILLAR_BOX = new Aabb();
    private static final Ray PICK_RAY = new Ray();
    private static final Frustum FRUSTUM = new Frustum();

    public static void main(String[] args) {
        Config cfg = Config.defaults()
                .title("OneStep - M4_CameraWorld")
                .size(1280, 720)
                .assetRoot("src/main/resources")
                .sceneName("M4_CameraWorld")
                .cursorVisible(true);
        Game game = Game.create(cfg);

        AutoCloseable scope = Resources.scope();
        Font font = Assets.font(findFont(), 16f);
        Resources.track(font);

        boolean forceResize = Boolean.getBoolean("onestep.sample.forceResize");
        boolean forceF11 = Boolean.getBoolean("onestep.sample.forceF11");
        int quitFrame = Integer.getInteger("onestep.sample.frames", 600);
        String capturePath = System.getProperty("onestep.sample.capturePath");

        Mesh cube = Mesh.primitive(Primitive.CUBE);
        Mesh sphere = Mesh.primitive(Primitive.SPHERE);
        Mesh ground = MeshBuilder.begin().addPlane(new Vec3(), 26f, 26f).build();
        Material groundMat = Material.create("camera_ground")
                .albedo(Color.rgb(0.12f, 0.17f, 0.22f)).roughness(0.95f);
        Material pillarMat = Material.create("camera_pillar")
                .albedo(Color.rgb(0.3f, 0.42f, 0.55f)).roughness(0.6f).metallic(0.15f);
        Material targetMat = Material.create("camera_target")
                .albedo(Color.rgb(1f, 0.45f, 0.12f)).emissive(Color.rgb(0.6f, 0.18f, 0.02f), 1.2f);

        Camera gate = Camera.create().position(0f, 8f, 15f).lookAt(0f, 1f, 0f).fov(68f);
        Spline rail = Spline.catmullRom(List.of(
                new Vec3(-8f, 3f, -6f), new Vec3(0f, 6f, -9f),
                new Vec3(8f, 3f, -3f), new Vec3(4f, 7f, 7f),
                new Vec3(-6f, 4f, 6f)));
        Entity[] pillars = new Entity[8];

        AtomicInteger frames = new AtomicInteger();
        int[] controller = {1}, frustumHits = {0};
        float[] orbitYaw = {25f}, orbitPitch = {18f};
        boolean[] hud = {true};

        Debug.category("camera").enabled(true);
        Debug.showBounds(true);

        game.onClose(() -> {
            try { scope.close(); } catch (Exception ignored) { }
            Log.info("M4_CameraWorld frame time: " + Time.frameMsStats());
        });

        game.loop((frame, dt) -> {
            int f = frames.incrementAndGet();
            Scene scene = frame.scene();

            // Game.run() binds a fresh renderer-owned scene/camera; author on the first live frame.
            if (f == 1) {
                scene.clear();
                Entity floor = Entity.create("floor").mesh(ground).material(groundMat).layer(0);
                for (int i = 0; i < pillars.length; i++) {
                    float a = i * 0.7853982f;
                    Entity pillar = Entity.create("pillar" + i).tag("pillar")
                            .mesh(cube).material(pillarMat).layer(0);
                    pillar.transform().position((float) Math.cos(a) * 7f,
                            0.6f + (i % 3) * 0.35f, (float) Math.sin(a) * 7f);
                    pillar.transform().scale(0.55f, 1.2f + (i % 3) * 0.7f, 0.55f);
                    pillars[i] = pillar;
                }
                Entity marker = Entity.create("target").tag("target")
                        .mesh(sphere).material(targetMat).layer(1);
                scene.add(floor).add(marker);
                scene.add(Light.sun(new Vec3(0.4f, 0.85f, 0.3f), Color.rgb(1f, 0.94f, 0.86f), 1.2f));
                scene.add(Light.point(new Vec3(0f, 5f, 0f), Color.rgb(0.4f, 0.7f, 1f), 12f, 10f)
                        .flicker(1.3f, 0.08f));

                Camera view = Camera.create().position(0f, 5f, 12f)
                        .lookAt(0f, 1f, 0f).fov(62f);
                view.bounds(new Aabb(-16f, -4f, -16f, 16f, 18f, 16f));
                view.mode(Camera.Mode.GAME);
                Camera.setActive(view);
            }

            Camera camera = frame.camera();
            float t = Time.elapsed();

            Debug.category("camera").begin();

            if (Input.wasKeyPressed(Input.Key.ESCAPE)) game.quit();
            if (Input.wasKeyPressed(Input.Key.H)) hud[0] = !hud[0];
            if (Input.wasKeyPressed(Input.Key.NUM_1)) controller[0] = 1;
            if (Input.wasKeyPressed(Input.Key.NUM_2)) controller[0] = 2;
            if (Input.wasKeyPressed(Input.Key.NUM_3)) controller[0] = 3;
            if (Input.wasKeyPressed(Input.Key.NUM_4)) controller[0] = 4;
            if (Input.wasKeyPressed(Input.Key.Z)) camera.zoomTo(40f + 18f * (0.5f + 0.5f * (float) Math.sin(t)), 0.8f);
            if (Input.wasKeyPressed(Input.Key.X)) {
                camera.shake(0.45f, 0.35f);
                camera.punch(0f, 1f, 0f, 0.35f);
            }
            if (Input.wasKeyPressed(Input.Key.T)) camera.transitionTo(gate, 1.2f);
            if (f % 240 == 0) camera.shake(0.28f, 0.3f);

            float a = t * 0.7f;
            TARGET.set((float) Math.cos(a) * 4.2f,
                    1.4f + (float) Math.sin(a * 1.3f) * 0.8f,
                    (float) Math.sin(a) * 4.2f);
            Entity marker = scene.find("target");
            if (marker != null) marker.transform().position(TARGET);
            TARGET_BOUNDS.set(TARGET.x - 0.7f, TARGET.y - 0.7f, TARGET.z - 0.7f,
                    TARGET.x + 0.7f, TARGET.y + 0.7f, TARGET.z + 0.7f);

            switch (controller[0]) {
                case 1 -> {
                    camera.clearOrbit().clearFly().clearRail();
                    camera.follow(TARGET, 8f);
                    camera.followOffset(0f, 3.5f, 9f);
                    camera.lookahead((float) Math.cos(a) * 1.2f, 0f, (float) Math.sin(a) * 1.2f);
                    camera.deadzone(160f, 90f);
                }
                case 2 -> {
                    camera.stopFollow().clearFly().clearRail();
                    if (Input.isMouseDown(Input.Button.LEFT)) {
                        orbitYaw[0] -= (float) Input.mouseDX() * 0.18f;
                        orbitPitch[0] -= (float) Input.mouseDY() * 0.18f;
                    }
                    camera.orbit(TARGET, 8f,
                            orbitYaw[0] + t * 12f,
                            Math.max(-70f, Math.min(70f, orbitPitch[0] + 6f * (float) Math.sin(t * 0.4f))));
                }
                case 3 -> {
                    camera.stopFollow().clearOrbit().clearRail();
                    camera.flyController(7f);
                    float forward = (Input.isKeyDown(Input.Key.NUM_8) ? 1f : 0f)
                            - (Input.isKeyDown(Input.Key.NUM_5) ? 1f : 0f);
                    float strafe = (Input.isKeyDown(Input.Key.NUM_6) ? 1f : 0f)
                            - (Input.isKeyDown(Input.Key.NUM_4) ? 1f : 0f);
                    float up = (Input.isKeyDown(Input.Key.NUM_9) ? 1f : 0f)
                            - (Input.isKeyDown(Input.Key.NUM_7) ? 1f : 0f);
                    camera.flyAxes(forward, strafe, up);
                }
                default -> {
                    camera.stopFollow().clearOrbit().clearFly();
                    camera.railTrack(rail, 4.5f);
                }
            }

            camera.positionInto(EYE);
            camera.forward(FORWARD);
            camera.up(UP);
            camera.frustum(FRUSTUM);
            Debug.graph("cameraDistance", (float) Math.sqrt(
                    (EYE.x - TARGET.x) * (EYE.x - TARGET.x)
                            + (EYE.y - TARGET.y) * (EYE.y - TARGET.y)
                            + (EYE.z - TARGET.z) * (EYE.z - TARGET.z)));

            camera.screenRay((float) Input.mouseX(), (float) Input.mouseY(), PICK_RAY);
            SceneQuery hit = scene.raycast(PICK_RAY, 80f);
            camera.worldToScreen(TARGET, SCREEN);

            Debug.setLineWidth(0.03f);
            Debug.grid(ORIGIN, 12f, 12, GRID_COLOR);
            Debug.axes(ORIGIN, 2f);
            Debug.sphere(TARGET, 0.65f, TARGET_COLOR);
            Debug.point(TARGET, 0.18f, HIT_COLOR);
            Debug.bounds(TARGET_BOUNDS, HIT_COLOR);
            Debug.frustum(EYE, FORWARD, UP, camera.fov(), 16f / 9f,
                    camera.near(), camera.far(), FRUSTUM_COLOR);
            Debug.ray(PICK_RAY.origin, PICK_RAY.direction,
                    hit.hit() ? hit.distance : 28f, RAY_COLOR);
            if (hit.hit()) Debug.point(hit.point, 0.22f, HIT_COLOR);

            frustumHits[0] = 0;
            for (int i = 0; i < pillars.length; i++) {
                Entity pillar = pillars[i];
                if (pillar == null || pillar.destroyed()) continue;
                Vec3 pp = pillar.position();
                Vec3 ps = pillar.transform().scale();
                PILLAR_BOX.set(pp.x - ps.x * 0.5f, pp.y - ps.y * 0.5f, pp.z - ps.z * 0.5f,
                        pp.x + ps.x * 0.5f, pp.y + ps.y * 0.5f, pp.z + ps.z * 0.5f);
                if (FRUSTUM.contains(PILLAR_BOX)) frustumHits[0]++;
                Debug.bounds(PILLAR_BOX, FRUSTUM.contains(PILLAR_BOX) ? INSIDE_COLOR : OUTSIDE_COLOR);
            }
            for (int i = 0; i < 40; i++) {
                rail.sample(i / 40f, RAIL_A);
                rail.sample((i + 1) / 40f, RAIL_B);
                Debug.line(RAIL_A, RAIL_B, RAIL_COLOR);
            }

            Debug.category("camera").end();

            if (capturePath != null && f == 60) game.renderer().captureNextFrame(capturePath);
            if (forceResize && f == 120) game.coreWindow().toggleFullscreen();
            if (forceF11 && f == 240) game.coreWindow().toggleFullscreen();
            if (f >= quitFrame) game.quit();

            Canvas c = frame.canvas().reset();
            if (!hud[0]) return;
            c.setFont(font).setFontSize(16f).setColor(Color.WHITE)
                    .drawString("M4 CameraWorld - public controllers, world helpers and screen math", 24, 30);
            c.setColor(HUD_DIM)
                    .drawString("ESC exit | J/K/L renderer mode | 1 follow | 2 orbit drag | 3 fly | 4 rail", 24, 56);
            c.drawString("fly 8/5 fwd-back, 4/6 strafe, 9/7 up-down | Z zoom | X shake | T transition | H hud", 24, 80);
            c.drawString("controller=" + controllerName(controller[0]) + " mode=" + camera.mode()
                    + " fov=" + (int) camera.fov() + " rail=" + (int) camera.railDistance()
                    + " frustumHits=" + frustumHits[0], 24, 104);
            c.drawString("targetScreen=(" + (int) SCREEN.x + "," + (int) SCREEN.y + ") pick="
                    + (hit.hit() ? hit.entity.name() : "miss") + " | " + Time.frameMsStats(), 24, 128);
            c.drawString(Debug.stats(), 24, 152);
        });

        game.run();
    }

    private static String controllerName(int value) {
        return switch (value) {
            case 1 -> "follow";
            case 2 -> "orbit";
            case 3 -> "fly";
            default -> "rail";
        };
    }

    private static String findFont() {
        String[] candidates = {"fonts/DejaVuSans.ttf", "src/main/resources/fonts/DejaVuSans.ttf",
                "C:/Windows/Fonts/verdana.ttf", "C:/Windows/Fonts/arial.ttf"};
        for (String candidate : candidates) {
            if (candidate.startsWith("C:/")) {
                if (Files.exists(Path.of(candidate))) return candidate;
            } else if (Assets.exists(candidate)) return candidate;
        }
        return candidates[0];
    }
}
