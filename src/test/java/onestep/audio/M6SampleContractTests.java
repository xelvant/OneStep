package onestep.audio;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Headless source-contract checks for the three M6 samples and their shared content. */
class M6SampleContractTests {

    private static String source(String relative) throws IOException {
        Path path = Path.of(relative);
        assertTrue(Files.isRegularFile(path), "missing sample source: " + path);
        return Files.readString(path, StandardCharsets.UTF_8);
    }

    private static void requireAll(String label, String source, String... tokens) {
        for (String token : tokens) {
            assertTrue(source.contains(token), label + " must reference '" + token + "'");
        }
    }

    @Test
    void soundLabCoversProceduralToolsBusesAndAnalysis() throws IOException {
        String src = source("samples/M6_SoundLab/Main.java");
        requireAll("M6_SoundLab", src,
                "AudioConfig", "debug(true)", "Sfx.generate", "Audio.playRandom",
                "Audio.reverse", "Audio.pitchShift", "Assets.sound", "Bus.create",
                "Effect.lowpass", "Effect.echo", "Audio.saveSnapshot", "Audio.applySnapshot",
                "Audio.spectrum", "Audio.waveform", "Audio.rms", "Audio.peak", "Audio.beatDetect",
                "forceResize", "forceF11", "quitFrame", "Time.frameMsAvg", "Audio.update CPU",
                "AL_ERRORS=0 LEAKS=0");
        assertFalse(src.contains("import onestep.internal."), "sample must use only public API");
    }

    @Test
    void spatialWorldCoversListenerSourcesHooksAndZones() throws IOException {
        String src = source("samples/M6_SpatialWorld/Main.java");
        requireAll("M6_SpatialWorld", src,
                "AudioListener", "AudioSource", "AudioOcclusion", "AudioReverbZone",
                "audio_listener", "Audio.occlusion", "Audio.reverbZone", "Audio.autoReverb",
                "Audio.surfaceSounds", "Audio.footstep", "BlockType.create", "World.create",
                "DistanceModel", "Audio.listenerFromCamera", "Audio.listenerVelocity",
                "forceResize", "forceF11", "quitFrame", "Time.frameMsAvg", "Audio.update CPU",
                "AL_ERRORS=0 LEAKS=0");
        assertFalse(src.contains("import onestep.internal."), "sample must use only public API");
    }

    @Test
    void musicCoversStreamingPlaylistLayersAndTiming() throws IOException {
        String src = source("samples/M6_Music/Main.java");
        requireAll("M6_Music", src,
                "Music.fromBytes", "Playlist.create", "crossfade", "MusicLayers.create",
                "MusicState.define", "transitionTo", "loopPoints", "onBeat", "Subtitles.show",
                "Subtitles.draw", "Audio.devices");
        // Device enumeration is shown in the HUD; setDevice is intentionally not invoked because
        // changing the OS device mid-sample is not a safe default.
        assertTrue(src.contains("stats.backend") || src.contains("stats.device"));
        requireAll("M6_Music", src,
                "forceResize", "forceF11", "quitFrame", "Time.frameMsAvg", "Audio.update CPU",
                "AL_ERRORS=0 LEAKS=0");
        assertFalse(src.contains("import onestep.internal."), "sample must use only public API");
    }

    @Test
    void sharedSampleContentIsGameOwnedAndPublicOnly() throws IOException {
        String src = source("samples/common/SampleSounds.java");
        requireAll("SampleSounds", src,
                "Synth.create", "Sfx.generate", "Sfx.mutate", "Sequence.create",
                "AudioIO.writeWav", "Audio.concat", "Audio.mix", "Audio.placeholderBeep");
        assertFalse(src.contains("import onestep.internal."), "sample content must use only public API");
        assertFalse(src.contains("Bus.music") && src.contains("Bus.sfx"),
                "sample content must not rely on built-in game buses");
    }

    @Test
    void gradleWiresAllThreeSamples() throws IOException {
        String src = source("build.gradle.kts");
        for (String token : List.of("samples/common", "samples/M6_SoundLab",
                "samples/M6_SpatialWorld", "samples/M6_Music",
                "runM6SoundLab", "runM6SpatialWorld", "runM6Music")) {
            assertTrue(src.contains(token), "build.gradle.kts must contain " + token);
        }
    }
}
