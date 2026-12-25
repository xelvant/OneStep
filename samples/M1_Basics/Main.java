import onestep.assets.Assets;
import onestep.assets.Font;
import onestep.assets.Texture;
import onestep.core.Config;
import onestep.core.Game;
import onestep.core.Input;
import onestep.core.Log;
import onestep.core.Resources;
import onestep.core.Time;
import onestep.core.Window;
import onestep.gfx2d.Canvas;
import onestep.internal.gpu.FrameGpu;
import onestep.math.Color;
import onestep.util.Timer;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * M1c sample ported to M2 Canvas: one PNG quad, bitmap text, 2x SDF text and a
 * 256 px atlas preview. Press R to re-read the PNG into the same atlas slot.
 * No raw Vulkan or GLSL is used here.
 */
public class Main {
    private static final String TEXTURE_PATH = "tiles/bricks/diffuse.png";
    private static final Color WHITE = Color.rgb(1f, 1f, 1f);
    private static final Color CYAN = Color.rgb(0.35f, 0.95f, 1f);
    private static final Deque<Float> FRAME_TIMES = new ArrayDeque<>();
    private static final Deque<Float> SESSION_TIMES = new ArrayDeque<>();
    private static final List<Texture> STRESS_TEXTURES = new ArrayList<>();
    private static final AtomicBoolean RELOADING = new AtomicBoolean();

    public static void main(String[] args) {
        Config cfg = Config.defaults()
                .title("OneStep M1c - GPU resources (R = reload, T = 200 textures)")
                .size(1280, 720)
                .assetRoot("src/main/resources")
                .uploadBudgetMB(8);
        Game game = Game.create(cfg);

        Texture bricks = Assets.texture(TEXTURE_PATH);
        String fontPath = findFont();
        AutoCloseable scope = Resources.scope();
        Font bitmap = Assets.font(fontPath, 24f);
        Font sdf = Font.sdf(fontPath, 24f);
        Resources.track(bitmap);
        Resources.track(sdf);
        Log.info("M1c font: %s", fontPath);
        game.onClose(() -> {
            logTiming("M1c final", SESSION_TIMES);
            try { scope.close(); } catch (Exception ignored) { }
        });

        Input.action("reload").bind(Input.Key.R);

        Timer.every(1.0f, () -> {
            if (!FrameGpu.isInitialized() || FRAME_TIMES.isEmpty()) return;
            Log.info("M1c stats: fps=%.1f %s %s", Time.fpsAvg(),
                    timing(FRAME_TIMES), FrameGpu.instance().stats());
            FRAME_TIMES.clear();
        });

        int[] autoFrames = {0};
        game.loop((frame, dt) -> {
            // Test-only unattended shutdown; the visible scene is unchanged.
            if (Boolean.getBoolean("onestep.sample.autoquit") && ++autoFrames[0] > 120) {
                game.quit();
                return;
            }
            float frameMs = Time.unscaledDelta() * 1000f;
            FRAME_TIMES.addLast(frameMs);
            SESSION_TIMES.addLast(frameMs);
            if (FRAME_TIMES.size() > 3600) FRAME_TIMES.removeFirst();
            if (SESSION_TIMES.size() > 10000) SESSION_TIMES.removeFirst();
            if (Input.wasKeyPressed(Input.Key.R) && RELOADING.compareAndSet(false, true)) {
                Game.current().runAsync(() -> {
                    try {
                        Path file = Path.of(TEXTURE_PATH);
                        if (!Files.exists(file)) file = Path.of(Assets.root(), TEXTURE_PATH);
                        Files.setLastModifiedTime(file, FileTime.from(Instant.now()));
                    } catch (Exception e) {
                        Log.warn("M1c: could not touch %s: %s", TEXTURE_PATH, e);
                    }
                    Assets.reload(bricks);
                    Log.info("M1c: R touched %s and re-decoded into its existing slot", TEXTURE_PATH);
                    RELOADING.set(false);
                    return null;
                });
            }
            if (Input.wasKeyPressed(Input.Key.T) && STRESS_TEXTURES.isEmpty()) {
                for (int i = 0; i < 200; i++) {
                    final int n = i;
                    STRESS_TEXTURES.add(Assets.generateTexture(32, 32, (x, y) ->
                            onestep.math.Color.rgb((x + n) / 63f, y / 31f, n / 199f)));
                }
                Log.info("M1c: T pressed, queued %d 32x32 textures", STRESS_TEXTURES.size());
            }

            // Screen space: origin top-left, +Y down, pixels. Canvas batches all of it.
            Canvas c = frame.canvas().reset();
            c.setColor(WHITE);
            c.drawImage(bricks, 64f, 96f, 256f, 256f);
            c.drawImage(bricks.region(0, 0, 128, 128), 352f, 96f, 128f, 128f);
            c.drawAtlasPage(0, 500f, 96f, 256f, 256f);
            c.setFont(bitmap).setFontSize(24f).setColor(WHITE)
                    .drawString("M1c bitmap font - real stb_truetype metrics", 64f, 380f);
            c.setFont(sdf).setFontSize(48f).setColor(CYAN)
                    .drawString("M1c SDF font at 2x", 64f, 430f);
            c.setFont(bitmap).setFontSize(24f).setColor(WHITE)
                    .drawString("R: hot reload  |  T: load 200 small textures  |  atlas page 0 above",
                            64f, 510f);
            int dbg = Game.current().renderer().reflectionDebug();
            String dbgName = dbg == 1 ? "RAW MIRROR" : dbg == 2 ? "MIRROR UV" : "SHADED";
            c.setColor(CYAN).drawString("F6 water mirror debug: " + dbgName
                    + "  (water is the large plane)", 64f, 545f);
        });

        game.run();
    }

    private static String timing(Deque<Float> samples) {
        if (samples.isEmpty()) return "frameAvg=0.00ms p99=0.00ms";
        float[] values = new float[samples.size()];
        int i = 0;
        for (float value : samples) values[i++] = value;
        Arrays.sort(values);
        float total = 0f;
        for (float value : values) total += value;
        float p99 = values[Math.min(values.length - 1, (int) Math.ceil(values.length * 0.99) - 1)];
        return String.format("frameAvg=%.2fms p99=%.2fms n=%d", total / values.length, p99, values.length);
    }

    private static void logTiming(String label, Deque<Float> samples) {
        if (samples.isEmpty()) return;
        Log.info("%s: %s", label, timing(samples));
    }

    /** Ships without a redistributable font; use a bundled one if present, else a system TTF. */
    private static String findFont() {
        String[] candidates = {
                "fonts/DejaVuSans.ttf",
                "src/main/resources/fonts/DejaVuSans.ttf",
                "C:/Windows/Fonts/verdana.ttf",
                "C:/Windows/Fonts/arial.ttf"
        };
        for (String candidate : candidates) {
            if (candidate.startsWith("C:/")) {
                if (Files.exists(Path.of(candidate))) return candidate;
            } else if (Assets.exists(candidate)) {
                return candidate;
            }
        }
        return candidates[0]; // Font logs a warning and glyphs stay blank if truly missing
    }
}
