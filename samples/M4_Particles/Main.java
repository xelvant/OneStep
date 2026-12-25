import onestep.assets.Assets;
import onestep.assets.Font;
import onestep.assets.Texture;
import onestep.core.Config;
import onestep.core.Game;
import onestep.core.Input;
import onestep.core.Log;
import onestep.core.Resources;
import onestep.core.Time;
import onestep.gfx.Beam;
import onestep.gfx.Camera;
import onestep.gfx.Decal;
import onestep.gfx.Draw3D;
import onestep.gfx.Entity;
import onestep.gfx.Light;
import onestep.gfx.Lightning;
import onestep.gfx.Material;
import onestep.gfx.Mesh;
import onestep.gfx.MeshBuilder;
import onestep.gfx.Particles;
import onestep.gfx.Primitive;
import onestep.gfx.Scene;
import onestep.gfx.Trail;
import onestep.gfx.Weather;
import onestep.gfx2d.Canvas;
import onestep.math.Color;
import onestep.math.Vec3;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * M4 particles: all eight CPU particle presets plus periodic bursts, a live decal, a trail,
 * beams and lightning. Emitters move every frame; helper objects are refreshed or recycled
 * so the sample stays active for the whole run.
 *
 * <p>Controls: ESC exit, 1..8 toggle presets, B burst all, H hud, J/K/L camera mode.</p>
 */
public class Main {
    private static final Particles.Preset[] PRESETS = Particles.Preset.values();

    private static final Color[] MARKER_COLORS = {
            Color.rgb(1f, 0.55f, 0.12f), Color.rgb(0.55f, 0.55f, 0.6f),
            Color.rgb(1f, 0.85f, 0.2f), Color.rgb(0.75f, 0.68f, 0.52f),
            Color.rgb(0.35f, 0.85f, 1f), Color.rgb(0.85f, 0.1f, 0.15f),
            Color.rgb(0.5f, 0.85f, 1f), Color.rgb(0.45f, 0.6f, 0.95f)
    };

    private static final Color GRID_COLOR = Color.rgb(0.2f, 0.26f, 0.32f);
    private static final Color DECAL_COLOR = Color.rgba(1f, 0.72f, 0.2f, 0.6f);
    private static final Color TRAIL_COLOR = Color.rgb(0.35f, 0.95f, 0.75f);
    private static final Color BEAM_COLOR = Color.rgb(0.35f, 0.75f, 1f);
    private static final Color BOLT_COLOR = Color.rgb(0.85f, 0.92f, 1f);
    private static final Color HUD_DIM = Color.rgb(0.75f, 0.84f, 0.95f);

    // Reused scratch vectors: no Vec3 allocations in the per-frame callback.
    private static final Vec3 ORIGIN = new Vec3();
    private static final Vec3 ANCHOR = new Vec3();
    private static final Vec3 COMET = new Vec3();
    private static final Vec3 BEAM_FROM = new Vec3();
    private static final Vec3 BEAM_TO = new Vec3(0f, 4.5f, 0f);
    private static final Vec3 BOLT_FROM = new Vec3(0f, 7f, 0f);
    private static final Vec3 BOLT_TO = new Vec3();
    private static final Vec3 DECAL_SIZE = new Vec3(1.8f, 1.8f, 1f);
    private static final Vec3 DECAL_NORMAL = new Vec3(0f, 1f, 0f);
    private static final Vec3 WIND = new Vec3(0.7f, 0f, 0.7f);

