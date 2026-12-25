package onestep.audio;

import onestep.internal.audio.AudioUtil;

/** Generic parameter-driven effect generation and mutation. No game-specific helpers. */
public final class Sfx {
    private Sfx() { }

    public static Sound generate(SfxParams p) {
        if (p == null) p = new SfxParams();
        AudioUtil.Rng rng = new AudioUtil.Rng(p.seed);
        float jitter = 1f + (p.pitchJitter == 0f ? 0f : rng.range(-p.pitchJitter, p.pitchJitter));
        Synth synth = Synth.create()
                .wave(p.wave)
                .frequency(p.frequency * jitter)
                .envelope(p.attack, p.decay, p.sustain, p.release)
                .filter(p.filterHz, p.resonance)
                .sampleRate(p.sampleRate)
                .seeded(p.seed);
        if (p.kind == SfxParams.Kind.SWEEP || p.kind == SfxParams.Kind.BURST) {
            float[] base = synth.render(p.duration).pcm.samples;
            int frames = base.length;
            float[] swept = new float[frames];
            float phase = 0f;
            float from = p.frequency * jitter, to = p.endFrequency * jitter;
            for (int i = 0; i < frames; i++) {
                float t = i / (float) Math.max(1, frames - 1);
                float hz = from + (to - from) * t;
                phase += hz / (float) p.sampleRate;
                phase -= (float) Math.floor(phase);
                float carrier = base[i];
                swept[i] = AudioUtil.clamp(carrier * (p.kind == SfxParams.Kind.BURST
                        ? (float) Math.sin(2.0 * Math.PI * phase) : (0.5f + phase)), -1f, 1f);
            }
            if (p.noiseAmount > 0f) {
                for (int i = 0; i < frames; i++) {
                    swept[i] = AudioUtil.clamp(swept[i] * (1f - p.noiseAmount)
                            + (rng.nextFloat() * 2f - 1f) * p.noiseAmount, -1f, 1f);
                }
            }
            return Sound.fromPcm("sfx", swept, 1, p.sampleRate);
        }
        if (p.noiseAmount > 0f) {
            Sound tone = synth.render(p.duration);
            Sound noise = Synth.create().wave(Synth.Wave.NOISE).sampleRate(p.sampleRate)
                    .seeded(p.seed + 17L).render(p.duration);
            float[] mixed = new float[tone.frames()];
            for (int i = 0; i < mixed.length; i++) {
                mixed[i] = AudioUtil.clamp(tone.pcm.samples[i] * (1f - p.noiseAmount)
                        + noise.pcm.samples[i] * p.noiseAmount, -1f, 1f);
            }
            return Sound.fromPcm("sfx", mixed, 1, p.sampleRate);
        }
        return synth.render(p.duration);
    }

    /** Returns a new sound with pitch and length perturbed by a deterministic seed. */
    public static Sound mutate(Sound sound, long seed) {
        if (sound == null) return null;
        AudioUtil.Rng rng = new AudioUtil.Rng(seed);
        float rate = sound.sampleRate() * rng.range(0.8f, 1.25f);
        float[] pcm = AudioUtil.resample(sound.pcm.samples, sound.channels(), sound.sampleRate(), (int) rate);
        int frames = Math.min(sound.frames(), pcm.length / sound.channels());
        float[] out = new float[frames * sound.channels()];
        System.arraycopy(pcm, 0, out, 0, out.length);
        return Sound.fromPcm("sfx-mutated", out, sound.channels(), sound.sampleRate());
    }
    public static Sound randomize(long seed) {
        AudioUtil.Rng rng = new AudioUtil.Rng(seed);
        SfxParams p = new SfxParams(SfxParams.Kind.values()[(int) (rng.nextFloat() * SfxParams.Kind.values().length)]);
        p.wave = Synth.Wave.values()[(int) (rng.nextFloat() * Synth.Wave.values().length)];
        p.frequency = rng.range(120f, 1800f);
        p.endFrequency = rng.range(80f, 2400f);
        p.duration = rng.range(0.04f, 0.8f);
        p.attack = rng.range(0.001f, 0.05f);
        p.decay = rng.range(0.01f, 0.2f);
        p.sustain = rng.range(0.1f, 0.9f);
        p.release = rng.range(0.02f, 0.4f);
        p.noiseAmount = rng.nextFloat() * 0.4f;
        p.filterHz = rng.range(800f, 16000f);
        p.seed = seed;
        return generate(p);
    }
}
