package onestep.audio;

import onestep.audio.events.DeviceChanged;
import onestep.core.Log;
import onestep.gfx.Camera;
import onestep.internal.audio.AudioEngine;
import onestep.internal.audio.AudioUtil;
import onestep.internal.audio.Fft;
import onestep.internal.audio.WavDecoder;
import onestep.math.Vec3;
import onestep.util.EventBus;
import onestep.util.Scheduler;
import onestep.world.RayHit;
import onestep.world.World;

import java.util.Map;
import java.util.function.Consumer;

/**
 * Public audio facade. All calls are made on the game thread; decoding and streaming
 * happen on private worker threads. No OpenAL type appears in this class or any public
 * audio signature.
 */
public final class Audio {
    /** Computes occlusion in [0, 1] for a listener-to-source segment. */
    @FunctionalInterface
    public interface OcclusionProvider {
        float occlusion(Vec3 from, Vec3 to);
    }

    private static final Vec3 listenerPositionScratch = new Vec3();
    private static final Vec3 listenerForwardScratch = new Vec3();
    private static final Vec3 listenerUpScratch = new Vec3();
    private static Sound placeholder;

    private Audio() { }

    public static AudioEngine engine() { return AudioEngine.get(); }

    public static void init(AudioConfig config) { AudioEngine.initialize(config, false); }
    /** Headless/test entry point: never attempts to open an audio device. */
    public static void initNull(AudioConfig config) { AudioEngine.initialize(config, true); }
    public static void shutdown() {
        AudioEngine e = AudioEngine.get();
        e.shutdown();
    }
    public static void update(float dt) { AudioEngine.get().update(dt); }
    public static void debug(boolean value) { AudioEngine.get().debug(value); }
    public static void masterVolume(float value) { AudioEngine.get().masterVolume(value); }
    public static void pauseAll() { AudioEngine.get().pauseAll(); }
    public static void resumeAll() { AudioEngine.get().resumeAll(); }
    public static void stopAll() { AudioEngine.get().stopAll(); }
    public static AudioStats stats() { return AudioEngine.get().stats(); }
    public static AudioDeviceInfo[] devices() { return AudioEngine.get().devices(); }
    public static boolean setDevice(int index) { return AudioEngine.get().setDevice(index); }
    public static void onDeviceChange(Consumer<DeviceChanged> cb) {
        EventBus.on(DeviceChanged.class, cb);
    }
    public static float latency() { return AudioEngine.get().latencyMs(); }
    public static int sampleRate() { return AudioEngine.get().sampleRate(); }
    public static boolean hrtfEnabled() { return AudioEngine.get().hrtfEnabled(); }

    // ------------------------------------------------------------- one-shots

    public static SoundInstance playOneShot(Sound sound, float volume) {
        return sound == null ? null : sound.play(volume, 1f, 0f);
    }
    public static SoundInstance playRandom(Sound... sounds) {
        if (sounds == null || sounds.length == 0) return null;
        int index = (int) (Math.abs(System.nanoTime()) % sounds.length);
        return sounds[index] == null ? null : sounds[index].play();
    }
    public static void playDelayed(Sound sound, float seconds) {
        if (sound == null || seconds <= 0f) return;
        Scheduler.after(seconds, () -> sound.play());
    }

    // ------------------------------------------------------------- listener / 3D

    public static void listener(Vec3 position, Vec3 forward, Vec3 up) {
        if (position == null || forward == null || up == null) return;
        AudioEngine.get().listener(position.x, position.y, position.z,
                forward.x, forward.y, forward.z, up.x, up.y, up.z);
    }
    public static void listener(float px, float py, float pz, float fx, float fy, float fz,
                                float ux, float uy, float uz) {
        AudioEngine.get().listener(px, py, pz, fx, fy, fz, ux, uy, uz);
    }
    public static void listenerFromCamera(Camera camera) {
        if (camera == null) return;
        camera.positionInto(listenerPositionScratch);
        camera.forward(listenerForwardScratch);
        camera.up(listenerUpScratch);
        listener(listenerPositionScratch, listenerForwardScratch, listenerUpScratch);
    }
    public static void listenerVelocity(Vec3 velocity) { AudioEngine.get().listenerVelocity(velocity); }
    public static void distanceModel(DistanceModel model) { AudioEngine.get().distanceModel(model); }
    public static DistanceModel distanceModel() { return AudioEngine.get().distanceModel(); }
    public static void rolloff(float value) { AudioEngine.get().rolloff(value); }
    public static void refDistance(float value) { AudioEngine.get().refDistance(value); }
    public static void maxDistance(float value) { AudioEngine.get().maxDistance(value); }
    public static void doppler(float value) { AudioEngine.get().doppler(value); }

