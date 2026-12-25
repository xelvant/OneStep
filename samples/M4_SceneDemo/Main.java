import onestep.assets.Assets;
import onestep.assets.Font;
import onestep.core.Config;
import onestep.core.Game;
import onestep.core.Input;
import onestep.core.Log;
import onestep.core.Resources;
import onestep.core.Time;
import onestep.gfx.Camera;
import onestep.gfx.Draw3D;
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
import onestep.math.Quat;
import onestep.math.Ray;
import onestep.math.Vec3;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * M4 scene demo: a code-authored Scene with an entity hierarchy, lights, AABB picking and
 * key-driven JSON save/load. The camera ray and moving overlap box are refreshed every frame;
 * name/tag/predicate queries are sampled periodically for the HUD.
 *
 * <p>Controls: ESC exit, O save, I load, R rebuild, H toggle HUD, J/K/L camera mode.</p>
 */
public class Main {
    private static final String SAMPLE = "M4_SceneDemo";
    private static final String SAVE_PATH = Path.of(
            System.getProperty("java.io.tmpdir", "."), "m4_scene_demo.json").toString();

    // Reused scratch state: the frame callback must not allocate per entity/frame.
    private static final Quat SPIN = new Quat();
    private static final Ray PICK_RAY = new Ray();
    private static final Aabb OVERLAP_BOX = new Aabb();
    private static final Vec3 ORIGIN = new Vec3();
    private static final Vec3 ORB_0 = new Vec3();

    public static void main(String[] args) {
        Config cfg = Config.defaults()
                .title("OneStep - M4_SceneDemo")
                .size(1280, 720)
                .assetRoot("src/main/resources")
                .sceneName("M4_SceneDemo")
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
        Mesh padMesh = MeshBuilder.begin().addPlane(new Vec3(), 12f, 12f).build();
        Material coreMat = Material.create("scene_core")
                .albedo(Color.rgb(0.3f, 0.65f, 1f)).roughness(0.3f).metallic(0.2f);
        Material orbMat = Material.create("scene_orb")
                .albedo(Color.rgb(1f, 0.55f, 0.2f)).emissive(Color.rgb(0.4f, 0.12f, 0.02f), 0.8f);
        Material padMat = Material.create("scene_pad")
                .albedo(Color.rgb(0.18f, 0.22f, 0.28f)).roughness(0.95f);

        Light[] point = new Light[1];

        AtomicInteger frames = new AtomicInteger();
        boolean[] hud = {true};
        int[] found = {0}, tagged = {0}, queried = {0}, overlaps = {0}, rayHit = {0};

        game.onClose(() -> {
            try { scope.close(); } catch (Exception ignored) { }
            Log.info("M4_SceneDemo frame time: " + Time.frameMsStats());
        });

        game.loop((frame, dt) -> {
            int f = frames.incrementAndGet();
            Scene scene = frame.scene();
            Camera camera = frame.camera();
            float t = Time.elapsed();

            // Game.run() binds a fresh renderer-owned scene, so author on the first live frame.
            if (f == 1) {
                buildDemo(scene, cube, sphere, padMesh, coreMat, orbMat, padMat, point);
                camera.position(0f, 6f, 12f).lookAt(0f, 1.2f, 0f);
            }

            if (Input.wasKeyPressed(Input.Key.ESCAPE)) game.quit();
            if (Input.wasKeyPressed(Input.Key.H)) hud[0] = !hud[0];
            if (Input.wasKeyPressed(Input.Key.O)) scene.save(SAVE_PATH);
            if (Input.wasKeyPressed(Input.Key.I) && Files.isRegularFile(Path.of(SAVE_PATH))) {
                scene.load(SAVE_PATH);
                // Scene.load restores entity data only; rebind the CPU meshes and the
                // scene-owned point light (which is not part of the JSON payload).
                restoreDemo(scene, cube, sphere, padMesh, coreMat, orbMat, padMat, point);
            }
            if (Input.wasKeyPressed(Input.Key.R)) {
                buildDemo(scene, cube, sphere, padMesh, coreMat, orbMat, padMat, point);
            }

            // Continuous hierarchy + light animation.
            Entity rig = scene.find("rig");
            if (rig != null) {
                float a = t * 0.45f;
                SPIN.set(0f, (float) Math.sin(a * 0.5f), 0f, (float) Math.cos(a * 0.5f));
                rig.transform().rotation(SPIN);
            }
            for (int i = 0; i < 3; i++) {
                Entity orb = scene.find("orb" + i);
                if (orb == null) continue;
                float a = t * (0.85f + i * 0.27f) + i * 2.0943951f;
                float radius = 1.7f + i * 0.6f;
                float x = (float) Math.cos(a) * radius;
                float y = 1.35f + i * 0.32f + (float) Math.sin(a * 1.7f) * 0.45f;
                float z = (float) Math.sin(a) * radius;
                orb.transform().position(x, y, z);
                if (i == 0) ORB_0.set(x, y, z);
            }
            if (point[0] != null) {
                point[0].position().set((float) Math.cos(t * 0.8f) * 3.2f,
                        2.7f + (float) Math.sin(t * 1.4f) * 0.65f,
                        (float) Math.sin(t * 0.8f) * 3.2f);
                point[0].intensity(8f + 3f * (float) Math.sin(t * 2.2f));
            }

            // find / findByTag / query are sampled at 2 Hz to keep allocations modest.
            if (f % 30 == 0) {
                found[0] = scene.find("core") == null ? 0 : 1;
                tagged[0] = scene.findByTag("orbit").size();
                queried[0] = scene.query(e -> e.layer() == 1).size();
            }
            // Moving AABB overlap test against the authored meshes.
            if (f % 15 == 0) {
                OVERLAP_BOX.set(ORB_0.x - 0.9f, ORB_0.y - 0.9f, ORB_0.z - 0.9f,
                        ORB_0.x + 0.9f, ORB_0.y + 0.9f, ORB_0.z + 0.9f);
                overlaps[0] = scene.overlapAabb(OVERLAP_BOX).size();
            }

            // Mouse-ray picking over mesh entities; SceneQuery is a reused result object.
            camera.screenRay((float) Input.mouseX(), (float) Input.mouseY(), PICK_RAY);
            SceneQuery hit = scene.raycast(PICK_RAY, 80f);
            rayHit[0] = hit.hit() ? 1 : 0;

            Draw3D.resetState();
            Draw3D.setLineWidth(0.04f);
            Draw3D.grid(ORIGIN, 12f, 12, Color.rgb(0.22f, 0.28f, 0.34f));
            Draw3D.ray(PICK_RAY.origin, PICK_RAY.direction,
                    hit.hit() ? hit.distance : 24f, Color.rgb(0.3f, 0.9f, 0.75f));
            if (hit.hit()) Draw3D.wireSphere(hit.point, 0.24f, 10, Color.rgb(1f, 0.85f, 0.2f));
            Draw3D.wireBox(OVERLAP_BOX, Color.rgb(1f, 0.45f, 0.7f));

            if (capturePath != null && f == 60) game.renderer().captureNextFrame(capturePath);
            if (forceResize && f == 120) game.coreWindow().toggleFullscreen();
            if (forceF11 && f == 240) game.coreWindow().toggleFullscreen();
            if (f >= quitFrame) game.quit();

            Canvas c = frame.canvas().reset();
            if (!hud[0]) return;
            c.setFont(font).setFontSize(16f).setColor(Color.WHITE)
                    .drawString("M4 SceneDemo - code-authored scene graph, queries and save/load", 24, 30);
            c.setColor(Color.rgb(0.75f, 0.84f, 0.95f))
                    .drawString("ESC exit | O save | I load | R rebuild | H hud | J/K/L camera mode", 24, 56);
            c.drawString("find=" + found[0] + " tags=" + tagged[0] + " query=" + queried[0]
                    + " overlaps=" + overlaps[0] + " ray=" + (rayHit[0] == 1 ? "hit" : "miss"), 24, 82);
            c.drawString("entities=" + scene.entityCount() + " lights=" + scene.lightCount()
                    + " | " + Time.frameMsStats(), 24, 106);
            c.drawString("temp scene: " + SAVE_PATH, 24, 130);
        });

        game.run();
    }

