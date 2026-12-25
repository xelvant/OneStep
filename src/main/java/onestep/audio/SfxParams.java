package onestep.audio;

/** Plain parameter bag for {@link Sfx#generate(SfxParams)}. No named effects are built in. */
public final class SfxParams {
    public enum Kind { TONE, SWEEP, NOISE, BURST }

    public Kind kind = Kind.TONE;
    public Synth.Wave wave = Synth.Wave.SINE;
    public float frequency = 440f, endFrequency = 440f;
    public float duration = 0.2f, attack = 0.005f, decay = 0.05f, sustain = 0.7f, release = 0.08f;
    public float noiseAmount, filterHz = 18000f, resonance = 0.7f;
    public float pitchJitter;
    public int sampleRate = 44100;
    public long seed = 1L;

    public SfxParams() { }
    public SfxParams(Kind kind) { this.kind = kind == null ? Kind.TONE : kind; }

    public SfxParams kind(Kind value) { kind = value == null ? Kind.TONE : value; return this; }
    public SfxParams wave(Synth.Wave value) { wave = value == null ? Synth.Wave.SINE : value; return this; }
    public SfxParams frequency(float value) { frequency = value; return this; }
    public SfxParams endFrequency(float value) { endFrequency = value; return this; }
    public SfxParams duration(float value) { duration = Math.max(0.01f, value); return this; }
    public SfxParams envelope(float a, float d, float s, float r) {
        attack = a; decay = d; sustain = s; release = r; return this;
    }
    public SfxParams noise(float amount) { noiseAmount = amount; return this; }
    public SfxParams filter(float hz, float res) { filterHz = hz; resonance = res; return this; }
    public SfxParams jitter(float amount) { pitchJitter = amount; return this; }
    public SfxParams seeded(long value) { seed = value; return this; }
    public SfxParams copy() {
        SfxParams p = new SfxParams(kind);
        p.wave = wave; p.frequency = frequency; p.endFrequency = endFrequency; p.duration = duration;
        p.attack = attack; p.decay = decay; p.sustain = sustain; p.release = release;
        p.noiseAmount = noiseAmount; p.filterHz = filterHz; p.resonance = resonance;
        p.pitchJitter = pitchJitter; p.sampleRate = sampleRate; p.seed = seed;
        return p;
    }
}
