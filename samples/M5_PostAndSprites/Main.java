import onestep.assets.Assets;
import onestep.assets.Font;
import onestep.assets.Texture;
import onestep.assets.TextureRegion;
import onestep.core.Config;
import onestep.core.Game;
import onestep.core.Input;
import onestep.core.Log;
import onestep.core.Resources;
import onestep.core.Time;
import onestep.gfx.Draw3D;
import onestep.gfx.Effects;
import onestep.gfx.Entity;
import onestep.gfx.Light;
import onestep.gfx.Material;
import onestep.gfx.Mesh;
import onestep.gfx.Particles;
import onestep.gfx.Primitive;
import onestep.gfx.Scene;
import onestep.gfx2d.Canvas;
import onestep.math.Color;
import onestep.math.Vec3;
import onestep.shader.Nodes;
import onestep.shader.PostChain;
import onestep.shader.Shader;
import onestep.shader.ShaderBuilder;
import onestep.shader.Shaders;
import onestep.sprite.SpriteBatch;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * M5 post-processing and sprite shaders: three Shaders post presets in an ordered
 * PostChain, Canvas shapes drawn with a sprite shader, SpriteBatch sprites drawn with a
 * second sprite shader, and the particle state hook exercised with a preset shader.
 *
 * <p>Controls: ESC exit, 1 vignette, 2 CRT, 3 blur, O cycle order, H hud, J/K/L camera mode.</p>
 */
public class Main {
    private static final Input.Key RELOAD_KEY = resolveReloadKey();
    private static final String SAMPLE = "M5_PostAndSprites";

    private static final Color HUD_DIM = Color.rgb(0.75f, 0.84f, 0.95f);
    private static final Color GRID_COLOR = Color.rgb(0.2f, 0.26f, 0.32f);
    private static final Color CANVAS_TINT = Color.rgb(0.6f, 0.85f, 1f);
    private static final Vec3 ORIGIN = new Vec3();
    private static final Vec3 MAGIC_ANCHOR = new Vec3(-3.4f, 1.4f, 0f);

