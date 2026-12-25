import onestep.assets.Assets;
import onestep.assets.Font;
import onestep.core.Config;
import onestep.core.Game;
import onestep.core.Input;
import onestep.core.Log;
import onestep.core.Resources;
import onestep.core.Time;
import onestep.gfx.Draw3D;
import onestep.gfx.Effects;
import onestep.gfx.Entity;
import onestep.gfx.Environment;
import onestep.gfx.Fog;
import onestep.gfx.Light;
import onestep.gfx.Material;
import onestep.gfx.Mesh;
import onestep.gfx.MeshBuilder;
import onestep.gfx.Primitive;
import onestep.gfx.Scene;
import onestep.gfx.Shadows;
import onestep.gfx.Sky;
import onestep.gfx.Water;
import onestep.gfx.Weather;
import onestep.gfx2d.Canvas;
import onestep.math.Aabb;
import onestep.math.Color;
import onestep.math.Vec3;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * M4 environment sample: a continuously changing day/night cycle, fog, weather, water,
 * reflections, shadows and post-processing. Facade values that are retained as state but
 * not consumed by the M4 renderer are called out in the HUD.
 *
 * <p>Controls: ESC exit, 1 rain, 2 snow, 3 clear, 4 fog mode, 5 water, 6 shadows,
 * 7 bloom, 8 tonemap, 9 reflection probe, H hud, J/K/L camera mode.</p>
 */
public class Main {
    private static final Effects.Tonemap[] TONEMAPS = Effects.Tonemap.values();
    private static final Color DAY_TOP = Color.rgb(0.18f, 0.42f, 0.82f);
    private static final Color NIGHT_TOP = Color.rgb(0.02f, 0.04f, 0.12f);
    private static final Color DAY_HORIZON = Color.rgb(0.78f, 0.86f, 0.95f);
    private static final Color NIGHT_HORIZON = Color.rgb(0.08f, 0.1f, 0.2f);
    private static final Color FOG_DAY = Color.rgb(0.68f, 0.78f, 0.88f);
    private static final Color FOG_NIGHT = Color.rgb(0.08f, 0.1f, 0.18f);
    private static final Color DAY_AMBIENT = Color.rgb(0.24f, 0.28f, 0.32f);
    private static final Color NIGHT_AMBIENT = Color.rgb(0.05f, 0.06f, 0.1f);
    private static final Color DAY_SKY = Color.rgb(0.48f, 0.64f, 0.86f);
    private static final Color NIGHT_SKY = Color.rgb(0.1f, 0.14f, 0.26f);
    private static final Color DAY_GROUND = Color.rgb(0.26f, 0.22f, 0.18f);
    private static final Color NIGHT_GROUND = Color.rgb(0.05f, 0.05f, 0.08f);
    private static final Color WATER_SHALLOW = Color.rgb(0.16f, 0.62f, 0.7f);
    private static final Color WATER_DEEP = Color.rgb(0.03f, 0.16f, 0.32f);
    private static final Color GRID_COLOR = Color.rgb(0.24f, 0.3f, 0.36f);
    private static final Color SUN_COLOR = Color.rgb(1f, 0.86f, 0.55f);
    private static final Color PROBE_COLOR = Color.rgb(0.4f, 0.9f, 1f);
    private static final Color WEATHER_COLOR = Color.rgb(0.65f, 0.82f, 1f);
    private static final Color HUD_DIM = Color.rgb(0.75f, 0.84f, 0.95f);

    private static final Color SKY_SCRATCH = new Color();
    private static final Color HORIZON_SCRATCH = new Color();
    private static final Color FOG_SCRATCH = new Color();
    private static final Color AMBIENT_SCRATCH = new Color();
    private static final Color SKY_HEMI_SCRATCH = new Color();
    private static final Color GROUND_HEMI_SCRATCH = new Color();

    private static final Vec3 ORIGIN = new Vec3();
    private static final Vec3 SUN_ORIGIN = new Vec3(0f, 4f, 0f);
    private static final Vec3 WIND = new Vec3(0.8f, 0f, 0.6f);
    private static final Vec3 PROBE_POS = new Vec3();
    private static final Vec3 STREAK_A = new Vec3();
    private static final Vec3 STREAK_B = new Vec3();
    private static final Aabb PILLAR_BOX = new Aabb();

