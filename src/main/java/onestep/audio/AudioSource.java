package onestep.audio;

import onestep.gfx.Component;
import onestep.gfx.Entity;
import onestep.math.Vec3;

/** Entity-attached positional emitter. The game supplies the sound; the library does not. */
public final class AudioSource implements Component {
    private Sound sound;
    private final Vec3 position = new Vec3();
    private Bus bus;
    private float volume = 1f, pitch = 1f;
    private float coneInner = 360f, coneOuter = 360f, coneOuterGain = 1f;
    private boolean looping, spatial = true, autoStart = true;
    private SoundInstance instance;
    private Entity entity;

    private AudioSource() { }

    public static AudioSource create() { return new AudioSource(); }
    public AudioSource sound(Sound value) { sound = value; return this; }
    public AudioSource position(Vec3 value) { if (value != null) position.set(value); return this; }
    public Vec3 position() { return position; }
    public AudioSource loop(boolean value) { looping = value; return this; }
    public boolean loop() { return looping; }
    public AudioSource spatial(boolean value) { spatial = value; return this; }
    public boolean spatial() { return spatial; }
    public AudioSource cone(float innerDegrees, float outerDegrees, float outerGain) {
        coneInner = innerDegrees; coneOuter = outerDegrees; coneOuterGain = outerGain;
        return this;
    }
    public AudioSource setBus(Bus value) { bus = value; return this; }
    public AudioSource volume(float value) { volume = value; return this; }
    public AudioSource pitch(float value) { pitch = value; return this; }
    /** Set false when the game wants to call start() itself. */
    public AudioSource autoStart(boolean value) { autoStart = value; return this; }
    public boolean autoStart() { return autoStart; }
    public AudioSource attach(Entity target) {
        if (target == null) return this;
        if (entity != null) entity.remove(AudioSource.class);
        entity = target;
        entity.add(this);
        return this;
    }
    public SoundInstance start() {
        if (sound == null) return null;
        if (instance != null && instance.isPlaying()) return instance;
        instance = sound.playAt(position, volume);
        if (instance != null) {
            instance.pitch(pitch);
            instance.loop(looping);
            instance.cone(coneInner, coneOuter, coneOuterGain);
            if (spatial) instance.position(position);
            instance.setBus(bus);
        }
        return instance;
    }
    public SoundInstance instance() { return instance; }
    public void stop() {
        if (instance != null) instance.stop();
        instance = null;
    }

    @Override public void onAttach(Entity owner) {
        entity = owner;
        if (autoStart) start();
    }
    @Override public void update(Entity owner, float dt) {
        if (instance == null || !instance.isPlaying() || owner.position() == null) return;
        instance.position(owner.position());
    }
    @Override public void onDetach(Entity owner) {
        stop();
        if (entity == owner) entity = null;
    }
}
