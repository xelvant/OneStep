package onestep.audio;

import onestep.gfx.Entity;
import onestep.internal.audio.AudioEngine;
import onestep.math.Vec3;

import java.util.function.Consumer;

/** A generation-checked handle to one playing voice. Stale handles are safe no-ops. */
public final class SoundInstance {
    final int voiceIndex;
    final int generation;
    private final Sound sound;

    public SoundInstance(Sound sound, int voiceIndex, int generation) {
        this.sound = sound;
        this.voiceIndex = voiceIndex;
        this.generation = generation;
    }

    public Sound sound() { return sound; }
    public boolean valid() { return AudioEngine.get().valid(voiceIndex, generation); }
    public boolean isPlaying() { return valid() && AudioEngine.get().playing(voiceIndex, generation); }

    public void stop() { if (valid()) AudioEngine.get().stopVoice(voiceIndex, generation); }
    public void pause() { if (valid()) AudioEngine.get().pauseVoice(voiceIndex, generation); }
    public void resume() { if (valid()) AudioEngine.get().resumeVoice(voiceIndex, generation); }
    public void volume(float value) { if (valid()) AudioEngine.get().voiceGain(voiceIndex, generation, value); }
    public void pitch(float value) { if (valid()) AudioEngine.get().voicePitch(voiceIndex, generation, value); }
    public void pan(float value) { if (valid()) AudioEngine.get().voicePan(voiceIndex, generation, value); }
    public void position(Vec3 value) { if (valid()) AudioEngine.get().voicePosition(voiceIndex, generation, value); }
    public void velocity(Vec3 value) { if (valid()) AudioEngine.get().voiceVelocity(voiceIndex, generation, value); }
    public void direction(Vec3 value) { if (valid()) AudioEngine.get().voiceDirection(voiceIndex, generation, value); }
    public void cone(float innerDegrees, float outerDegrees, float outerGain) {
        if (valid()) AudioEngine.get().voiceCone(voiceIndex, generation, innerDegrees, outerDegrees, outerGain);
    }
    public void loop(boolean value) { if (valid()) AudioEngine.get().voiceLoop(voiceIndex, generation, value); }
    public void seek(float seconds) { if (valid()) AudioEngine.get().voiceSeek(voiceIndex, generation, seconds); }
    /** Shifts this voice by milliseconds: positive skips forward, negative rewinds. */
    public SoundInstance offsetMillis(long milliseconds) {
        if (valid()) {
            AudioEngine engine = AudioEngine.get();
            float target = Math.max(0f, engine.voiceTime(voiceIndex, generation) + milliseconds / 1000f);
            engine.voiceSeek(voiceIndex, generation, target);
        }
        return this;
    }
    /** Coarse whole-second form of {@link #offsetMillis(long)}. */
    public SoundInstance offsetSeconds(int seconds) { return offsetMillis(seconds * 1000L); }
    public void fadeIn(float seconds) { if (valid()) AudioEngine.get().voiceFade(voiceIndex, generation, 0f, 1f, seconds); }
    public void fadeOut(float seconds) { if (valid()) AudioEngine.get().voiceFade(voiceIndex, generation, 1f, 0f, seconds); }
    public void setBus(Bus bus) { if (valid()) AudioEngine.get().voiceBus(voiceIndex, generation, bus); }
    public void priority(int value) { if (valid()) AudioEngine.get().voicePriority(voiceIndex, generation, value); }
    public void follow(Entity entity) { if (valid()) AudioEngine.get().voiceFollow(voiceIndex, generation, entity); }
    public void onFinish(Consumer<SoundInstance> cb) {
        if (valid()) AudioEngine.get().voiceFinish(voiceIndex, generation, cb);
    }

    @Override public String toString() {
        return "SoundInstance{" + sound.name() + " voice=" + voiceIndex + " gen=" + generation
                + (valid() ? "" : " STALE") + "}";
    }
}
