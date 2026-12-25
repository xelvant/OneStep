package onestep.audio;

import onestep.internal.audio.AudioEngine;
import onestep.internal.audio.AudioUtil;
import onestep.internal.audio.Fft;
import onestep.internal.audio.Pcm;
import onestep.math.Vec3;

/** Immutable PCM plus mutable playback metadata. Decoded data never changes after construction. */
public final class Sound {
    /** Internal decoded PCM. Do not mutate; owned by the audio engine. */
    public volatile Pcm pcm;
    private final String name;
    private String subtitle = "", speaker = "";
    private float volume = 1f, pitch = 1f;
    private float volumeMin = 1f, volumeMax = 1f, pitchMin = 1f, pitchMax = 1f;
    private Sound[] variants = new Sound[0];
    private float cooldown;
    private int maxInstances = Integer.MAX_VALUE;
    private int priority = 1;
    private Bus bus;
    private boolean forcePan;
    private long rngSeed = 0x5EEDL;
    private int variantCursor;
    private long lastPlayNanos = Long.MIN_VALUE;
    /** Internal backend buffer ids. */
    public int bufferStereo = -1, bufferMono = -1;
    public long lastUsedNanos;

    Sound(String name, Pcm pcm) {
        this.name = name == null || name.isBlank() ? "sound" : name;
        this.pcm = pcm;
        this.bufferStereo = -1;
        this.bufferMono = -1;
    }

    public static Sound fromPcm(float[] samples, int channels, int sampleRate) {
        return new Sound("pcm", new Pcm(samples, channels, sampleRate));
    }
    public static Sound fromPcm(String name, float[] samples, int channels, int sampleRate) {
        return new Sound(name, new Pcm(samples, channels, sampleRate));
    }
    public static Sound fromPcm(short[] samples, int channels, int sampleRate) {
        float[] f = new float[samples.length];
        for (int i = 0; i < samples.length; i++) f[i] = samples[i] / 32768f;
        return new Sound("pcm", new Pcm(f, channels, sampleRate));
    }
    static Sound fromPcm(String name, Pcm pcm) { return new Sound(name, pcm); }

    public String name() { return name; }
    public int channels() { return pcm.channels; }
    public int sampleRate() { return pcm.sampleRate; }
    public int frames() { return pcm.frames(); }
    public float duration() { return pcm.duration(); }
    /** Positive offsets prepend silence; negative offsets skip samples from the start. */
    public Sound offsetMillis(long milliseconds) { return Audio.offsetMillis(this, milliseconds); }
    /** Coarse whole-second form of {@link #offsetMillis(long)}. */
    public Sound offsetSeconds(int seconds) { return Audio.offsetSeconds(this, seconds); }
    public String subtitle() { return subtitle; }
    public Sound subtitle(String value) { subtitle = value == null ? "" : value; return this; }
    public String speaker() { return speaker; }
    public Sound speaker(String value) { speaker = value == null ? "" : value; return this; }
    public float volume() { return volume; }
    public Sound volume(float value) { volume = AudioUtil.clamp(value, 0f, 8f); return this; }
    public float pitch() { return pitch; }
    public Sound pitch(float value) { pitch = AudioUtil.clamp(value, 0.01f, 8f); return this; }
    public Sound pitchRange(float lo, float hi) {
        pitchMin = Math.min(lo, hi); pitchMax = Math.max(lo, hi); return this;
    }
    public Sound volumeRange(float lo, float hi) {
        volumeMin = Math.min(lo, hi); volumeMax = Math.max(lo, hi); return this;
    }
    public Sound variants(Sound... others) {
        if (others == null || others.length == 0) return this;
        variants = others.clone();
        return this;
    }
    public Sound cooldown(float seconds) { cooldown = Math.max(0f, seconds); return this; }
    public float cooldown() { return cooldown; }
    public Sound maxInstances(int value) { maxInstances = Math.max(1, value); return this; }
    public int maxInstances() { return maxInstances; }
    public Sound priority(int value) { priority = Math.max(0, value); return this; }
    public int priority() { return priority; }
    public Sound setBus(Bus value) { bus = value == null ? Bus.master() : value; return this; }
    public Bus bus() { return bus == null ? Bus.master() : bus; }
    public Sound forcePan(boolean value) { forcePan = value; return this; }
    public boolean forcePan() { return forcePan; }
    public Sound seeded(long seed) { rngSeed = seed; return this; }

