import onestep.assets.Assets;
import onestep.assets.Font;
import onestep.core.Config;
import onestep.core.Game;
import onestep.core.Input;
import onestep.core.Log;
import onestep.core.Resources;
import onestep.core.Time;
import onestep.gfx.Camera;
import onestep.gfx.Component;
import onestep.gfx.Draw3D;
import onestep.gfx.Entity;
import onestep.gfx.Material;
import onestep.gfx.Mesh;
import onestep.gfx.Prefab;
import onestep.gfx.Primitive;
import onestep.gfx.Scene;
import onestep.gfx2d.Canvas;
import onestep.math.Color;
import onestep.math.Quat;
import onestep.math.Vec3;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * M4 entities: components, tags/layers, parent-child transforms, all four lifecycle
 * callbacks, lifetime-managed entities, a Prefab factory and periodic scene queries.
 * The carrier and its satellites animate every frame while fixed-step ticks accumulate
 * through a second component callback.
 *
 * <p>Controls: ESC exit, P spawn prefab drone, L spawn short-lived entity,
 * C force collision callback, H toggle HUD, J/K/L camera mode.</p>
 */
public class Main {
    /** Component that keeps an entity on an elliptical orbit and counts fixed ticks. */
    private static final class Orbit implements Component {
        private final float radius, speed, height;
        private final int[] ticks;
        Orbit(float radius, float speed, float height, int[] ticks) {
            this.radius = radius; this.speed = speed; this.height = height; this.ticks = ticks;
        }
        @Override public void update(Entity e, float dt) {
            float a = Time.elapsed() * speed;
            e.transform().position((float) Math.cos(a) * radius,
                    height + (float) Math.sin(a * 2f) * 0.28f,
                    (float) Math.sin(a) * radius);
        }
        @Override public void fixedUpdate(Entity e, float dt) { ticks[0]++; }
    }

    /** Component that rewrites local scale; no allocation in update. */
    private static final class Pulse implements Component {
        private final float base, amplitude, speed;
        Pulse(float base, float amplitude, float speed) {
            this.base = base; this.amplitude = amplitude; this.speed = speed;
        }
        @Override public void update(Entity e, float dt) {
            float s = base + amplitude * (float) Math.sin(Time.elapsed() * speed);
            e.transform().scale(s, s, s);
        }
    }

    private static final Quat YAW = new Quat();
    private static final Vec3 ORIGIN = new Vec3();
    private static final Vec3 SPAWN_POS = new Vec3();
    private static final Vec3 SCRATCH = new Vec3();
    private static final Entity[] DRONES = new Entity[12];

