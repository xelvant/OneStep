package onestep.audio;

import onestep.internal.audio.AudioUtil;

/**
 * Plain effect data. Lowpass and highpass combine into the one direct filter per voice;
 * every other type is an EFX send effect attached to an auxiliary slot.
 */
public final class Effect {
    public enum Kind {
        LOWPASS(10), HIGHPASS(11), REVERB(0), ECHO(1), CHORUS(2), FLANGER(3),
        DISTORTION(4), RING_MOD(5), AUTOWAH(6), COMPRESSOR(7), EQUALIZER(8), PITCH_SHIFT(9);

        /** Internal backend type code; not an OpenAL constant exposed to callers. */
        public final int backendType;
        Kind(int backendType) { this.backendType = backendType; }
    }

    public final Kind kind;
    public final float[] params;

    private Effect(Kind kind, float[] params) {
        this.kind = kind;
        this.params = params.clone();
    }

    public boolean isDirectFilter() { return kind == Kind.LOWPASS || kind == Kind.HIGHPASS; }

    public static Effect lowpass(float hz) { return new Effect(Kind.LOWPASS, new float[]{Math.max(20f, hz)}); }
    public static Effect highpass(float hz) { return new Effect(Kind.HIGHPASS, new float[]{Math.max(20f, hz)}); }
    public static Effect reverb(ReverbPreset preset) {
        return new Effect(Kind.REVERB, (preset == null ? ReverbPreset.GENERIC : preset).params());
    }
    public static Effect reverb(float decaySeconds) {
        float[] p = ReverbPreset.GENERIC.params();
        p[4] = AudioUtil.clamp(decaySeconds, 0.1f, 20f);
        return new Effect(Kind.REVERB, p);
    }
    public static Effect echo(float delay, float feedback) {
        return new Effect(Kind.ECHO, new float[]{AudioUtil.clamp(delay, 0f, 1f), 0f, 0f,
                AudioUtil.clamp(feedback, 0f, 1f), 0f});
    }
    public static Effect chorus() {
        return new Effect(Kind.CHORUS, new float[]{0, 0, 1.1f, 0.3f, 0.25f, 0.004f});
    }
    public static Effect flanger() {
        return new Effect(Kind.FLANGER, new float[]{0, 0, 0.4f, 0.7f, 0.5f, 0.001f});
    }
    public static Effect distortion(float amount) {
        return new Effect(Kind.DISTORTION, new float[]{AudioUtil.clamp(amount, 0f, 1f), 0.5f, 8000f});
    }
    public static Effect ringMod(float hz) { return new Effect(Kind.RING_MOD, new float[]{Math.max(0f, hz), 800f}); }
    public static Effect autoWah() { return new Effect(Kind.AUTOWAH, new float[]{0.02f, 0.1f, 5f, 0.1f}); }
    public static Effect compressor(float threshold) {
        return new Effect(Kind.COMPRESSOR, new float[]{threshold});
    }
    public static Effect eq(float[] bands) {
        float[] p = new float[10];
        for (int i = 0; i < Math.min(10, bands == null ? 0 : bands.length); i++) p[i] = bands[i];
        p[0] = p[0] <= 0f ? 1f : p[0]; p[2] = p[2] <= 0f ? 1f : p[2];
        p[5] = p[5] <= 0f ? 1f : p[5]; p[8] = p[8] <= 0f ? 1f : p[8];
        return new Effect(Kind.EQUALIZER, p);
    }
    public static Effect pitchShift(float semitones) {
        return new Effect(Kind.PITCH_SHIFT, new float[]{semitones, 0f});
    }

    /** Returns a copy with every parameter clamped to conservative EFX-safe ranges. */
    public Effect clamped() {
        float[] p = params.clone();
        for (int i = 0; i < p.length; i++) {
            if (Float.isNaN(p[i]) || Float.isInfinite(p[i])) p[i] = 0f;
        }
        return new Effect(kind, p);
    }

    @Override public String toString() { return "Effect." + kind; }
}