    private static void buildDemo(Scene scene, Mesh cube, Mesh sphere, Mesh padMesh,
                                  Material coreMat, Material orbMat, Material padMat, Light[] point) {
        scene.clear();
        Entity rig = Entity.create("rig").tag("rig").layer(1);
        Entity core = Entity.create("core").tag("focus").mesh(cube).material(coreMat).layer(1);
        core.transform().position(0f, 1.7f, 0f);
        rig.child(core);
        for (int i = 0; i < 3; i++) {
            Entity orb = Entity.create("orb" + i).tag("orbit").mesh(sphere).material(orbMat).layer(1);
            orb.transform().scale(0.6f, 0.6f, 0.6f);
            rig.child(orb);
        }
        Entity pad = Entity.create("pad").tag("ground").mesh(padMesh).material(padMat).layer(0);
        scene.add(rig).add(pad);
        scene.add(Light.sun(new Vec3(0.38f, 0.86f, 0.34f), Color.rgb(1f, 0.94f, 0.84f), 1.1f));
        point[0] = Light.point(new Vec3(0f, 3f, 0f), Color.rgb(1f, 0.55f, 0.25f), 14f, 9f);
        scene.add(point[0]);
    }

    private static void restoreDemo(Scene scene, Mesh cube, Mesh sphere, Mesh padMesh,
                                    Material coreMat, Material orbMat, Material padMat, Light[] point) {
        Entity rig = scene.find("rig");
        Entity core = scene.find("core");
        if (rig != null && core != null) {
            core.mesh(cube).material(coreMat);
            rig.child(core);
            for (int i = 0; i < 3; i++) {
                Entity orb = scene.find("orb" + i);
                if (orb != null) {
                    orb.mesh(sphere).material(orbMat);
                    rig.child(orb);
                }
            }
        }
        Entity pad = scene.find("pad");
        if (pad != null) pad.mesh(padMesh).material(padMat);
        point[0] = Light.point(new Vec3(0f, 3f, 0f), Color.rgb(1f, 0.55f, 0.25f), 14f, 9f);
        scene.add(point[0]);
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
