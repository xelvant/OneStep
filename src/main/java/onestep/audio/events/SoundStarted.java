package onestep.audio.events;

import onestep.audio.Sound;

/** Emitted on the main thread when a sound starts. */
public final class SoundStarted {
    public final Sound sound;
    public SoundStarted(Sound sound) { this.sound = sound; }
}