    public static void main(String[] args) {
        Config cfg = Config.defaults()
                .title("OneStep - M4_Particles")
                .size(1280, 720)
                .assetRoot("src/main/resources")
                .sceneName("M4_Particles")
                .cursorVisible(true);
        Game game = Game.create(cfg);

        AutoCloseable scope = Resources.scope();
        Font font = Assets.font(findFont(), 16f);
        Resources.track(font);

        boolean forceResize = Boolean.getBoolean("onestep.sample.forceResize");
        boolean forceF11 = Boolean.getBoolean("onestep.sample.forceF11");
        int quitFrame = Integer.getInteger("onestep.sample.frames", 600);
        String capturePath = System.getProperty("onestep.sample.capturePath");

        Mesh sphere = Mesh.primitive(Primitive.SPHERE);
        Mesh cube = Mesh.primitive(Primitive.CUBE);
        Mesh ground = MeshBuilder.begin().addPlane(new Vec3(), 16f, 16f).build();
        Material groundMat = Material.create("particle_ground")
                .albedo(Color.rgb(0.13f, 0.17f, 0.21f)).roughness(0.95f);
        Material pylonMat = Material.create("particle_pylon")
                .albedo(Color.rgb(0.28f, 0.34f, 0.4f)).roughness(0.6f);
        Material cometMat = Material.create("particle_comet")
                .albedo(Color.rgb(0.3f, 1f, 0.75f)).emissive(Color.rgb(0.05f, 0.35f, 0.25f), 1.4f);

        Texture decalTexture = Assets.texture("test_only/test.png");
        Particles[] systems = new Particles[PRESETS.length];
        Decal[] decal = new Decal[1];
        Trail[] trail = new Trail[1];
        Entity[] cometEntity = new Entity[1];

        AtomicInteger frames = new AtomicInteger();
        int[] beamsSpawned = {0}, boltsSpawned = {0}, bursts = {0};
        boolean[] hud = {true};

        game.onClose(() -> {
            try { scope.close(); } catch (Exception ignored) { }
            Log.info("M4_Particles frame time: " + Time.frameMsStats());
        });

        game.loop((frame, dt) -> {
            int f = frames.incrementAndGet();
            Scene scene = frame.scene();
            float t = Time.elapsed();

            // Game.run() builds the renderer-owned scene; author on the first live frame.
            if (f == 1) {
                scene.clear();
                Entity floor = Entity.create("floor").mesh(ground).material(groundMat).layer(0);
                for (int i = 0; i < 4; i++) {
                    float a = i * 1.5707963f;
                    Entity pylon = Entity.create("pylon" + i).mesh(cube).material(pylonMat).layer(0);
                    pylon.transform().position((float) Math.cos(a) * 6f, 1f, (float) Math.sin(a) * 6f);
                    pylon.transform().scale(0.35f, 2f, 0.35f);
                }
                Entity comet = Entity.create("comet").mesh(sphere).material(cometMat).layer(2);
                scene.add(floor).add(comet);
                cometEntity[0] = comet;

                for (int i = 0; i < PRESETS.length; i++) {
                    anchorFor(i, t, ANCHOR);
                    systems[i] = Particles.preset(PRESETS[i])
                            .maxCount(256)
                            .position(ANCHOR)
                            .play();
                    scene.add(systems[i]);
                }

                decal[0] = Decal.create(decalTexture, ORIGIN, DECAL_SIZE, DECAL_NORMAL)
                        .color(DECAL_COLOR).angle(0f);
                scene.add(decal[0]);
                trail[0] = Trail.create(comet).width(0.16f).length(1.1f).color(TRAIL_COLOR);
                scene.add(trail[0]);

                scene.add(Light.sun(new Vec3(0.38f, 0.86f, 0.34f),
                        Color.rgb(1f, 0.94f, 0.86f), 1.1f));
                scene.add(Light.point(new Vec3(0f, 4f, 0f),
                        Color.rgb(0.4f, 0.8f, 1f), 12f, 12f).flicker(1.1f, 0.08f));

                frame.camera().position(0f, 6f, 13f).lookAt(0f, 1.4f, 0f).fov(64f);
                frame.camera().mode(Camera.Mode.GAME);
            }

            if (Input.wasKeyPressed(Input.Key.ESCAPE)) game.quit();
            if (Input.wasKeyPressed(Input.Key.H)) hud[0] = !hud[0];
            if (Input.wasKeyPressed(Input.Key.B)) burstAll(systems, bursts);
            for (int i = 0; i < PRESETS.length; i++) {
                if (wasPresetKey(i)) {
                    if (systems[i].playing()) systems[i].stop(); else systems[i].play();
                }
            }

            for (int i = 0; i < PRESETS.length; i++) {
                anchorFor(i, t, ANCHOR);
                systems[i].position().set(ANCHOR);
            }
            Weather.rain(systems[Particles.Preset.RAIN.ordinal()].playing() ? 0.7f : 0f);
            Weather.snow(systems[Particles.Preset.SMOKE.ordinal()].playing() ? 0.25f : 0f);
            Weather.wind(WIND, 0.5f);
            Weather.lightning(0.02f);

            if (f % 20 == 0) {
                int index = (f / 20) % PRESETS.length;
                if (systems[index].playing()) {
                    systems[index].burst(10 + index, systems[index].position());
                    bursts[0]++;
                }
            }
            if (f % 180 == 0) burstAll(systems, bursts);

            Entity comet = cometEntity[0];
            if (comet != null && !comet.destroyed()) {
                COMET.set((float) Math.cos(t * 1.25f) * 5f,
                        2.2f + (float) Math.sin(t * 0.85f) * 1.1f,
                        (float) Math.sin(t * 1.25f) * 5f);
                comet.transform().position(COMET);
            }
            if (decal[0] != null) {
                decal[0].position().set((float) Math.cos(t * 0.6f) * 2.5f,
                        0.03f, (float) Math.sin(t * 0.6f) * 2.5f);
                decal[0].angle(t * 0.55f);
            }

            if (f % 30 == 0) {
                BEAM_FROM.set((float) Math.cos(t * 1.8f) * 4f,
                        0.4f + (float) Math.sin(t * 2.1f) * 0.3f,
                        (float) Math.sin(t * 1.8f) * 4f);
                scene.add(Beam.create(BEAM_FROM, BEAM_TO)
                        .width(0.055f).color(BEAM_COLOR).scroll(1.6f).life(0.75f));
                beamsSpawned[0]++;
            }
            if (f % 90 == 0) {
                BOLT_TO.set(COMET.x, 0.2f, COMET.z);
                scene.add(Lightning.bolt(BOLT_FROM, BOLT_TO, 18, 0.5f)
                        .color(BOLT_COLOR).width(0.075f).life(0.4f));
                boltsSpawned[0]++;
            }

            frame.camera().position((float) Math.cos(t * 0.18f) * 13f, 6f,
                    (float) Math.sin(t * 0.18f) * 13f).lookAt(0f, 1.4f, 0f);

            Draw3D.resetState();
            Draw3D.setLineWidth(0.03f);
            Draw3D.grid(ORIGIN, 10f, 10, GRID_COLOR);
            Draw3D.axes(ORIGIN, 2f);
            Draw3D.wireSphere(COMET, 0.55f, 12, TRAIL_COLOR);
            for (int i = 0; i < PRESETS.length; i++) {
                Draw3D.wireSphere(systems[i].position(), 0.16f, 8, MARKER_COLORS[i]);
            }

            if (capturePath != null && f == 60) game.renderer().captureNextFrame(capturePath);
            if (forceResize && f == 120) game.coreWindow().toggleFullscreen();
            if (forceF11 && f == 240) game.coreWindow().toggleFullscreen();
            if (f >= quitFrame) game.quit();

            Canvas c = frame.canvas().reset();
            if (!hud[0]) return;
            c.setFont(font).setFontSize(16f).setColor(Color.WHITE)
                    .drawString("M4 Particles - CPU presets, bursts, decals, trails, beams and lightning", 24, 30);
            c.setColor(HUD_DIM)
                    .drawString("ESC exit | 1..8 toggle presets | B burst all | H hud | J/K/L camera mode", 24, 56);
            c.drawString("fire smoke sparks dust magic blood splash rain", 24, 80);
            c.drawString(activeMask(systems) + " particles=" + particleCount(systems)
                    + " bursts=" + bursts[0] + " trail=" + trail[0].pointCount()
                    + " beams=" + beamsSpawned[0] + " bolts=" + boltsSpawned[0], 24, 104);
            c.drawString("weather=" + Weather.rain() + "/" + Weather.snow()
                    + " lightning=" + Weather.lightning() + " | " + Time.frameMsStats(), 24, 128);
            c.drawString("M4 particles are CPU-simulated; gpu(true) is compatibility-only.", 24, 152);
        });

        game.run();
    }