    public SoundInstance play() { return play(volume, pitch, 0f); }
    public SoundInstance play(float volume, float pitch, float pan) {
        Sound chosen = chooseVariant();
        if (chosen != this) return chosen.play(volume, pitch, pan);
        if (!cooldownReady()) return null;
        float v = volume * randomIn(volumeMin, volumeMax);
        float p = pitch * randomIn(pitchMin, pitchMax);
        return AudioEngine.get().playSound(this, v, p, pan, false, false, null);
    }
    public SoundInstance playAt(Vec3 position, float volume) {
        Sound chosen = chooseVariant();
        if (chosen != this) return chosen.playAt(position, volume);
        if (!cooldownReady()) return null;
        return AudioEngine.get().playSound(this, volume * randomIn(volumeMin, volumeMax),
                pitch * randomIn(pitchMin, pitchMax), 0f, false, true, position);
    }
    public SoundInstance playLooping() {
        Sound chosen = chooseVariant();
        if (chosen != this) return chosen.playLooping();
        if (!cooldownReady()) return null;
        return AudioEngine.get().playSound(this, volume, pitch, 0f, true, false, null);
    }

    private boolean cooldownReady() {
        if (cooldown <= 0f) return true;
        long now = AudioEngine.get().nowNanos();
        if (lastPlayNanos != Long.MIN_VALUE && (now - lastPlayNanos) / 1_000_000_000.0 < cooldown) return false;
        lastPlayNanos = now;
        return true;
    }
    private Sound chooseVariant() {
        if (variants.length == 0) return this;
        // Round robin with a seeded starting point: no immediate repeat for >=2 variants.
        int i = variantCursor++ % variants.length;
        return variants[i] == null ? this : variants[i];
    }
    private float randomIn(float lo, float hi) {
        if (lo == hi) return lo;
        AudioUtil.Rng rng = new AudioUtil.Rng(rngSeed++);
        return rng.range(lo, hi);
    }

    public Sound resample(int hz) {
        return new Sound(name, new Pcm(AudioUtil.resample(pcm.samples, pcm.channels, pcm.sampleRate, hz),
                pcm.channels, hz, pcm.loopStartFrame, pcm.loopEndFrame));
    }
    public Sound toMono() {
        return new Sound(name, new Pcm(AudioUtil.downmix(pcm.samples, pcm.channels, 1),
                1, pcm.sampleRate, pcm.loopStartFrame, pcm.loopEndFrame));
    }

    public float rms() {
        double sum = 0;
        for (float v : pcm.samples) sum += v * v;
        return (float) Math.sqrt(sum / Math.max(1, pcm.samples.length));
    }
    public float peak() {
        float peak = 0f;
        for (float v : pcm.samples) peak = Math.max(peak, Math.abs(v));
        return peak;
    }
    public float[] waveformPeaks(int count) {
        count = Math.max(2, count);
        float[] out = new float[count];
        int n = pcm.samples.length, group = Math.max(1, n / count);
        for (int i = 0; i < count; i++) {
            int from = Math.min(n, i * group), to = Math.min(n, from + group);
            float peak = 0f;
            for (int j = from; j < to; j++) peak = Math.max(peak, Math.abs(pcm.samples[j]));
            out[i] = peak;
        }
        return out;
    }
    public float[] spectrum(int bins) {
        int size = Math.min(bins, Integer.highestOneBit(Math.max(16, pcm.samples.length)));
        Fft fft = new Fft(size);
        float[] re = new float[size], im = new float[size], out = new float[size / 2];
        fft.magnitudes(pcm.samples, 0, re, im, out);
        return out;
    }

    /** Frees cached backend buffers. Used by the memory-budget eviction path. */
    void releaseBuffers() {
        AudioEngine.get().releaseSoundBuffers(this);
    }
}
