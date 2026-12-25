package onestep.internal.audio;

/** Immutable interleaved float PCM. Samples are normalized to [-1, 1]. */
public final class Pcm {
    public final float[] samples;
    public final int channels;
    public final int sampleRate;
    public final int loopStartFrame;
    public final int loopEndFrame;

    public Pcm(float[] samples, int channels, int sampleRate) {
        this(samples, channels, sampleRate, -1, -1);
    }

    public Pcm(float[] samples, int channels, int sampleRate, int loopStartFrame, int loopEndFrame) {
        if (channels <= 0 || sampleRate <= 0) throw new IllegalArgumentException("bad PCM format");
        this.samples = samples.clone();
        this.channels = channels;
        this.sampleRate = sampleRate;
        this.loopStartFrame = loopStartFrame;
        this.loopEndFrame = loopEndFrame;
    }

    public int frames() { return samples.length / channels; }
    public float duration() { return frames() / (float) sampleRate; }
    public boolean hasLoop() { return loopStartFrame >= 0 && loopEndFrame > loopStartFrame; }
}