    private static void anchorFor(int index, float time, Vec3 out) {
        float a = time * (0.32f + index * 0.04f) + index * 0.7853982f;
        float radius = 2.6f + index * 0.35f;
        float y = 0.8f + index * 0.34f;
        if (PRESETS[index] == Particles.Preset.RAIN) y = 6f;
        if (PRESETS[index] == Particles.Preset.SPLASH) y = 0.4f;
        out.set((float) Math.cos(a) * radius, y, (float) Math.sin(a) * radius);
    }

    private static void burstAll(Particles[] systems, int[] bursts) {
        for (int i = 0; i < systems.length; i++) {
            if (!systems[i].playing()) continue;
            systems[i].burst(12 + i, systems[i].position());
            bursts[0]++;
        }
    }

    private static boolean wasPresetKey(int index) {
        return switch (index) {
            case 0 -> Input.wasKeyPressed(Input.Key.NUM_1);
            case 1 -> Input.wasKeyPressed(Input.Key.NUM_2);
            case 2 -> Input.wasKeyPressed(Input.Key.NUM_3);
            case 3 -> Input.wasKeyPressed(Input.Key.NUM_4);
            case 4 -> Input.wasKeyPressed(Input.Key.NUM_5);
            case 5 -> Input.wasKeyPressed(Input.Key.NUM_6);
            case 6 -> Input.wasKeyPressed(Input.Key.NUM_7);
            default -> Input.wasKeyPressed(Input.Key.NUM_8);
        };
    }

    private static String activeMask(Particles[] systems) {
        char[] mask = new char[systems.length];
        for (int i = 0; i < systems.length; i++) mask[i] = systems[i].playing() ? '#' : '.';
        return "active=" + new String(mask);
    }

    private static int particleCount(Particles[] systems) {
        int total = 0;
        for (Particles system : systems) total += system.count();
        return total;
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
