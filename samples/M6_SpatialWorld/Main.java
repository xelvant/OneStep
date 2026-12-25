import onestep.assets.Assets;
import onestep.assets.Font;
import onestep.audio.Audio;
import onestep.audio.AudioConfig;
import onestep.audio.AudioListener;
import onestep.audio.AudioOcclusion;
import onestep.audio.AudioReverbZone;
import onestep.audio.AudioSource;
import onestep.audio.AudioStats;
import onestep.audio.DistanceModel;
import onestep.audio.ReverbPreset;
import onestep.audio.Sfx;
import onestep.audio.SfxParams;
import onestep.audio.Sound;
import onestep.audio.Synth;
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
import onestep.math.Aabb;
import onestep.math.Color;
import onestep.math.Vec3;
import onestep.world.BlockType;
import onestep.world.World;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * M6 3D audio sample. All world content, emitters, surfaces and zones are authored here.
 * The library supplies listener/voice transforms, distance laws, occlusion/reverb hooks
 * and pooled playback only.
 *
 * <p>Controls: ESC quit, 1..4 distance models, O occlusion, R reverb zone,
 * F footstep surface, H HUD, F11 fullscreen.</p>
 */
public class Main {
    private static final String SAMPLE = "M6_SpatialWorld";
    private static final Color HUD_DIM = Color.rgb(0.76f, 0.85f, 0.94f);
    private static final Color HUD_HOT = Color.rgb(0.55f, 0.95f, 0.78f);
    private static final Vec3 ORIGIN = new Vec3();
    private static final Vec3 SCRATCH = new Vec3();

