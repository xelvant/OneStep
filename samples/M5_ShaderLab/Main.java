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
import onestep.shader.ShaderStats;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * M5 interactive node-graph lab. Number keys rebuild a ShaderBuilder.surface("lab")
 * graph from the noise, color, lighting or screen node families; the generated GLSL,
 * graph DOT file, stats and diagnostics are all surfaced on the HUD. B triggers a
 * dedicated intentionally broken builder so the compile error path is visible without
 * taking down the sample.
 *
 * <p>Controls: ESC exit, 1 noise, 2 color, 3 lighting, 4 screen, R rebuild,
 * B broken compile demo, H hud, J/K/L camera mode.</p>
 */
public class Main {
    private static final String SAMPLE = "M5_ShaderLab";

    private static final String[] FAMILIES = {"noise", "color", "lighting", "screen"};
    private static final Path GLSL_PATH = Path.of("build/m5/lab.glsl");
    private static final Path DOT_PATH = Path.of("build/m5/lab.dot");
    private static final Input.Key RELOAD_KEY = resolveReloadKey();

    private static final Color HUD_DIM = Color.rgb(0.75f, 0.84f, 0.95f);
    private static final Color GRID_COLOR = Color.rgb(0.2f, 0.26f, 0.32f);
    private static final Vec3 ORIGIN = new Vec3();

    /** Snapshot of one rebuild: compiled shader, graph diagnostics and HUD text. */
    private static final class LabBuild {
        volatile Shader shader;
        Shader appliedShader;
        final ShaderStats graphStats;
        final String diagnostics;
        final String summary;

        LabBuild(Shader shader, ShaderStats graphStats, String diagnostics, String summary) {
            this.shader = shader;
            this.graphStats = graphStats;
            this.diagnostics = diagnostics;
            this.summary = summary;
        }
    }

    public static void main(String[] args) {
        Config cfg = Config.defaults()
                .title("OneStep - M5_ShaderLab")
                .size(1280, 720)
                .assetRoot("src/main/resources")
                .sceneName("M5_ShaderLab")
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

        Mesh cube = Mesh.primitive(Primitive.CUBE);
        Material subjectMat = Material.create("lab_subject");
        LabBuild initial = rebuild(0, subjectMat, false, null);

        AtomicInteger frames = new AtomicInteger();
        boolean[] hud = {true};
        int[] family = {0};
        LabBuild[] current = {initial};
        String[] broken = {"not triggered"};

        game.onClose(() -> {
            try { scope.close(); } catch (Exception ignored) { }
            Log.info("M5_ShaderLab frame time: " + Time.frameMsStats());
        });

        game.loop((frame, dt) -> {
            int f = frames.incrementAndGet();
            Scene scene = frame.scene();
            float t = Time.elapsed();

            if (f == 1) {
                scene.clear();
                Entity subject = Entity.create("lab_subject").mesh(cube)
                        .material(subjectMat).layer(0);
                subject.transform().position(0f, 1.7f, 0f);
                scene.add(subject);
                scene.add(Light.sun(new Vec3(0.4f, 0.85f, 0.3f),
                        Color.rgb(1f, 0.94f, 0.86f), 1.1f));
                scene.add(Light.point(new Vec3(3f, 3f, 4f),
                        Color.rgb(0.4f, 0.8f, 1f), 10f, 10f));
                frame.camera().position(0f, 3.6f, 8f).lookAt(0f, 1.5f, 0f);
                frame.features().pbr(true);
            }

            if (Input.wasKeyPressed(Input.Key.ESCAPE)) game.quit();
            if (Input.wasKeyPressed(Input.Key.H)) hud[0] = !hud[0];
            int next = -1;
            if (Input.wasKeyPressed(Input.Key.NUM_1)) next = 0;
            if (Input.wasKeyPressed(Input.Key.NUM_2)) next = 1;
            if (Input.wasKeyPressed(Input.Key.NUM_3)) next = 2;
            if (Input.wasKeyPressed(Input.Key.NUM_4)) next = 3;
            boolean rebuildRequested = next >= 0 || Input.wasKeyPressed(Input.Key.R)
                    || Input.wasKeyPressed(RELOAD_KEY) || (forceReload && f == 300);
            if (rebuildRequested) {
                if (next >= 0) family[0] = next;
                current[0] = rebuild(family[0], subjectMat, true, null);
            }
            if (Input.wasKeyPressed(Input.Key.B)) rebuildBrokenAsync(broken);

            LabBuild build = current[0];
            Shader ready = build.shader;
            if (ready != null && ready != build.appliedShader) {
                build.appliedShader = ready;
                subjectMat.shader(ready).set("labAmount", 0.5f);
            }
            if (ready != null) {
                ready.setParam("labAmount", 0.5f + 0.45f * (float) Math.sin(t * 1.2f));
            }
            Entity subject = scene.find("lab_subject");
            if (subject != null) subject.transform().rotation(0f, t * 0.4f, 0f);

            Draw3D.resetState();
            Draw3D.setLineWidth(0.03f);
            Draw3D.grid(ORIGIN, 10f, 10, GRID_COLOR);

            if (capturePath != null && f == 60) game.renderer().captureNextFrame(capturePath);
            if (forceResize && f == 120) game.coreWindow().toggleFullscreen();
            if (forceF11 && f == 240) game.coreWindow().toggleFullscreen();
            if (f >= quitFrame) game.quit();

            Canvas c = frame.canvas().reset();
            if (!hud[0]) return;
            c.setFont(font).setFontSize(16f).setColor(Color.WHITE)
                    .drawString("M5 ShaderLab - interactive ShaderBuilder node graph", 24, 30);
            c.setColor(HUD_DIM)
                    .drawString("ESC exit | 1 noise 2 color 3 lighting 4 screen | R/F6 rebuild | B broken | H hud", 24, 56);
            c.drawString(build.summary, 24, 80);
            c.drawString("graph=" + build.graphStats + " shader="
                    + (build.shader == null ? "compiling" : build.shader.stats()), 24, 104);
            c.drawString("diagnostics=" + build.diagnostics, 24, 128);
            c.drawString("brokenDemo=" + broken[0], 24, 152);
            c.drawString("J/K/L camera mode | " + Time.frameMsStats(), 24, 176);
        });

        game.run();
    }

