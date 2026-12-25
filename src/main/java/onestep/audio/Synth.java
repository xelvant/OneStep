package onestep.audio;

import onestep.internal.audio.AudioUtil;

/**
 * Small deterministic synth. Every parameter is explicit; the library ships no presets
 * and no named sound generators.
 */
public final class Synth {
    public enum Wave { SINE, SQUARE, SAW, TRIANGLE, NOISE }

    private Wave wave = Wave.SINE;
    private float frequency = 440f, detune;
    private float attack = 0.005f, decay = 0.05f, sustain = 0.7f, release = 0.1f;
    private float filterHz = 18000f, resonance = 0.7f;
    private float lfoRate, lfoDepth;
    private int sampleRate = 44100;
    private long seed = 1L;

    private Synth() { }

    public static Synth create() { return new Synth(); }
    public Synth wave(Wave value) { wave = value == null ? Wave.SINE : value; return this; }
    public Synth frequency(float hz) { frequency = Math.max(0.01f, hz); return this; }
    public Synth detune(float cents) { detune = cents; return this; }
    public Synth envelope(float a, float d, float s, float r) {
        attack = Math.max(0f, a); decay = Math.max(0f, d);
        sustain = AudioUtil.clamp(s, 0f, 1f); release = Math.max(0f, r);
        return this;
    }
    public Synth filter(float cutoffHz, float resonanceValue) {
        filterHz = Math.max(20f, cutoffHz);
        resonance = AudioUtil.clamp(resonanceValue, 0f, 1f);
        return this;
    }
    public Synth lfo(float rateHz, float depth) {
        lfoRate = Math.max(0f, rateHz); lfoDepth = AudioUtil.clamp(depth, 0f, 1f); return this;
    }
    public Synth sampleRate(int value) { sampleRate = Math.max(8000, value); return this; }
    public Synth seeded(long value) { seed = value; return this; }

    public Sound render(float seconds) {
        int frames = Math.max(1, (int) (Math.max(0f, seconds) * sampleRate));
        float[] out = new float[frames];
        AudioUtil.Rng rng = new AudioUtil.Rng(seed);
        float phase = 0f, lfoPhase = 0f, lp = 0f;
        float hz = frequency * (float) Math.pow(2.0, detune / 1200.0);
        float relative = filterHz / (float) sampleRate;
        float coefficient = AudioUtil.clamp(1f - (float) Math.exp(-6.2831853f * relative), 0.001f, 1f);
        float feedback = resonance * 0.9f;
        for (int i = 0; i < frames; i++) {
            float t = i / (float) sampleRate;
            float sample = switch (wave) {
                case SQUARE -> (phase < 0.5f ? 1f : -1f);
                case SAW -> 2f * phase - 1f;
                case TRIANGLE -> 1f - 4f * Math.abs(phase - 0.5f);
                case NOISE -> rng.nextFloat() * 2f - 1f;
                default -> (float) Math.sin(2.0 * Math.PI * phase);
            };
            float lfo = lfoRate > 0f ? (float) Math.sin(2.0 * Math.PI * lfoPhase) * lfoDepth : 0f;
            float env = envelopeAt(t, seconds);
            lp += coefficient * (sample * env * (1f + lfo) - lp) + feedback * (sample * env - lp) * 0.1f;
            out[i] = AudioUtil.clamp(lp, -1f, 1f);
            if (wave != Wave.NOISE) phase += hz / (float) sampleRate;
            else phase += hz / (float) sampleRate;
            phase -= (float) Math.floor(phase);
            lfoPhase += lfoRate / (float) sampleRate;
            lfoPhase -= (float) Math.floor(lfoPhase);
        }
        return Sound.fromPcm("synth", out, 1, sampleRate);
    }

    private float envelopeAt(float t, float duration) {
        float releaseStart = Math.max(attack + decay, duration - release);
        if (t < attack) return attack <= 0f ? 1f : t / attack;
        if (t < attack + decay) {
            float k = (t - attack) / Math.max(0.0001f, decay);
            return 1f + (sustain - 1f) * k;
        }
        if (t >= releaseStart && release > 0f) {
            return sustain * Math.max(0f, (duration - t) / release);
        }
        return sustain;
    }
}