    public static void occlusion(boolean enabled) { AudioEngine.get().occlusion(enabled); }
    /** Sample/library bridge: any world query can supply occlusion without an audio->world dependency. */
    public static void occlusion(OcclusionProvider provider) {
        AudioEngine.get().occlusionProvider(provider);
        AudioEngine.get().occlusion(provider != null);
    }
    /** Generic world raycast occlusion. Solid blocks attenuate and low-pass a voice. */
    public static void occlusionRaycast(World world) {
        if (world == null) { occlusion(false); return; }
        RayHit hit = new RayHit();
        Vec3 direction = new Vec3();
        occlusion((from, to) -> {
            float dx = to.x - from.x, dy = to.y - from.y, dz = to.z - from.z;
            float dist = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (dist < 0.001f) return 0f;
            float inv = 1f / dist;
            direction.set(dx * inv, dy * inv, dz * inv);
            boolean blocked = world.raycast(from, direction, dist, hit)
                    && hit.hit && hit.block != null && hit.block.type != null && hit.block.type.solid();
            return blocked ? 1f : 0f;
        });
    }
    public static void reverbZone(onestep.math.Aabb box, ReverbPreset preset) {
        AudioEngine.get().addReverbZone(box, preset);
    }
    public static void clearReverbZones() { AudioEngine.get().clearReverbZones(); }
    public static void autoReverb(boolean enabled) { AudioEngine.get().autoReverb(enabled); }
    public static void footstep(Object surface, Vec3 position, float speed) {
        AudioEngine.get().footstep(surface, position, speed);
    }
    public static void surfaceSounds(Map<Object, Sound> map) { AudioEngine.get().surfaceSounds(map); }

    // ------------------------------------------------------------- focus / snapshots

    public static void setLowpassOnFocusLoss(boolean value) {
        AudioLog.once("focus-lowpass", "AudioConfig.lowpassOnFocusLoss controls focus-loss filtering");
    }
    public static void setMuteOnFocusLoss(boolean value) {
        AudioLog.once("focus-mute", "AudioConfig.muteOnFocusLoss controls focus-loss muting");
    }
    public static void focus(boolean value) { AudioEngine.get().focus(value); }
    public static boolean focused() { return AudioEngine.get().focused(); }
    public static AudioSnapshot saveSnapshot(String name) { return AudioEngine.get().saveSnapshot(name); }
    public static boolean applySnapshot(String name, float seconds) {
        return AudioEngine.get().applySnapshot(name, seconds);
    }

    // ------------------------------------------------------------- synthesis / tools

