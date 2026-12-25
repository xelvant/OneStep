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
import onestep.gfx2d.BlendMode;
import onestep.gfx2d.Canvas;
import onestep.gfx2d.Gradient;
import onestep.gfx2d.HUD;
import onestep.gfx2d.Path;
import onestep.gfx2d.RenderTexture;
import onestep.gfx2d.Text;
import onestep.gfx2d.Theme;
import onestep.gfx2d.Ui;
import onestep.internal.gpu.FrameGpu;
import onestep.math.Color;
import onestep.sprite.BillboardMode;
import onestep.sprite.Sprite;
import onestep.sprite.SpriteBatch;

import java.nio.file.Files;
import java.util.concurrent.atomic.AtomicReference;

/** M2 sample: Canvas shapes, text, RenderTexture, HDR billboards and immediate-mode UI. */
public class Main {
    private static final String TEXTURE_PATH = "tiles/bricks/diffuse.png";
    private static final float[] HEALTH = {82f};
    private static final boolean[] TOGGLE = {true};

    public static void main(String[] args) {
        Config cfg = Config.defaults()
                .title("OneStep M2 - Canvas, sprites, RenderTexture and UI")
                .size(1280, 720)
                .assetRoot("src/main/resources")
                .uploadBudgetMB(8);
        Game game = Game.create(cfg);

        Texture bricks = Assets.texture(TEXTURE_PATH);
        String fontPath = findFont();
        AutoCloseable scope = Resources.scope();
        Font font = Assets.font(fontPath, 24f);
        Font sdf = Font.sdf(fontPath, 32f);
        Resources.track(font);
        Resources.track(sdf);
        Log.info("M2 font: %s", fontPath);

        AtomicReference<RenderTexture> target = new AtomicReference<>();
        Text typewriter = Text.typewriter("Canvas text is batched with every other 2D draw", 36f);
        float[] slider = {0.35f};
        int[] tab = {0};
        int[] autoFrames = {0};

        game.onClose(() -> {
            RenderTexture rt = target.get();
            if (rt != null) rt.close();
            try { scope.close(); } catch (Exception ignored) { }
        });

        game.loop((frame, dt) -> {
            if (Boolean.getBoolean("onestep.sample.autoquit") && ++autoFrames[0] > 120) {
                game.quit();
                return;
            }
            if (Input.wasKeyPressed(Input.Key.ESCAPE)) { game.quit(); return; }

            if (target.get() == null && FrameGpu.isInitialized()) {
                target.set(RenderTexture.createDepth(320, 200));
            }
            RenderTexture rt = target.get();

            // Offscreen Canvas target: recorded before HDR, sampled by the screen Canvas.
            if (rt != null && rt.ready()) {
                Canvas off = rt.canvas().reset();
                off.setColor(Color.hex("#101820")).fillRect(0, 0, rt.width(), rt.height());
                off.setGradient(Gradient.horizontal(Color.hex("#33aaff"), Color.hex("#ff4d8d")))
                        .fillRoundRect(12, 12, 296, 176, 24);
                off.setPaint(null).setColor(Color.WHITE).setFont(font).setFontSize(22f)
                        .drawString("RenderTexture", 24, 44);
                off.setColor(Color.BLACK).fillCircle(78, 122, 38);
                off.setColor(Color.rgb(1f, 0.85f, 0.2f)).fillCircle(242, 122, 38);
            }

            Canvas c = frame.canvas().reset();
            c.setFont(font).setFontSize(24f).setColor(Color.WHITE)
                    .drawString("M2 Canvas - shapes, gradients, text and batched images", 28, 34);
            c.setFont(sdf).setFontSize(18f).setColor(Color.rgb(0.35f, 0.95f, 1f))
                    .drawString("SDF", 28, 64);

            c.setColor(Color.rgb(0.25f, 0.75f, 1f));
            c.drawLine(28, 92, 250, 92);
            c.setStroke(3f).setColor(Color.hex("#ff4d8d")).drawRoundRect(28, 108, 180, 90, 16);
            c.setPaint(null).setGradient(Gradient.vertical(Color.RED, Color.BLUE))
                    .fillCircle(300, 153, 46);
            onestep.gfx2d.Path curve = onestep.gfx2d.Path.create()
                    .moveTo(380, 190).cubicTo(430, 80, 520, 230, 580, 110);
            c.setPaint(null).setColor(Color.GREEN).setStroke(4f).draw(curve);

            c.setColor(Color.WHITE).drawImage(bricks, 28, 220, 192, 192);
            if (rt != null) c.drawRenderTexture(rt, 248, 220, 320, 200);

            typewriter.time(Time.elapsed()).draw(c, 600, 232, 22f, Color.WHITE, font);
            c.setFont(font);
            Text.drawGradient(c, "Gradient text", 600f, 272f, 26f,
                    Color.rgb(0.35f, 0.95f, 1f), Color.PINK);

            HUD.healthBar(c, 28, 440, 220, 18, HEALTH[0], 100f);
            HUD.crosshair(c, 940f, 420f, HUD.CrosshairStyle.PLUS.ordinal());

            // HDR billboards are projected by SpritePass inside the scene render pass.
            SpriteBatch.begin(null, null);
            SpriteBatch.setBlend(BlendMode.ALPHA);
            SpriteBatch.drawBillboard(new TextureRegion(bricks), -2f, 1.2f, -5f, 1.6f, 1.6f,
                    BillboardMode.FULL, 0, 1, 0, Color.WHITE);
            SpriteBatch.drawBillboard(bricks.region(0, 0, 128, 128), 2f, 1.1f, -6f, 1.4f, 1.4f,
                    BillboardMode.Y_AXIS, 0, 1, 0, Color.rgb(0.5f, 0.8f, 1f));
            SpriteBatch.end();

            Sprite worldSprite = Sprite.create(bricks)
                    .position(0f, 0.8f, -4f).size(1.2f, 1.2f)
                    .billboard(BillboardMode.FULL).sortLayer(3);
            worldSprite.submit(SpriteBatch.queue());

            Ui.theme(Theme.dark().font(font).fontSize(18f).rounding(8f).spacing(6f));
            Ui.begin(c);
            Ui.panel("Immediate UI", new float[]{760, 28, 480, 300}, () -> {
                Ui.label("Update to M2 Canvas UI");
                Ui.button("Click me");
                Ui.checkbox("Enabled", TOGGLE);
                Ui.slider("Amount", slider, 0f, 1f);
                Ui.progressBar(slider[0], "Value");
                Ui.tabs(new String[]{"Canvas", "Sprites", "UI"}, tab);
                Ui.separator();
                Ui.label("Tooltips and widgets are drawn by the same Canvas batcher.");
            });
            Ui.end();

            c.setFont(font).setFontSize(16f).setColor(Color.rgb(0.7f, 0.75f, 0.8f))
                    .drawString("ESC to exit  |  " + FrameGpu.instance().stats(), 28, 690);
        });

        game.run();
    }

    private static String findFont() {
        String[] candidates = {
                "fonts/DejaVuSans.ttf",
                "src/main/resources/fonts/DejaVuSans.ttf",
                "C:/Windows/Fonts/verdana.ttf",
                "C:/Windows/Fonts/arial.ttf"
        };
        for (String candidate : candidates) {
            if (candidate.startsWith("C:/")) {
                if (Files.exists(java.nio.file.Path.of(candidate))) return candidate;
            } else if (Assets.exists(candidate)) {
                return candidate;
            }
        }
        return candidates[0];
    }
}