    public static void main(String[] args) {
        Config cfg = Config.defaults()
                .title("OneStep - M5_PostAndSprites")
                .size(1280, 720)
                .assetRoot("src/main/resources")
                .sceneName("M5_PostAndSprites")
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

        // Public Shaders post presets; each factory returns a fresh builder, nothing hidden.
        var vignetteBuilder = Shaders.postVignette();
        if (Boolean.getBoolean("onestep.sample.dumpGlsl")) {
            vignetteBuilder.dump(Path.of("build/m5/verify/post_vignette.glsl"));
        }
        Shader[] vignette = { vignetteBuilder.build() };
        Shader crt = Shaders.postCrt().build();
        Shader blur = Shaders.postBlur().build();

        // The public Effects facade owns the live renderer post chain.
        PostChain chain = Effects.postChain();
        chain.clear();
        chain.add("vignette", vignette[0]).add("crt", crt).add("blur", blur);
        chain.setOrder("vignette", "crt", "blur");
        String[] reloadResult = {"not used"};

        Shader canvasSpriteShader = buildCanvasSpriteShader();
        Shader worldSpriteShader = buildWorldSpriteShader();
        Shader particlePreset = Shaders.emissivePulse(Color.rgb(0.35f, 0.85f, 1f), 4f).build();

        Mesh cube = Mesh.primitive(Primitive.CUBE);
        Mesh sphere = Mesh.primitive(Primitive.SPHERE);
        Material cubeMat = Material.create("post_cube")
                .albedo(Color.rgb(0.28f, 0.42f, 0.62f)).roughness(0.45f).metallic(0.15f);
        Material sphereMat = Material.create("post_sphere")
                .albedo(Color.rgb(0.86f, 0.42f, 0.2f)).roughness(0.32f);
        Particles[] particles = new Particles[1];

        Texture spriteTexture = Assets.texture("test_only/test.png");
        TextureRegion spriteRegion = new TextureRegion(spriteTexture);

        AtomicInteger frames = new AtomicInteger();
        boolean[] hud = {true};
        boolean[] enabled = {true, true, true};
        int[] order = {0};
        String[] chainText = {""};

        game.onClose(() -> {
            try { scope.close(); } catch (Exception ignored) { }
            Log.info("M5_PostAndSprites frame time: " + Time.frameMsStats());
        });

        game.loop((frame, dt) -> {
            int f = frames.incrementAndGet();
            Scene scene = frame.scene();
            float t = Time.elapsed();

            if (f == 1) {
                scene.clear();
                Entity box = Entity.create("post_box").mesh(cube).material(cubeMat).layer(0);
                box.transform().position(1.8f, 1.1f, 0f);
                Entity ball = Entity.create("post_ball").mesh(sphere).material(sphereMat).layer(0);
                ball.transform().position(4f, 1f, 1f).scale(0.8f, 0.8f, 0.8f);
                scene.add(box).add(ball);
                particles[0] = Particles.preset(Particles.Preset.MAGIC)
                        .maxCount(160).position(MAGIC_ANCHOR).play();
                particles[0].setShader(particlePreset);
                scene.add(particles[0]);
                scene.add(Light.sun(new Vec3(0.4f, 0.85f, 0.3f),
                        Color.rgb(1f, 0.94f, 0.86f), 1.1f));
                scene.add(Light.point(new Vec3(0f, 4f, 6f),
                        Color.rgb(0.4f, 0.8f, 1f), 12f, 12f));
                frame.camera().position(0f, 4f, 13f).lookAt(0f, 1.2f, 0f);
                frame.features().pbr(true).bloom(true);
            }

            if (Input.wasKeyPressed(Input.Key.ESCAPE)) game.quit();
            if (Input.wasKeyPressed(Input.Key.H)) hud[0] = !hud[0];
            if (Input.wasKeyPressed(Input.Key.NUM_1)) {
                enabled[0] = !enabled[0];
                chain.enabled("vignette", enabled[0]);
            }
            if (Input.wasKeyPressed(Input.Key.NUM_2)) {
                enabled[1] = !enabled[1];
                chain.enabled("crt", enabled[1]);
            }
            if (Input.wasKeyPressed(Input.Key.NUM_3)) {
                enabled[2] = !enabled[2];
                chain.enabled("blur", enabled[2]);
            }
            if (Input.wasKeyPressed(Input.Key.O)) {
                order[0] = (order[0] + 1) % 2;
                if (order[0] == 0) chain.setOrder("vignette", "crt", "blur");
                else chain.setOrder("blur", "vignette", "crt");
            }
            if (Input.wasKeyPressed(RELOAD_KEY) || (forceReload && f == 300)) {
                Shader previous = vignette[0];
                reloadResult[0] = "reloading";
                previous.reloadAsync(reloaded -> {
                    if (reloaded != previous) {
                        vignette[0] = reloaded;
                        chain.add("vignette", reloaded);
                        chain.enabled("vignette", enabled[0]);
                        reloadResult[0] = "ok";
                    } else {
                        reloadResult[0] = "kept previous";
                    }
                });
            }

            vignette[0].setParam("amount", 0.55f + 0.25f * (float) Math.sin(t * 0.7f));
            crt.setParam("scan", 0.18f + 0.12f * (float) Math.sin(t * 1.3f));
            canvasSpriteShader.setParam("tint", CANVAS_TINT);

            // Custom sprite shader on the sprite pass; the batch itself is unchanged otherwise.
            SpriteBatch.begin(frame.camera(), null);
            SpriteBatch.setShader(worldSpriteShader);
            SpriteBatch.draw(spriteRegion, 2.4f, 1.6f, 0f, 1.5f, 1.5f, Color.WHITE);
            SpriteBatch.draw(spriteRegion, 4.4f, 2.4f, 0f, 0.9f, 0.9f, Color.rgb(1f, 0.8f, 0.4f));
            SpriteBatch.end();

            Draw3D.resetState();
            Draw3D.setLineWidth(0.03f);
            Draw3D.grid(ORIGIN, 12f, 12, GRID_COLOR);

            // Canvas shapes with a custom sprite shader. reset() below clears the shader and
            // transform so the HUD text is drawn upright with the normal canvas pipeline.
            Canvas c = frame.canvas().reset();
            c.setShader(canvasSpriteShader)
                    .setColor(Color.rgba(0.3f, 0.7f, 1f, 0.75f))
                    .drawRect(60f, 150f, 260f, 150f)
                    .setColor(Color.rgba(1f, 0.55f, 0.25f, 0.7f))
                    .drawCircle(420f, 220f, 68f)
                    .setStroke(3f)
                    .setColor(Color.rgba(0.6f, 1f, 0.7f, 0.9f))
                    .drawLine(530f, 160f, 760f, 290f);
            c.reset();

            if (capturePath != null && f == 60) game.renderer().captureNextFrame(capturePath);
            if (forceResize && f == 120) game.coreWindow().toggleFullscreen();
            if (forceF11 && f == 240) game.coreWindow().toggleFullscreen();
            if (f >= quitFrame) game.quit();

            c.setFont(font).setFontSize(16f).setColor(Color.WHITE)
                    .drawString("M5 PostAndSprites - post chain, Canvas and sprite shaders", 24, 30);
            c.setColor(HUD_DIM)
                    .drawString("ESC exit | 1 vignette 2 CRT 3 blur | O order | F6 reload | H hud | J/K/L camera mode", 24, 56);
            if (f % 30 == 1) chainText[0] = describeChain(chain);
            c.drawString(chainText[0], 24, 80);
            c.drawString("canvasShader=" + canvasSpriteShader.name()
                    + " spriteShader=" + worldSpriteShader.name()
                    + " particleShader=" + particlePreset.name(), 24, 104);
            c.drawString("HUD text is upright (canvas shader cleared before text). | "
                    + "reload=" + reloadResult[0] + " | " + Time.frameMsStats(), 24, 128);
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

    private static Shader buildCanvasSpriteShader() {
        ShaderBuilder sb = ShaderBuilder.sprite("m5_canvas_tint");
        var tint = sb.paramColor("tint", Color.rgb(0.6f, 0.85f, 1f));
        var bands = Nodes.scanlines(sb.uv().mul(sb.f(8f))).mul(0.25f).add(0.75f);
        sb.output().color(tint.mul(bands).append(sb.paramFloat("alpha", 0.85f)));
        sb.blend(onestep.shader.Blend.ALPHA);
        sb.queue(onestep.shader.Queue.TRANSPARENT);
        return sb.build();
    }

    private static Shader buildWorldSpriteShader() {
        ShaderBuilder sb = ShaderBuilder.sprite("m5_world_sprite_wobble");
        var phase = sb.time().mul(sb.paramFloat("freq", 3f)).add(sb.uv().y().mul(6.283185f)).sin();
        var uv = sb.uv().add(phase.mul(sb.paramFloat("amp", 0.01f)).append(sb.f(0f)));
        var src = sb.paramTexture("spriteTex", Assets.placeholder()).sample(uv);
        sb.output().color(src);
        sb.blend(onestep.shader.Blend.ALPHA);
        sb.queue(onestep.shader.Queue.TRANSPARENT);
        return sb.build();
    }

    private static String describeChain(PostChain chain) {
        StringBuilder out = new StringBuilder("postChain(");
        for (PostChain.Entry entry : chain.entries()) {
            if (out.charAt(out.length() - 1) != '(') out.append(", ");
            out.append(entry.name()).append(entry.enabled() ? "=on" : "=off");
        }
        return out.append(")").toString();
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
