import onestep.assets.Assets;
import onestep.assets.Font;
import onestep.core.Config;
import onestep.core.Game;
import onestep.core.Input;
import onestep.core.Log;
import onestep.core.Resources;
import onestep.core.Time;
import onestep.gfx.Draw3D;
import onestep.gfx.Entity;
import onestep.gfx.Light;
import onestep.gfx.Material;
import onestep.gfx.Mesh;
import onestep.gfx.MeshBuilder;
import onestep.gfx.Primitive;
import onestep.gfx.Scene;
import onestep.gfx2d.Canvas;
import onestep.math.Color;
import onestep.math.Vec3;
import onestep.shader.Diagnostic;
import onestep.shader.Node;
import onestep.shader.Nodes;
import onestep.shader.Shader;
import onestep.shader.ShaderBuilder;
import onestep.shader.Shaders;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * M5 shader gallery: eight Shaders presets plus one custom ShaderBuilder.surface graph,
 * all attached through Material.shader(...) and drawn as live scene entities.
 *
 * <p>Controls: ESC exit, F6 reload the first preset shader (F5 fallback when the
 * harness does not expose F6), H toggle HUD, J/K/L camera mode.</p>
 */
public class Main {
    private static final String SAMPLE = "M5_ShaderGallery";

    private static final Color HUD_DIM = Color.rgb(0.75f, 0.84f, 0.95f);
    private static final Color GRID_COLOR = Color.rgb(0.2f, 0.26f, 0.32f);
    private static final Vec3 ORIGIN = new Vec3();

    private static final String[] NAMES = {
            "pbr", "toon", "hologram", "lava", "water", "foliage", "glowingCrystal", "portal"
    };

    // Chosen so Input.Key.F6 is used as soon as the harness exposes it; F5 is a safe fallback.
    private static final Input.Key RELOAD_KEY = resolveReloadKey();

