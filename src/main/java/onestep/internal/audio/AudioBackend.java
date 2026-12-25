package onestep.internal.audio;

import java.util.List;

/**
 * Single lock-protected path to a native audio implementation.
 *
 * <p>Every method call is serialized by the implementation. Game code never touches
 * OpenAL types; the engine converts all values to primitives before reaching this layer.</p>
 */
public interface AudioBackend extends AutoCloseable {
    String name();
    boolean isNull();
    String deviceName();
    List<String> devices();
    int maxSources();
    /** Number of usable indexed auxiliary sends; zero when EFX is absent. */
    default int maxAuxiliarySends() { return 0; }
    int sampleRate();
    float latencyMs();
    boolean supportsEfx();
    boolean supportsHrtf();
    boolean supportsReopen();
    boolean supportsDisconnect();
    boolean supportsSourceResampler();
    boolean supportsFloatBuffers();
    void setDebug(boolean debug);

    int createBuffer(int channels, int sampleRate, float[] pcm);
    void uploadBuffer(int buffer, int channels, int sampleRate, float[] pcm, int frames);
    void deleteBuffer(int buffer);
    int createSource();
    void deleteSource(int source);
    void bindBuffer(int source, int buffer);
    void play(int source);
    void stop(int source);
    void pause(int source);
    void rewind(int source);
    /** Moves a static source to an absolute playback time in seconds. */
    default void sourceOffset(int source, float seconds) {
        if (seconds <= 0f) rewind(source);
    }
    boolean playing(int source);

    /** Makes the device context current on the calling worker thread. */
    default void makeCurrent() { }
    int processed(int source);
    void queue(int source, int buffer);
    int unqueue(int source);
    /** Stops the source and returns every queued buffer to the free pool. */
    void clearQueued(int source);

    void sourceParams(int source, float gain, float pitch, float px, float py, float pz,
                      float vx, float vy, float vz, float dx, float dy, float dz,
                      boolean spatial, float refDistance, float maxDistance, float rolloff,
                      int distanceModel, float coneInnerDeg, float coneOuterDeg, float coneOuterGain);
    void listener(float px, float py, float pz, float fx, float fy, float fz,
                  float ux, float uy, float uz, float vx, float vy, float vz,
                  float gain, float dopplerVelocity);
    void setDistanceModel(int model);

    int createFilter();
    void deleteFilter(int filter);
    void filterParams(int filter, float lowpassHz, float highpassHz, int sampleRate);
    void sourceFilter(int source, int filter);
    int createEffect(int type, float[] params);
    void updateEffect(int effect, int type, float[] params);
    void deleteEffect(int effect);
    int createAuxSlot(int effect, float gain);
    void deleteAuxSlot(int slot);
    void auxSlotGain(int slot, float gain);
    /** Indexed send; index 0 is the first auxiliary send. slot 0 means "no send". */
    void sourceSend(int source, int index, int slot, float gain);

    /** Optionally reopens the current device; returns false when no capability exists. */
    boolean reopenDevice(int hrtfMode);
    /** Switches to a named device when ALC_SOFT_reopen_device is available. */
    boolean setDevice(String name, int hrtfMode);
    /** Comma-separated capability names, for diagnostics only. */
    String extensions();
    /** True when ALC_EXT_disconnect reports a disconnected device. */
    default boolean deviceDisconnected() { return false; }
    /** True when HRTF is active, not merely supported. */
    default boolean hrtfEnabled() { return false; }

    /** Resource counts for the leak report. */
    int[] resourceCounts();

    @Override void close();
}
