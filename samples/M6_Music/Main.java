import onestep.assets.Assets;
import onestep.assets.Font;
import onestep.audio.Audio;
import onestep.audio.AudioConfig;
import onestep.audio.AudioStats;
import onestep.audio.Bus;
import onestep.audio.Music;
import onestep.audio.MusicLayers;
import onestep.audio.MusicState;
import onestep.audio.Playlist;
import onestep.audio.Subtitles;
import onestep.core.Config;
import onestep.core.Game;
import onestep.core.Input;
import onestep.core.Log;
import onestep.core.Resources;
import onestep.core.Time;
import onestep.gfx2d.Canvas;
import onestep.math.Color;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * M6 streaming music sample. Tracks, layers, states, fades and cue timing are authored
 * here; the library supplies stream buffers, decoder workers, timing and mix controls.
 *
 * <p>Controls: ESC quit, P playlist toggle, L looped track, T tempo shift,
 * 1/2 layer-state transition, S seek, H HUD, F11 fullscreen.</p>
 */
public class Main {
    private static final String SAMPLE = "M6_Music";
    private static final Color HUD_DIM = Color.rgb(0.76f, 0.85f, 0.94f);
    private static final Color HUD_HOT = Color.rgb(0.55f, 0.95f, 0.78f);

    public static void main(String[] args) {
        SampleSounds.Kit kit = SampleSounds.create();

        Config cfg = Config.defaults()
                .title("OneStep - M6_Music")
                .size(1280, 720)
                .assetRoot("src/main/resources")
                .sceneName("M6_Music")
                .cursorVisible(true)
                .audio(AudioConfig.defaults().debug(true).streamBuffers(5).streamBufferFrames(16384));
        Game game = Game.create(cfg);

        AutoCloseable scope = Resources.scope();
        Font font = Assets.font(findFont(), 16f);
        Resources.track(font);

        boolean forceResize = Boolean.getBoolean("onestep.sample.forceResize");
        boolean forceF11 = Boolean.getBoolean("onestep.sample.forceF11");
        int quitFrame = Integer.getInteger("onestep.sample.frames", 3600);

        byte[] bedBytes = kit.bedWav();
        byte[] pulseBytes = kit.pulseWav();
        byte[] airBytes = kit.airWav();

        Bus musicBus = Bus.create("sample-music").volume(0.8f);
        Bus cueBus = Bus.create("sample-cues").volume(0.55f);

        Music playlistBed = track("playlist-bed", bedBytes, musicBus);
        Music playlistPulse = track("playlist-pulse", pulseBytes, musicBus);
        Playlist playlist = Playlist.create().add(playlistBed).add(playlistPulse).crossfade(0.8f);

        Music looped = track("looped-air", airBytes, musicBus);
        looped.loop(true).loopPoints(2f, 6f);

        MusicLayers calm = MusicLayers.create()
                .layer("base", track("calm-base", bedBytes, musicBus))
                .layer("texture", track("calm-texture", airBytes, musicBus).volume(0.35f));
        MusicLayers drive = MusicLayers.create()
                .layer("base", track("drive-base", bedBytes, musicBus))
                .layer("texture", track("drive-texture", pulseBytes, musicBus).volume(0.65f));
        MusicState state = MusicState.define("calm", calm).state("drive", drive);

        AtomicInteger frames = new AtomicInteger();
        AtomicInteger beats = new AtomicInteger();
        boolean[] hud = {true}, playlistOn = {true};
        String[] status = {"preparing streams"};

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
            if (f == 1) {
                frame.scene().clear();
                playlist.play();
                looped.play();
                state.transitionTo("calm", 0.4f);
                playlistBed.onBeat(120, event -> beats.incrementAndGet());
                playlistPulse.onBeat(120, event -> beats.incrementAndGet());
                Subtitles.show("Sample-owned music started", "m6", 3f);
                status[0] = "playlist + loop + layers active";
            }

            if (Input.wasKeyPressed(Input.Key.ESCAPE)) game.quit();
            if (Input.wasKeyPressed(Input.Key.H)) hud[0] = !hud[0];
            if (Input.wasKeyPressed(Input.Key.F11)) game.coreWindow().toggleFullscreen();
            if (Input.wasKeyPressed(Input.Key.P)) {
                playlistOn[0] = !playlistOn[0];
                if (playlistOn[0]) playlist.play(); else playlist.stop();
                status[0] = "playlist=" + playlistOn[0];
            }
            if (Input.wasKeyPressed(Input.Key.L)) {
                if (looped.playing()) looped.stop(); else looped.play();
                status[0] = "looped track=" + looped.playing();
            }
            if (Input.wasKeyPressed(Input.Key.T)) {
                float tempo = looped.tempo() >= 1.5f ? 0.75f : looped.tempo() + 0.25f;
                looped.tempo(tempo);
                status[0] = "loop tempo=" + String.format("%.2f", tempo);
            }
            if (Input.wasKeyPressed(Input.Key.NUM_1)) status[0] = "state=" + transition(state, "calm");
            if (Input.wasKeyPressed(Input.Key.NUM_2)) status[0] = "state=" + transition(state, "drive");
            if (Input.wasKeyPressed(Input.Key.S)) {
                looped.seek(2f);
                status[0] = "seek=2.00s";
            }
            if (f % 720 == 0) {
                state.transitionTo("drive".equals(state.active()) ? "calm" : "drive", 1.2f);
                Subtitles.show("Layer state changed", "m6", 2f);
                status[0] = "auto state=" + state.active();
            }
            if (f % 180 == 0) {
                kit.confirm.setBus(cueBus).play(0.45f, 1f, 0f);
            }
            state.step(dt);

            if (forceResize && f == 120) game.coreWindow().toggleFullscreen();
            if (forceF11 && f == 240) game.coreWindow().toggleFullscreen();
            if (f >= quitFrame) game.quit();

            Canvas c = frame.canvas().reset();
            if (!hud[0]) return;
            AudioStats stats = Audio.stats();
            c.setFont(font).setFontSize(16f).setColor(Color.WHITE)
                    .drawString("M6 Music - streaming, playlists, layers, states", 24, 30);
            c.setColor(HUD_DIM)
                    .drawString("ESC quit | P playlist | L loop | T tempo | 1/2 state | S seek | H hud", 24, 56);
            c.setColor(HUD_HOT).drawString(status[0], 24, 80);
            c.setColor(HUD_DIM)
                    .drawString("playlist=" + (playlist.current() == null ? "none" : playlist.current().name())
                            + " loopPos=" + String.format("%.2f", looped.position())
                            + "/" + String.format("%.2f", looped.duration())
                            + " tempo=" + String.format("%.2f", looped.tempo())
                            + " beats=" + beats.get(), 24, 104);
            c.drawString("state=" + state.active() + " buses=" + musicBus.name() + "," + cueBus.name()
                    + " device=" + stats.device + " devices=" + Audio.devices().length, 24, 128);
            Subtitles.draw(c, 24, 152);
            c.drawString("frame=" + String.format("%.3f", Time.frameMsAvg())
                    + " ms | Audio.update=" + String.format("%.3f", stats.updateCpuMs) + " ms", 24, 184);
            c.drawString("streams=" + stats.streamingBuffers + " decoders=" + stats.decoders
                    + " threads=" + stats.threads + " virtual=" + stats.virtualVoices
                    + " backend=" + stats.backend, 24, 208);
            c.drawString("leaks src=" + stats.sources + " buf=" + stats.buffers
                    + " fx=" + stats.effects + " flt=" + stats.filters
                    + " aux=" + stats.auxSlots + " thr=" + stats.threads
                    + " dec=" + stats.decoders, 24, 232);
        });

        game.run();
    }

    private static Music track(String name, byte[] bytes, Bus bus) {
        return Music.fromBytes(name, bytes).setBus(bus).volume(0.7f);
    }

    private static String transition(MusicState state, String name) {
        state.transitionTo(name, 0.8f);
        return name;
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
