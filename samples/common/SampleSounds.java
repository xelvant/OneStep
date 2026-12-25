import onestep.audio.Audio;
import onestep.audio.AudioIO;
import onestep.audio.Effect;
import onestep.audio.Sfx;
import onestep.audio.SfxParams;
import onestep.audio.Sequence;
import onestep.audio.Sound;
import onestep.audio.Synth;

import java.io.ByteArrayOutputStream;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Game-side audio content for the M6 samples.
 *
 * <p>Nothing in this file is part of the library. The names below describe sample content
 * only; the library itself ships no sounds, buses (other than master), presets or layers.
 * Every asset is generated locally as 16-bit WAV bytes, so the samples have no external
 * audio-file dependency.</p>
 */
public final class SampleSounds {
    /** All content owned by one sample instance. */
    public static final class Kit {
        public final Sound uiTick, confirm, cancel, place, breakBlock, step, beacon;
        public final Sound sweep, noise, pad, mutated;
        public final byte[] bedWav, pulseWav, airWav;
        private final Map<Object, Sound> surfaces = new LinkedHashMap<>();

        Kit() {
            uiTick = tone(880f, 0.045f, Synth.Wave.SINE, 9000f, 11L);
            confirm = Sfx.generate(new SfxParams(SfxParams.Kind.SWEEP)
                    .wave(Synth.Wave.TRIANGLE).frequency(420f).endFrequency(840f)
                    .duration(0.16f).envelope(0.004f, 0.03f, 0.8f, 0.06f)
                    .filter(12000f, 0.35f).seeded(21L));
            cancel = Sfx.generate(new SfxParams(SfxParams.Kind.SWEEP)
                    .wave(Synth.Wave.SAW).frequency(520f).endFrequency(180f)
                    .duration(0.18f).envelope(0.003f, 0.04f, 0.6f, 0.08f)
                    .filter(6000f, 0.45f).seeded(22L));
            place = tone(240f, 0.12f, Synth.Wave.TRIANGLE, 5200f, 31L);
            breakBlock = Sfx.generate(new SfxParams(SfxParams.Kind.BURST)
                    .wave(Synth.Wave.NOISE).frequency(180f).duration(0.22f)
                    .envelope(0.002f, 0.05f, 0.4f, 0.12f).noise(0.65f)
                    .filter(4200f, 0.5f).seeded(33L));
            step = Sfx.generate(new SfxParams(SfxParams.Kind.TONE)
                    .wave(Synth.Wave.NOISE).frequency(140f).duration(0.07f)
                    .envelope(0.001f, 0.02f, 0.25f, 0.03f).noise(0.8f)
                    .filter(2600f, 0.4f).seeded(34L));
            beacon = tone(660f, 0.75f, Synth.Wave.SINE, 12000f, 41L);
            sweep = Sfx.generate(new SfxParams(SfxParams.Kind.SWEEP)
                    .wave(Synth.Wave.SAW).frequency(180f).endFrequency(1800f)
                    .duration(0.55f).envelope(0.02f, 0.12f, 0.7f, 0.18f)
                    .filter(9000f, 0.6f).seeded(51L));
            noise = Synth.create().wave(Synth.Wave.NOISE).sampleRate(22050)
                    .envelope(0.05f, 0.2f, 0.45f, 0.4f).filter(3800f, 0.7f)
                    .seeded(52L).render(0.8f);
            pad = Synth.create().wave(Synth.Wave.TRIANGLE).frequency(220f).sampleRate(22050)
                    .envelope(0.35f, 0.4f, 0.65f, 0.6f).filter(2400f, 0.4f)
                    .lfo(4f, 0.12f).seeded(53L).render(1.4f);
            mutated = Sfx.mutate(place, 71L);

            surfaces.put("stone", step);
            surfaces.put("panel", uiTick);
            surfaces.put("gravel", Sfx.mutate(step, 72L));

            bedWav = wav(bedTrack());
            pulseWav = wav(pulseTrack());
            airWav = wav(airTrack());
        }

        public Sound placeholder() { return Audio.placeholderBeep(); }
        public Map<Object, Sound> surfaces() { return surfaces; }
        public byte[] bedWav() { return bedWav.clone(); }
        public byte[] pulseWav() { return pulseWav.clone(); }
        public byte[] airWav() { return airWav.clone(); }
        public Sound[] variationPool() { return new Sound[]{uiTick, confirm, beacon, sweep}; }
    }

    private SampleSounds() { }

    public static Kit create() { return new Kit(); }

    private static Sound tone(float hz, float seconds, Synth.Wave wave, float cutoff, long seed) {
        return Synth.create().wave(wave).frequency(hz).sampleRate(44100)
                .envelope(0.004f, 0.03f, 0.65f, Math.max(0.03f, seconds * 0.35f))
                .filter(cutoff, 0.4f).seeded(seed).render(seconds);
    }

    private static byte[] wav(Sound sound) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            AudioIO.writeWav(sound, out);
        } catch (Exception e) {
            throw new IllegalStateException("sample WAV generation failed", e);
        }
        return out.toByteArray();
    }

    /** Eight-second neutral bed. Loop points are supplied by the game, not the library. */
    private static Sound bedTrack() {
        Sound bar = Sequence.create().sampleRate(22050)
                .note(0.00f, 220.00f, 0.48f, Synth.Wave.TRIANGLE, 0.22f)
                .note(0.50f, 329.63f, 0.48f, Synth.Wave.SINE, 0.19f)
                .note(1.00f, 261.63f, 0.48f, Synth.Wave.TRIANGLE, 0.20f)
                .note(1.50f, 392.00f, 0.48f, Synth.Wave.SINE, 0.18f)
                .render();
        return repeat(bar, 4);
    }

    private static Sound pulseTrack() {
        Sound bar = Sequence.create().sampleRate(22050)
                .note(0.00f, 110.00f, 0.16f, Synth.Wave.SQUARE, 0.14f)
                .note(0.50f, 110.00f, 0.13f, Synth.Wave.SQUARE, 0.12f)
                .note(1.00f, 146.83f, 0.16f, Synth.Wave.SQUARE, 0.13f)
                .note(1.50f, 110.00f, 0.13f, Synth.Wave.SQUARE, 0.12f)
                .render();
        return repeat(bar, 4);
    }

    private static Sound airTrack() {
        Sound bar = Sequence.create().sampleRate(22050)
                .note(0.00f, 880.00f, 0.90f, Synth.Wave.SINE, 0.06f)
                .note(1.00f, 1174.66f, 0.90f, Synth.Wave.SINE, 0.05f)
                .render();
        Sound air = Synth.create().wave(Synth.Wave.NOISE).sampleRate(22050)
                .envelope(0.8f, 0.6f, 0.3f, 0.8f).filter(5200f, 0.3f)
                .seeded(91L).render(2f);
        return repeat(Audio.mix(bar, air), 4);
    }

    private static Sound repeat(Sound source, int times) {
        Sound out = source;
        for (int i = 1; i < times; i++) out = Audio.concat(out, source);
        return out;
    }

    /** Demonstrates an effect object owned entirely by the sample. */
    public static Effect sampleLowpass(float hz) { return Effect.lowpass(hz); }
}
