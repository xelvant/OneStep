package onestep.audio;

import java.nio.file.Path;

/** Immutable audio startup configuration. No OpenAL or other backend types are exposed. */
public final class AudioConfig {
    /** HRTF request. AUTO never forces a device that does not advertise ALC_SOFT_HRTF. */
    public enum Hrtf { OFF, AUTO, ON }

    private final String device;
    private final int sampleRateHint;
    private final int maxVoices;
    private final Hrtf hrtf;
    private final int auxSends;
    private final int streamBuffers;
    private final int streamBufferFrames;
    private final float masterVolume;
    private final boolean muteOnFocusLoss;
    private final boolean lowpassOnFocusLoss;
    private final int maxSoundMemoryMB;
    private final boolean debug;
    private final Path cacheDirectory;

    private AudioConfig(String device, int sampleRateHint, int maxVoices, Hrtf hrtf,
                        int auxSends, int streamBuffers, int streamBufferFrames,
                        float masterVolume, boolean muteOnFocusLoss, boolean lowpassOnFocusLoss,
                        int maxSoundMemoryMB, boolean debug, Path cacheDirectory) {
        this.device = device;
        this.sampleRateHint = sampleRateHint;
        this.maxVoices = maxVoices;
        this.hrtf = hrtf;
        this.auxSends = auxSends;
        this.streamBuffers = streamBuffers;
        this.streamBufferFrames = streamBufferFrames;
        this.masterVolume = masterVolume;
        this.muteOnFocusLoss = muteOnFocusLoss;
        this.lowpassOnFocusLoss = lowpassOnFocusLoss;
        this.maxSoundMemoryMB = maxSoundMemoryMB;
        this.debug = debug;
        this.cacheDirectory = cacheDirectory;
    }

    public static AudioConfig defaults() { return new AudioConfig(null, 48000, 64, Hrtf.AUTO,
            2, 4, 24000, 1f, true, false, 64, false, Path.of("build", "m6", "audio-cache")); }

    public String device() { return device; }
    public int sampleRateHint() { return sampleRateHint; }
    public int maxVoices() { return maxVoices; }
    public Hrtf hrtf() { return hrtf; }
    public int auxSends() { return auxSends; }
    public int streamBuffers() { return streamBuffers; }
    public int streamBufferFrames() { return streamBufferFrames; }
    public float masterVolume() { return masterVolume; }
    public boolean muteOnFocusLoss() { return muteOnFocusLoss; }
    public boolean lowpassOnFocusLoss() { return lowpassOnFocusLoss; }
    public int maxSoundMemoryMB() { return maxSoundMemoryMB; }
    public boolean debug() { return debug; }
    public Path cacheDirectory() { return cacheDirectory; }

    public AudioConfig device(String value) { return new AudioConfig(value, sampleRateHint, maxVoices,
            hrtf, auxSends, streamBuffers, streamBufferFrames, masterVolume, muteOnFocusLoss,
            lowpassOnFocusLoss, maxSoundMemoryMB, debug, cacheDirectory); }
    public AudioConfig sampleRateHint(int value) { return new AudioConfig(device, value, maxVoices,
            hrtf, auxSends, streamBuffers, streamBufferFrames, masterVolume, muteOnFocusLoss,
            lowpassOnFocusLoss, maxSoundMemoryMB, debug, cacheDirectory); }
    public AudioConfig maxVoices(int value) { return new AudioConfig(device, sampleRateHint, value,
            hrtf, auxSends, streamBuffers, streamBufferFrames, masterVolume, muteOnFocusLoss,
            lowpassOnFocusLoss, maxSoundMemoryMB, debug, cacheDirectory); }
    public AudioConfig hrtf(Hrtf value) { return new AudioConfig(device, sampleRateHint, maxVoices,
            value, auxSends, streamBuffers, streamBufferFrames, masterVolume, muteOnFocusLoss,
            lowpassOnFocusLoss, maxSoundMemoryMB, debug, cacheDirectory); }
    public AudioConfig auxSends(int value) { return new AudioConfig(device, sampleRateHint, maxVoices,
            hrtf, value, streamBuffers, streamBufferFrames, masterVolume, muteOnFocusLoss,
            lowpassOnFocusLoss, maxSoundMemoryMB, debug, cacheDirectory); }
    public AudioConfig streamBuffers(int value) { return new AudioConfig(device, sampleRateHint,
            maxVoices, hrtf, auxSends, value, streamBufferFrames, masterVolume, muteOnFocusLoss,
            lowpassOnFocusLoss, maxSoundMemoryMB, debug, cacheDirectory); }
    public AudioConfig streamBufferFrames(int value) { return new AudioConfig(device, sampleRateHint,
            maxVoices, hrtf, auxSends, streamBuffers, value, masterVolume, muteOnFocusLoss,
            lowpassOnFocusLoss, maxSoundMemoryMB, debug, cacheDirectory); }
    public AudioConfig masterVolume(float value) { return new AudioConfig(device, sampleRateHint,
            maxVoices, hrtf, auxSends, streamBuffers, streamBufferFrames, value, muteOnFocusLoss,
            lowpassOnFocusLoss, maxSoundMemoryMB, debug, cacheDirectory); }
    public AudioConfig muteOnFocusLoss(boolean value) { return new AudioConfig(device, sampleRateHint,
            maxVoices, hrtf, auxSends, streamBuffers, streamBufferFrames, masterVolume, value,
            lowpassOnFocusLoss, maxSoundMemoryMB, debug, cacheDirectory); }
    public AudioConfig lowpassOnFocusLoss(boolean value) { return new AudioConfig(device, sampleRateHint,
            maxVoices, hrtf, auxSends, streamBuffers, streamBufferFrames, masterVolume, muteOnFocusLoss,
            value, maxSoundMemoryMB, debug, cacheDirectory); }
    public AudioConfig maxSoundMemoryMB(int value) { return new AudioConfig(device, sampleRateHint,
            maxVoices, hrtf, auxSends, streamBuffers, streamBufferFrames, masterVolume, muteOnFocusLoss,
            lowpassOnFocusLoss, value, debug, cacheDirectory); }
    public AudioConfig debug(boolean value) { return new AudioConfig(device, sampleRateHint, maxVoices,
            hrtf, auxSends, streamBuffers, streamBufferFrames, masterVolume, muteOnFocusLoss,
            lowpassOnFocusLoss, maxSoundMemoryMB, value, cacheDirectory); }
    public AudioConfig cacheDirectory(Path value) { return new AudioConfig(device, sampleRateHint,
            maxVoices, hrtf, auxSends, streamBuffers, streamBufferFrames, masterVolume, muteOnFocusLoss,
            lowpassOnFocusLoss, maxSoundMemoryMB, debug, value); }
}
