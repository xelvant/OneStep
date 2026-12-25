package onestep.audio;

/** Snapshot of audio runtime counters. All values are sampled, not estimated. */
public final class AudioStats {
    public final String backend;
    public final String device;
    public final boolean nullBackend;
    public final int voicesUsed, voicesPeak, virtualVoices, maxVoices;
    public final int streamingBuffers, bufferMemoryBytes, decodeQueue;
    public final float updateCpuMs;
    public final int sources, buffers, effects, filters, auxSlots, threads, decoders;

    public AudioStats(String backend, String device, boolean nullBackend,
                      int voicesUsed, int voicesPeak, int virtualVoices, int maxVoices,
                      int streamingBuffers, int bufferMemoryBytes, int decodeQueue,
                      float updateCpuMs, int[] resources) {
        this.backend = backend;
        this.device = device;
        this.nullBackend = nullBackend;
        this.voicesUsed = voicesUsed;
        this.voicesPeak = voicesPeak;
        this.virtualVoices = virtualVoices;
        this.maxVoices = maxVoices;
        this.streamingBuffers = streamingBuffers;
        this.bufferMemoryBytes = bufferMemoryBytes;
        this.decodeQueue = decodeQueue;
        this.updateCpuMs = updateCpuMs;
        int[] r = resources == null ? new int[7] : resources;
        this.sources = r[0];
        this.buffers = r[1];
        this.effects = r[2];
        this.filters = r[3];
        this.auxSlots = r[4];
        this.threads = r[5];
        this.decoders = r[6];
    }

    @Override public String toString() {
        return "AudioStats{" + backend + " device=" + device
                + " voices=" + voicesUsed + "/" + maxVoices + " peak=" + voicesPeak
                + " virtual=" + virtualVoices + " streams=" + streamingBuffers
                + " bufferMB=" + String.format("%.2f", bufferMemoryBytes / 1048576f)
                + " decodeQueue=" + decodeQueue + " updateMs=" + String.format("%.3f", updateCpuMs)
                + " leaks={src=" + sources + ",buf=" + buffers + ",fx=" + effects
                + ",flt=" + filters + ",aux=" + auxSlots + ",thr=" + threads
                + ",dec=" + decoders + "}}";
    }
}
