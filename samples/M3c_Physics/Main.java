import onestep.assets.Assets;
import onestep.assets.Font;
import onestep.assets.Texture;
import onestep.core.Config;
import onestep.core.Game;
import onestep.core.Input;
import onestep.core.Log;
import onestep.core.Resources;
import onestep.core.Time;
import onestep.gfx.Debug;
import onestep.gfx2d.Canvas;
import onestep.internal.gpu.FrameGpu;
import onestep.math.Color;
import onestep.math.Vec2;
import onestep.math.Vec3;
import onestep.physics.Body;
import onestep.physics.CharacterController;
import onestep.physics.Collider;
import onestep.physics.Joint;
import onestep.physics.JointType;
import onestep.physics.Physics;
import onestep.world.BlockType;
import onestep.world.Grid;
import onestep.world.World;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

/** M3c physics sample: fixed-step bodies, joints, triggers, platform carry and controller. */
public class Main {
    private static final Texture BRICKS = Assets.texture("tiles/bricks/diffuse.png");
    private static final BlockType FLOOR = BlockType.create("m3c_physics_floor")
            .texture(BRICKS).register();

    public static void main(String[] args) {
        Config cfg = Config.defaults()
                .title("OneStep M3c - Physics")
                .size(1280, 720)
                .assetRoot("src/main/resources")
                .uploadBudgetMB(8);
        Game game = Game.create(cfg);

        AutoCloseable scope = Resources.scope();
        Font font = Assets.font(findFont(), 18f);
        Resources.track(font);
        Debug.showLights(true);
        Debug.overlay(true);
        Debug.category("m3c.physics").enabled(true);

        World world = World.create(24 * Grid.VOXELS_PER_UNIT, 8 * Grid.VOXELS_PER_UNIT,
                24 * Grid.VOXELS_PER_UNIT);
        world.fillFloor(FLOOR, 0, 0, 20 * 64, 20 * 64, 0);

        Physics.clear();
        Physics.gravity(0f, -9.81f, 0f);
        Physics.fixedStep(1f / 60f);
        Physics.maxSubSteps(5);
        Physics.solverIterations(4);
        Physics.collideWorld(true);
        Physics.debugDraw(true);
        Physics.layers("prop", "sensor")
                .collide("player", "world")
                .collide("player", "prop")
                .collide("prop", "world")
                .collide("sensor", "player")
                .collide("sensor", "prop");

        Body platform = Body.create(Collider.box(3f, 0.4f, 3f))
                .kinematic().layer("world").position(4f, 2f, 4f);
        Body rider = Body.create(Collider.box(0.8f, 0.8f, 0.8f))
                .dynamic().mass(1f).friction(0.9f).restitution(0f)
                .layer("player").mask("world", "prop")
                .position(4f, 3f, 4f);

        Body jointA = Body.create(Collider.box(0.7f, 0.7f, 0.7f))
                .dynamic().mass(1f).restitution(0.1f)
                .layer("prop").mask("world", "prop")
                .position(10f, 3f, 4f);
        Body jointB = Body.create(Collider.box(0.7f, 0.7f, 0.7f))
                .dynamic().mass(1f).restitution(0.1f)
                .layer("prop").mask("world", "prop")
                .position(12f, 3f, 4f);
        Joint.create(jointA, jointB, JointType.DISTANCE).length(2f).stiffness(80f).damping(8f);

        int[] triggerHits = {0};
        Body sensor = Body.create(Collider.box(2f, 2f, 2f).trigger(true))
                .staticBody().layer("sensor").position(16f, 1.5f, 4f)
                .onTriggerEnter(other -> triggerHits[0]++);
        Body visitor = Body.create(Collider.sphere(0.4f))
                .dynamic().mass(1f).restitution(0.2f)
                .layer("prop").mask("world", "sensor", "prop")
                .position(13f, 3f, 4f).velocity(2.5f, 0f, 0f);

        Body compound = Body.create(Collider.compound(
                Collider.box(1.2f, 0.3f, 1.2f),
                Collider.box(0.3f, 1f, 0.3f).at(0f, 0.6f, 0f)))
                .dynamic().mass(2f).layer("prop").mask("world", "prop")
                .position(5f, 4f, 14f);

        CharacterController controller = CharacterController.create(Collider.capsule(0.35f, 1.6f))
                .speed(4f).acceleration(40f).stepHeight(0.45f).gravity(18f)
                .platformCarry(true);
        controller.setPosition(9f, 3f, 14f);
        Vec2 moveInput = new Vec2();

        Vec3 platformLabel = new Vec3(4f, 3.2f, 4f);
        Vec3 controllerLabel = new Vec3(9f, 3.2f, 14f);
        AtomicInteger frames = new AtomicInteger();
        boolean autoQuit = Boolean.getBoolean("onestep.sample.autoquit");
        boolean forceResize = Boolean.getBoolean("onestep.sample.forceResize");
        boolean forceF11 = Boolean.getBoolean("onestep.sample.forceF11");
        boolean noHud = Boolean.getBoolean("onestep.sample.noHud");
        int quitFrame = Integer.getInteger("onestep.sample.frames", 170);
        String capturePath = System.getProperty("onestep.sample.capturePath");
        int captureFrame = Integer.getInteger("onestep.sample.captureFrame", 80);

        game.onClose(() -> {
            try { scope.close(); } catch (Exception ignored) { }
            Physics.clear();
            world.shutdownMesher();
        });

        game.loop((frame, dt) -> {
            int f = frames.incrementAndGet();

            if (f == 60) platform.velocity(1.2f, 0f, 0f);
            if (f == 120) platform.velocity(0f, 0f, 0f);
            if (f == 90) controller.jump();

            float sweep = Time.elapsed() * 0.8f;
            moveInput.set((float) Math.cos(sweep) * 0.45f, (float) Math.sin(sweep) * 0.45f);
            controller.move(moveInput, dt);
            Physics.step(dt);

            Debug.begin("m3c.physics");
            Debug.sphere(controller.position(), 0.35f, Color.rgb(1f, 0.85f, 0.3f));
            Debug.light(platformLabel, Color.rgb(0.35f, 0.75f, 1f), 0.35f);
            Debug.light(controllerLabel, Color.rgb(1f, 0.65f, 0.25f), 0.3f);
            Debug.graph("bodies", Physics.bodyCount());
            Debug.end("m3c.physics");

            if (capturePath != null && f == captureFrame) game.renderer().captureNextFrame(capturePath);
            if (forceResize && f == 40) game.coreWindow().toggleFullscreen();
            if (forceF11 && f == 80) game.coreWindow().toggleFullscreen();
            if (f == quitFrame) {
                Log.info("M3c_Physics metrics frame=%d bodies=%d joints=%d triggers=%d | %s | %s | %s",
                        f, Physics.bodyCount(), Physics.joints().size(), triggerHits[0],
                        Time.frameMsStats(), Debug.stats(), FrameGpu.instance().stats());
            }
            if (autoQuit && f > quitFrame) { game.quit(); return; }
            if (Input.wasKeyPressed(Input.Key.ESCAPE)) { game.quit(); return; }

            Canvas c = frame.canvas().reset();
            if (noHud) return;
            c.setFont(font).setFontSize(18f).setColor(Color.WHITE)
                    .drawString("M3c physics - fixed step, joints, triggers, carry, controller", 24, 30);
            c.setColor(Color.rgb(0.75f, 0.82f, 0.9f))
                    .drawString("ESC exit | bodies=" + Physics.bodyCount()
                            + " joints=" + Physics.joints().size() + " triggers=" + triggerHits[0], 24, 56);
            c.drawString(Time.frameMsStats(), 24, 82);
            c.drawString(world.meshStats(), 24, 106);
        });

        game.run();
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
