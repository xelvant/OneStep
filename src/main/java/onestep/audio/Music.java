package onestep.audio;

import onestep.internal.audio.AudioEngine;
import onestep.internal.audio.StreamHandle;
import onestep.core.Log;
import onestep.util.EventBus;
import onestep.audio.events.MusicBeat;

import java.util.function.Consumer;

/**
 * A decoded stream with its own source. Streaming buffers are recycled by the dedicated
 * audio thread; the decoder runs on a private worker. All controls are main-thread only.
 */
public final class Music {
    private final String name;
    private volatile byte[] bytes;
    private StreamHandle handle;
    private float volume = 1f;
    private Bus bus;
    private boolean looping, suppressAutoNext;
    private float loopStartSeconds = -1f, loopEndSeconds = -1f;
    private boolean loopPointsApplied;
    private Playlist playlist;
    private Consumer<MusicBeat> beatCallback;
    private java.util.function.Consumer<MusicBeat> busListener;
    private boolean playing;
    private float pendingOffsetSeconds;
    private boolean initRequested;

    Music(String name, byte[] bytes) {
        this.name = name == null || name.isBlank() ? "music" : name;
        this.bytes = bytes == null ? new byte[0] : bytes.clone();
    }

    public static Music fromBytes(String name, byte[] data) { return new Music(name, data); }
    public String name() { return name; }
    public byte[] bytes() { return bytes.clone(); }
    /** Loading hook used by Assets; safe only while the stream is stopped. */
    public void setData(byte[] data) { bytes = data == null ? new byte[0] : data.clone(); }
    public StreamHandle handle() { return handle; }

    public Music setBus(Bus value) {
        bus = value == null ? Bus.master() : value;
        initRequested = false;
        return this;
    }
    public Bus bus() { return bus == null ? Bus.master() : bus; }

    /**
     * Prepares a bus named after the audio file. The bus is created on first play(), so this
     * is safe to call before {@code Game.create()} initializes audio. Explicit {@link #setBus}
     * calls always win.
     */
    public Music init() { initRequested = true; return this; }

    private void ensureBus() {
        if (!initRequested || bus != null) return;
        bus = Bus.create(busName());
        initRequested = false;
    }

    private String busName() {
        String simple = name.replace('\\', '/');
        int slash = simple.lastIndexOf('/');
        if (slash >= 0) simple = simple.substring(slash + 1);
        return simple.isEmpty() ? "music" : simple;
    }

    public float volume() { return volume; }
    public Music volume(float value) { volume = onestep.internal.audio.AudioUtil.clamp(value, 0f, 4f);
        if (handle != null) handle.volume = volume; return this; }

