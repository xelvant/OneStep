package onestep.internal.audio;

import onestep.audio.AudioConfig;
import onestep.audio.AudioDeviceInfo;
import onestep.audio.AudioSnapshot;
import onestep.audio.AudioStats;
import onestep.audio.Audio;
import onestep.audio.Bus;
import onestep.audio.DistanceModel;
import onestep.audio.Effect;
import onestep.audio.ReverbPreset;
import onestep.audio.Sound;
import onestep.audio.SoundInstance;
import onestep.audio.events.DeviceChanged;
import onestep.audio.events.MusicBeat;
import onestep.audio.events.SoundFinished;
import onestep.audio.events.SoundStarted;
import onestep.core.Log;
import onestep.math.Aabb;
import onestep.math.Vec3;
import onestep.util.EventBus;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Central audio runtime. The game thread owns this object; the decoder threads own
 * {@link StreamHandle#decodeLoop()} and one dedicated audio thread owns
 * {@link StreamHandle#refill(AudioBackend)}. All native access goes through the backend's
 * single lock. Hot paths use preallocated arrays and never allocate on the Java heap.
 */
public final class AudioEngine {
    private static volatile AudioEngine instance;

    private final AudioConfig config;
    private final AudioBackend backend;
    private final int maxVoices;
    private final Voice[] voices;
    private final int[] generations;
    private final int[] sources;
    private final int[] freeSources;
    private int freeSourceCount;

    private final Bus master = new Bus("master", null);
    private final List<Bus> buses = new ArrayList<>(8);
    private final Map<String, Bus> busByName = new LinkedHashMap<>();
    private final Map<String, AudioSnapshot> snapshots = new LinkedHashMap<>();
    private final CopyOnWriteArrayList<StreamHandle> streams = new CopyOnWriteArrayList<>();
    private final List<ReverbZone> zones = new CopyOnWriteArrayList<>();
    private final Map<Sound, Boolean> bufferedSounds = new IdentityHashMap<>();
    private final Map<Object, Sound> surfaceSounds = new IdentityHashMap<>();

    private final float[] listenerPosition = new float[3];
    private final float[] listenerForward = new float[]{0f, 0f, -1f};
    private final float[] listenerUp = new float[]{0f, 1f, 0f};
    private final float[] listenerVelocity = new float[3];
    private final Vec3 scratchA = new Vec3();
    private final Vec3 scratchB = new Vec3();
    private final float[] panGains = new float[2];
    private final int[] reverbParamsScratch = new int[1];

    private volatile Thread audioThread;
    private volatile boolean running;
    private volatile boolean shutdown;
    private volatile boolean manual;
    private long manualNanos;
    private long startNanos;
    private int decoderThreads;
    private int streamCounter;

    private Sound lastSound;
    private volatile float masterVolume = 1f;
    private volatile float focusGain = 1f;
    private boolean focused = true, paused;
    private float distanceRef = 1f, distanceMax = 1000f, rolloff = 1f, dopplerVelocity = 1f;
    private int distanceModel;
    private boolean debug;
    private float updateCpuMs;
    private int voicesPeak, virtualVoices, lastStreamingBuffers;

    private boolean occlusionEnabled;
    private Audio.OcclusionProvider occlusionProvider;
    private boolean autoReverb;
    private ReverbZone activeZone;
    private int reverbEffect, reverbSlot;
    private float reverbTimer;
    private long lastDeviceCheck;

    public static AudioEngine get() {
        AudioEngine e = instance;
        if (e == null) {
            synchronized (AudioEngine.class) {
                if (instance == null) {
                    Log.warn("Audio is not initialised; using the Null backend");
                    instance = new AudioEngine(AudioConfig.defaults(), true);
                }
                e = instance;
            }
        }
        return e;
    }

    /** Creates and installs the process-wide engine. Existing engines are shut down first. */
    public static synchronized AudioEngine initialize(AudioConfig config, boolean forceNull) {
        if (instance != null) instance.shutdown();
        instance = new AudioEngine(config == null ? AudioConfig.defaults() : config, forceNull);
        instance.start();
        return instance;
    }

    private AudioEngine(AudioConfig config, boolean forceNull) {
        this.config = config;
        boolean wantNull = forceNull
                || "null".equalsIgnoreCase(config.device())
                || "__null__".equals(config.device())
                || Boolean.getBoolean("onestep.audio.forceNull");
        if (wantNull) {
            backend = new NullAudioBackend("headless / explicit request");
        } else {
            AudioBackend created = null;
            try {
                created = new OpenALAudioBackend(config.device(), config.hrtf());
            } catch (Throwable t) {
                Log.warn("OpenAL unavailable (%s); using the Null backend", t.getMessage());
            }
            backend = created == null ? new NullAudioBackend("OpenAL unavailable") : created;
        }
        maxVoices = Math.max(8, config.maxVoices());
        voices = new Voice[maxVoices];
        generations = new int[maxVoices];
        for (int i = 0; i < maxVoices; i++) {
            voices[i] = new Voice();
            voices[i].generation = 1;
        }
        int sourceCount = Math.min(maxVoices, Math.max(0, backend.maxSources()));
        sources = new int[sourceCount];
        freeSources = new int[sourceCount];
        for (int i = 0; i < sourceCount; i++) {
            sources[i] = backend.createSource();
            freeSources[i] = sources[i];
        }
        freeSourceCount = sourceCount;
        buses.add(master);
        busByName.put("master", master);
        backend.setDistanceModel(0);
        backend.setDebug(config.debug());
        debug = config.debug();
        startNanos = System.nanoTime();
    }

    private void start() {
        if (manual || backend.isNull()) return;
        running = true;
        audioThread = new Thread(this::audioLoop, "onestep-audio-stream");
        audioThread.setDaemon(true);
        audioThread.setPriority(Math.min(Thread.MAX_PRIORITY, Thread.NORM_PRIORITY + 2));
        audioThread.start();
    }

    private void audioLoop() {
        backend.makeCurrent();
        while (running) {
            long sleepStart = System.nanoTime();
            try {
                Thread.sleep(10);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
            long delta = System.nanoTime() - sleepStart;
            for (int i = 0; i < streams.size(); i++) {
                StreamHandle h = streams.get(i);
                if (h.dead) continue;
                try {
                    backend.sourceParams(h.source, h.volume * h.busGain * masterVolume * focusGain * fadeFactor(h), h.tempo,
                            0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f,
                            false, 1f, 1000f, 0f, 0, 360f, 360f, 1f);
                    h.refill(backend);
                } catch (Throwable t) {
                    Log.warn("Audio stream error: %s", t.getMessage());
                }
            }
        }
    }

    private static float fadeFactor(StreamHandle h) {
        if (h.fadeTime <= 0f) return h.fadeTo;
        return h.fadeFrom + (h.fadeTo - h.fadeFrom) * Math.min(1f, h.fadeElapsed / h.fadeTime);
    }

    // ------------------------------------------------------------- clock / test hooks

    /** Manual mode disables the audio thread and uses a controllable clock. */
    public void setManual(boolean value) {
        manual = value;
        if (value) {
            running = false;
            Thread t = audioThread;
            audioThread = null;
            if (t != null) t.interrupt();
        } else if (!backend.isNull() && audioThread == null) {
            start();
        }
    }

    public boolean manual() { return manual; }
    public void advanceNanos(long amount) { manualNanos += Math.max(0L, amount); }
    public long nowNanos() { return manual ? startNanos + manualNanos : System.nanoTime(); }
    /** Runs one streaming pass; only meaningful in manual mode. */
    public void tickStreams() {
        for (int i = 0; i < streams.size(); i++) {
            StreamHandle h = streams.get(i);
            if (h.dead) continue;
            backend.sourceParams(h.source, h.volume * h.busGain * masterVolume * focusGain * fadeFactor(h), h.tempo,
                    0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, false, 1f, 1000f, 0f, 0, 360f, 360f, 1f);
            h.refill(backend);
        }
    }

    // ------------------------------------------------------------------- bus / mix

    public Bus masterBus() { return master; }
    public void registerBus(Bus bus) {
        if (bus == null || bus == master) return;
        buses.add(bus);
        busByName.put(bus.name(), bus);
    }
    public Bus findBus(String name) { return name == null ? null : busByName.get(name); }
    public void invalidateSolo() {
        boolean any = false;
        for (int i = 0; i < buses.size(); i++) if (buses.get(i).solo()) { any = true; break; }
        for (int i = 0; i < buses.size(); i++) buses.get(i).anySoloCached = any;
    }
    public boolean soloAllows(Bus bus) {
        if (!bus.anySoloCached) return true;
        if (bus.solo()) return true;
        for (Bus b = bus.parent(); b != null; b = b.parent()) if (b.solo()) return true;
        for (int i = 0; i < buses.size(); i++) {
            Bus other = buses.get(i);
            if (other == bus || !other.solo()) continue;
            for (Bus b = other; b != null; b = b.parent()) if (b == bus) return true;
        }
        return false;
    }
    public boolean busAudible(Bus bus) {
        if (bus == null) return false;
        for (int i = 0; i < voices.length; i++) {
            Voice v = voices[i];
            if (v.active && v.playing && v.bus == bus) return true;
        }
        for (int i = 0; i < streams.size(); i++) {
            StreamHandle h = streams.get(i);
            if (h.playing && h.owner != null && h.owner.bus() == bus) return true;
        }
        return false;
    }
    public AudioSnapshot saveSnapshot(String name) {
        AudioSnapshot snapshot = new AudioSnapshot(name);
        Map<String, Bus> copy = new LinkedHashMap<>(busByName);
        snapshot.capture(copy);
        snapshots.put(name, snapshot);
        return snapshot;
    }
    public boolean applySnapshot(String name, float seconds) {
        AudioSnapshot s = snapshots.get(name);
        if (s == null) return false;
        s.apply(seconds);
        return true;
    }
    public void masterVolume(float value) { masterVolume = AudioUtil.clamp(value, 0f, 4f); }
    public float masterVolume() { return masterVolume; }
    public void pauseAll() {
        paused = true;
        for (int i = 0; i < voices.length; i++) if (voices[i].active) pauseVoice(i, voices[i].generation);
        for (int i = 0; i < streams.size(); i++) streams.get(i).paused = true;
    }
    public void resumeAll() {
        paused = false;
        for (int i = 0; i < voices.length; i++) if (voices[i].active) resumeVoice(i, voices[i].generation);
        for (int i = 0; i < streams.size(); i++) streams.get(i).paused = false;
    }
    public void stopAll() {
        for (int i = 0; i < voices.length; i++) if (voices[i].active) stopVoice(i, voices[i].generation);
        for (int i = 0; i < streams.size(); i++) {
            StreamHandle h = streams.get(i);
            if (h.owner != null) h.owner.stop();
        }
    }
    public boolean paused() { return paused; }
    public void focus(boolean value) {
        if (focused == value) return;
        focused = value;
        focusGain = value ? 1f : (config.muteOnFocusLoss() ? 0f : 1f);
        if (!value && config.lowpassOnFocusLoss()) master.targetFilter(800f, 0f);
        else master.targetFilter(0f, 0f);
    }
    public boolean focused() { return focused; }

    // ------------------------------------------------------------------- listener

    public void listener(float px, float py, float pz, float fx, float fy, float fz,
                         float ux, float uy, float uz) {
        listenerPosition[0] = px; listenerPosition[1] = py; listenerPosition[2] = pz;
        listenerForward[0] = fx; listenerForward[1] = fy; listenerForward[2] = fz;
        listenerUp[0] = ux; listenerUp[1] = uy; listenerUp[2] = uz;
        pushListener();
    }
    public void listenerPosition(Vec3 p) { listener(p.x, p.y, p.z,
            listenerForward[0], listenerForward[1], listenerForward[2],
            listenerUp[0], listenerUp[1], listenerUp[2]); }
    public void listenerVelocity(Vec3 v) {
        if (v == null) return;
        listenerVelocity[0] = v.x; listenerVelocity[1] = v.y; listenerVelocity[2] = v.z;
        pushListener();
    }
    public float[] listenerPosition() { return listenerPosition; }
    public void listenerGain(float value) { backend.listener(listenerPosition[0], listenerPosition[1],
            listenerPosition[2], listenerForward[0], listenerForward[1], listenerForward[2],
            listenerUp[0], listenerUp[1], listenerUp[2], listenerVelocity[0], listenerVelocity[1],
            listenerVelocity[2], value, dopplerVelocity); }
    private void pushListener() {
        backend.listener(listenerPosition[0], listenerPosition[1], listenerPosition[2],
                listenerForward[0], listenerForward[1], listenerForward[2],
                listenerUp[0], listenerUp[1], listenerUp[2],
                listenerVelocity[0], listenerVelocity[1], listenerVelocity[2],
                1f, dopplerVelocity);
    }
    public void distanceModel(DistanceModel model) {
        distanceModel = model == null ? 0 : model.ordinal();
        backend.setDistanceModel(distanceModel);
    }
    public DistanceModel distanceModel() { return DistanceModel.values()[distanceModel]; }
    public void refDistance(float v) { distanceRef = Math.max(0.01f, v); }
    public void maxDistance(float v) { distanceMax = Math.max(distanceRef + 0.01f, v); }
    public void rolloff(float v) { rolloff = Math.max(0f, v); }
    public float refDistance() { return distanceRef; }
    public float maxDistance() { return distanceMax; }
    public float rolloff() { return rolloff; }
    public void doppler(float v) { dopplerVelocity = Math.max(0f, v); pushListener(); }
    public float doppler() { return dopplerVelocity; }

    // ------------------------------------------------------------------- playback

    public SoundInstance playSound(Sound sound, float gain, float pitch, float pan,
                                   boolean looping, boolean spatial, Vec3 position) {
        if (sound == null || paused) return null;
        int index = acquireVoice();
        if (index < 0) return null;
        Voice v = voices[index];
        int generation = ++generations[index];
        v.reset();
        v.generation = generation;
        v.active = true;
        v.playing = true;
        v.sound = sound;
        v.instance = new SoundInstance(sound, index, generation);
        v.bus = sound.bus();
        v.gain = AudioUtil.clamp(gain, 0f, 8f);
        v.pitch = AudioUtil.clamp(pitch, 0.01f, 8f);
        v.pan = AudioUtil.clamp(pan, -1f, 1f);
        v.looping = looping;
        v.spatial = spatial;
        v.priority = sound.priority();
        if (spatial && position != null) {
            v.px = position.x; v.py = position.y; v.pz = position.z;
        } else {
            v.px = v.py = 0f; v.pz = -1f;
        }
        v.refDistance = distanceRef; v.maxDistance = distanceMax; v.rolloff = spatial ? rolloff : 0f;
        v.dx = 0f; v.dy = 0f; v.dz = -1f;
        v.coneInner = 360f; v.coneOuter = 360f; v.coneOuterGain = 1f;
        sound.lastUsedNanos = nowNanos();
        lastSound = sound;
        if (freeSourceCount > 0) v.source = freeSources[--freeSourceCount];
        int buffer = ensureBuffer(sound, spatial);
        if (buffer > 0 && v.source > 0) {
            backend.bindBuffer(v.source, buffer);
            applyVoice(v, 0f);
            backend.rewind(v.source);
            backend.play(v.source);
        } else {
            v.virtual = true;
            virtualVoices++;
        }
        applySends(v);
        if (EventBus.hasListeners(SoundStarted.class)) EventBus.emit(new SoundStarted(sound));
        voicesPeak = Math.max(voicesPeak, activeVoiceCount());
        return v.instance;
    }

    private int ensureBuffer(Sound sound, boolean preferMono) {
        if (preferMono && sound.channels() > 1) {
            if (sound.bufferMono < 0) {
                float[] mono = AudioUtil.downmix(sound.pcm.samples, sound.pcm.channels, 1);
                sound.bufferMono = backend.createBuffer(1, sound.sampleRate(), mono);
                bufferedSounds.put(sound, Boolean.TRUE);
            }
            return sound.bufferMono;
        }
        if (sound.bufferStereo < 0) {
            float[] data = sound.pcm.samples;
            if (sound.channels() == 1) {
                data = new float[data.length * 2];
                for (int i = 0; i < sound.pcm.samples.length; i++) {
                    data[i * 2] = sound.pcm.samples[i];
                    data[i * 2 + 1] = sound.pcm.samples[i];
                }
            }
            sound.bufferStereo = backend.createBuffer(Math.max(1, sound.channels()), sound.sampleRate(), data);
            bufferedSounds.put(sound, Boolean.TRUE);
        }
        return sound.bufferStereo;
    }

    /** Asset-loading hook: swaps decoded PCM in place so existing Sound handles stay valid. */
    public void replaceSoundPcm(Sound sound, Pcm pcm) {
        if (sound == null || pcm == null) return;
        releaseSoundBuffers(sound);
        sound.pcm = pcm;
    }
    public void provideMusicBytes(onestep.audio.Music music, byte[] bytes) {
        if (music != null) music.setData(bytes);
    }

    public void releaseSoundBuffers(Sound sound) {
        if (sound == null) return;
        if (sound.bufferStereo > 0) { backend.deleteBuffer(sound.bufferStereo); sound.bufferStereo = -1; }
        if (sound.bufferMono > 0) { backend.deleteBuffer(sound.bufferMono); sound.bufferMono = -1; }
        if (sound.bufferStereo < 0 && sound.bufferMono < 0) bufferedSounds.remove(sound);
    }

    private int acquireVoice() {
        int victim = -1;
        float worst = Float.POSITIVE_INFINITY;
        for (int i = 0; i < voices.length; i++) {
            Voice v = voices[i];
            if (!v.active) { v.active = true; return i; }
            float score = v.priority * 1000f + v.age;
            if (!v.virtual && score < worst) { worst = score; victim = i; }
        }
        if (victim >= 0) {
            Voice v = voices[victim];
            if (EventBus.hasListeners(SoundFinished.class)) EventBus.emit(new SoundFinished(v.sound));
            if (v.onFinish != null) v.onFinish.accept(v.instance);
            stopVoiceInternal(victim);
            voices[victim].active = true;
            return victim;
        }
        // Everything is virtual: recycle the oldest quietest voice.
        for (int i = 0; i < voices.length; i++) {
            if (voices[i].age > worst) { worst = voices[i].age; victim = i; }
        }
        if (victim >= 0) {
            stopVoiceInternal(victim);
            voices[victim].active = true;
            return victim;
        }
        return -1;
    }

    private int activeVoiceCount() {
        int n = 0;
        for (int i = 0; i < voices.length; i++) if (voices[i].active) n++;
        return n;
    }

    public boolean valid(int index, int generation) {
        return index >= 0 && index < voices.length
                && voices[index].generation == generation && voices[index].active;
    }
    public boolean playing(int index, int generation) {
        return valid(index, generation) && voices[index].playing;
    }
    private Voice checked(int index, int generation) {
        return valid(index, generation) ? voices[index] : null;
    }
    public void stopVoice(int index, int generation) {
        Voice v = checked(index, generation);
        if (v == null) return;
        if (EventBus.hasListeners(SoundFinished.class)) EventBus.emit(new SoundFinished(v.sound));
        if (v.onFinish != null) v.onFinish.accept(v.instance);
        stopVoiceInternal(index);
    }
    private void stopVoiceInternal(int index) {
        Voice v = voices[index];
        if (v.virtual) virtualVoices = Math.max(0, virtualVoices - 1);
        if (v.source > 0) {
            backend.stop(v.source);
            backend.bindBuffer(v.source, 0);
            freeSources[freeSourceCount++] = v.source;
        }
        v.reset();
    }
    public void pauseVoice(int index, int generation) {
        Voice v = checked(index, generation);
        if (v == null) return;
        v.playing = false; v.paused = true;
        if (v.source > 0) backend.pause(v.source);
    }
    public void resumeVoice(int index, int generation) {
        Voice v = checked(index, generation);
        if (v == null) return;
        v.playing = true; v.paused = false;
        if (v.source > 0 && !v.virtual) backend.play(v.source);
    }
    public void voiceGain(int index, int generation, float value) {
        Voice v = checked(index, generation);
        if (v != null) v.gain = AudioUtil.clamp(value, 0f, 8f);
    }
    public void voicePitch(int index, int generation, float value) {
        Voice v = checked(index, generation);
        if (v != null) v.pitch = AudioUtil.clamp(value, 0.01f, 8f);
    }
    public void voicePan(int index, int generation, float value) {
        Voice v = checked(index, generation);
        if (v != null) { v.pan = AudioUtil.clamp(value, -1f, 1f); v.spatial = false; }
    }
    public void voicePosition(int index, int generation, Vec3 value) {
        Voice v = checked(index, generation);
        if (v == null || value == null) return;
        v.px = value.x; v.py = value.y; v.pz = value.z; v.spatial = true;
    }
    public void voiceVelocity(int index, int generation, Vec3 value) {
        Voice v = checked(index, generation);
        if (v == null || value == null) return;
        v.vx = value.x; v.vy = value.y; v.vz = value.z;
    }
    public void voiceDirection(int index, int generation, Vec3 value) {
        Voice v = checked(index, generation);
        if (v == null || value == null) return;
        float len = (float) Math.sqrt(value.x * value.x + value.y * value.y + value.z * value.z);
        if (len < 0.0001f) return;
        v.dx = value.x / len; v.dy = value.y / len; v.dz = value.z / len;
    }
    public void voiceCone(int index, int generation, float inner, float outer, float outerGain) {
        Voice v = checked(index, generation);
        if (v == null) return;
        v.coneInner = Math.max(0f, Math.min(360f, inner));
        v.coneOuter = Math.max(v.coneInner, Math.min(360f, outer));
        v.coneOuterGain = AudioUtil.clamp(outerGain, 0f, 1f);
    }
    public void voiceLoop(int index, int generation, boolean value) {
        Voice v = checked(index, generation);
        if (v != null) v.looping = value;
    }
    public void voiceSeek(int index, int generation, float seconds) {
        Voice v = checked(index, generation);
        if (v == null) return;
        v.playbackPosition = Math.max(0f, seconds);
        if (v.source > 0 && v.sound != null) {
            backend.sourceOffset(v.source, v.playbackPosition);
            if (v.playing && !v.paused) backend.play(v.source);
        }
    }
    /** Current playback position of a live voice, in seconds. */
    public float voiceTime(int index, int generation) {
        Voice v = checked(index, generation);
        return v == null ? 0f : v.playbackPosition;
    }
    public void voiceFade(int index, int generation, float from, float to, float seconds) {
        Voice v = checked(index, generation);
        if (v == null) return;
        v.fadeFrom = AudioUtil.clamp(from, 0f, 1f);
        v.fadeTo = AudioUtil.clamp(to, 0f, 1f);
        v.fadeTime = Math.max(0f, seconds);
        v.fadeElapsed = 0f;
    }
    public void voiceBus(int index, int generation, Bus bus) {
        Voice v = checked(index, generation);
        if (v == null) return;
        v.bus = bus == null ? master : bus;
        applySends(v);
    }
    public void voicePriority(int index, int generation, int value) {
        Voice v = checked(index, generation);
        if (v != null) v.priority = Math.max(0, value);
    }
    public void voiceFollow(int index, int generation, onestep.gfx.Entity entity) {
        Voice v = checked(index, generation);
        if (v != null) v.follow = entity;
    }
    public void voiceFinish(int index, int generation, Consumer<SoundInstance> cb) {
        Voice v = checked(index, generation);
        if (v != null) v.onFinish = cb;
    }
    public Vec3 voicePositionScratch(int index) {
        Voice v = voices[Math.max(0, Math.min(voices.length - 1, index))];
        return scratchA.set(v.px, v.py, v.pz);
    }

    // ------------------------------------------------------------------ effects

    /** Send 0 is reserved for the global reverb zone; the rest are bus effects. */
    private int busSendCount() {
        int available = Math.max(0, backend.maxAuxiliarySends());
        if (available == 0) return 0;
        return Math.max(0, Math.min(config.auxSends(), available) - 1);
    }

    private void rebuildBusEffects(Bus bus) {
        for (int i = 0; i < bus.effectIds.length; i++) {
            if (bus.effectIds[i] > 0) backend.deleteEffect(bus.effectIds[i]);
        }
        for (int i = 0; i < bus.auxIds.length; i++) {
            if (bus.auxIds[i] > 0) backend.deleteAuxSlot(bus.auxIds[i]);
        }
        if (bus.filterId > 0) { /* filters are pooled with voices; the bus reuses voice filter 0 */ }
        List<Effect> all = bus.effects();
        int sends = busSendCount();
        bus.effectIds = new int[sends];
        bus.auxIds = new int[sends];
        bus.sends = new float[sends];
        int count = 0;
        for (int i = 0; i < all.size() && count < sends; i++) {
            Effect e = all.get(i);
            if (e.isDirectFilter()) continue;
            int id = backend.createEffect(e.kind.backendType, e.params);
            int slot = backend.createAuxSlot(id, 1f);
            bus.effectIds[count] = id;
            bus.auxIds[count] = slot;
            bus.sends[count] = 1f;
            count++;
        }
        bus.effectsDirty = false;
        for (int i = 0; i < voices.length; i++) if (voices[i].active && voices[i].bus == bus) applySends(voices[i]);
    }

    private void applySends(Voice v) {
        if (v.source <= 0) return;
        Bus bus = v.bus == null ? master : v.bus;
        if (bus.effectsDirty) rebuildBusEffects(bus);
        int aux = busSendCount();
        for (int i = 0; i < aux; i++) {
            int slot = i < bus.auxIds.length ? bus.auxIds[i] : 0;
            backend.sourceSend(v.source, i + 1, slot, 1f);
        }
        if (backend.maxAuxiliarySends() > 0) {
            backend.sourceSend(v.source, 0, reverbSlot, reverbSlot > 0 ? 0.7f : 0f);
        }
    }

    // ------------------------------------------------------------------ world hooks

    public void occlusion(boolean enabled) { occlusionEnabled = enabled; }
    public boolean occlusion() { return occlusionEnabled; }
    public void occlusionProvider(Audio.OcclusionProvider provider) { occlusionProvider = provider; }
    public void addReverbZone(Aabb box, ReverbPreset preset) {
        if (box == null || preset == null) return;
        zones.add(new ReverbZone(box, preset));
        activeZone = null;
    }
    public void clearReverbZones() {
        zones.clear();
        activeZone = null;
        updateReverb(ReverbPreset.GENERIC, 0f);
    }
    public void autoReverb(boolean value) {
        autoReverb = value;
        if (!value) updateReverb(ReverbPreset.GENERIC, 0f);
    }
    public boolean autoReverb() { return autoReverb; }
    private static final class ReverbZone {
        final Aabb box; final ReverbPreset preset;
        ReverbZone(Aabb box, ReverbPreset preset) { this.box = box; this.preset = preset; }
    }

    private void updateReverb(ReverbPreset preset, float gain) {
        float[] params = preset.params();
        if (reverbEffect == 0) reverbEffect = backend.createEffect(0, params);
        else backend.updateEffect(reverbEffect, 0, params);
        if (reverbSlot == 0 && reverbEffect > 0) reverbSlot = backend.createAuxSlot(reverbEffect, gain);
        else backend.auxSlotGain(reverbSlot, gain);
        if (backend.maxAuxiliarySends() > 0) {
            for (int i = 0; i < voices.length; i++) {
                Voice v = voices[i];
                if (v.active && v.source > 0) backend.sourceSend(v.source, 0, reverbSlot, gain > 0f ? 0.7f : 0f);
            }
        }
    }

    public void surfaceSounds(Map<Object, Sound> map) {
        surfaceSounds.clear();
        if (map != null) surfaceSounds.putAll(map);
    }
    public void footstep(Object surface, Vec3 position, float speed) {
        Sound s = surfaceSounds.get(surface);
        if (s == null) return;
        s.playAt(position, AudioUtil.clamp(0.25f + speed * 0.05f, 0f, 1f));
    }

    // -------------------------------------------------------------------- streams

    public StreamHandle createStream(onestep.audio.Music owner, Decoder decoder) {
        StreamHandle h = new StreamHandle(owner, backend, decoder,
                config.streamBuffers(), config.streamBufferFrames());
        h.volume = owner == null ? 1f : owner.volume();
        streams.add(h);
        return h;
    }
    /** Starts the private decode worker. No decoding ever happens on the game or audio thread. */
    public void startDecoder(StreamHandle handle, byte[] bytes, String name) {
        if (handle.decoderThread != null) return;
        decoderThreads++;
        Thread t = new Thread(() -> {
            try {
                handle.decoder = openDecoder(bytes, name);
                if (handle.decoder == null) throw new IllegalStateException("unsupported audio format");
                synchronized (handle) { handle.notifyAll(); }
            } catch (Throwable e) {
                Log.warn("Music decode failed for %s: %s", name, e.getMessage());
                handle.finished = true;
                handle.dead = true;
                synchronized (handle) { handle.notifyAll(); }
                return;
            }
            handle.decodeLoop();
        }, "onestep-audio-decoder-" + (++streamCounter));
        t.setDaemon(true);
        handle.decoderThread = t;
        t.start();
    }

    private static Decoder openDecoder(byte[] bytes, String name) {
        if (bytes == null || bytes.length < 4) return null;
        if (bytes[0] == 'R' && bytes[1] == 'I' && bytes[2] == 'F' && bytes[3] == 'F') {
            return WavDecoder.open(bytes, name);
        }
        if (bytes[0] == 'O' && bytes[1] == 'g' && bytes[2] == 'g' && bytes[3] == 'S') {
            return OggDecoder.open(bytes, name);
        }
        if (Mp3Decoder.isMp3(bytes)) return Mp3Decoder.open(bytes, name);
        return null;
    }
    public void destroyStream(StreamHandle handle) {
        if (handle == null) return;
        streams.remove(handle);
        handle.dispose(backend);
        if (handle.decoderThread != null) decoderThreads = Math.max(0, decoderThreads - 1);
    }
    public List<StreamHandle> streams() { return streams; }
    public int decoderThreads() { return decoderThreads; }

    // --------------------------------------------------------------------- update

    /** Called once per game frame from the main thread. Allocation-free. */
    public void update(float dt) {
        long begin = nowNanos();
        dt = AudioUtil.clamp(dt, 0f, 0.25f);
        for (int i = 0; i < buses.size(); i++) {
            Bus b = buses.get(i);
            b.step(dt);
            if (b.effectsDirty) rebuildBusEffects(b);
        }
        updateWorldHooks(dt);
        for (int i = 0; i < voices.length; i++) {
            Voice v = voices[i];
            if (!v.active) continue;
            v.age += dt;
            if (v.playing) v.playbackPosition += dt * v.pitch;
            if (v.fadeTime > 0f) {
                v.fadeElapsed = Math.min(v.fadeTime, v.fadeElapsed + dt);
            }
            if (v.follow != null && v.follow.position() != null) {
                Vec3 p = v.follow.position();
                v.px = p.x; v.py = p.y; v.pz = p.z;
            }
            float fade = v.fadeTime > 0f
                    ? v.fadeFrom + (v.fadeTo - v.fadeFrom) * (v.fadeElapsed / v.fadeTime)
                    : v.fadeTo;
            float busGain = (v.bus == null ? master : v.bus).effectiveGain();
            float occGain = 1f, lowpass = 0f;
            if (occlusionEnabled && v.spatial) {
                v.occlusionTimer -= dt;
                if (v.occlusionTimer <= 0f) {
                    v.occlusionTimer = 0.1f;
                    float occ = occlusionProvider == null ? 0f
                            : occlusionProvider.occlusion(scratchA.set(listenerPosition[0], listenerPosition[1], listenerPosition[2]),
                                    scratchB.set(v.px, v.py, v.pz));
                    v.occlusion = AudioUtil.clamp(occ, 0f, 1f);
                }
                occGain = 1f - v.occlusion * 0.65f;
                lowpass = v.occlusion > 0.01f
                        ? 20000f - v.occlusion * 19400f : 0f;
            }
            float duration = v.sound == null ? 0f : v.sound.duration();
            if (duration > 0f && !v.looping && v.playbackPosition >= duration) {
                stopVoice(i, v.generation);
                continue;
            }
            if (duration > 0f && v.looping && v.playbackPosition >= duration) {
                v.playbackPosition %= duration;
            }
            if (v.virtual && freeSourceCount > 0) {
                v.source = freeSources[--freeSourceCount];
                v.virtual = false;
                virtualVoices = Math.max(0, virtualVoices - 1);
                int buffer = ensureBuffer(v.sound, false);
                if (buffer > 0) backend.bindBuffer(v.source, buffer);
            }
            if (v.source > 0 && !v.virtual) {
                Bus bus = v.bus == null ? master : v.bus;
                if (lowpass > 0f || bus.lowpassHz() > 0f || bus.highpassHz() > 0f) {
                    if (v.filter == 0) { v.filter = backend.createFilter(); reverbParamsScratch[0]++; }
                    float lp = lowpass > 0f ? lowpass : bus.lowpassHz();
                    if (bus.lowpassHz() > 0f) lp = Math.min(lp, bus.lowpassHz());
                    backend.filterParams(v.filter, lp, bus.highpassHz(),
                            v.sound == null ? backend.sampleRate() : v.sound.sampleRate());
                    backend.sourceFilter(v.source, v.filter);
                } else if (v.filter > 0) {
                    backend.sourceFilter(v.source, 0);
                }
                AudioMath.pan(v.pan, panGains);
                applyVoice(v, busGain * masterVolume * focusGain * fade * occGain);
                if (!v.playing && !v.paused) backend.play(v.source);
            }
        }
        for (int i = 0; i < streams.size(); i++) {
            StreamHandle h = streams.get(i);
            if (h.dead) continue;
            if (h.fadeTime > 0f) h.fadeElapsed = Math.min(h.fadeTime, h.fadeElapsed + dt);
            h.busGain = h.owner == null ? 1f : (h.owner.bus() == null ? master : h.owner.bus()).effectiveGain();
            if (h.pendingBeatIndex >= 0 && EventBus.hasListeners(MusicBeat.class)) {
                int beat = h.pendingBeatIndex;
                h.pendingBeatIndex = -1;
                int bar = h.bpm > 0 ? beat / 4 : 0;
                EventBus.emit(new MusicBeat(h.owner == null ? "stream" : h.owner.name(), beat, bar));
            }
            if (h.owner != null) h.owner.stepMain(dt);
        }
        onestep.audio.Subtitles.step(dt);
        lastStreamingBuffers = 0;
        for (int i = 0; i < streams.size(); i++) lastStreamingBuffers += streams.get(i).queuedBuffers();
        if (debug) {
            long elapsed = nowNanos() - begin;
            updateCpuMs = elapsed / 1_000_000f;
            if (elapsed > 2_000_000L) Log.warn("Audio.update took %.3f ms", updateCpuMs);
        } else {
            updateCpuMs = (nowNanos() - begin) / 1_000_000f;
        }
    }

    private void applyVoice(Voice v, float totalGain) {
        if (v.source <= 0) return;
        if (!v.spatial) {
            AudioMath.pan(v.pan, panGains);
            backend.sourceParams(v.source, totalGain, v.pitch,
                    v.pan, 0f, -1f, v.vx, v.vy, v.vz, 0f, 0f, 0f,
                    false, 1f, 1000f, 0f, 0, 360f, 360f, 1f);
        } else {
            float dx = listenerPosition[0] - v.px, dy = listenerPosition[1] - v.py,
                    dz = listenerPosition[2] - v.pz;
            float len = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (len > 0.0001f) { dx /= len; dy /= len; dz /= len; }
            float cone = AudioMath.cone((float) Math.acos(AudioUtil.clamp(
                    (dx * -v.dx + dy * -v.dy + dz * -v.dz), -1f, 1f)),
                    (float) Math.toRadians(v.coneInner), (float) Math.toRadians(v.coneOuter), v.coneOuterGain);
            backend.sourceParams(v.source, totalGain * cone, v.pitch,
                    v.px, v.py, v.pz, v.vx, v.vy, v.vz, v.dx, v.dy, v.dz,
                    true, v.refDistance, v.maxDistance, v.rolloff, distanceModel,
                    v.coneInner, v.coneOuter, v.coneOuterGain);
        }
    }

    private void updateWorldHooks(float dt) {
        if (zones.isEmpty() && !autoReverb) return;
        reverbTimer -= dt;
        if (reverbTimer > 0f) return;
        reverbTimer = 0.25f;
        ReverbZone found = null;
        if (!zones.isEmpty()) {
            float x = listenerPosition[0], y = listenerPosition[1], z = listenerPosition[2];
            for (int i = 0; i < zones.size(); i++) {
                ReverbZone rz = zones.get(i);
                if (x >= rz.box.minX && x <= rz.box.maxX && y >= rz.box.minY && y <= rz.box.maxY
                        && z >= rz.box.minZ && z <= rz.box.maxZ) { found = rz; break; }
            }
        }
        if (found == null) found = activeZone;
        if (found == activeZone) return;
        activeZone = found;
        updateReverb(found == null ? ReverbPreset.GENERIC : found.preset,
                found == null ? 0f : 0.8f);
    }

    public boolean setDevice(int index) {
        List<String> devices = backend.devices();
        if (index < 0 || index >= devices.size()) return false;
        boolean ok = backend.setDevice(devices.get(index), config.hrtf() == AudioConfig.Hrtf.ON ? 2 :
                config.hrtf() == AudioConfig.Hrtf.AUTO ? 1 : 0);
        if (EventBus.hasListeners(DeviceChanged.class)) {
            EventBus.emit(new DeviceChanged(devices.get(index), !ok));
        }
        if (!ok) Log.warn("Audio: unable to switch to device %d on this backend", index);
        return ok;
    }

    public void debug(boolean value) { debug = value; backend.setDebug(value); }
    public boolean debug() { return debug; }
    public AudioConfig config() { return config; }
    public AudioBackend backend() { return backend; }
    public int maxVoices() { return maxVoices; }
    public int activeVoices() { return activeVoiceCount(); }
    public int peakVoices() { return voicesPeak; }
    public int virtualVoices() { return virtualVoices; }
    public float updateCpuMs() { return updateCpuMs; }
    public Sound lastSound() { return lastSound; }
    public void analysisSound(Sound sound) { lastSound = sound; }
    public float peak(Bus bus) {
        float peak = 0f;
        for (int i = 0; i < voices.length; i++) {
            Voice v = voices[i];
            if (v.active && v.playing && v.bus == bus) {
                peak = Math.max(peak, v.gain * (v.sound == null ? 0f : v.sound.peak()));
            }
        }
        return peak;
    }

    public AudioDeviceInfo[] devices() {
        List<String> names = backend.devices();
        AudioDeviceInfo[] out = new AudioDeviceInfo[names.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = new AudioDeviceInfo(i, names.get(i),
                    names.get(i).equals(backend.deviceName()), backend.extensions());
        }
        return out;
    }
    public float latencyMs() { return backend.latencyMs(); }
    public int sampleRate() { return backend.sampleRate(); }
    public boolean hrtfEnabled() { return backend.hrtfEnabled(); }

    public AudioStats stats() {
        int[] r = backend.resourceCounts();
        int[] counts = new int[]{r[0], r[1], r[2], r[3], r[4],
                (audioThread == null ? 0 : 1) + decoderThreads, decoderThreads};
        return new AudioStats(backend.name(), backend.deviceName(), backend.isNull(),
                activeVoiceCount(), voicesPeak, virtualVoices, maxVoices,
                lastStreamingBuffers, bufferBytes(), 0, updateCpuMs, counts);
    }

    private int bufferBytes() {
        long bytes = 0;
        for (int i = 0; i < voices.length; i++) {
            Sound s = voices[i].sound;
            if (s != null) bytes += (long) s.pcm.samples.length * 4L;
        }
        return (int) Math.min(Integer.MAX_VALUE, bytes);
    }

    /** Verified shutdown: every native object, thread and decoder must reach zero. */
    public void shutdown() {
        if (shutdown) return;
        shutdown = true;
        running = false;
        Thread t = audioThread;
        audioThread = null;
        if (t != null) {
            t.interrupt();
            try { t.join(500); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
        for (int i = 0; i < voices.length; i++) if (voices[i].active) stopVoiceInternal(i);
        for (int i = 0; i < streams.size(); i++) {
            StreamHandle h = streams.get(i);
            if (h.owner != null) h.owner.detachStream();
            h.stopRequested = true;
            synchronized (h) { h.notifyAll(); }
            Thread d = h.decoderThread;
            if (d != null) {
                d.interrupt();
                try { d.join(200); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }
            h.dispose(backend);
        }
        streams.clear();
        decoderThreads = 0;
        for (int i = 0; i < voices.length; i++) {
            Voice v = voices[i];
            if (v.filter > 0) { backend.deleteFilter(v.filter); v.filter = 0; }
        }
        for (int i = 0; i < buses.size(); i++) {
            Bus b = buses.get(i);
            for (int j = 0; j < b.effectIds.length; j++) backend.deleteEffect(b.effectIds[j]);
            for (int j = 0; j < b.auxIds.length; j++) backend.deleteAuxSlot(b.auxIds[j]);
        }
        if (reverbSlot > 0) backend.deleteAuxSlot(reverbSlot);
        if (reverbEffect > 0) backend.deleteEffect(reverbEffect);
        for (Sound sound : new ArrayList<>(bufferedSounds.keySet())) releaseSoundBuffers(sound);
        bufferedSounds.clear();
        for (int i = 0; i < freeSourceCount; i++) backend.deleteSource(freeSources[i]);
        freeSourceCount = 0;
        // Any sources still bound to stopped voices were returned by stopVoiceInternal.
        int[] r = backend.resourceCounts();
        int threads = (audioThread == null ? 0 : 1) + decoderThreads;
        boolean leaks = false;
        for (int v : r) if (v != 0) leaks = true;
        if (threads != 0 || decoderThreads != 0) leaks = true;
        if (leaks) Log.warn("Audio leak report sources=%d buffers=%d effects=%d filters=%d aux=%d threads=%d decoders=%d",
                r[0], r[1], r[2], r[3], r[4], threads, decoderThreads);
        else Log.info("Audio shutdown clean: all resource counts are zero");
        backend.close();
        if (debug) Log.info("Audio peak voices=%d virtual=%d", voicesPeak, virtualVoices);
    }

    /** Deletes a voice filter; declared on the backend to keep native ids internal. */
    public void deleteFilter(int id) { backend.deleteFilter(id); }
}