    private static LabBuild rebuild(int family, Material material) {
        return rebuild(family, material, false, null);
    }

    private static LabBuild rebuild(int family, Material material, boolean async,
                                    Consumer<Shader> onReady) {
        ShaderBuilder sb = ShaderBuilder.surface("lab");
        Node[] mask = new Node[1];
        String groupName;
        Node amount = sb.paramFloat("labAmount", 0.5f).range(0f, 1f);

        switch (family) {
            case 0 -> {
                groupName = "Noise family";
                sb.group(groupName, () -> mask[0] = Nodes.fbm(
                        sb.worldPos().mul(sb.f(0.7f)).add(sb.time().mul(0.08f)), 4, 2f, 0.5f));
            }
            case 1 -> {
                groupName = "Color family";
                sb.group(groupName, () -> mask[0] = Nodes.palette(sb.uv().x(),
                        sb.color(0.08f, 0.12f, 0.3f), sb.color(0.2f, 0.65f, 0.85f),
                        sb.color(0.95f, 0.55f, 0.2f), sb.color(0.95f, 0.9f, 0.65f)));
            }
            case 2 -> {
                groupName = "Lighting family";
                sb.group(groupName, () -> mask[0] = Nodes.fresnel(sb.normal(), sb.viewDir(), 3f)
                        .add(Nodes.lambert(sb.normal(), sb.lightDir()).mul(0.5f)));
            }
            default -> {
                groupName = "Screen family";
                sb.group(groupName, () -> mask[0] = Nodes.vignette(sb.screenUv(), sb.f(0.6f))
                        .add(Nodes.scanlines(sb.screenUv().mul(sb.f(12f))).mul(0.35f)));
            }
        }

        sb.name(mask[0], "labMask_" + FAMILIES[family]);
        sb.comment(mask[0], "Rebuilt from the " + FAMILIES[family] + " node family");
        Node base = sb.color(0.16f, 0.2f, 0.26f);
        Node accent = sb.color(0.35f, 0.75f, 1f);
        Node albedo = base.mix(accent, mask[0].saturate().mul(amount));
        sb.output().albedo(albedo).roughness(sb.f(0.45f)).ao(sb.f(1f))
                .emissive(accent.mul(mask[0].mul(0.3f)), 0.5f);
        sb.variant("LAB_" + FAMILIES[family].toUpperCase(java.util.Locale.ROOT), true);
        sb.hotReload(true);

        List<Diagnostic> diagnostics = sb.validate();
        String glsl = sb.toGlsl();
        ShaderStats graphStats = sb.stats();
        sb.dump(GLSL_PATH);
        sb.graphDot(DOT_PATH);
        StringBuilder diagText = new StringBuilder();
        for (int i = 0; i < diagnostics.size() && i < 3; i++) {
            if (i > 0) diagText.append(" | ");
            diagText.append(diagnostics.get(i).severity()).append(':')
                    .append(diagnostics.get(i).message());
        }
        if (diagText.length() == 0) diagText.append("none");

        String summary = "family=" + FAMILIES[family] + " glslChars=" + glsl.length()
                + " dump=" + GLSL_PATH + " dot=" + DOT_PATH;
        LabBuild build = new LabBuild(null, graphStats, diagText.toString(), summary);
        if (async) {
            sb.buildAsync(shader -> {
                build.shader = shader;
                if (onReady != null) onReady.accept(shader);
            }, error -> Log.error("[M5_ShaderLab] async rebuild failed: %s", error.getMessage()));
        } else {
            build.shader = sb.build();
            if (onReady != null) onReady.accept(build.shader);
        }
        return build;
    }

    private static void rebuildBrokenAsync(String[] broken) {
        // A dedicated builder whose emitted GLSL is intentionally invalid. This code
        // path runs only on the B key; the good lab shader is never replaced by it.
        broken[0] = "compiling";
        ShaderBuilder bad = ShaderBuilder.unlit("lab_broken");
        bad.rawGlsl("vec4 labBrokenColor(){ return vec4(M5_UNDEFINED_SYMBOL, 0.0, 0.0, 1.0); }");
        bad.output().color(bad.rawCall("labBrokenColor", Node.Type.VEC4));
        bad.buildAsync(
                shader -> broken[0] = "unexpected success (check compiler)",
                error -> {
                    String message = error.getMessage() == null
                            ? error.getClass().getSimpleName() : error.getMessage();
                    broken[0] = message.length() > 110 ? message.substring(0, 110) + "..." : message;
                });
    }

    private static Input.Key resolveReloadKey() {
        try {
            return Input.Key.valueOf("F6");
        } catch (IllegalArgumentException ignored) {
            return Input.Key.F5;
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