    public static void main(String[] args) {
        Config cfg = Config.defaults()
                .title("OneStep - M5_ShaderGallery")
                .size(1280, 720)
                .assetRoot("src/main/resources")
                .sceneName("M5_ShaderGallery")
                .cursorVisible(true);
        Game game = Game.create(cfg);

        AutoCloseable scope = Resources.scope();
        Font font = Assets.font(findFont(), 16f);
        Resources.track(font);

        boolean forceResize = Boolean.getBoolean("onestep.sample.forceResize");
        boolean forceF11 = Boolean.getBoolean("onestep.sample.forceF11");
        boolean forceReload = Boolean.getBoolean("onestep.sample.forceReload");
        int quitFrame = Integer.getInteger("onestep.sample.frames", 600);
        String capturePath = System.getProperty("onestep.sample.capturePath");
        boolean clearCache = Boolean.getBoolean("onestep.sample.clearShaderCache");

        if (clearCache) clearShaderCache();

        long startupStart = System.nanoTime();
        ShaderBuilder[] builders = new ShaderBuilder[NAMES.length];
        builders[0] = Shaders.pbr();
        builders[1] = Shaders.toon(4, true);
        builders[2] = Shaders.hologram(Color.rgb(0.25f, 0.9f, 1f), 0.8f);
        builders[3] = Shaders.lava(1f, Color.rgb(1f, 0.35f, 0.03f), Color.rgb(0.16f, 0.02f, 0.02f));
        builders[4] = Shaders.water(0f, 0.15f, 1f);
        builders[5] = Shaders.foliage(0.35f);
        builders[6] = Shaders.glowingCrystal(Color.rgb(0.35f, 0.8f, 1f), 2f);
        builders[7] = Shaders.portal(Color.rgb(0.55f, 0.25f, 1f), 1f);

        Shader[] shaders = new Shader[NAMES.length];
        boolean dumpGlsl = Boolean.getBoolean("onestep.sample.dumpGlsl");
        for (int i = 0; i < NAMES.length; i++) {
            if (dumpGlsl) builders[i].dump(Path.of("build/m5/verify", NAMES[i] + ".glsl"));
            shaders[i] = builders[i].build();
        }

        // Section 11.7-style custom surface graph, built from the same public node API.
        ShaderBuilder customBuilder = ShaderBuilder.surface("gallery_mossy_wet_stone");
        Node grain = Nodes.fbm(customBuilder.worldPos().mul(customBuilder.f(0.8f)), 4, 2f, 0.5f);
        customBuilder.name(grain, "galleryGrain");
        Node wet = customBuilder.paramFloat("wetness", 0.4f).range(0f, 1f);
        Node moss = Nodes.tint(customBuilder.color(0.14f, 0.3f, 0.1f),
                customBuilder.color(0.38f, 0.35f, 0.3f).mul(grain.mul(0.35f).add(0.75f)));
        Nodes.Wetness wetOut = Nodes.wetness(moss, customBuilder.f(0.82f), wet);
        customBuilder.output().albedo(wetOut.albedo()).roughness(wetOut.roughness())
                .ao(customBuilder.f(1f)).emissive(customBuilder.f(0f), 0f);
        customBuilder.queue(onestep.shader.Queue.OPAQUE);
        String customGlsl = customBuilder.toGlsl();
        List<Diagnostic> diagnostics = customBuilder.validate();
        onestep.shader.ShaderStats customStats = customBuilder.stats();
        Shader customShader = customBuilder.build();

        long startupMs = (System.nanoTime() - startupStart) / 1_000_000L;
        int cacheHits = 0;
        for (Shader sh : shaders) if (sh.stats().cacheHit()) cacheHits++;
        if (customShader.stats().cacheHit()) cacheHits++;
        int shaderCount = shaders.length + 1;
        Log.info(SAMPLE + " startup: " + startupMs + " ms");
        Log.info(SAMPLE + " cache hits: " + cacheHits + "/" + shaderCount);
        Log.info(SAMPLE + " custom graph: glslChars=" + customGlsl.length()
                + " diagnostics=" + diagnostics.size() + " " + customStats);

        Mesh cube = Mesh.primitive(Primitive.CUBE);
        Mesh sphere = Mesh.primitive(Primitive.SPHERE);
        Mesh plane = MeshBuilder.begin().addPlane(new Vec3(), 3.4f, 3.4f).build();
        Mesh[] meshes = {cube, sphere, cube, sphere, plane, cube, sphere, plane, cube};

        Material[] materials = new Material[NAMES.length + 1];
        for (int i = 0; i < NAMES.length; i++) {
            materials[i] = Material.create("m5_" + NAMES[i]).shader(shaders[i]);
        }
        materials[NAMES.length] = Material.create("m5_custom_wet_stone").shader(customShader)
                .set("wetness", 0.4f);
        Entity[] displays = new Entity[NAMES.length + 1];

        String presetList = "pbr | toon | hologram | lava | water | foliage | glowingCrystal | portal | custom";
        AtomicInteger frames = new AtomicInteger();
        boolean[] hud = {true};
        long[] lastStartup = {startupMs};
        String[] reloadResult = {"not used"};

        game.onClose(() -> {
            try { scope.close(); } catch (Exception ignored) { }
            Log.info("M5_ShaderGallery frame time: " + Time.frameMsStats());
        });

        game.loop((frame, dt) -> {
            int f = frames.incrementAndGet();
            Scene scene = frame.scene();
            float t = Time.elapsed();

            // Game.run() binds a fresh renderer-owned scene; author on the first live frame.
            if (f == 1) {
                scene.clear();
                for (int i = 0; i < displays.length; i++) {
                    float x = (i - (displays.length - 1) * 0.5f) * 2.6f;
                    Entity entity = Entity.create("gallery_" + i).mesh(meshes[i])
                            .material(materials[i]).layer(0);
                    entity.transform().position(x, i == 4 || i == 7 ? 0.05f : 1.15f, 0f);
                    if (i == 4 || i == 7) entity.transform().scale(1f, 1f, 1f);
                    else entity.transform().scale(0.9f, 1.9f, 0.9f);
                    displays[i] = entity;
                    scene.add(entity);
                }
                scene.add(Light.sun(new Vec3(0.4f, 0.85f, 0.3f),
                        Color.rgb(1f, 0.94f, 0.86f), 1.1f));
                scene.add(Light.point(new Vec3(0f, 4f, 5f),
                        Color.rgb(0.4f, 0.8f, 1f), 12f, 11f));
                frame.camera().position(0f, 4.5f, 16f).lookAt(0f, 1.2f, 0f);
                frame.features().pbr(true).bloom(true).environment(true).ibl(true);
            }

            if (Input.wasKeyPressed(Input.Key.ESCAPE)) game.quit();
            if (Input.wasKeyPressed(Input.Key.H)) hud[0] = !hud[0];
            if (Input.wasKeyPressed(RELOAD_KEY) || (forceReload && f == 300)) {
                // Recompile on the M5 worker; the frame only schedules work and never blocks.
                Shader previous = shaders[0];
                reloadResult[0] = "reloading";
                previous.reloadAsync(reloaded -> {
                    if (reloaded != previous) {
                        shaders[0] = reloaded;
                        materials[0].shader(reloaded);
                        reloadResult[0] = "ok";
                    } else {
                        reloadResult[0] = "kept previous";
                    }
                });
            }

            // Runtime material/shader parameter animation without a recompile.
            materials[2].set("speed", 1.5f + 0.8f * (float) Math.sin(t * 0.9f));
            shaders[3].setParam("speed", 0.6f + 0.4f * (float) Math.sin(t * 0.7f));
            shaders[4].setParam("speed", 0.8f + 0.5f * (float) Math.sin(t * 0.5f));
            shaders[7].setParam("speed", 0.7f + 0.6f * (float) Math.sin(t * 1.1f));
            materials[NAMES.length].set("wetness", 0.5f + 0.45f * (float) Math.sin(t * 0.8f));
            customShader.setParam("wetness", 0.5f + 0.45f * (float) Math.sin(t * 0.8f));

            for (int i = 0; i < displays.length; i++) {
                Entity entity = displays[i];
                if (entity == null) continue;
                if (i != 4 && i != 7) entity.transform().rotation(0f, t * (0.25f + i * 0.03f), 0f);
            }

            Draw3D.resetState();
            Draw3D.setLineWidth(0.03f);
            Draw3D.grid(ORIGIN, 14f, 14, GRID_COLOR);

            if (capturePath != null && f == 60) game.renderer().captureNextFrame(capturePath);
            if (forceResize && f == 120) game.coreWindow().toggleFullscreen();
            if (forceF11 && f == 240) game.coreWindow().toggleFullscreen();
            if (f >= quitFrame) game.quit();

            Canvas c = frame.canvas().reset();
            if (!hud[0]) return;
            c.setFont(font).setFontSize(16f).setColor(Color.WHITE)
                    .drawString("M5 ShaderGallery - Shaders presets + custom node graph", 24, 30);
            c.setColor(HUD_DIM)
                    .drawString("ESC exit | " + reloadKeyName() + " reload | H hud | J/K/L camera mode", 24, 56);
            c.drawString(presetList, 24, 80);
            c.drawString("startup=" + lastStartup[0] + "ms customNodes=" + customStats.nodeCount()
                    + " reachable=" + customStats.optimizedNodeCount() + " diagnostics="
                    + diagnostics.size(), 24, 104);
            c.drawString("reload=" + reloadResult[0] + " cacheClear=" + clearCache + " | "
                    + Time.frameMsStats(), 24, 128);
        });

        game.run();
    }

    private static Input.Key resolveReloadKey() {
        try {
            return Input.Key.valueOf("F6");
        } catch (IllegalArgumentException ignored) {
            return Input.Key.F5;
        }
    }

    private static String reloadKeyName() {
        return RELOAD_KEY == Input.Key.F5 ? "F5/F6 reload" : "F6 reload";
    }

    private static void clearShaderCache() {
        Path cache = Path.of("build/m5/shader-cache");
        if (!Files.exists(cache)) return;
        try {
            Files.walkFileTree(cache, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                    Files.deleteIfExists(file);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(Path dir, IOException error) throws IOException {
                    if (error != null) throw error;
                    Files.deleteIfExists(dir);
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            Log.warn(SAMPLE + " cache clear skipped: " + e.getMessage());
        }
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