    public static void main(String[] args) {
        Config cfg = Config.defaults()
                .title("OneStep - M4_Environment")
                .size(1280, 720)
                .assetRoot("src/main/resources")
                .sceneName("M4_Environment")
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
        Mesh groundMesh = MeshBuilder.begin().addPlane(new Vec3(0f, -0.2f, 0f), 30f, 30f).build();
        Mesh waterMesh = MeshBuilder.begin().addPlane(new Vec3(), 30f, 30f).build();
        Material groundMat = Material.create("env_ground")
                .albedo(Color.rgb(0.16f, 0.2f, 0.24f)).roughness(0.92f);
        Material pillarMat = Material.create("env_pillar")
                .albedo(Color.rgb(0.32f, 0.36f, 0.42f)).roughness(0.55f).metallic(0.12f);
        Material waterMat = Material.create("env_water_proxy")
                .albedo(Color.rgb(0.12f, 0.45f, 0.55f)).alpha(0.55f)
                .alphaMode(Material.AlphaMode.BLEND).roughness(0.12f).metallic(0.15f);
        Entity[] pillars = new Entity[8];

        AtomicInteger frames = new AtomicInteger();
        int[] weatherMode = {0}, fogMode = {0}, tonemapIndex = {1};
        boolean[] hud = {true}, waterOn = {true}, shadowsOn = {true};
        boolean[] bloomOn = {true}, probeOn = {true};

        game.onClose(() -> {
            try { scope.close(); } catch (Exception ignored) { }
            Log.info("M4_Environment frame time: " + Time.frameMsStats());
        });

        game.loop((frame, dt) -> {
            int f = frames.incrementAndGet();
            Scene scene = frame.scene();
            float t = Time.elapsed();

            // Game.run() binds a fresh renderer-owned scene; author on the first live frame.
            if (f == 1) {
                scene.clear();
                Entity ground = Entity.create("ground").mesh(groundMesh).material(groundMat).layer(0);
                Entity water = Entity.create("water_proxy").mesh(waterMesh).material(waterMat).layer(1);
                for (int i = 0; i < pillars.length; i++) {
                    Entity pillar = Entity.create("pillar" + i).tag("pillar")
                            .mesh(cube).material(pillarMat).layer(0);
                    pillar.transform().scale(0.7f, 1.5f + (i % 3) * 0.6f, 0.7f);
                    pillars[i] = pillar;
                }
                scene.add(ground).add(water);
                scene.add(Light.sun(new Vec3(0.4f, 0.85f, 0.3f), Color.rgb(1f, 0.94f, 0.86f), 1.1f));
                scene.add(Light.point(new Vec3(-4f, 3f, 2f), Color.rgb(0.4f, 0.7f, 1f), 11f, 9f)
                        .flicker(0.9f, 0.12f));
                frame.camera().position(0f, 6f, 14f).lookAt(0f, 1f, 0f);
                frame.features().pbr(true).ibl(true).environment(true).water(true)
                        .shadows(true).directionalLight(true).pointLights(true)
                        .bloom(true).ssao(true).taa(true);
                Effects.dynamicResolution(false, 60f);
                Shadows.setSunCascades(2, 80f);
            }

            if (Input.wasKeyPressed(Input.Key.ESCAPE)) game.quit();
            if (Input.wasKeyPressed(Input.Key.H)) hud[0] = !hud[0];
            if (Input.wasKeyPressed(Input.Key.NUM_1)) weatherMode[0] = 0;
            if (Input.wasKeyPressed(Input.Key.NUM_2)) weatherMode[0] = 1;
            if (Input.wasKeyPressed(Input.Key.NUM_3)) weatherMode[0] = 2;
            if (Input.wasKeyPressed(Input.Key.NUM_4)) fogMode[0] = (fogMode[0] + 1) % 3;
            if (Input.wasKeyPressed(Input.Key.NUM_5)) {
                waterOn[0] = !waterOn[0];
                frame.features().water(waterOn[0]);
            }
            if (Input.wasKeyPressed(Input.Key.NUM_6)) {
                shadowsOn[0] = !shadowsOn[0];
                frame.features().shadows(shadowsOn[0]);
            }
            if (Input.wasKeyPressed(Input.Key.NUM_7)) {
                bloomOn[0] = !bloomOn[0];
                frame.features().bloom(bloomOn[0]);
            }
            if (Input.wasKeyPressed(Input.Key.NUM_8)) {
                tonemapIndex[0] = (tonemapIndex[0] + 1) % TONEMAPS.length;
            }
            if (Input.wasKeyPressed(Input.Key.NUM_9)) {
                probeOn[0] = !probeOn[0];
                frame.features().environment(probeOn[0]).ibl(probeOn[0]);
            }

            float hour = 6f + ((t * 0.9f) % 18f);
            float day = 0.5f + 0.5f * (float) Math.sin((hour - 6f) / 18f * Math.PI);
            Sky.timeOfDay(hour);
            lerpColor(SKY_SCRATCH, NIGHT_TOP, DAY_TOP, day);
            lerpColor(HORIZON_SCRATCH, NIGHT_HORIZON, DAY_HORIZON, day);
            Sky.color(SKY_SCRATCH, HORIZON_SCRATCH);
            Sky.procedural(Sky.sunDirection(), 2f + 4f * day);
            Sky.clouds(0.18f + 0.18f * day, 0.03f);
            Sky.stars(day < 0.35f);

            lerpColor(FOG_SCRATCH, FOG_NIGHT, FOG_DAY, day);
            switch (fogMode[0]) {
                case 0 -> Fog.linear(18f + 6f * day, 90f + 20f * day, FOG_SCRATCH);
                case 1 -> Fog.exp(0.012f + 0.006f * day, FOG_SCRATCH);
                default -> {
                    Fog.height(0f, 0.08f + 0.05f * day);
                    Fog.exp(0.006f, FOG_SCRATCH);
                }
            }
            Fog.volumetric(waterOn[0], 0.008f + 0.004f * day, 0.6f);

            float wet = 0f;
            if (weatherMode[0] == 0) {
                wet = 0.6f + 0.2f * (float) Math.sin(t * 1.7f);
                Weather.rain(wet);
                Weather.snow(0f);
                Weather.lightning(0.04f);
            } else if (weatherMode[0] == 1) {
                wet = 0.7f;
                Weather.rain(0f);
                Weather.snow(wet);
                Weather.lightning(0f);
            } else {
                Weather.rain(0f);
                Weather.snow(0f);
                Weather.lightning(0f);
            }
            Weather.wind(WIND, 0.4f + 0.3f * day);

            lerpColor(AMBIENT_SCRATCH, NIGHT_AMBIENT, DAY_AMBIENT, day);
            lerpColor(SKY_HEMI_SCRATCH, NIGHT_SKY, DAY_SKY, day);
            lerpColor(GROUND_HEMI_SCRATCH, NIGHT_GROUND, DAY_GROUND, day);
            Environment.ambient(AMBIENT_SCRATCH);
            Environment.hemisphere(SKY_HEMI_SCRATCH, GROUND_HEMI_SCRATCH, 0.6f + 0.5f * day);
            Environment.exposure(0.8f + 0.4f * day);
            PROBE_POS.set((float) Math.cos(t * 0.4f) * 5f, 2.5f, (float) Math.sin(t * 0.4f) * 5f);
            if (probeOn[0]) Environment.reflectionProbe(PROBE_POS, 24f);

            if (waterOn[0]) {
                Water.create(0f, 30f);
                Water.color(WATER_SHALLOW.r, WATER_SHALLOW.g, WATER_SHALLOW.b);
                Water.waves(0.15f + 0.1f * day, 0.35f, t * 0.8f);
                Water.reflectivity(0.6f);
                Water.opacity(0.78f);
                Water.foam(weatherMode[0] == 0);
                Water.planarReflection(probeOn[0]);
                Water.refraction(true);
                Water.depthColor(WATER_SHALLOW, WATER_DEEP);
            }

            Effects.bloom(bloomOn[0]);
            Effects.bloomIntensity(0.6f + 0.4f * day);
            Effects.bloomThreshold(0.7f);
            Effects.tonemap(TONEMAPS[tonemapIndex[0]]);
            Effects.exposure(0.9f + 0.3f * day);
            Effects.vignette(0.2f + 0.1f * day);
            Effects.chromaticAberration(0.001f + 0.003f * wet);
            Effects.filmGrain(0.03f * wet);
            Effects.fxaa(true);
            Effects.taa(true);
            Effects.motionBlur(true, 0.15f + 0.12f * day);
            Effects.outline(PROBE_COLOR, 1f);
            if (f % 180 == 0) Effects.flash(Color.WHITE, 0.12f);

            Shadows.setSoftness(1f + 0.5f * day);
            Shadows.setMaxDistance(140f);
            Shadows.staticBake(false);
            Shadows.enabled(shadowsOn[0]);
            frame.features().shadows(shadowsOn[0]).sunShadows(shadowsOn[0])
                    .pointShadows(shadowsOn[0]).spotShadows(shadowsOn[0]);

            for (int i = 0; i < pillars.length; i++) {
                Entity pillar = pillars[i];
                if (pillar == null || pillar.destroyed()) continue;
                float a = i * 0.7853982f;
                float x = (float) Math.cos(a) * 6f;
                float z = (float) Math.sin(a) * 6f;
                float y = 0.75f + (i % 3) * 0.3f + (waterOn[0] ? Water.heightAt(x, z) * 0.3f : 0f);
                pillar.transform().position(x, y, z);
            }

            Draw3D.resetState();
            Draw3D.setLineWidth(0.035f);
            Draw3D.grid(ORIGIN, 14f, 14, GRID_COLOR);
            Draw3D.ray(SUN_ORIGIN, Sky.sunDirection(), 6f, SUN_COLOR);
            Draw3D.wireSphere(PROBE_POS, 0.45f, 10, PROBE_COLOR);
            if (wet > 0f) {
                int streaks = 12 + (int) (18f * wet);
                for (int i = 0; i < streaks; i++) {
                    float phase = (t * (weatherMode[0] == 0 ? 2.2f : 0.5f) + i * 0.37f) % 6f;
                    float x = -7f + (i * 1.73f) % 14f;
                    float z = -7f + (i * 2.41f) % 14f;
                    STREAK_A.set(x, 6f - phase, z);
                    STREAK_B.set(x + WIND.x * 0.25f, STREAK_A.y - (weatherMode[0] == 0 ? 1.2f : 0.2f),
                            z + WIND.z * 0.25f);
                    Draw3D.line(STREAK_A, STREAK_B, WEATHER_COLOR, 0.02f);
                }
            }

            if (capturePath != null && f == 60) game.renderer().captureNextFrame(capturePath);
            if (forceResize && f == 120) game.coreWindow().toggleFullscreen();
            if (forceF11 && f == 240) game.coreWindow().toggleFullscreen();
            if (f >= quitFrame) game.quit();

            Canvas c = frame.canvas().reset();
            if (!hud[0]) return;
            c.setFont(font).setFontSize(16f).setColor(Color.WHITE)
                    .drawString("M4 Environment - sky, fog, weather, water, shadows and post FX", 24, 30);
            c.setColor(HUD_DIM)
                    .drawString("ESC exit | 1 rain 2 snow 3 clear | 4 fog | 5 water | 6 shadows | 7 bloom", 24, 56);
            c.drawString("8 tonemap | 9 probe | H hud | J/K/L camera mode", 24, 80);
            c.drawString("time=" + (int) hour + ":00 day=" + day + " weather=" + weatherName(weatherMode[0])
                    + " fog=" + fogName(fogMode[0]) + " | " + Time.frameMsStats(), 24, 104);
            c.drawString("water=" + waterOn[0] + " height=" + (waterOn[0] ? Water.heightAt(0f, 0f) : 0f)
                    + " shadows=" + shadowsOn[0] + " bloom=" + bloomOn[0]
                    + " tonemap=" + TONEMAPS[tonemapIndex[0]], 24, 128);
            c.drawString("Sky/Water/Effects values are state-backed in M4; renderer switches are live.", 24, 152);
        });

        game.run();
    }

    private static void lerpColor(Color out, Color a, Color b, float t) {
        out.set(a.r + (b.r - a.r) * t, a.g + (b.g - a.g) * t,
                a.b + (b.b - a.b) * t, a.a + (b.a - a.a) * t);
    }

    private static String weatherName(int value) {
        return switch (value) {
            case 0 -> "rain";
            case 1 -> "snow";
            default -> "clear";
        };
    }

    private static String fogName(int value) {
        return switch (value) {
            case 0 -> "linear";
            case 1 -> "exp";
            default -> "height";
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
