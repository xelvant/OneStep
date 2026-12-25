import game.ecs.AABB;
import game.ecs.EntityKind;
import game.ecs.LightEntity;
import game.ecs.Vec3f;
import onestep.assets.Assets;
import onestep.assets.Font;
import onestep.assets.Texture;
import onestep.core.Config;
import onestep.core.Game;
import onestep.core.Input;
import onestep.core.Log;
import onestep.core.Resources;
import onestep.core.Time;
import onestep.gfx2d.BlendMode;
import onestep.gfx2d.Canvas;
import onestep.internal.gpu.FrameGpu;
import onestep.math.Color;
import onestep.math.Vec3;
import onestep.sprite.BillboardMode;
import onestep.sprite.SpriteBatch;
import onestep.util.Timer;
import onestep.world.BlockType;
import onestep.world.Grid;
import onestep.world.RayHit;
import onestep.world.World;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** M3a floor sample and Step 0.5 visual proof: Canvas crosshair plus a world-space mouse marker. */
public class Main {
    private static final String TEX = "tiles/bricks/diffuse.png";
    private static final BlockType FLOOR = BlockType.create("floor_stone")
            .size(1f, 1f, 1f).texture(Assets.texture(TEX)).register();

    public static void main(String[] args) {
        Config cfg = Config.defaults()
                .title("OneStep M3a - Floor / camera + mouse world proof")
                .size(1280, 720)
                .assetRoot("src/main/resources")
                .uploadBudgetMB(8);
        Game game = Game.create(cfg);

        String fontPath = findFont();
        AutoCloseable scope = Resources.scope();
        Font font = Assets.font(fontPath, 20f);
        Resources.track(font);

        World world = World.create(32 * Grid.VOXELS_PER_UNIT, 8 * Grid.VOXELS_PER_UNIT,
                32 * Grid.VOXELS_PER_UNIT);
        world.fillFloor(FLOOR, 0, 0, 20 * 64, 8 * 64, 0);
        world.fillWalls(FLOOR, 2 * 64, 64, 2 * 64, 4 * 64, 2 * 64, 2 * 64);
        if (Boolean.getBoolean("onestep.sample.shadowProofScene")) {
            // Proof-only occluder; its point-light chunk shadow falls on a legacy model.
            world.fillCylinder(FLOOR, new Vec3(144, 64, 304), 48f, 5 * 64);
        }

        AtomicInteger frames = new AtomicInteger();
        AtomicBoolean reloading = new AtomicBoolean();
        Vec3 marker = new Vec3();
        RayHit hit = new RayHit();
        int[] minimizeState = {0};
        boolean autoQuit = Boolean.getBoolean("onestep.sample.autoquit");
        boolean autoReload = Boolean.getBoolean("onestep.sample.forceReload");
        boolean forceResize = Boolean.getBoolean("onestep.sample.forceResize");
        boolean forceF11 = Boolean.getBoolean("onestep.sample.forceF11");
        boolean forceMinimize = Boolean.getBoolean("onestep.sample.forceMinimize");
        boolean cameraSweep = Boolean.getBoolean("onestep.sample.cameraSweep");
        boolean fixedCamera = Boolean.getBoolean("onestep.sample.fixedCamera");
        boolean noHud = Boolean.getBoolean("onestep.sample.noHud");
        boolean noMarker = Boolean.getBoolean("onestep.sample.noMarker");
        boolean shaderProof = Boolean.getBoolean("onestep.sample.proofMode");
        boolean shadowProofScene = Boolean.getBoolean("onestep.sample.shadowProofScene");
        int captureFrame = Integer.getInteger("onestep.sample.captureFrame", -1);
        String capturePath = System.getProperty("onestep.sample.capturePath");
        int quitFrame = Integer.getInteger("onestep.sample.frames", 150);

        Timer.every(1f, () -> {
            if (!FrameGpu.isInitialized()) return;
            Log.info("M3_Floor stats: fps=%.1f %s | worldBlocks=%d bytes/block=%.1f | %s | %s",
                    Time.fpsAvg(), Time.frameMsStats(), world.count(), world.bytesPerPlacedBlock(),
                    world.meshStats(), FrameGpu.instance().stats());
        });

        game.onClose(() -> {
            try { scope.close(); } catch (Exception ignored) { }
            world.shutdownMesher();
        });

        game.loop((frame, dt) -> {
            int f = frames.incrementAndGet();
            if (shadowProofScene && f == 1) {
                // Legacy PBR model receiving the chunk caster's point-light shadow.
                game.renderer().getScene().place(
                        game.renderer().getScene().create(EntityKind.DEAD, "block", new Vec3f(),
                                new AABB(0f, 0f, 0f, 1f, 1f, 1f)),
                        new Vec3f(4f, 0f, 3f), true);
                game.renderer().getScene().addLight(
                        LightEntity.point(new Vec3f(0f, 6f, 6f), 1f, 1f, 1f, 24f, 250f));
            }
            if (shaderProof && f == 1) game.renderer().setShaderProofMode();
            if (fixedCamera && f == 1) game.renderer().setCameraPosition(0f, 2f, 9f);
            if (capturePath != null && f == captureFrame) {
                game.renderer().captureNextFrame(capturePath);
            }
            if (capturePath != null && f == captureFrame + 2) {
                game.quit();
                return;
            }
            if (autoQuit && f > quitFrame) {
                game.quit();
                return;
            }
            if (Input.wasKeyPressed(Input.Key.ESCAPE)) { game.quit(); return; }
            if ((Input.wasKeyPressed(Input.Key.R) || (autoReload && f == 100))
                    && reloading.compareAndSet(false, true)) {
                Game.current().runAsync(() -> {
                    try {
                        Path file = Path.of(TEX);
                        if (!Files.exists(file)) file = Path.of(Assets.root(), TEX);
                        Files.setLastModifiedTime(file, FileTime.from(Instant.now()));
                    } catch (Exception e) {
                        Log.warn("M3_Floor: could not touch %s: %s", TEX, e);
                    }
                    Assets.reload(Assets.texture(TEX));
                    Log.info("M3_Floor: R re-decoded %s into the same atlas slot", TEX);
                    reloading.set(false);
                    return null;
                });
            }
            if (forceResize && f == 40) game.coreWindow().toggleFullscreen();
            if (forceF11 && f == 80) game.coreWindow().toggleFullscreen();
            if (forceMinimize && f == 60 && minimizeState[0] == 0) {
                game.coreWindow().minimize();
                minimizeState[0] = 1;
                Log.info("M3_Floor minimized at frame %d", f);
            }
            if (forceMinimize && f == 100 && minimizeState[0] == 1) {
                game.coreWindow().restore();
                minimizeState[0] = 2;
                Log.info("M3_Floor restored at frame %d", f);
            }
            if (cameraSweep) {
                if (f == 20) game.renderer().setCameraPosition(0f, 2f, 9f);
                if (f == 60) game.renderer().setCameraPosition(4f, 3f, 6f);
                if (f == 100) game.renderer().setCameraPosition(8f, 5f, 4f);
                if (f == 40 || f == 80 || f == 120) {
                    Log.info("M3_Floor camera %s: %s",
                            game.renderer().cameraPositionString(), FrameGpu.instance().stats());
                }
            }

            // Step 0.5: the world-space marker is recomputed from the published CameraState,
            // so it stays under the cursor even while WASD/middle-drag moves the camera.
            boolean onPlane = Input.mouseWorldPoint(0f, marker);
            boolean onBlock = Input.mouseBlock(12f, hit);
            if (!noMarker) {
                SpriteBatch.begin(null, null);
                SpriteBatch.setBlend(BlendMode.ALPHA);
                if (onPlane) {
                    SpriteBatch.drawBillboard(Assets.texture(TEX).region(0, 0, 64, 64),
                            marker.x, 0.03f, marker.z, 0.45f, 0.45f,
                            BillboardMode.FULL, 0, 1, 0, Color.rgb(0.3f, 1f, 1f));
                }
                SpriteBatch.end();
            }

            if (!noHud) {
                Canvas c = frame.canvas().reset();
            c.setFont(font).setFontSize(20f).setColor(Color.WHITE)
                    .drawString("M3a floor - voxels, worker meshing, mouse-world helpers", 24, 32);
            c.setColor(Color.rgb(0.75f, 0.82f, 0.9f))
                    .drawString("WASD / Space / Shift move camera  |  middle-drag looks  |  R reload  |  ESC exits", 24, 60);
            c.drawString("mouse plane  : " + (onPlane
                            ? String.format("%.2f, %.2f, %.2f", marker.x, marker.y, marker.z) : "off plane"),
                    24, 88);
            c.drawString("mouse block  : " + (onBlock
                            ? String.format("%d,%d,%d face=%d", hit.block.vx, hit.block.vy, hit.block.vz, hit.face)
                            : "none"), 24, 112);
            c.drawString(world.meshStats() + " | bytes/block " + String.format("%.1f", world.bytesPerPlacedBlock()), 24, 140);
            c.drawString(Time.frameMsStats(), 24, 164);
            c.drawString(FrameGpu.instance().stats(), 24, 188);
            c.drawString("camera " + game.renderer().cameraPositionString()
                    + " | minimized=" + game.coreWindow().isMinimized(), 24, 212);

            float mx = (float) Input.mouseX(), my = (float) Input.mouseY();
            c.setStroke(2f).setColor(Color.rgb(0.3f, 1f, 1f));
            c.drawLine(mx - 12f, my, mx + 12f, my);
            c.drawLine(mx, my - 12f, mx, my + 12f);
            }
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
                if (Files.exists(Path.of(candidate))) return candidate;
            } else if (Assets.exists(candidate)) return candidate;
        }
        return candidates[0];
    }
}