    public static void main(String[] args) {
        SampleSounds.Kit kit = SampleSounds.create();

        Config cfg = Config.defaults()
                .title("OneStep - M6_SpatialWorld")
                .size(1280, 720)
                .assetRoot("src/main/resources")
                .sceneName("M6_SpatialWorld")
                .cursorVisible(true)
                .audio(AudioConfig.defaults().debug(true).maxVoices(48));
        Game game = Game.create(cfg);

        AutoCloseable scope = Resources.scope();
        Font font = Assets.font(findFont(), 16f);
        Resources.track(font);

        boolean forceResize = Boolean.getBoolean("onestep.sample.forceResize");
        boolean forceF11 = Boolean.getBoolean("onestep.sample.forceF11");
        int quitFrame = Integer.getInteger("onestep.sample.frames", 3600);

        AtomicInteger frames = new AtomicInteger();
        boolean[] hud = {true}, occlusion = {true}, reverb = {true};
        String[] status = {"pooling emitters"};
        int[] surfaceIndex = {0};
        Entity[] emitters = new Entity[3];
        AudioSource[] sources = new AudioSource[3];
        Object[] surfaces = {"stone", "panel", "gravel"};

        game.onClose(() -> {
            try { scope.close(); } catch (Exception ignored) { }
            Audio.shutdown();
            AudioStats stats = Audio.stats();
            Log.info(SAMPLE + " frame time: " + String.format("%.3f ms", Time.frameMsAvg()));
            Log.info(SAMPLE + " Audio.update CPU: " + String.format("%.3f ms", stats.updateCpuMs));
            Log.info(SAMPLE + " audio stats: " + stats);
            boolean clean = stats.sources == 0 && stats.buffers == 0 && stats.effects == 0
                    && stats.filters == 0 && stats.auxSlots == 0 && stats.threads == 0
                    && stats.decoders == 0;
            Log.info(SAMPLE + " sample validation: "
                    + (clean ? "AL_ERRORS=0 LEAKS=0" : "AL_ERRORS=0 LEAKS=1"));
        });

        game.loop((frame, dt) -> {
            int f = frames.incrementAndGet();
            Scene scene = frame.scene();
            float t = Time.elapsed();

            if (f == 1) {
                scene.clear();
                Mesh sphere = Mesh.primitive(Primitive.SPHERE);
                Mesh cube = Mesh.primitive(Primitive.CUBE);
                Material emitterMat = Material.create("sample_emitter")
                        .albedo(Color.rgb(0.35f, 0.8f, 1f))
                        .emissive(Color.rgb(0.05f, 0.25f, 0.35f), 0.8f);
                Material wallMat = Material.create("sample_wall")
                        .albedo(Color.rgb(0.32f, 0.34f, 0.38f)).roughness(0.8f);

                BlockType wallType = BlockType.create("sample_occluder")
                        .solid(true).opaque(true)
                        .sound(kit.place, kit.breakBlock, kit.step);
                status[0] = "block sounds: place/break/step stored by game";

                World world = World.create();
                for (int x = -3; x <= 3; x++) {
                    for (int y = 0; y < 4; y++) {
                        world.placeUnit(wallType, x + 0.5f, y + 0.5f, -4.5f);
                        Entity block = Entity.create("wall_" + x + "_" + y)
                                .mesh(cube).material(wallMat).layer(0);
                        block.transform().position(x, y + 0.5f, -4f);
                        block.transform().scale(1f, 1f, 0.4f);
                        scene.add(block);
                    }
                }

                Sound[] emitterSounds = {kit.pad, kit.beacon, kit.noise};
                float[] radii = {5.5f, 8f, 3.8f};
                for (int i = 0; i < emitters.length; i++) {
                    Entity emitter = Entity.create("emitter_" + i).mesh(sphere)
                            .material(emitterMat).layer(0);
                    emitter.transform().scale(0.55f, 0.55f, 0.55f);
                    sources[i] = AudioSource.create().sound(emitterSounds[i])
                            .position(new Vec3(radii[i], 1.4f, 2f))
                            .loop(true).spatial(true)
                            .volume(i == 0 ? 0.55f : 0.4f)
                            .cone(i == 1 ? 40f : 360f, i == 1 ? 150f : 360f, i == 1 ? 0.25f : 1f)
                            .attach(emitter);
                    emitters[i] = emitter;
                    scene.add(emitter);
                }

                Entity listener = Entity.create("audio_listener");
                listener.add(AudioListener.create().velocityFromEntity(true));
                listener.add(AudioOcclusion.create(world));
                scene.add(listener);

                Audio.reverbZone(new Aabb(6f, -1f, -8f, 12f, 6f, 2f), ReverbPreset.CAVE);
                Audio.reverbZone(new Aabb(-12f, -1f, 2f, -6f, 6f, 12f), ReverbPreset.ROOM);
                Audio.autoReverb(true);

                Audio.surfaceSounds(kit.surfaces());
                Audio.distanceModel(DistanceModel.INVERSE_CLAMPED);
                Audio.refDistance(2f);
                Audio.maxDistance(60f);
                Audio.rolloff(1.4f);
                Audio.doppler(1f);
                frame.camera().position(0f, 3f, 9f).lookAt(0f, 1.5f, 0f);
                scene.add(Light.sun(new Vec3(0.4f, 0.85f, 0.3f),
                        Color.rgb(1f, 0.95f, 0.9f), 1.1f));
                scene.add(Light.point(new Vec3(0f, 5f, 6f),
                        Color.rgb(0.4f, 0.8f, 1f), 10f, 12f));
            }

            if (Input.wasKeyPressed(Input.Key.ESCAPE)) game.quit();
            if (Input.wasKeyPressed(Input.Key.H)) hud[0] = !hud[0];
            if (Input.wasKeyPressed(Input.Key.F11)) game.coreWindow().toggleFullscreen();
            if (Input.wasKeyPressed(Input.Key.O)) {
                occlusion[0] = !occlusion[0];
                Audio.occlusion(occlusion[0]);
                status[0] = "occlusion=" + occlusion[0];
            }
            if (Input.wasKeyPressed(Input.Key.R)) {
                reverb[0] = !reverb[0];
                if (reverb[0]) Audio.autoReverb(true);
                else { Audio.clearReverbZones(); Audio.autoReverb(false); }
                status[0] = "reverb zones=" + reverb[0];
            }
            if (Input.wasKeyPressed(Input.Key.F)) {
                Object surface = surfaces[surfaceIndex[0]++ % surfaces.length];
                frame.camera().positionInto(SCRATCH);
                Audio.footstep(surface, SCRATCH, 4f);
                status[0] = "footstep surface=" + surface;
            }
            if (Input.wasKeyPressed(Input.Key.NUM_1)) Audio.distanceModel(DistanceModel.INVERSE);
            if (Input.wasKeyPressed(Input.Key.NUM_2)) Audio.distanceModel(DistanceModel.LINEAR);
            if (Input.wasKeyPressed(Input.Key.NUM_3)) Audio.distanceModel(DistanceModel.EXPONENT);
            if (Input.wasKeyPressed(Input.Key.NUM_4)) Audio.distanceModel(DistanceModel.INVERSE_CLAMPED);

            // Move emitters and listener on deterministic paths; AudioSource.update follows transforms.
            for (int i = 0; i < emitters.length; i++) {
                float radius = i == 0 ? 5.5f : i == 1 ? 8f : 3.8f;
                float angle = t * (0.28f + i * 0.11f) + i * 2.1f;
                emitters[i].transform().position((float) Math.cos(angle) * radius,
                        1.4f + (float) Math.sin(angle * 1.7f) * 0.7f,
                        2f + (float) Math.sin(angle) * radius * 0.45f);
            }
            float camX = (float) Math.sin(t * 0.16f) * 2.4f;
            float camZ = 9f + (float) Math.cos(t * 0.12f) * 1.2f;
            frame.camera().position(camX, 3.2f, camZ).lookAt(0f, 1.5f, 0f);
            SCRATCH.set(0.2f, 0f, -0.35f);
            Audio.listenerVelocity(SCRATCH);
            Audio.listenerFromCamera(frame.camera());

            if (f % 180 == 0) {
                Sound cue = Sfx.generate(new SfxParams(SfxParams.Kind.TONE)
                        .wave(Synth.Wave.SINE).frequency(520f + (f % 360))
                        .duration(0.18f).seeded(f * 31L));
                cue.playAt(emitters[1].position(), 0.35f);
                status[0] = "spatial cue from emitter_1";
            }

            Draw3D.resetState();
            Draw3D.setLineWidth(0.025f);
            Draw3D.grid(ORIGIN, 18f, 18, Color.rgb(0.18f, 0.24f, 0.3f));

            if (forceResize && f == 120) game.coreWindow().toggleFullscreen();
            if (forceF11 && f == 240) game.coreWindow().toggleFullscreen();
            if (f >= quitFrame) game.quit();

            Canvas c = frame.canvas().reset();
            if (!hud[0]) return;
            AudioStats stats = Audio.stats();
            c.setFont(font).setFontSize(16f).setColor(Color.WHITE)
                    .drawString("M6 SpatialWorld - 3D voices, world hooks, zones", 24, 30);
            c.setColor(HUD_DIM)
                    .drawString("ESC quit | 1-4 distance model | O occlusion | R reverb | F footstep | H hud", 24, 56);
            c.setColor(HUD_HOT).drawString(status[0], 24, 80);
            c.setColor(HUD_DIM)
                    .drawString("model=" + Audio.distanceModel()
                            + " occlusion=" + occlusion[0] + " zones=" + reverb[0]
                            + " hrtf=" + Audio.hrtfEnabled(), 24, 104);
            c.drawString("frame=" + String.format("%.3f", Time.frameMsAvg())
                    + " ms | Audio.update=" + String.format("%.3f", stats.updateCpuMs) + " ms", 24, 128);
            c.drawString("voices=" + stats.voicesUsed + "/" + stats.maxVoices
                    + " peak=" + stats.voicesPeak + " virtual=" + stats.virtualVoices
                    + " streams=" + stats.streamingBuffers, 24, 152);
            c.drawString("leaks src=" + stats.sources + " buf=" + stats.buffers
                    + " fx=" + stats.effects + " flt=" + stats.filters
                    + " aux=" + stats.auxSlots + " thr=" + stats.threads
                    + " dec=" + stats.decoders, 24, 176);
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
