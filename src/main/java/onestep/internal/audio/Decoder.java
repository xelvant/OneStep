package onestep.internal.audio;

/** Streaming decoder contract. All positions are in PCM frames. */
public interface Decoder extends AutoCloseable {
    int channels();
    int sampleRate();
    long frames();
    long position();
    boolean seek(long frame);
    /** Reads up to {@code frames} frames into interleaved float samples. Returns frames read. */
    int read(float[] out, int offset, int frames);
    long loopStart();
    long loopEnd();
    @Override void close();
}
