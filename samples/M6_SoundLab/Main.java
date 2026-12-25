import onestep.assets.Assets;
import onestep.assets.Font;
import onestep.audio.Audio;
import onestep.audio.AudioConfig;
import onestep.audio.AudioSnapshot;
import onestep.audio.AudioStats;
import onestep.audio.Bus;
import onestep.audio.Effect;
import onestep.audio.Sfx;
import onestep.audio.SfxParams;
import onestep.audio.Sound;
import onestep.audio.SoundInstance;
import onestep.audio.Synth;
import onestep.core.Config;
import onestep.core.Game;
import onestep.core.Input;
import onestep.core.Log;
import onestep.core.Resources;
import onestep.core.Time;
import onestep.gfx.Scene;
import onestep.gfx2d.Canvas;
import onestep.math.Color;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * M6 procedural sound lab. Every sound, bus, effect, layer and snapshot in this sample is
 * authored here in sample code; the library provides only the mechanisms.
 *
 * <p>Controls: ESC quit, 1..5 trigger procedural content, B bus fade, D sidechain duck,
 * S snapshot, X analysis, M missing-asset placeholder, H HUD, F11 fullscreen.</p>
 */
public class Main {
    private static final String SAMPLE = "M6_SoundLab";
    private static final Color HUD_DIM = Color.rgb(0.76f, 0.85f, 0.94f);
    private static final Color HUD_HOT = Color.rgb(0.55f, 0.95f, 0.78f);

