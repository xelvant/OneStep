package onestep.audio;

import onestep.assets.Assets;
import onestep.gfx.Entity;
import onestep.gfx.Scene;
import onestep.internal.audio.AudioEngine;
import onestep.internal.audio.AudioMath;
import onestep.internal.audio.Mp3Decoder;
import onestep.internal.audio.StreamHandle;
import onestep.math.Vec3;
import onestep.world.BlockType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Headless M6 audio tests. All tests use the Null backend and a manual clock. */
class M6AudioTests {

    private static Sound beep(float seconds, float hz) {
        return Synth.create().wave(Synth.Wave.SINE).frequency(hz).sampleRate(22050).render(seconds);
    }

    private static Sound stereo(float seconds, float hz) {
        Sound mono = beep(seconds, hz);
        float[] both = new float[mono.pcm.samples.length * 2];
        for (int i = 0; i < mono.frames(); i++) {
            both[i * 2] = mono.pcm.samples[i];
            both[i * 2 + 1] = mono.pcm.samples[i];
        }
        return Sound.fromPcm("stereo", both, 2, mono.sampleRate());
    }

    private static byte[] wav(Sound sound) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertDoesNotThrow(() -> AudioIO.writeWav(sound, out));
        return out.toByteArray();
    }

    @BeforeEach
    void setUp() {
        Audio.initNull(AudioConfig.defaults().debug(true));
        Audio.engine().setManual(true);
    }

    @AfterEach
    void tearDown() {
        Audio.shutdown();
    }

    @Test
    void decodersRoundTripWavAndRejectCorruption() {
        Sound source = beep(0.1f, 440f);
        Sound decoded = AudioIO.read(wav(source), "tone.wav");
        assertEquals(source.sampleRate(), decoded.sampleRate());
        assertEquals(source.channels(), decoded.channels());
        assertTrue(Math.abs(decoded.duration() - source.duration()) < 0.01f);
        assertTrue(AudioIO.info(wav(source), "tone.wav").contains("PCM"));
        assertThrows(IllegalArgumentException.class, () -> AudioIO.read(new byte[]{1, 2, 3, 4}, "bad"));
        assertThrows(RuntimeException.class, () -> AudioIO.read(
                "RIFF____WAVEfmt bad".getBytes(StandardCharsets.US_ASCII), "bad.wav"));
    }

    @Test
    void mp3DecodesStreamsAndSeeks() throws Exception {
        byte[] mp3 = Files.readAllBytes(Path.of("src", "test", "resources", "audio", "test-tone.mp3"));
        assertTrue(Mp3Decoder.isMp3(mp3));
        assertTrue(AudioIO.supported().contains("mp3 (read)"));

        Sound decoded = AudioIO.read(mp3, "test-tone.mp3");
        assertEquals(1, decoded.channels());
        assertEquals(44100, decoded.sampleRate());
        assertTrue(decoded.duration() > 0.4f && decoded.duration() < 0.6f,
                "unexpected MP3 duration " + decoded.duration());
        assertTrue(AudioIO.info(mp3, "test-tone.mp3").startsWith("MPEG"));

        Music music = Music.fromBytes("mp3-stream", mp3).offsetMillis(100);
        music.play();
        StreamHandle handle = music.handle();
        assertNotNull(handle);
        long deadline = System.nanoTime() + 3_000_000_000L;
        while (handle.decoder == null && System.nanoTime() < deadline) Thread.sleep(5);
        assertNotNull(handle.decoder, "MP3 decoder worker must initialise the stream");
        Audio.update(0.016f);
        assertEquals(0.1f, music.position(), 0.01f);
        assertTrue(music.duration() > 0.4f && music.duration() < 0.6f);
        Audio.offsetMillis(music, 100);
        assertEquals(0.2f, music.position(), 0.01f);
        music.stop();
    }

    @Test
    void assetsLoadMp3ThroughPublicHooks() throws Exception {
        Assets.clearAudioCache();
        try {
            Sound sound = Assets.sound("audio/test-tone.mp3");
            long deadline = System.nanoTime() + 3_000_000_000L;
            while (sound.sampleRate() != 44100 && System.nanoTime() < deadline) Thread.sleep(5);
            assertEquals(1, sound.channels());
            assertEquals(44100, sound.sampleRate());
            assertTrue(sound.duration() > 0.4f && sound.duration() < 0.6f);

            Music music = Assets.music("audio/test-tone.mp3");
            assertTrue(Mp3Decoder.isMp3(music.bytes()),
                    "Assets.music must contain real bytes immediately");

            music.play();
            StreamHandle handle = music.handle();
            assertNotNull(handle);
            deadline = System.nanoTime() + 3_000_000_000L;
            while (handle.decoder == null && System.nanoTime() < deadline) Thread.sleep(5);
            assertNotNull(handle.decoder, "Assets.music MP3 decoder must open");
            assertTrue(music.duration() > 0.4f && music.duration() < 0.6f);
            music.stop();

            Assets.clearAudioCache();
            Music asyncMusic = Assets.musicAsync("audio/test-tone.mp3");
            deadline = System.nanoTime() + 3_000_000_000L;
            while (!Mp3Decoder.isMp3(asyncMusic.bytes()) && System.nanoTime() < deadline) Thread.sleep(5);
            assertTrue(Mp3Decoder.isMp3(asyncMusic.bytes()),
                    "Assets.musicAsync must deliver real bytes on a worker");
        } finally {
            Assets.clearAudioCache();
        }
    }

    @Test
    void musicInitCreatesFileNamedBusOnPlay() throws Exception {
        byte[] mp3 = Files.readAllBytes(Path.of("src", "test", "resources", "audio", "test-tone.mp3"));
        Music song = Music.fromBytes("audio/tracks/my-song.mp3", mp3).init();
        assertSame(Bus.master(), song.bus(), "init must be safe before playback");

        song.play();
        try {
            assertNotSame(Bus.master(), song.bus());
            assertEquals("my-song.mp3", song.bus().name());
            Bus autoBus = song.bus();
            song.stop();
            song.init();
            song.play();
            assertSame(autoBus, song.bus(), "init must not create duplicate buses");
        } finally {
            song.stop();
        }

        Bus custom = Bus.create("custom-music");
        Music explicit = Music.fromBytes("audio/other.mp3", mp3).init().setBus(custom);
        explicit.play();
        try {
            assertSame(custom, explicit.bus(), "an explicit bus must win over init");
        } finally {
            explicit.stop();
        }
    }

    @Test
    void offsetsDelaySoundsAndMoveStreamsAndVoices() {
        Sound tone = beep(0.1f, 440f);
        int rate = tone.sampleRate();
        Sound delayed = Audio.offsetMillis(tone, 50);
        assertEquals(tone.frames() + rate / 20, delayed.frames(), 2);
        assertEquals(0f, delayed.pcm.samples[0]);
        Sound skipped = Audio.offsetMillis(tone, -50);
        assertEquals(tone.frames() - rate / 20, skipped.frames(), 2);
        assertEquals(tone.frames() + rate, Audio.offsetSeconds(tone, 1).frames(), 2);
        assertNull(Audio.offsetMillis((Sound) null, 50));

        Music music = Music.fromBytes("offset", wav(tone));
        assertSame(music, Audio.offsetMillis(music, 250));
        assertSame(music, Audio.offsetSeconds(music, 1));

        SoundInstance instance = tone.play();
        assertNotNull(instance);
        assertSame(instance, Audio.offsetMillis(instance, 25));
        assertEquals(0.025f, Audio.engine().voiceTime(instance.voiceIndex, instance.generation), 1e-5f);
        assertSame(instance, Audio.offsetSeconds(instance, 1));
        assertEquals(1.025f, Audio.engine().voiceTime(instance.voiceIndex, instance.generation), 1e-5f);
    }

    @Test
    void voicesArePooledGenerationCheckedAndStoppable() {
        Sound s = beep(0.5f, 330f);
        SoundInstance instance = s.play(0.8f, 1f, 0f);
        assertNotNull(instance);
        assertTrue(instance.valid());
        assertTrue(instance.isPlaying());
        Audio.update(0.1f);
        assertTrue(instance.isPlaying());
        instance.pause();
        assertFalse(instance.isPlaying());
        instance.resume();
        assertTrue(instance.isPlaying());
        instance.stop();
        assertFalse(instance.valid());
        assertDoesNotThrow(instance::stop);
        assertDoesNotThrow(() -> instance.volume(0.2f));
        Audio.update(0.6f);
        assertEquals(0, Audio.engine().activeVoices());
    }

    @Test
    void busesFadeDuckSnapshotAndSolo() {
        Bus bus = Bus.create("layer");
        bus.volume(0.5f).mute(false).solo(false);
        bus.fadeTo(1f, 1f);
        Audio.update(0.5f);
        assertTrue(bus.volume() > 0.5f && bus.volume() < 1f);
        Audio.update(0.25f);
        Audio.update(0.25f);
        Audio.update(0.25f);
        assertEquals(1f, bus.volume(), 1e-5f);
        bus.addEffect(Effect.lowpass(800f)).addEffect(Effect.echo(0.1f, 0.2f));
        assertEquals(2, bus.effects().size());
        bus.removeEffect(bus.effects().get(0));
        assertEquals(1, bus.effects().size());
        Bus trigger = Bus.create("trigger");
        bus.duck(trigger, 0.5f, 0.01f, 0.01f);
        assertEquals(1, bus.ducks().size());
        AudioSnapshot snapshot = Audio.saveSnapshot("state-a");
        assertNotNull(snapshot);
        bus.volume(0.2f);
        assertTrue(Audio.applySnapshot("state-a", 0f));
        Audio.update(0.016f);
        assertTrue(bus.volume() > 0.2f);
        bus.solo(true);
        assertTrue(bus.solo());
        bus.solo(false);
        assertFalse(bus.solo());
    }

    @Test
    void distancePanConeAndListenerMathArePure() {
        float[] gains = new float[2];
        AudioMath.pan(-1f, gains);
        assertTrue(gains[0] > gains[1]);
        AudioMath.pan(1f, gains);
        assertTrue(gains[1] > gains[0]);
        assertTrue(AudioMath.attenuation(AudioMath.DistanceModel.INVERSE, 10f, 1f, 100f, 1f) < 1f);
        assertEquals(1f, AudioMath.attenuation(AudioMath.DistanceModel.INVERSE_CLAMPED,
                0.1f, 1f, 100f, 1f), 1e-5f);
        assertEquals(1f, AudioMath.cone(0f, 30f, 60f, 0.2f), 1e-5f);
        assertEquals(0.2f, AudioMath.cone(90f, 30f, 60f, 0.2f), 1e-5f);
        Audio.listener(new Vec3(1, 2, 3), new Vec3(0, 0, -1), new Vec3(0, 1, 0));
        Audio.listenerVelocity(new Vec3(1, 0, 0));
        Audio.distanceModel(DistanceModel.INVERSE_CLAMPED);
        Audio.refDistance(2f);
        Audio.maxDistance(50f);
        Audio.rolloff(1.5f);
        Audio.doppler(2f);
        assertEquals(2f, Audio.engine().refDistance(), 1e-5f);
        assertEquals(50f, Audio.engine().maxDistance(), 1e-5f);
        assertEquals(DistanceModel.INVERSE_CLAMPED, Audio.engine().distanceModel());
    }

    @Test
    void spatialVoicesUseMonoVariantAndOcclusionHook() {
        Sound s = stereo(0.4f, 220f);
        Audio.occlusion((from, to) -> 0.8f);
        SoundInstance instance = s.playAt(new Vec3(4, 0, -6), 1f);
        assertNotNull(instance);
        assertTrue(Audio.engine().stats().nullBackend);
        for (int i = 0; i < 10; i++) {
            Audio.engine().advanceNanos(10_000_000L);
            Audio.update(0.016f);
        }
        assertTrue(instance.isPlaying());
        assertTrue(s.bufferMono >= 0, "spatial playback must create a mono buffer");
    }

    @Test
    void musicStreamsOnManualClockAndShutsDownCleanly() throws Exception {
        byte[] wav = wav(beep(0.6f, 300f));
        Music music = Music.fromBytes("stream", wav);
        music.volume(0.7f).loop(false);
        music.play();
        StreamHandle handle = music.handle();
        assertNotNull(handle);
        AudioEngine engine = Audio.engine();
        long deadline = System.nanoTime() + 3_000_000_000L;
        while (handle.decoder == null && System.nanoTime() < deadline) Thread.sleep(5);
        assertNotNull(handle.decoder, "decoder worker must initialise the stream");
        for (int i = 0; i < 120; i++) {
            engine.advanceNanos(10_000_000L);
            Audio.update(0.016f);
            engine.tickStreams();
            Thread.sleep(2);
        }
        assertTrue(music.position() > 0f, "stream position must advance");
        assertTrue(music.duration() > 0.5f);
        music.seek(0.1f);
        music.fadeOut(0.2f);
        Audio.update(0.1f);
        music.stop();
        assertFalse(music.playing());
    }

    @Test
    void playlistLayersAndStateTransition() {
        Music a = Music.fromBytes("a", wav(beep(0.2f, 300f)));
        Music b = Music.fromBytes("b", wav(beep(0.2f, 450f)));
        Playlist playlist = Playlist.create().add(a).add(b).crossfade(0.1f);
        playlist.play();
        assertSame(a, playlist.current());
        assertSame(b, playlist.next());
        assertSame(a, playlist.previous());
        MusicLayers layers = MusicLayers.create().layer("base", a).layer("upper", b);
        layers.setLayerVolume("upper", 0.5f);
        layers.fadeLayer("upper", 0f, 0.5f);
        layers.step(0.25f);
        assertTrue(layers.layerVolume("upper") < 0.5f);
        MusicState state = MusicState.define("first", layers)
                .state("second", MusicLayers.create().layer("base", b));
        state.transitionTo("second", 0.2f).step(0.1f);
        assertEquals("second", state.active());
    }

    @Test
    void synthSfxAndToolsAreDeterministic() {
        Sound a = Synth.create().wave(Synth.Wave.SAW).frequency(220f)
                .envelope(0.01f, 0.05f, 0.6f, 0.1f).filter(4000f, 0.5f).render(0.2f);
        Sound b = Synth.create().wave(Synth.Wave.SAW).frequency(220f)
                .envelope(0.01f, 0.05f, 0.6f, 0.1f).filter(4000f, 0.5f).render(0.2f);
        assertArrayEquals(a.pcm.samples, b.pcm.samples);
        Sound generated = Sfx.generate(new SfxParams(SfxParams.Kind.SWEEP)
                .frequency(300f).endFrequency(900f).duration(0.1f).seeded(7L));
        assertTrue(generated.frames() > 0);
        assertNotNull(Sfx.mutate(generated, 3L));
        assertNotNull(Sfx.randomize(9L));
        assertNotNull(Sequence.create().note(0f, 440f, 0.1f, Synth.Wave.SINE, 0.5f).render());
        Sound tone = beep(0.2f, 440f);
        assertEquals(tone.frames(), Audio.reverse(tone).frames());
        assertEquals(tone.frames(), Audio.normalize(tone).frames());
        assertEquals(tone.frames(), Audio.fade(tone, 0.01f, 0.05f).frames());
        assertEquals(tone.frames(), Audio.trim(tone, 0f, 1f).frames());
        assertEquals(tone.channels(), Audio.toMono(tone).channels());
        assertTrue(Audio.resample(tone, 44100).sampleRate() == 44100);
        assertEquals(2, Audio.concat(tone, tone).frames() / tone.frames());
        assertEquals(1, Audio.mix(tone, tone).frames() / tone.frames());
        assertTrue(Audio.spectrum(64).length == 32);
        assertEquals(64, Audio.waveform(64).length);
        assertTrue(Audio.rms() >= 0f || Audio.engine().lastSound() == null);
        assertTrue(Audio.beatDetect(tone) >= 0f);
        assertThrows(UnsupportedOperationException.class, () -> Audio.record(1f));
    }

    @Test
    void worldHooksAndComponentsUseFakes() {
        Scene previous = Scene.current();
        Scene scene = Scene.create("m6-audio-test");
        Scene.setActive(scene);
        try {
            Sound footstep = beep(0.05f, 180f);
            Audio.surfaceSounds(Map.of("surface", footstep));
            Audio.footstep("surface", new Vec3(1, 0, 2), 4f);
            Audio.update(0.016f);
            assertEquals(1, Audio.engine().activeVoices());

            BlockType block = BlockType.create("m6_test_block")
                    .sound("place-token", "break-token", "step-token");
            assertEquals("place-token", block.placeSound());
            assertEquals("break-token", block.breakSound());
            assertEquals("step-token", block.stepSound());
            assertEquals("place-token", block.sound());

            Audio.reverbZone(new onestep.math.Aabb(-1, -1, -1, 1, 1, 1), ReverbPreset.ROOM);
            Audio.autoReverb(false);
            Audio.update(0.3f);
            Audio.clearReverbZones();

            Entity entity = Entity.create("emitter");
            AudioSource source = AudioSource.create().sound(beep(0.3f, 260f))
                    .position(new Vec3(2, 0, 0)).attach(entity);
            if (source.autoStart()) assertNotNull(source.instance());
            Audio.update(0.016f);
            source.stop();
            assertDoesNotThrow(() -> AudioListener.create().update(entity, 0.016f));
            assertDoesNotThrow(() -> AudioOcclusion.create(null).onAttach(entity));
            Audio.occlusion(false);
        } finally {
            Scene.setActive(previous);
        }
    }

    @Test
    void forcedNullBackendAndLeakCountsAreClean() {
        assertTrue(Audio.stats().nullBackend);
        assertEquals(0, Audio.stats().sources);
        assertEquals(0, Audio.stats().threads);
        assertEquals(0, Audio.stats().decoders);
        Audio.init(AudioConfig.defaults().device("null"));
        assertTrue(Audio.stats().nullBackend);
        Audio.shutdown();
        AudioStats stats = Audio.stats();
        assertEquals(0, stats.sources);
        assertEquals(0, stats.buffers);
        assertEquals(0, stats.effects);
        assertEquals(0, stats.filters);
        assertEquals(0, stats.auxSlots);
        assertEquals(0, stats.threads);
        assertEquals(0, stats.decoders);
    }

    @Test
    void optionalRealDeviceSmokeTestRunsOnlyWhenExplicitlyEnabled() {
        Assumptions.assumeTrue(Boolean.getBoolean("onestep.audio.deviceSmoke"),
                "real-device smoke test is opt-in on CI/headless machines");
        Audio.init(AudioConfig.defaults());
        AudioStats stats = Audio.stats();
        if (stats.nullBackend) {
            Assumptions.assumeTrue(false, "no real OpenAL device is available on this machine");
        }
        assertFalse(stats.nullBackend, "a real device was requested");
        assertTrue(Audio.devices().length >= 0);
        assertTrue(Audio.sampleRate() > 0);
        assertDoesNotThrow(() -> Audio.update(0.016f));
    }

    @Test
    void libraryContainsNoGameSpecificAudioContent() throws Exception {
        List<Path> files;
        try (var stream = Files.walk(Path.of("src", "main", "java", "onestep", "audio"))) {
            files = stream.filter(p -> p.toString().endsWith(".java")).toList();
        }
        assertFalse(files.isEmpty());
        String[] forbidden = {"Sfx.jump", "Sfx.coin", "Sfx.hit", "Sfx.explosion", "Sfx.laser",
                "Sfx.powerup", "Sfx.blip", "Bus.music", "Bus.sfx", "Bus.ui", "Bus.voice",
                "\"underwater\"", "onestep.gfx.Water", "onestep.gfx.Weather"};
        for (Path file : files) {
            String source = Files.readString(file, StandardCharsets.UTF_8);
            for (String token : forbidden) {
                assertFalse(source.contains(token), file + " contains game-specific token " + token);
            }
        }
    }
}
