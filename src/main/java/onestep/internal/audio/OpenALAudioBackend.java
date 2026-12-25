package onestep.internal.audio;

import onestep.audio.AudioConfig;
import onestep.core.Log;
import org.lwjgl.openal.AL;
import org.lwjgl.openal.AL10;
import org.lwjgl.openal.AL11;
import org.lwjgl.openal.ALCapabilities;
import org.lwjgl.openal.ALC;
import org.lwjgl.openal.ALC10;
import org.lwjgl.openal.ALC11;
import org.lwjgl.openal.ALCCapabilities;
import org.lwjgl.openal.ALUtil;
import org.lwjgl.openal.EnumerateAllExt;
import org.lwjgl.openal.EXTFloat32;
import org.lwjgl.openal.EXTEfx;
import org.lwjgl.openal.SOFTHRTF;
import org.lwjgl.openal.SOFTReopenDevice;
import org.lwjgl.openal.SOFTSourceResampler;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.ShortBuffer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * OpenAL backend. Every public method takes the same {@link #lock}; there are no other
 * entry points into the native library. Callbacks never run on the audio thread.
 */
public final class OpenALAudioBackend implements AudioBackend {
    private final Object lock = new Object();
    private long device, context;
    private ALCCapabilities alcCaps;
    private String deviceName = "unknown";
    private final boolean efx, hrtf, reopen, disconnect, sourceResampler, floatBuffers;
    private final int defaultResampler;
    private final String resamplerName;
    private final int maxSources, sampleRate, maxAuxSends;
    private final Set<Integer> buffers = new HashSet<>();
    private final Set<Integer> sources = new HashSet<>();
    private final Set<Integer> effects = new HashSet<>();
    private final Set<Integer> filters = new HashSet<>();
    private final Set<Integer> slots = new HashSet<>();
    private final java.util.Map<Integer, ArrayList<Integer>> queues = new java.util.HashMap<>();
    private boolean debug;
    private boolean closed;
    private ByteBuffer uploadScratch;
    private FloatBuffer uploadFloatScratch;

    public OpenALAudioBackend(String requestedDevice, AudioConfig.Hrtf hrtfMode) {
        ensureAlc();
        long dev = 0L;
        long ctx = 0L;
        ALCCapabilities caps = null;
        String name = "unknown";
        boolean useEfx = false, useHrtf = false, useReopen = false, useDisconnect = false,
                useSourceResampler = false, useFloatBuffers = false;
        int voices = 64, rate = 48000, resampler = -1, sends = 0;
        String resamplerName = "unavailable";
        try {
            if (requestedDevice != null && !requestedDevice.isBlank()) {
                dev = ALC10.alcOpenDevice(requestedDevice);
            }
            if (dev == 0L) dev = ALC10.alcOpenDevice((ByteBuffer) null);
            if (dev == 0L) throw new IllegalStateException("ALC could not open a device");
            caps = ALC.createCapabilities(dev);
            useEfx = caps.ALC_EXT_EFX;
            useHrtf = caps.ALC_SOFT_HRTF;
            useReopen = caps.ALC_SOFT_reopen_device;
            useDisconnect = caps.ALC_EXT_disconnect;
            if (useHrtf && hrtfMode != AudioConfig.Hrtf.OFF && hrtfMode != null) {
                int required = hrtfMode == AudioConfig.Hrtf.ON
                        ? SOFTHRTF.ALC_HRTF_REQUIRED_SOFT : SOFTHRTF.ALC_DONT_CARE_SOFT;
                try (MemoryStack stack = MemoryStack.stackPush()) {
                    IntBuffer attrs = stack.mallocInt(3);
                    attrs.put(SOFTHRTF.ALC_HRTF_SOFT).put(required).put(0).flip();
                    ctx = ALC10.alcCreateContext(dev, attrs);
                }
            }
            if (ctx == 0L) ctx = ALC10.alcCreateContext(dev, (IntBuffer) null);
            if (ctx == 0L) throw new IllegalStateException("ALC could not create a context");
            if (!ALC10.alcMakeContextCurrent(ctx)) throw new IllegalStateException("could not make context current");
            ALCapabilities alCaps = AL.createCapabilities(caps);
            useSourceResampler = alCaps.AL_SOFT_source_resampler;
            useFloatBuffers = alCaps.AL_EXT_FLOAT32;
            if (useSourceResampler) {
                int def = AL10.alGetInteger(SOFTSourceResampler.AL_DEFAULT_RESAMPLER_SOFT);
                int count = AL10.alGetInteger(SOFTSourceResampler.AL_NUM_RESAMPLERS_SOFT);
                resampler = def;
                for (String preferred : new String[]{"47th order Sinc", "23rd order Sinc", "11th order Sinc"}) {
                    for (int i = 0; i < count; i++) {
                        String candidate = SOFTSourceResampler.alGetStringiSOFT(
                                SOFTSourceResampler.AL_RESAMPLER_NAME_SOFT, i);
                        if (preferred.equals(candidate)) {
                            resampler = i;
                            resamplerName = candidate;
                            break;
                        }
                    }
                    if (!"unavailable".equals(resamplerName)) break;
                }
                if ("unavailable".equals(resamplerName)) resamplerName = "default(" + resampler + ")";
            }
            if (useEfx) {
                sends = safeInteger(dev, EXTEfx.ALC_MAX_AUXILIARY_SENDS, 0);
                if (sends <= 0) useEfx = false;
            }
            name = ALC10.alcGetString(dev, ALC10.ALC_DEVICE_SPECIFIER);
            if (name == null || name.isBlank()) name = "OpenAL device";
            voices = safeInteger(dev, ALC11.ALC_MONO_SOURCES, 64);
            rate = safeInteger(dev, ALC10.ALC_FREQUENCY, 48000);
            clearErrors();
        } catch (Throwable t) {
            if (ctx != 0L) ALC10.alcDestroyContext(ctx);
            if (dev != 0L) ALC10.alcCloseDevice(dev);
            throw new IllegalStateException("OpenAL init failed: " + t.getMessage(), t);
        }
        this.device = dev;
        this.context = ctx;
        this.alcCaps = caps;
        this.deviceName = name;
        this.efx = useEfx;
        this.hrtf = useHrtf;
        this.reopen = useReopen;
        this.disconnect = useDisconnect;
        this.sourceResampler = useSourceResampler && resampler >= 0;
        this.floatBuffers = useFloatBuffers;
        this.defaultResampler = sourceResampler ? resampler : -1;
        this.resamplerName = resamplerName;
        this.maxSources = Math.max(1, voices);
        this.sampleRate = Math.max(8000, rate);
        this.maxAuxSends = Math.max(0, sends);
        if (hrtf) {
            safeInteger(device, SOFTHRTF.ALC_HRTF_STATUS_SOFT, -1);
        }
        if (!efx) Log.warn("Audio: EFX unavailable; effects and filters are skipped, direct playback works");
    }

    /** LWJGL 3.4 throws if ALC was already created by a host integration; reuse it instead. */
    private static void ensureAlc() {
        try {
            ALC.create();
        } catch (IllegalStateException alreadyCreated) {
            if (ALC.getFunctionProvider() == null) throw alreadyCreated;
        }
    }

    private static int safeInteger(long device, int param, int fallback) {
        try { return ALC10.alcGetInteger(device, param); }
        catch (Throwable t) { return fallback; }
    }

    private void clearErrors() {
        while (AL10.alGetError() != AL10.AL_NO_ERROR) { /* drain */ }
        while (ALC10.alcGetError(device) != ALC10.ALC_NO_ERROR) { /* drain */ }
    }

    private void check(String call) {
        if (!debug) return;
        int al = AL10.alGetError();
        if (al != AL10.AL_NO_ERROR) Log.warn("AL error 0x%s after %s", Integer.toHexString(al), call);
        int alc = ALC10.alcGetError(device);
        if (alc != ALC10.ALC_NO_ERROR) Log.warn("ALC error 0x%s after %s", Integer.toHexString(alc), call);
    }

    @Override public String name() { return "OpenAL"; }
    @Override public boolean isNull() { return false; }
    @Override public String deviceName() { return deviceName; }
    @Override public int maxSources() { return maxSources; }
    @Override public int maxAuxiliarySends() { return efx ? maxAuxSends : 0; }
    @Override public int sampleRate() { return sampleRate; }
    @Override public float latencyMs() {
        synchronized (lock) {
            if (!alcCaps.ALC_SOFT_output_limiter && !alcCaps.OpenALC11) return 0f;
            return safeInteger(device, ALC10.ALC_REFRESH, 0) / 1000f;
        }
    }
    @Override public boolean supportsEfx() { return efx; }
    @Override public boolean supportsHrtf() { return hrtf; }
    @Override public boolean supportsReopen() { return reopen; }
    @Override public boolean supportsDisconnect() { return disconnect; }
    @Override public boolean supportsSourceResampler() { return sourceResampler; }
    @Override public boolean supportsFloatBuffers() { return floatBuffers; }
    @Override public void setDebug(boolean value) { synchronized (lock) { debug = value; } }

    @Override public List<String> devices() {
        synchronized (lock) {
            List<String> list = ALUtil.getStringList(0L,
                    alcCaps.ALC_ENUMERATE_ALL_EXT ? EnumerateAllExt.ALC_ALL_DEVICES_SPECIFIER
                            : ALC10.ALC_DEVICE_SPECIFIER);
            return list == null ? List.of() : List.copyOf(list);
        }
    }

    @Override public int createBuffer(int channels, int sampleRate, float[] pcm) {
        synchronized (lock) {
            int id = AL10.alGenBuffers();
            check("alGenBuffers");
            buffers.add(id);
            if (pcm != null) uploadBuffer(id, channels, sampleRate, pcm, pcm.length / Math.max(1, channels));
            return id;
        }
    }

    @Override public void uploadBuffer(int buffer, int channels, int sampleRate, float[] pcm, int frames) {
        synchronized (lock) {
            if (frames <= 0 || pcm == null || pcm.length == 0) return;
            int count = frames * channels;
            if (floatBuffers) {
                if (uploadFloatScratch == null || uploadFloatScratch.capacity() < count) {
                    if (uploadFloatScratch != null) MemoryUtil.memFree(uploadFloatScratch);
                    uploadFloatScratch = MemoryUtil.memAllocFloat(Math.max(count, 16384));
                }
                uploadFloatScratch.clear();
                uploadFloatScratch.put(pcm, 0, count).flip();
                int format = channels >= 2
                        ? EXTFloat32.AL_FORMAT_STEREO_FLOAT32 : EXTFloat32.AL_FORMAT_MONO_FLOAT32;
                AL10.alBufferData(buffer, format, uploadFloatScratch, sampleRate);
                check("alBufferData(float32)");
                return;
            }
            int format = channels >= 2 ? AL10.AL_FORMAT_STEREO16 : AL10.AL_FORMAT_MONO16;
            int bytes = count * 2;
            if (uploadScratch == null || uploadScratch.capacity() < bytes) {
                if (uploadScratch != null) MemoryUtil.memFree(uploadScratch);
                uploadScratch = MemoryUtil.memAlloc(Math.max(bytes, 65536));
            }
            uploadScratch.clear();
            uploadScratch.limit(bytes);
            ShortBuffer shortBuffer = uploadScratch.asShortBuffer();
            for (int i = 0; i < count; i++) {
                float v = AudioUtil.clamp(pcm[i], -1f, 1f);
                shortBuffer.put((short) (v < 0f ? v * 32768f : v * 32767f));
            }
            shortBuffer.flip();
            AL10.alBufferData(buffer, format, shortBuffer, sampleRate);
            check("alBufferData");
        }
    }

    @Override public void deleteBuffer(int buffer) {
        synchronized (lock) {
            if (!buffers.remove(buffer)) return;
            AL10.alDeleteBuffers(buffer);
            check("deleteBuffer");
        }
    }

    @Override public int createSource() {
        synchronized (lock) {
            int id = AL10.alGenSources();
            check("alGenSources");
            if (sourceResampler) {
                AL10.alSourcei(id, SOFTSourceResampler.AL_SOURCE_RESAMPLER_SOFT, defaultResampler);
                check("alSourcei(AL_SOURCE_RESAMPLER_SOFT)");
            }
            sources.add(id);
            queues.put(id, new ArrayList<>(8));
            return id;
        }
    }

    @Override public void deleteSource(int source) {
        synchronized (lock) {
            if (!sources.remove(source)) return;
            try { AL10.alSourceStop(source); } catch (Throwable ignored) { }
            drainQueuedBuffers(source);
            AL10.alDeleteSources(source);
            check("alDeleteSources");
            queues.remove(source);
        }
    }

    @Override public void bindBuffer(int source, int buffer) {
        synchronized (lock) { AL10.alSourcei(source, AL10.AL_BUFFER, buffer); check("bindBuffer"); }
    }
    @Override public void play(int source) {
        synchronized (lock) { AL10.alSourcePlay(source); check("alSourcePlay"); }
    }
    @Override public void stop(int source) {
        synchronized (lock) { AL10.alSourceStop(source); check("alSourceStop"); }
    }
    @Override public void pause(int source) {
        synchronized (lock) { AL10.alSourcePause(source); check("alSourcePause"); }
    }
    @Override public void rewind(int source) {
        synchronized (lock) { AL10.alSourceRewind(source); check("alSourceRewind"); }
    }
    @Override public void sourceOffset(int source, float seconds) {
        synchronized (lock) {
            AL10.alSourceRewind(source);
            AL11.alSourcef(source, AL11.AL_SEC_OFFSET, Math.max(0f, seconds));
            check("sourceOffset");
        }
    }
    @Override public void makeCurrent() {
        synchronized (lock) {
            if (closed || context == 0L) return;
            ALC10.alcMakeContextCurrent(context);
            AL.createCapabilities(alcCaps);
        }
    }

    @Override public boolean playing(int source) {
        synchronized (lock) {
            int state = AL10.alGetSourcei(source, AL10.AL_SOURCE_STATE);
            return state == AL10.AL_PLAYING;
        }
    }

    @Override public int processed(int source) {
        synchronized (lock) { return AL10.alGetSourcei(source, AL10.AL_BUFFERS_PROCESSED); }
    }
    @Override public void queue(int source, int buffer) {
        synchronized (lock) {
            AL10.alSourceQueueBuffers(source, buffer);
            ArrayList<Integer> q = queues.computeIfAbsent(source, k -> new ArrayList<>(8));
            q.add(buffer);
            check("alSourceQueueBuffers");
        }
    }
    @Override public int unqueue(int source) {
        synchronized (lock) {
            if (AL10.alGetSourcei(source, AL10.AL_BUFFERS_PROCESSED) <= 0) return 0;
            int buffer = AL10.alSourceUnqueueBuffers(source);
            ArrayList<Integer> q = queues.get(source);
            if (q != null && !q.isEmpty()) {
                int index = q.indexOf(buffer);
                q.remove(index >= 0 ? index : 0);
            }
            check("alSourceUnqueueBuffers");
            return buffer;
        }
    }

    /** Uses OpenAL's own queue count; the Java-side list is only a fallback bookkeeping aid. */
    private void drainQueuedBuffers(int source) {
        int queued = Math.max(0, AL10.alGetSourcei(source, AL10.AL_BUFFERS_QUEUED));
        for (int i = 0; i < queued; i++) AL10.alSourceUnqueueBuffers(source);
        ArrayList<Integer> q = queues.get(source);
        if (q != null) q.clear();
    }

    @Override public void clearQueued(int source) {
        synchronized (lock) {
            AL10.alSourceStop(source);
            drainQueuedBuffers(source);
            check("clearQueued");
        }
    }

    @Override public void sourceParams(int source, float gain, float pitch, float px, float py, float pz,
                                       float vx, float vy, float vz, float dx, float dy, float dz,
                                       boolean spatial, float refDistance, float maxDistance, float rolloff,
                                       int distanceModel, float coneInnerDeg, float coneOuterDeg,
                                       float coneOuterGain) {
        synchronized (lock) {
            AL10.alSourcef(source, AL10.AL_GAIN, Math.max(0f, gain));
            AL10.alSourcef(source, AL10.AL_PITCH, Math.max(0.01f, pitch));
            AL10.alSourcei(source, AL10.AL_SOURCE_RELATIVE, spatial ? AL10.AL_FALSE : AL10.AL_TRUE);
            try (MemoryStack stack = MemoryStack.stackPush()) {
                FloatBuffer p = stack.floats(px, py, pz);
                FloatBuffer v = stack.floats(vx, vy, vz);
                FloatBuffer d = stack.floats(dx, dy, dz);
                AL10.alSourcefv(source, AL10.AL_POSITION, p);
                AL10.alSourcefv(source, AL10.AL_VELOCITY, v);
                AL10.alSourcefv(source, AL10.AL_DIRECTION, d);
            }
            AL10.alSourcef(source, AL10.AL_REFERENCE_DISTANCE, Math.max(0.01f, refDistance));
            AL10.alSourcef(source, AL10.AL_MAX_DISTANCE, Math.max(0.01f, maxDistance));
            AL10.alSourcef(source, AL10.AL_ROLLOFF_FACTOR, Math.max(0f, rolloff));
            AL10.alSourcef(source, AL10.AL_CONE_INNER_ANGLE, coneInnerDeg);
            AL10.alSourcef(source, AL10.AL_CONE_OUTER_ANGLE, coneOuterDeg);
            AL10.alSourcef(source, AL10.AL_CONE_OUTER_GAIN, AudioUtil.clamp(coneOuterGain, 0f, 1f));
            AL10.alSourcei(source, AL10.AL_DISTANCE_MODEL, distanceModel(distanceModel));
            check("sourceParams");
        }
    }

    private static int distanceModel(int model) {
        return switch (model) {
            case 1 -> AL11.AL_LINEAR_DISTANCE;
            case 2 -> AL11.AL_EXPONENT_DISTANCE;
            case 3 -> AL10.AL_INVERSE_DISTANCE_CLAMPED;
            case 4 -> AL11.AL_LINEAR_DISTANCE_CLAMPED;
            case 5 -> AL11.AL_EXPONENT_DISTANCE_CLAMPED;
            default -> AL10.AL_INVERSE_DISTANCE;
        };
    }

    @Override public void listener(float px, float py, float pz, float fx, float fy, float fz,
                                   float ux, float uy, float uz, float vx, float vy, float vz,
                                   float gain, float dopplerVelocity) {
        synchronized (lock) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                AL10.alListenerfv(AL10.AL_POSITION, stack.floats(px, py, pz));
                AL10.alListenerfv(AL10.AL_VELOCITY, stack.floats(vx, vy, vz));
                AL10.alListenerfv(AL10.AL_ORIENTATION, stack.floats(fx, fy, fz, ux, uy, uz));
            }
            AL10.alListenerf(AL10.AL_GAIN, Math.max(0f, gain));
            AL10.alDopplerVelocity(Math.max(0f, dopplerVelocity));
            check("listener");
        }
    }

    @Override public void setDistanceModel(int model) {
        synchronized (lock) { AL10.alDistanceModel(distanceModel(model)); check("alDistanceModel"); }
    }

    @Override public int createFilter() {
        synchronized (lock) {
            if (!efx) return 0;
            int id = EXTEfx.alGenFilters();
            filters.add(id);
            EXTEfx.alFilteri(id, EXTEfx.AL_FILTER_TYPE, EXTEfx.AL_FILTER_BANDPASS);
            EXTEfx.alFilterf(id, EXTEfx.AL_BANDPASS_GAINHF, 1f);
            check("createFilter");
            return id;
        }
    }

    @Override public void deleteFilter(int filter) {
        synchronized (lock) {
            if (!filters.remove(filter)) return;
            EXTEfx.alDeleteFilters(filter);
            check("alDeleteFilters");
        }
    }

    @Override public void filterParams(int filter, float lowpassHz, float highpassHz, int sampleRate) {
        synchronized (lock) {
            if (!efx || filter == 0) return;
            float[] gains = new float[3];
            AudioMath.filter(lowpassHz, highpassHz, sampleRate, gains);
            boolean low = lowpassHz > 0f, high = highpassHz > 0f;
            int type = low && high ? EXTEfx.AL_FILTER_BANDPASS
                    : (high ? EXTEfx.AL_FILTER_HIGHPASS : EXTEfx.AL_FILTER_LOWPASS);
            EXTEfx.alFilteri(filter, EXTEfx.AL_FILTER_TYPE, type);
            if (type == EXTEfx.AL_FILTER_BANDPASS) {
                EXTEfx.alFilterf(filter, EXTEfx.AL_BANDPASS_GAINLF, gains[1]);
                EXTEfx.alFilterf(filter, EXTEfx.AL_BANDPASS_GAINHF, gains[2]);
            } else if (type == EXTEfx.AL_FILTER_LOWPASS) {
                EXTEfx.alFilterf(filter, EXTEfx.AL_LOWPASS_GAINHF, gains[2]);
            } else {
                EXTEfx.alFilterf(filter, EXTEfx.AL_HIGHPASS_GAINLF, gains[1]);
            }
            check("filterParams");
        }
    }

    @Override public void sourceFilter(int source, int filter) {
        synchronized (lock) {
            if (!efx) return;
            AL10.alSourcei(source, EXTEfx.AL_DIRECT_FILTER, filter);
            check("sourceFilter");
        }
    }

    @Override public int createEffect(int type, float[] params) {
        synchronized (lock) {
            if (!efx) return 0;
            int id = EXTEfx.alGenEffects();
            effects.add(id);
            int effectType = switch (type) {
                case 1 -> EXTEfx.AL_EFFECT_ECHO;
                case 2 -> EXTEfx.AL_EFFECT_CHORUS;
                case 3 -> EXTEfx.AL_EFFECT_FLANGER;
                case 4 -> EXTEfx.AL_EFFECT_DISTORTION;
                case 5 -> EXTEfx.AL_EFFECT_RING_MODULATOR;
                case 6 -> EXTEfx.AL_EFFECT_AUTOWAH;
                case 7 -> EXTEfx.AL_EFFECT_COMPRESSOR;
                case 8 -> EXTEfx.AL_EFFECT_EQUALIZER;
                case 9 -> EXTEfx.AL_EFFECT_PITCH_SHIFTER;
                default -> EXTEfx.AL_EFFECT_REVERB;
            };
            EXTEfx.alEffecti(id, EXTEfx.AL_EFFECT_TYPE, effectType);
            applyEffectParams(id, type, params == null ? EMPTY_PARAMS : params);
            check("createEffect");
            return id;
        }
    }

    private static final float[] EMPTY_PARAMS = new float[16];

    private static void applyEffectParams(int id, int type, float[] p) {
        switch (type) {
            case 0 -> {
                EXTEfx.alEffectf(id, EXTEfx.AL_REVERB_DENSITY, clamp(p, 0, 0f, 1f));
                EXTEfx.alEffectf(id, EXTEfx.AL_REVERB_DIFFUSION, clamp(p, 1, 0f, 1f));
                EXTEfx.alEffectf(id, EXTEfx.AL_REVERB_GAIN, clamp(p, 2, 0f, 1f));
                EXTEfx.alEffectf(id, EXTEfx.AL_REVERB_GAINHF, clamp(p, 3, 0f, 1f));
                EXTEfx.alEffectf(id, EXTEfx.AL_REVERB_DECAY_TIME, clamp(p, 4, 0.1f, 20f));
                EXTEfx.alEffectf(id, EXTEfx.AL_REVERB_DECAY_HFRATIO, clamp(p, 5, 0.1f, 1f));
                EXTEfx.alEffectf(id, EXTEfx.AL_REVERB_REFLECTIONS_GAIN, clamp(p, 6, 0f, 1f));
                EXTEfx.alEffectf(id, EXTEfx.AL_REVERB_REFLECTIONS_DELAY, clamp(p, 7, 0f, 0.3f));
                EXTEfx.alEffectf(id, EXTEfx.AL_REVERB_LATE_REVERB_GAIN, clamp(p, 8, 0f, 1f));
                EXTEfx.alEffectf(id, EXTEfx.AL_REVERB_LATE_REVERB_DELAY, clamp(p, 9, 0f, 0.1f));
                EXTEfx.alEffectf(id, EXTEfx.AL_REVERB_AIR_ABSORPTION_GAINHF, clamp(p, 10, 0.892f, 1f));
                EXTEfx.alEffectf(id, EXTEfx.AL_REVERB_ROOM_ROLLOFF_FACTOR, clamp(p, 11, 0f, 10f));
            }
            case 1 -> {
                EXTEfx.alEffectf(id, EXTEfx.AL_ECHO_DELAY, clamp(p, 0, 0f, 1f));
                EXTEfx.alEffectf(id, EXTEfx.AL_ECHO_LRDELAY, clamp(p, 1, 0f, 1f));
                EXTEfx.alEffectf(id, EXTEfx.AL_ECHO_DAMPING, clamp(p, 2, 0f, 1f));
                EXTEfx.alEffectf(id, EXTEfx.AL_ECHO_FEEDBACK, clamp(p, 3, 0f, 1f));
                EXTEfx.alEffectf(id, EXTEfx.AL_ECHO_SPREAD, clamp(p, 4, -1f, 1f));
            }
            case 2, 3 -> {
                int base = type == 2 ? EXTEfx.AL_CHORUS_WAVEFORM : EXTEfx.AL_FLANGER_WAVEFORM;
                EXTEfx.alEffecti(id, base, EXTEfx.AL_CHORUS_WAVEFORM_SINUSOID);
                EXTEfx.alEffecti(id, base + 1, 0);
                EXTEfx.alEffectf(id, base + 2, clamp(p, 2, 0.1f, 10f));
                EXTEfx.alEffectf(id, base + 3, clamp(p, 3, 0f, 1f));
                EXTEfx.alEffectf(id, base + 4, clamp(p, 4, -1f, 1f));
                EXTEfx.alEffectf(id, base + 5, clamp(p, 5, 0f, 0.02f));
            }
            case 4 -> {
                EXTEfx.alEffectf(id, EXTEfx.AL_DISTORTION_EDGE, clamp(p, 0, 0f, 1f));
                EXTEfx.alEffectf(id, EXTEfx.AL_DISTORTION_GAIN, clamp(p, 1, 0.01f, 1f));
                EXTEfx.alEffectf(id, EXTEfx.AL_DISTORTION_LOWPASS_CUTOFF, clamp(p, 2, 0f, 24000f));
            }
            case 5 -> {
                EXTEfx.alEffectf(id, EXTEfx.AL_RING_MODULATOR_FREQUENCY, clamp(p, 0, 0f, 8000f));
                EXTEfx.alEffectf(id, EXTEfx.AL_RING_MODULATOR_HIGHPASS_CUTOFF, clamp(p, 1, 0f, 24000f));
            }
            case 6 -> {
                EXTEfx.alEffectf(id, EXTEfx.AL_AUTOWAH_ATTACK_TIME, clamp(p, 0, 0.0001f, 1f));
                EXTEfx.alEffectf(id, EXTEfx.AL_AUTOWAH_RELEASE_TIME, clamp(p, 1, 0.0001f, 1f));
                EXTEfx.alEffectf(id, EXTEfx.AL_AUTOWAH_RESONANCE, clamp(p, 2, 1f, 20f));
                EXTEfx.alEffectf(id, EXTEfx.AL_AUTOWAH_PEAK_GAIN, clamp(p, 3, 0.0001f, 0.316f));
            }
            case 7 -> EXTEfx.alEffecti(id, EXTEfx.AL_COMPRESSOR_ONOFF, p.length > 0 && p[0] >= 0.5f ? 1 : 0);
            case 8 -> {
                EXTEfx.alEffectf(id, EXTEfx.AL_EQUALIZER_LOW_GAIN, clamp(p, 0, 0.126f, 7.943f));
                EXTEfx.alEffectf(id, EXTEfx.AL_EQUALIZER_LOW_CUTOFF, clamp(p, 1, 50f, 800f));
                EXTEfx.alEffectf(id, EXTEfx.AL_EQUALIZER_MID1_GAIN, clamp(p, 2, 0.126f, 7.943f));
                EXTEfx.alEffectf(id, EXTEfx.AL_EQUALIZER_MID1_CENTER, clamp(p, 3, 200f, 3000f));
                EXTEfx.alEffectf(id, EXTEfx.AL_EQUALIZER_MID1_WIDTH, clamp(p, 4, 0.01f, 1f));
                EXTEfx.alEffectf(id, EXTEfx.AL_EQUALIZER_MID2_GAIN, clamp(p, 5, 0.126f, 7.943f));
                EXTEfx.alEffectf(id, EXTEfx.AL_EQUALIZER_MID2_CENTER, clamp(p, 6, 200f, 8000f));
                EXTEfx.alEffectf(id, EXTEfx.AL_EQUALIZER_MID2_WIDTH, clamp(p, 7, 0.01f, 1f));
                EXTEfx.alEffectf(id, EXTEfx.AL_EQUALIZER_HIGH_GAIN, clamp(p, 8, 0.126f, 7.943f));
                EXTEfx.alEffectf(id, EXTEfx.AL_EQUALIZER_HIGH_CUTOFF, clamp(p, 9, 4000f, 16000f));
            }
            case 9 -> {
                EXTEfx.alEffecti(id, EXTEfx.AL_PITCH_SHIFTER_COARSE_TUNE, (int) clamp(p, 0, -12f, 12f));
                EXTEfx.alEffecti(id, EXTEfx.AL_PITCH_SHIFTER_FINE_TUNE, (int) clamp(p, 1, -50f, 50f));
            }
            default -> { }
        }
    }

    private static float clamp(float[] p, int i, float lo, float hi) {
        float v = i < p.length ? p[i] : (lo + hi) * 0.5f;
        return AudioUtil.clamp(v, lo, hi);
    }

    @Override public void updateEffect(int effect, int type, float[] params) {
        synchronized (lock) {
            if (!efx || effect == 0) return;
            applyEffectParams(effect, type, params == null ? EMPTY_PARAMS : params);
            check("updateEffect");
        }
    }

    @Override public void deleteEffect(int effect) {
        synchronized (lock) {
            if (!effects.remove(effect)) return;
            EXTEfx.alDeleteEffects(effect);
            check("alDeleteEffects");
        }
    }

    @Override public int createAuxSlot(int effect, float gain) {
        synchronized (lock) {
            if (!efx) return 0;
            int id = EXTEfx.alGenAuxiliaryEffectSlots();
            slots.add(id);
            EXTEfx.alAuxiliaryEffectSloti(id, EXTEfx.AL_EFFECTSLOT_EFFECT, effect);
            EXTEfx.alAuxiliaryEffectSlotf(id, EXTEfx.AL_EFFECTSLOT_GAIN, Math.max(0f, gain));
            check("createAuxSlot");
            return id;
        }
    }
    @Override public void deleteAuxSlot(int slot) {
        synchronized (lock) {
            if (!slots.remove(slot)) return;
            EXTEfx.alDeleteAuxiliaryEffectSlots(slot);
            check("alDeleteAuxiliaryEffectSlots");
        }
    }
    @Override public void auxSlotGain(int slot, float gain) {
        synchronized (lock) {
            if (slot == 0) return;
            EXTEfx.alAuxiliaryEffectSlotf(slot, EXTEfx.AL_EFFECTSLOT_GAIN, Math.max(0f, gain));
        }
    }
    @Override public void sourceSend(int source, int index, int slot, float gain) {
        synchronized (lock) {
            if (!efx || index < 0 || index >= maxAuxSends) return;
            int send = (slot == 0 || gain <= 0f) ? EXTEfx.AL_EFFECTSLOT_NULL : slot;
            AL11.alSource3i(source, EXTEfx.AL_AUXILIARY_SEND_FILTER, send, index, 0);
            check("sourceSend");
        }
    }

    @Override public boolean reopenDevice(int hrtfMode) {
        synchronized (lock) {
            if (!reopen || closed) return false;
            boolean ok;
            try (MemoryStack stack = MemoryStack.stackPush()) {
                IntBuffer attr = stack.mallocInt(1);
                if (hrtf && hrtfMode >= 0) {
                    IntBuffer attrs = stack.mallocInt(3);
                    attrs.put(SOFTHRTF.ALC_HRTF_SOFT)
                            .put(hrtfMode == 2 ? SOFTHRTF.ALC_HRTF_REQUIRED_SOFT : SOFTHRTF.ALC_DONT_CARE_SOFT)
                            .put(0).flip();
                    ok = SOFTReopenDevice.alcReopenDeviceSOFT(device, (ByteBuffer) null, attrs);
                } else {
                    ok = SOFTReopenDevice.alcReopenDeviceSOFT(device, (ByteBuffer) null, attr.put(0).flip());
                }
            }
            check("alcReopenDeviceSOFT");
            return ok;
        }
    }

    @Override public boolean setDevice(String name, int hrtfMode) {
        synchronized (lock) {
            if (!reopen || closed || name == null || name.isBlank()) return false;
            boolean ok;
            try (MemoryStack stack = MemoryStack.stackPush()) {
                IntBuffer attrs = stack.mallocInt(1);
                ok = SOFTReopenDevice.alcReopenDeviceSOFT(device, name, attrs.put(0).flip());
            }
            check("alcReopenDeviceSOFT(name)");
            if (!ok) return false;
            try {
                ALC10.alcMakeContextCurrent(0L);
                if (context != 0L) ALC10.alcDestroyContext(context);
                context = ALC10.alcCreateContext(device, (IntBuffer) null);
                if (context == 0L || !ALC10.alcMakeContextCurrent(context)) {
                    Log.warn("Audio: device reopened but context recreation failed");
                    context = 0L;
                    return false;
                }
                AL.createCapabilities(alcCaps);
                clearErrors();
                deviceName = name;
                Log.info("Audio device switched to '%s'", name);
                return true;
            } catch (Throwable t) {
                Log.warn("Audio device switch failed: %s", t.getMessage());
                return false;
            }
        }
    }

    @Override public String extensions() {
        StringBuilder b = new StringBuilder();
        if (efx) b.append("EFX,");
        if (hrtf) b.append("SOFT_HRTF,");
        if (reopen) b.append("SOFT_reopen_device,");
        if (disconnect) b.append("EXT_disconnect,");
        if (sourceResampler) b.append("SOFT_source_resampler,");
        return b.length() == 0 ? "core OpenAL" : b.substring(0, b.length() - 1);
    }

    @Override public int[] resourceCounts() {
        synchronized (lock) {
            return new int[]{sources.size(), buffers.size(), effects.size(), filters.size(),
                    slots.size(), 0, 0};
        }
    }

    @Override public void close() {
        synchronized (lock) {
            if (closed) return;
            for (int s : new ArrayList<>(sources)) {
                try { AL10.alSourceStop(s); } catch (Throwable ignored) { }
                drainQueuedBuffers(s);
            }
            if (!sources.isEmpty()) {
                try (MemoryStack stack = MemoryStack.stackPush()) {
                    IntBuffer ids = stack.mallocInt(sources.size());
                    for (int s : sources) ids.put(s);
                    ids.flip();
                    AL10.alDeleteSources(ids);
                    check("alDeleteSources");
                }
            }
            if (!buffers.isEmpty()) {
                try (MemoryStack stack = MemoryStack.stackPush()) {
                    IntBuffer ids = stack.mallocInt(buffers.size());
                    for (int b : buffers) ids.put(b);
                    ids.flip();
                    AL10.alDeleteBuffers(ids);
                    check("closeDeleteBuffers");
                }
            }
            if (!filters.isEmpty()) {
                try (MemoryStack stack = MemoryStack.stackPush()) {
                    IntBuffer ids = stack.mallocInt(filters.size());
                    for (int f : filters) ids.put(f);
                    ids.flip();
                    EXTEfx.alDeleteFilters(ids);
                }
            }
            if (!effects.isEmpty()) {
                try (MemoryStack stack = MemoryStack.stackPush()) {
                    IntBuffer ids = stack.mallocInt(effects.size());
                    for (int e : effects) ids.put(e);
                    ids.flip();
                    EXTEfx.alDeleteEffects(ids);
                }
            }
            if (!slots.isEmpty()) {
                try (MemoryStack stack = MemoryStack.stackPush()) {
                    IntBuffer ids = stack.mallocInt(slots.size());
                    for (int s : slots) ids.put(s);
                    ids.flip();
                    EXTEfx.alDeleteAuxiliaryEffectSlots(ids);
                }
            }
            sources.clear(); buffers.clear(); effects.clear(); filters.clear(); slots.clear(); queues.clear();
            if (uploadScratch != null) {
                MemoryUtil.memFree(uploadScratch);
                uploadScratch = null;
            }
            if (uploadFloatScratch != null) {
                MemoryUtil.memFree(uploadFloatScratch);
                uploadFloatScratch = null;
            }
            if (context != 0L) {
                ALC10.alcMakeContextCurrent(0L);
                ALC10.alcDestroyContext(context);
                context = 0L;
            }
            if (device != 0L) {
                ALC10.alcCloseDevice(device);
                device = 0L;
            }
            closed = true;
        }
    }
}