    public boolean playing() { return playing && handle != null && handle.playing; }
    public void play() {
        ensureBus();
        AudioEngine engine = AudioEngine.get();
        if (handle == null || handle.dead) handle = engine.createStream(this, null);
        suppressAutoNext = false;
        loopPointsApplied = false;
        handle.volume = volume;
        handle.tempo = 1f;
        handle.looping = looping;
        handle.paused = false;
        handle.playing = true;
        handle.fadeFrom = 1f; handle.fadeTo = 1f; handle.fadeTime = 0f; handle.fadeElapsed = 0f;
        playing = true;
        engine.startDecoder(handle, bytes, name);
    }
    public void stop() {
        suppressAutoNext = true;
        playing = false;
        if (handle == null) return;
        handle.playing = false;
        handle.paused = false;
        handle.resetQueue(AudioEngine.get().backend());
    }
    public void pause() {
        if (handle == null) return;
        handle.paused = true;
    }
    public void resume() {
        if (handle == null) return;
        handle.paused = false;
        handle.playing = true;
    }
    public void fadeIn(float seconds) { fade(0f, 1f, seconds); }
    public void fadeOut(float seconds) { fade(1f, 0f, seconds); }
    private void fade(float from, float to, float seconds) {
        if (handle == null) return;
        handle.fadeFrom = from;
        handle.fadeTo = to;
        handle.fadeTime = Math.max(0f, seconds);
        handle.fadeElapsed = 0f;
    }
    public void crossfadeTo(Music other, float seconds) {
        if (other == null) return;
        fadeOut(seconds);
        other.volume(volume);
        other.play();
        other.fadeIn(seconds);
    }
    public Music loop(boolean value) {
        looping = value;
        if (handle != null) handle.looping = value;
        if (value && handle != null && handle.decoder != null) applyLoopPoints();
        return this;
    }
    public boolean loop() { return looping; }
    public Music loopPoints(float startSeconds, float endSeconds) {
        loopStartSeconds = startSeconds;
        loopEndSeconds = endSeconds;
        loopPointsApplied = false;
        if (handle != null && handle.decoder != null) applyLoopPoints();
        return this;
    }
    private void applyLoopPoints() {
        if (handle == null || handle.decoder == null || loopPointsApplied) return;
        int rate = handle.sampleRate();
        long frames = handle.frames();
        long start = loopStartSeconds < 0f ? 0 : (long) (loopStartSeconds * rate);
        long end = loopEndSeconds < 0f || loopEndSeconds * rate > frames
                ? frames : (long) (loopEndSeconds * rate);
        handle.loopStart = start;
        handle.loopEnd = end;
        loopPointsApplied = true;
        Log.info("Music loop points: %s %.2fs..%.2fs", name, start / (float) rate, end / (float) rate);
    }
    public Music seek(float seconds) {
        if (handle != null) handle.requestSeek(seconds);
        return this;
    }
    /** Shifts playback by milliseconds: positive skips forward, negative rewinds. */
    public Music offsetMillis(long milliseconds) {
        float delta = milliseconds / 1000f;
        if (handle != null && handle.decoder != null) seek(position() + delta);
        else pendingOffsetSeconds = Math.max(0f, pendingOffsetSeconds + delta);
        return this;
    }
    /** Coarse whole-second form of {@link #offsetMillis(long)}. */
    public Music offsetSeconds(int seconds) { return offsetMillis(seconds * 1000L); }
    public float position() { return handle == null ? 0f : handle.positionSeconds(); }
    public float duration() { return handle == null ? 0f : handle.durationSeconds(); }
    public Music tempo(float value) {
        if (handle != null) handle.tempo = onestep.internal.audio.AudioUtil.clamp(value, 0.25f, 4f);
        return this;
    }
    public float tempo() { return handle == null ? 1f : handle.tempo; }

    /** Beat callback is delivered on the main thread from Audio.update(). */
    public void onBeat(float bpm, Consumer<MusicBeat> cb) {
        if (handle != null) handle.bpm = Math.max(1, (int) bpm);
        beatCallback = cb;
        if (busListener != null) EventBus.off(MusicBeat.class, busListener);
        if (cb != null) {
            busListener = event -> {
                if (name.equals(event.source) && beatCallback != null) beatCallback.accept(event);
            };
            EventBus.on(MusicBeat.class, busListener);
        }
    }
    void assignPlaylist(Playlist value) { playlist = value; }

    /** Main-thread bookkeeping called by AudioEngine.update; allocation-free. */
    public void stepMain(float dt) {
        if (handle == null) return;
        if (handle.decoder != null && !loopPointsApplied && (loopStartSeconds >= 0f || loopEndSeconds >= 0f)) {
            applyLoopPoints();
        }
        if (handle.decoder != null && pendingOffsetSeconds > 0f) {
            handle.requestSeek(pendingOffsetSeconds);
            pendingOffsetSeconds = 0f;
        }
        if (handle.finished && !handle.playing && playing && !suppressAutoNext) {
            playing = false;
            if (playlist != null) playlist.advance();
        }
        if (handle.finished && !handle.playing) playing = false;
    }

    public void detachStream() {
        handle = null;
        playing = false;
        if (busListener != null) {
            EventBus.off(MusicBeat.class, busListener);
            busListener = null;
        }
    }
}