    public static Sound tone(float frequency, float seconds) {
        return Synth.create().wave(Synth.Wave.SINE).frequency(frequency).render(seconds);
    }
    public static Sound noise(float seconds) {
        return Synth.create().wave(Synth.Wave.NOISE).render(seconds);
    }
    public static Sound silence(float seconds) {
        int frames = Math.max(1, (int) (seconds * 48000f));
        return Sound.fromPcm(new float[frames], 1, 48000);
    }
    public static Sound mix(Sound a, Sound b) {
        if (a == null) return b;
        if (b == null) return a;
        float[] mixed = AudioUtil.mix(a.pcm.samples, b.pcm.samples, 1f, 1f);
        return Sound.fromPcm(mixed, 1, Math.max(a.sampleRate(), b.sampleRate()));
    }
    public static Sound concat(Sound a, Sound b) {
        if (a == null) return b;
        if (b == null) return a;
        float[] joined = new float[a.pcm.samples.length + b.pcm.samples.length];
        System.arraycopy(a.pcm.samples, 0, joined, 0, a.pcm.samples.length);
        System.arraycopy(b.pcm.samples, 0, joined, a.pcm.samples.length, b.pcm.samples.length);
        return Sound.fromPcm(joined, 1, Math.max(a.sampleRate(), b.sampleRate()));
    }
    public static Sound reverse(Sound sound) {
        if (sound == null) return null;
        float[] src = sound.pcm.samples, out = new float[src.length];
        for (int i = 0; i < src.length; i++) out[i] = src[src.length - 1 - i];
        return Sound.fromPcm(out, sound.channels(), sound.sampleRate());
    }
    public static Sound trim(Sound sound, float from, float to) {
        if (sound == null) return null;
        int channels = sound.channels();
        int a = Math.max(0, (int) (from * sound.sampleRate())) * channels;
        int b = Math.min(sound.pcm.samples.length, (int) (to * sound.sampleRate()) * channels);
        float[] out = new float[Math.max(0, b - a)];
        if (out.length > 0) System.arraycopy(sound.pcm.samples, a, out, 0, out.length);
        return Sound.fromPcm(out, channels, sound.sampleRate());
    }
    public static Sound normalize(Sound sound) {
        if (sound == null) return null;
        float[] out = sound.pcm.samples.clone();
        AudioUtil.normalize(out);
        return Sound.fromPcm(out, sound.channels(), sound.sampleRate());
    }
    public static Sound fade(Sound sound, float in, float out) {
        if (sound == null) return null;
        int ch = sound.channels(), frames = sound.frames();
        float[] pcm = sound.pcm.samples.clone();
        int inFrames = (int) (in * sound.sampleRate()), outFrames = (int) (out * sound.sampleRate());
        for (int f = 0; f < frames; f++) {
            float gain = 1f;
            if (f < inFrames) gain = f / (float) Math.max(1, inFrames);
            if (f >= frames - outFrames) gain = Math.min(gain, (frames - f) / (float) Math.max(1, outFrames));
            for (int c = 0; c < ch; c++) pcm[f * ch + c] *= gain;
        }
        return Sound.fromPcm(pcm, ch, sound.sampleRate());
    }
    public static Sound resample(Sound sound, int hz) { return sound == null ? null : sound.resample(hz); }
    public static Sound toMono(Sound sound) { return sound == null ? null : sound.toMono(); }
    /**
     * Offsets a sound in PCM time. Positive values prepend silence; negative values skip
     * samples from the start. Returns a new immutable sound.
     */
    public static Sound offsetMillis(Sound sound, long milliseconds) {
        if (sound == null) return null;
        int channels = Math.max(1, sound.channels());
        int rate = Math.max(1, sound.sampleRate());
        double seconds = milliseconds / 1000.0;
        long shift = (long) Math.floor(Math.abs(seconds) * rate);
        long delay = seconds >= 0d ? shift : 0L;
        long skip = seconds < 0d ? shift : 0L;
        long maxFrames = Integer.MAX_VALUE / (channels * 2L);
        delay = Math.min(delay, maxFrames);
        float[] src = sound.pcm.samples;
        int skipFrames = (int) Math.min(skip, sound.frames());
        int remaining = sound.frames() - skipFrames;
        float[] out = new float[(int) ((delay + remaining) * channels)];
        if (remaining > 0) System.arraycopy(src, skipFrames * channels,
                out, (int) delay * channels, remaining * channels);
        return Sound.fromPcm(sound.name() + "-offset", out, channels, rate);
    }
    /** Coarse whole-second form of {@link #offsetMillis(Sound, long)}. */
    public static Sound offsetSeconds(Sound sound, int seconds) {
        return offsetMillis(sound, seconds * 1000L);
    }
    /** Offsets streaming playback by skipping forward or rewinding from the current position. */
    public static Music offsetMillis(Music music, long milliseconds) {
        return music == null ? null : music.offsetMillis(milliseconds);
    }
    /** Coarse whole-second form of {@link #offsetMillis(Music, long)}. */
    public static Music offsetSeconds(Music music, int seconds) {
        return music == null ? null : music.offsetSeconds(seconds);
    }
    /** Offsets a live voice by skipping forward or rewinding from its current position. */
    public static SoundInstance offsetMillis(SoundInstance instance, long milliseconds) {
        return instance == null ? null : instance.offsetMillis(milliseconds);
    }
    /** Coarse whole-second form of {@link #offsetMillis(SoundInstance, long)}. */
    public static SoundInstance offsetSeconds(SoundInstance instance, int seconds) {
        return instance == null ? null : instance.offsetSeconds(seconds);
    }
    public static Sound pitchShift(Sound sound, float semitones) {
        if (sound == null) return null;
        int rate = Math.max(1000, (int) (sound.sampleRate() * (float) Math.pow(2.0, semitones / 12.0)));
        float[] pcm = AudioUtil.resample(sound.pcm.samples, sound.channels(), sound.sampleRate(), rate);
        int frames = sound.frames();
        int keep = Math.min(pcm.length, frames * sound.channels());
        float[] out = new float[keep];
        System.arraycopy(pcm, 0, out, 0, keep);
        return Sound.fromPcm(out, sound.channels(), sound.sampleRate());
    }
    public static void analysisSound(Sound sound) { AudioEngine.get().analysisSound(sound); }
    public static float[] spectrum(int bins) {
        Sound s = AudioEngine.get().lastSound();
        if (s == null) s = placeholderBeep();
        int n = Math.max(16, Integer.highestOneBit(Math.min(bins, 1 << 16)));
        float[] out = new float[n / 2];
        Fft fft = new Fft(n);
        fft.magnitudes(s.pcm.samples, 0, new float[n], new float[n], out);
        return out;
    }
    public static float[] waveform(int samples) {
        Sound s = AudioEngine.get().lastSound();
        return s == null ? new float[Math.max(1, samples)] : s.waveformPeaks(samples);
    }
    public static float rms() {
        Sound s = AudioEngine.get().lastSound();
        return s == null ? 0f : s.rms();
    }
    public static float peak(Bus bus) { return AudioEngine.get().peak(bus); }
    /** Conservative energy-onset estimate; returns beats per minute, or 0 when undecidable. */
    public static float beatDetect(Sound sound) {
        if (sound == null || sound.frames() < 512) return 0f;
        int hop = Math.max(64, sound.sampleRate() / 200);
        int windows = sound.frames() / hop;
        float[] energy = new float[windows];
        int ch = sound.channels();
        for (int w = 0; w < windows; w++) {
            float sum = 0f;
            for (int i = 0; i < hop; i++) {
                float v = sound.pcm.samples[(w * hop + i) * ch];
                sum += v * v;
            }
            energy[w] = sum / hop;
        }
        int bestLag = 0;
        float bestScore = 0f;
        for (int lag = 20; lag < Math.min(240, windows / 2); lag++) {
            float score = 0f;
            for (int i = lag; i < windows; i++) score += Math.max(0f, energy[i] - energy[i - lag]);
            if (score > bestScore) { bestScore = score; bestLag = lag; }
        }
        if (bestLag == 0) return 0f;
        return 60f / (bestLag / 200f);
    }

    /**
     * Recording is deferred to a later work item; use AudioIO to read captured files for now.
     * TODO: implement captured input once a microphone/input backend is in scope.
     */
    public static Sound record(float seconds) {
        throw new UnsupportedOperationException("Audio.record is not implemented in M6");
    }

    /** The single built-in sound: a short neutral beep for missing or corrupt assets. */
    public static synchronized Sound placeholderBeep() {
        if (placeholder == null) {
            int rate = 22050, frames = rate / 12;
            float[] pcm = new float[frames];
            for (int i = 0; i < frames; i++) {
                float envelope = (float) Math.sin(Math.PI * i / frames);
                pcm[i] = (float) Math.sin(2 * Math.PI * 880f * i / rate) * envelope * 0.18f;
            }
            placeholder = Sound.fromPcm("placeholder-beep", pcm, 1, rate)
                    .subtitle("Missing audio").seeded(1L);
        }
        return placeholder;
    }

    private static final class AudioLog {
        private static final java.util.Set<String> seen = java.util.concurrent.ConcurrentHashMap.newKeySet();
        static void once(String key, String message) {
            if (seen.add(key)) Log.warn(message);
        }
    }
}
