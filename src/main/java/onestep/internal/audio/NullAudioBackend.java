package onestep.internal.audio;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Headless/fallback backend. It is a real no-op implementation, not a stubbed facade. */
public final class NullAudioBackend implements AudioBackend {
    private final String reason;
    private final Set<Integer> buffers = new HashSet<>();
    private final Set<Integer> sources = new HashSet<>();
    private final Set<Integer> effects = new HashSet<>();
    private final Set<Integer> filters = new HashSet<>();
    private final Set<Integer> slots = new HashSet<>();
    private final Set<Integer> playing = new HashSet<>();
    private final List<String> devices = new ArrayList<>();
    private int next = 1;
    private boolean debug;

    public NullAudioBackend(String reason) { this.reason = reason == null ? "no device" : reason; }

    @Override public String name() { return "Null"; }
    @Override public boolean isNull() { return true; }
    @Override public String deviceName() { return "null (" + reason + ")"; }
    @Override public List<String> devices() { return List.copyOf(devices); }
    @Override public int maxSources() { return 0; }
    @Override public int sampleRate() { return 48000; }
    @Override public float latencyMs() { return 0f; }
    @Override public boolean supportsEfx() { return false; }
    @Override public boolean supportsHrtf() { return false; }
    @Override public boolean supportsReopen() { return false; }
    @Override public boolean supportsDisconnect() { return false; }
    @Override public boolean supportsSourceResampler() { return false; }
    @Override public boolean supportsFloatBuffers() { return true; }
    @Override public void setDebug(boolean value) { debug = value; }

    @Override public int createBuffer(int channels, int sampleRate, float[] pcm) {
        int id = next++;
        buffers.add(id);
        return id;
    }
    @Override public void uploadBuffer(int buffer, int channels, int sampleRate, float[] pcm, int frames) { }
    @Override public void deleteBuffer(int buffer) { buffers.remove(buffer); }
    @Override public int createSource() { int id = next++; sources.add(id); return id; }
    @Override public void deleteSource(int source) { sources.remove(source); playing.remove(source); }
    @Override public void bindBuffer(int source, int buffer) { }
    @Override public void play(int source) { playing.add(source); }
    @Override public void stop(int source) { playing.remove(source); }
    @Override public void pause(int source) { playing.remove(source); }
    @Override public void rewind(int source) { }
    @Override public boolean playing(int source) { return playing.contains(source); }
    @Override public int processed(int source) { return 0; }
    @Override public void queue(int source, int buffer) { }
    @Override public int unqueue(int source) { return 0; }
    @Override public void clearQueued(int source) { }
    @Override public void sourceParams(int source, float gain, float pitch, float px, float py, float pz,
                                       float vx, float vy, float vz, float dx, float dy, float dz,
                                       boolean spatial, float refDistance, float maxDistance, float rolloff,
                                       int distanceModel, float coneInnerDeg, float coneOuterDeg,
                                       float coneOuterGain) { }
    @Override public void listener(float px, float py, float pz, float fx, float fy, float fz,
                                   float ux, float uy, float uz, float vx, float vy, float vz,
                                   float gain, float dopplerVelocity) { }
    @Override public void setDistanceModel(int model) { }
    @Override public int createFilter() { int id = next++; filters.add(id); return id; }
    @Override public void deleteFilter(int filter) { filters.remove(filter); }
    @Override public void filterParams(int filter, float lowpassHz, float highpassHz, int sampleRate) { }
    @Override public void sourceFilter(int source, int filter) { }
    @Override public int createEffect(int type, float[] params) { int id = next++; effects.add(id); return id; }
    @Override public void updateEffect(int effect, int type, float[] params) { }
    @Override public void deleteEffect(int effect) { effects.remove(effect); }
    @Override public int createAuxSlot(int effect, float gain) { int id = next++; slots.add(id); return id; }
    @Override public void deleteAuxSlot(int slot) { slots.remove(slot); }
    @Override public void auxSlotGain(int slot, float gain) { }
    @Override public void sourceSend(int source, int index, int slot, float gain) { }
    @Override public boolean reopenDevice(int hrtfMode) { return false; }
    @Override public boolean setDevice(String name, int hrtfMode) { return false; }
    @Override public String extensions() { return "none (null backend)"; }
    @Override public int[] resourceCounts() {
        return new int[]{sources.size(), buffers.size(), effects.size(), filters.size(),
                slots.size(), 0, 0};
    }
    @Override public void close() {
        buffers.clear(); sources.clear(); effects.clear(); filters.clear(); slots.clear(); playing.clear();
        if (debug) System.out.println("[NullAudioBackend] closed cleanly");
    }
}