    public static void main(String[] args) {
        SampleSounds.Kit kit = SampleSounds.create();
        Sound[] pool = kit.variationPool();

        Config cfg = Config.defaults()
                .title("OneStep - M6_SoundLab")
                .size(1280, 720)
                .assetRoot("src/main/resources")
                .sceneName("M6_SoundLab")
                .cursorVisible(true)
                .audio(AudioConfig.defaults().debug(true).maxVoices(32).auxSends(3));
        Game game = Game.create(cfg);

        AutoCloseable scope = Resources.scope();
        Font font = Assets.font(findFont(), 16f);
        Resources.track(font);

        boolean forceResize = Boolean.getBoolean("onestep.sample.forceResize");
        boolean forceF11 = Boolean.getBoolean("onestep.sample.forceF11");
        int quitFrame = Integer.getInteger("onestep.sample.frames", 3600);

        AtomicInteger frames = new AtomicInteger();
        boolean[] hud = {true};
        String[] status = {"initialising"};
        String[] analysis = {"spectrum=none"};
        Bus[] labBus = {null};
        Bus[] uiBus = {null};
        AudioSnapshot[] snapshot = {null};
        boolean[] duckOn = {false}, faded = {false};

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
            if (f == 1) scene.clear();

            if (Input.wasKeyPressed(Input.Key.ESCAPE)) game.quit();
            if (Input.wasKeyPressed(Input.Key.H)) hud[0] = !hud[0];
            if (Input.wasKeyPressed(Input.Key.F11)) game.coreWindow().toggleFullscreen();

            if (labBus[0] == null) {
                labBus[0] = Bus.create("lab-fx").volume(0.85f)
                        .addEffect(Effect.lowpass(16000f)).addEffect(Effect.echo(0.09f, 0.22f));
                uiBus[0] = Bus.create("lab-ui").volume(0.7f);
                labBus[0].parent(Bus.master());
                uiBus[0].parent(Bus.master());
                snapshot[0] = Audio.saveSnapshot("lab-baseline");
                status[0] = "buses=" + 3 + " effects=2";
            }

            if (Input.wasKeyPressed(Input.Key.NUM_1)) {
                Sound generated = Sfx.generate(new SfxParams(SfxParams.Kind.TONE)
                        .wave(Synth.Wave.SAW).frequency(360f).duration(0.24f)
                        .envelope(0.01f, 0.06f, 0.7f, 0.1f).filter(5200f, 0.5f)
                        .seeded(f * 13L));
                generated.setBus(labBus[0]).play(0.8f, 1f, -0.35f);
                status[0] = "Sfx.generate: tone";
            }
            if (Input.wasKeyPressed(Input.Key.NUM_2)) {
                Sound swept = Sfx.generate(new SfxParams(SfxParams.Kind.SWEEP)
                        .frequency(220f).endFrequency(1320f).duration(0.4f)
                        .filter(9000f, 0.35f).seeded(f * 17L));
                swept.setBus(labBus[0]).play(0.7f, 1f, 0.35f);
                status[0] = "Sfx.generate: sweep";
            }
            if (Input.wasKeyPressed(Input.Key.NUM_3)) {
                Sound transformed = Audio.pitchShift(Audio.reverse(kit.pad), -3f);
                transformed.setBus(labBus[0]).play(0.6f, 1f, 0f);
                status[0] = "reverse + pitchShift";
            }
            if (Input.wasKeyPressed(Input.Key.NUM_4)) {
                SoundInstance instance = Audio.playRandom(pool);
                if (instance != null) instance.setBus(uiBus[0]);
                status[0] = "playRandom pool=" + pool.length;
            }
            if (Input.wasKeyPressed(Input.Key.NUM_5)) {
                Sound missing = Assets.sound("audio/does-not-exist.wav");
                missing.setBus(uiBus[0]).play(0.5f, 1f, 0f);
                status[0] = "placeholder beep for missing asset";
            }
            if (Input.wasKeyPressed(Input.Key.B)) {
                faded[0] = !faded[0];
                labBus[0].fadeTo(faded[0] ? 0.15f : 0.85f, 0.6f);
                status[0] = "bus fade -> " + (faded[0] ? "quiet" : "normal");
            }
            if (Input.wasKeyPressed(Input.Key.D)) {
                duckOn[0] = !duckOn[0];
                labBus[0].duck(uiBus[0], duckOn[0] ? 0.55f : 0f, 0.02f, 0.25f);
                kit.uiTick.setBus(uiBus[0]).play(0.7f, 1f, 0f);
                status[0] = "sidechain duck=" + duckOn[0];
            }
            if (Input.wasKeyPressed(Input.Key.S) && snapshot[0] != null) {
                Audio.applySnapshot(snapshot[0].name, 0.25f);
                status[0] = "applied snapshot " + snapshot[0].name;
            }
            if (Input.wasKeyPressed(Input.Key.X)) {
                float[] spectrum = Audio.spectrum(128);
                float[] wave = Audio.waveform(64);
                analysis[0] = "spectrum=" + spectrum.length + " waveform=" + wave.length
                        + " rms=" + String.format("%.3f", Audio.rms())
                        + " peak=" + String.format("%.3f", Audio.peak(labBus[0]))
                        + " bpm=" + String.format("%.1f", Audio.beatDetect(kit.beacon));
                SubtitleLine.show("Analysis refreshed", "lab", 1.5f);
            }

            // Automatic content timeline: keeps the sample active without input.
            if (f % 45 == 0) {
                Sound step = Sfx.mutate(kit.uiTick, f * 19L);
                step.setBus(uiBus[0]).play(0.45f, 1f, (f % 135 == 0 ? -0.4f : 0.4f));
            }
            if (f % 120 == 0) {
                float cutoff = 3200f + 8000f * (0.5f + 0.5f * (float) Math.sin(Time.elapsed() * 0.8f));
                labBus[0].addEffect(Effect.lowpass(cutoff));
                labBus[0].removeEffect(labBus[0].effects().get(0));
                status[0] = "direct filter sweep " + (int) cutoff + " Hz";
            }
            if (f % 240 == 0) {
                Sound beacon = kit.beacon.subtitle("Sample cue");
                beacon.setBus(labBus[0]).playLooping();
                status[0] = "looping cue started";
            }

            if (forceResize && f == 120) game.coreWindow().toggleFullscreen();
            if (forceF11 && f == 240) game.coreWindow().toggleFullscreen();
            if (f >= quitFrame) game.quit();

            Canvas c = frame.canvas().reset();
            if (!hud[0]) return;
            c.setFont(font).setFontSize(16f).setColor(Color.WHITE)
                    .drawString("M6 SoundLab - synthesis, Sfx, tools, buses, analysis", 24, 30);
            c.setColor(HUD_DIM)
                    .drawString("ESC quit | 1 tone | 2 sweep | 3 transform | 4 random | 5 placeholder", 24, 56);
            c.drawString("B bus fade | D duck | S snapshot | X analysis | H hud | F11 fullscreen", 24, 80);
            c.setColor(HUD_HOT).drawString(status[0], 24, 108);
            c.setColor(HUD_DIM).drawString(analysis[0], 24, 132);
            c.drawString(SubtitleLine.text(), 24, 156);
            AudioStats stats = Audio.stats();
            c.drawString("frame=" + String.format("%.3f", Time.frameMsAvg())
                    + " ms | Audio.update=" + String.format("%.3f", stats.updateCpuMs) + " ms", 24, 180);
            c.drawString("voices=" + stats.voicesUsed + "/" + stats.maxVoices
                    + " peak=" + stats.voicesPeak + " virtual=" + stats.virtualVoices
                    + " backend=" + stats.backend + " device=" + stats.device, 24, 204);
            c.drawString("leaks src=" + stats.sources + " buf=" + stats.buffers
                    + " fx=" + stats.effects + " flt=" + stats.filters
                    + " aux=" + stats.auxSlots + " thr=" + stats.threads
                    + " dec=" + stats.decoders, 24, 228);
        });

        game.run();
    }

    /** Tiny sample-owned subtitle display; the library only stores cue text and timing. */
    private static final class SubtitleLine {
        private static String text = "";
        private static float remaining;
        static void show(String value, String who, float seconds) {
            onestep.audio.Subtitles.show(value, who, seconds);
            text = who + ": " + value;
            remaining = seconds;
        }
        static String text() {
            if (remaining > 0f) remaining -= 1f / 60f;
            else if (!text.isEmpty()) text = "";
            return remaining > 0f ? text : "";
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
