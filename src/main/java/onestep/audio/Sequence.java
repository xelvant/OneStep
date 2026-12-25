package onestep.audio;

import java.util.ArrayList;
import java.util.List;

/** Generic timed note sequence. The game supplies all notes and timbres. */
public final class Sequence {
    private static final class Note {
        float time, frequency, duration, volume;
        Synth.Wave wave;
    }

    private final List<Note> notes = new ArrayList<>();
    private int sampleRate = 44100;

    private Sequence() { }

    public static Sequence create() { return new Sequence(); }
    public Sequence sampleRate(int value) { sampleRate = Math.max(8000, value); return this; }
    public Sequence note(float time, float frequency, float duration, Synth.Wave wave, float volume) {
        Note n = new Note();
        n.time = Math.max(0f, time); n.frequency = Math.max(1f, frequency);
        n.duration = Math.max(0.01f, duration); n.wave = wave; n.volume = volume;
        notes.add(n);
        return this;
    }
    public int size() { return notes.size(); }
    public Sound render() {
        float end = 0f;
        for (int i = 0; i < notes.size(); i++) {
            Note n = notes.get(i);
            end = Math.max(end, n.time + n.duration);
        }
        int frames = Math.max(1, (int) (end * sampleRate));
        float[] out = new float[frames];
        for (int i = 0; i < notes.size(); i++) {
            Note n = notes.get(i);
            Sound voice = Synth.create().wave(n.wave).frequency(n.frequency)
                    .envelope(Math.min(0.01f, n.duration * 0.1f), n.duration * 0.2f, 0.7f, n.duration * 0.3f)
                    .sampleRate(sampleRate).render(n.duration);
            int offset = Math.min(frames, (int) (n.time * sampleRate));
            for (int j = 0; j < voice.frames() && offset + j < frames; j++) {
                out[offset + j] += voice.pcm.samples[j] * n.volume;
            }
        }
        for (int i = 0; i < out.length; i++) out[i] = onestep.internal.audio.AudioUtil.clamp(out[i], -1f, 1f);
        return Sound.fromPcm("sequence", out, 1, sampleRate);
    }
}
