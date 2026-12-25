package onestep.audio;

import onestep.internal.audio.AudioEngine;
import onestep.internal.audio.AudioUtil;

import java.util.ArrayList;
import java.util.List;

/** A mixing node. The root {@link #master()} is the only built-in bus. */
public final class Bus {
    /** Envelope-followed sidechain. {@code this} bus is ducked while {@code trigger} is active. */
    public static final class Duck {
        public final Bus trigger;
        public final float amount, attack, release;
        public float envelope;
        Duck(Bus trigger, float amount, float attack, float release) {
            this.trigger = trigger;
            this.amount = AudioUtil.clamp(amount, 0f, 1f);
            this.attack = Math.max(0.001f, attack);
            this.release = Math.max(0.001f, release);
        }
    }

    private final String name;
    private final List<Effect> effects = new ArrayList<>(4);
    private final List<Duck> ducks = new ArrayList<>(2);
    private Bus parent;
    private float volume = 1f, fadeFrom = 1f, fadeTarget = 1f, fadeTime, fadeElapsed;
    private float pitch = 1f, lowpassHz, highpassHz, targetLowpass, targetHighpass;
    private boolean mute, solo;
    /** Internal runtime state. Not part of the supported API; owned by AudioEngine. */
    public int[] effectIds = new int[0];
    public int[] auxIds = new int[0];
    public float[] sends = new float[0];
    public int filterId;
    public boolean effectsDirty = true;
    public boolean anySoloCached;

    public Bus(String name, Bus parent) {
        this.name = name == null || name.isBlank() ? "bus" : name;
        this.parent = parent;
    }

    public static Bus master() { return AudioEngine.get().masterBus(); }
    public static Bus create(String name) {
        Bus bus = new Bus(name, master());
        AudioEngine.get().registerBus(bus);
        return bus;
    }

    public String name() { return name; }
    public Bus parent() { return parent; }
    public Bus parent(Bus value) {
        if (value == this) throw new IllegalArgumentException("a bus cannot parent itself");
        parent = value;
        return this;
    }
    public float volume() { return volume; }
    public Bus volume(float value) { volume = AudioUtil.clamp(value, 0f, 4f); fadeTime = 0f; return this; }
    public boolean mute() { return mute; }
    public Bus mute(boolean value) { mute = value; return this; }
    public boolean solo() { return solo; }
    public Bus solo(boolean value) { solo = value; AudioEngine.get().invalidateSolo(); return this; }
    public float pitch() { return pitch; }
    public Bus pitch(float value) { pitch = AudioUtil.clamp(value, 0.25f, 4f); return this; }

    public Bus fadeTo(float target, float seconds) {
        fadeFrom = volume;
        fadeTarget = AudioUtil.clamp(target, 0f, 4f);
        fadeTime = Math.max(0f, seconds);
        fadeElapsed = 0f;
        if (fadeTime <= 0f) volume = fadeTarget;
        return this;
    }

    public Bus addEffect(Effect effect) {
        if (effect == null) return this;
        effects.add(effect.clamped());
        effectsDirty = true;
        return this;
    }
    public Bus removeEffect(Effect effect) {
        if (effects.remove(effect)) effectsDirty = true;
        return this;
    }
    public List<Effect> effects() { return java.util.Collections.unmodifiableList(effects); }
    void clearEffects() { effects.clear(); effectsDirty = true; }

    public Bus duck(Bus trigger, float amount, float attack, float release) {
        if (trigger == null || trigger == this) return this;
        ducks.add(new Duck(trigger, amount, attack, release));
        return this;
    }
    public List<Duck> ducks() { return java.util.Collections.unmodifiableList(ducks); }

    /** Captures all buses and their current filter/effect state into a named snapshot. */
    public AudioSnapshot snapshot(String name) { return Audio.saveSnapshot(name); }
    /** Applies a previously saved snapshot. */
    public boolean applySnapshot(String name, float seconds) { return Audio.applySnapshot(name, seconds); }

    public float lowpassHz() { return lowpassHz; }
    public float highpassHz() { return highpassHz; }
    public void filter(float low, float high) { lowpassHz = low; highpassHz = high; }
    public void step(float dt) {
        if (fadeTime > 0f && fadeElapsed < fadeTime) {
            fadeElapsed = Math.min(fadeTime, fadeElapsed + dt);
            float t = fadeElapsed / fadeTime;
            volume = fadeFrom + (fadeTarget - fadeFrom) * t;
        } else if (fadeTime > 0f) {
            volume = fadeTarget;
            fadeTime = 0f;
        }
        lowpassHz = AudioMathSmooth.approach(lowpassHz, targetLowpass, dt);
        highpassHz = AudioMathSmooth.approach(highpassHz, targetHighpass, dt);
        for (int i = 0; i < ducks.size(); i++) {
            Duck d = ducks.get(i);
            float target = d.trigger.anyAudible() ? d.amount : 0f;
            d.envelope = AudioMathSmooth.approach(d.envelope, target, dt,
                    target > d.envelope ? d.attack : d.release);
        }
    }
    public void targetFilter(float low, float high) { targetLowpass = low; targetHighpass = high; }
    float duckAttenuation() {
        float gain = 1f;
        for (int i = 0; i < ducks.size(); i++) gain *= 1f - ducks.get(i).envelope;
        return gain;
    }
    boolean anyAudible() { return AudioEngine.get().busAudible(this); }

    /** Product of this bus and its ancestors, including mute/solo/duck rules. */
    public float effectiveGain() {
        float gain = volume * duckAttenuation();
        if (mute || !soloAllowed()) return 0f;
        for (Bus b = parent; b != null; b = b.parent) {
            gain *= b.volume * b.duckAttenuation();
            if (b.mute || !b.soloAllowed()) return 0f;
        }
        return gain;
    }

    private boolean soloAllowed() { return AudioEngine.get().soloAllows(this); }

    static Bus root(Bus bus) {
        while (bus.parent != null) bus = bus.parent;
        return bus;
    }

    @Override public String toString() { return "Bus(" + name + ")"; }

    /** Tiny helper kept out of the public surface. */
    private static final class AudioMathSmooth {
        static float approach(float current, float target, float dt) {
            return approach(current, target, dt, 0.05f);
        }
        static float approach(float current, float target, float dt, float tau) {
            if (dt <= 0f || tau <= 0f) return target;
            float a = 1f - (float) Math.exp(-dt / tau);
            return current + (target - current) * a;
        }
    }
}