    public static void main(String[] args) {
        Config cfg = Config.defaults()
                .title("OneStep - M4_Entities")
                .size(1280, 720)
                .assetRoot("src/main/resources")
                .sceneName("M4_Entities")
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
        Mesh cone = Mesh.primitive(Primitive.CONE);
        Material carrierMat = Material.create("carrier")
                .albedo(Color.rgb(0.28f, 0.7f, 1f)).metallic(0.35f).roughness(0.35f);
        Material satelliteMat = Material.create("satellite")
                .albedo(Color.rgb(1f, 0.72f, 0.25f)).emissive(Color.rgb(0.4f, 0.2f, 0.02f), 1f);
        Material droneMat = Material.create("drone")
                .albedo(Color.rgb(0.45f, 0.95f, 0.7f)).emissive(Color.rgb(0.05f, 0.35f, 0.2f), 0.9f);

        int[] fixedTicks = {0}, collisions = {0}, destroyed = {0};
        int[] spawned = {0}, prefabSpawns = {0};
        int[] taggedCount = {0}, componentCount = {0}, childCount = {0};

        Prefab.define("drone", pos -> {
            Entity d = Entity.create("drone").mesh(cone).material(droneMat);
            d.tag("drone").layer(4);
            d.transform().position(pos);
            d.transform().scale(0.65f, 0.65f, 0.65f);
            d.add(new Orbit(0.35f, 3f, 1f, fixedTicks));
            d.lifetime(7f);
            d.onDestroy(e -> destroyed[0]++);
            return d;
        });

        AtomicInteger frames = new AtomicInteger();
        boolean[] hud = {true};

        game.fixedUpdate(60, dt -> { /* Scene.fixedUpdate already drives entity components/callbacks. */ });

        game.onClose(() -> {
            try { scope.close(); } catch (Exception ignored) { }
            Log.info("M4_Entities frame time: " + Time.frameMsStats());
        });

        game.loop((frame, dt) -> {
            int f = frames.incrementAndGet();
            Scene live = frame.scene();
            Camera camera = frame.camera();
            if (f == 1) {
                // Game.run() binds a fresh renderer-owned scene; author on the first live frame.
                buildScene(live, cube, sphere, carrierMat, satelliteMat, fixedTicks, collisions, destroyed);
                camera.position(0f, 5f, 11f).lookAt(new Vec3(0f, 1.2f, 0f));
            }

            if (Input.wasKeyPressed(Input.Key.ESCAPE)) game.quit();
            if (Input.wasKeyPressed(Input.Key.H)) hud[0] = !hud[0];

            SPAWN_POS.set((float) Math.cos(f * 0.13f) * 4f, 1.6f + (f % 7) * 0.2f,
                    (float) Math.sin(f * 0.13f) * 4f);
            if (Input.wasKeyPressed(Input.Key.P) || f % 300 == 0) {
                DRONES[prefabSpawns[0] % DRONES.length] = Prefab.spawn("drone", SPAWN_POS);
                prefabSpawns[0]++;
                spawned[0]++;
            }
            if (Input.wasKeyPressed(Input.Key.L) || f % 180 == 0) {
                Entity shortLived = Entity.create("spark").mesh(sphere).material(satelliteMat)
                        .tag("spark").layer(4).lifetime(2.5f);
                shortLived.transform().position(SPAWN_POS.x, 2.6f, SPAWN_POS.z);
                shortLived.transform().scale(0.3f, 0.3f, 0.3f);
                shortLived.add(new Pulse(0.3f, 0.18f, 6f));
                shortLived.onDestroy(e -> destroyed[0]++);
                spawned[0]++;
            }
            if (Input.wasKeyPressed(Input.Key.C) || f % 45 == 0) {
                // Public callback dispatch: mirrors a gameplay collision without a physics backend.
                live.find("carrier").collision(live.find("satA"));
            }

            if (f % 30 == 0) {
                taggedCount[0] = live.findByTag("satellite").size();
                componentCount[0] = live.query(e -> e.has(Orbit.class)).size();
                childCount[0] = live.find("carrier") == null ? 0 : live.find("carrier").children().size();
            }

            Draw3D.resetState();
            Draw3D.setLineWidth(0.035f);
            Draw3D.grid(ORIGIN, 12f, 12, Color.rgb(0.2f, 0.26f, 0.32f));
            for (int i = 0; i < DRONES.length; i++) {
                Entity d = DRONES[i];
                if (d == null || d.destroyed()) continue;
                Draw3D.wireSphere(d.position(), 0.55f, 10, Color.rgb(0.35f, 0.95f, 0.7f));
            }
            Entity host = live.find("carrier");
            if (host != null) {
                Draw3D.wireSphere(host.position(), 0.85f, 12, Color.rgb(0.3f, 0.7f, 1f));
                for (Entity child : host.children()) {
                    SCRATCH.set(child.position().x, child.position().y, child.position().z);
                    Draw3D.line(host.position(), SCRATCH, Color.rgb(1f, 0.75f, 0.3f), 0.03f);
                }
            }

            if (capturePath != null && f == 60) game.renderer().captureNextFrame(capturePath);
            if (forceResize && f == 120) game.coreWindow().toggleFullscreen();
            if (forceF11 && f == 240) game.coreWindow().toggleFullscreen();
            if (f >= quitFrame) game.quit();

            Canvas c = frame.canvas().reset();
            if (!hud[0]) return;
            c.setFont(font).setFontSize(16f).setColor(Color.WHITE)
                    .drawString("M4 Entities - components, hierarchy, lifetime and prefabs", 24, 30);
            c.setColor(Color.rgb(0.75f, 0.84f, 0.95f))
                    .drawString("ESC exit | P prefab | L lifetime | C collision | H hud | J/K/L camera mode", 24, 56);
            c.drawString("spawned=" + spawned[0] + " prefabs=" + prefabSpawns[0] + " destroyed=" + destroyed[0]
                    + " collisions=" + collisions[0] + " fixedTicks=" + fixedTicks[0], 24, 82);
            c.drawString("tags=" + taggedCount[0] + " orbitComponents=" + componentCount[0]
                    + " carrierChildren=" + childCount[0] + " entities=" + live.entityCount(), 24, 106);
            c.drawString(Time.frameMsStats(), 24, 130);
        });

        game.run();
    }

    private static void buildScene(Scene scene, Mesh cube, Mesh sphere, Material carrierMat,
                                   Material satelliteMat, int[] fixedTicks, int[] collisions,
                                   int[] destroyed) {
        scene.clear();
        Entity carrier = Entity.create("carrier").tag("carrier").layer(2);
        carrier.mesh(cube).material(carrierMat);
        carrier.transform().scale(0.9f, 0.9f, 0.9f);
        carrier.add(new Pulse(0.9f, 0.12f, 2.1f));
        carrier.onUpdate((e, dt) -> {
            float a = Time.elapsed() * 0.5f;
            YAW.set(0f, (float) Math.sin(a), 0f, (float) Math.cos(a));
            e.transform().rotation(YAW);
        });
        carrier.onFixedUpdate((e, dt) -> fixedTicks[0]++);
        carrier.onCollision((e, other) -> collisions[0]++);
        carrier.onDestroy(e -> destroyed[0]++);

        Entity satA = Entity.create("satA").tag("satellite").mesh(sphere).material(satelliteMat).layer(3);
        Entity satB = Entity.create("satB").tag("satellite").mesh(sphere).material(satelliteMat).layer(3);
        satA.add(new Orbit(2.1f, 1.1f, 1.5f, fixedTicks));
        satB.add(new Orbit(3.2f, -0.7f, 2.1f, fixedTicks));
        carrier.child(satA).child(satB);
        scene.add(carrier);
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
