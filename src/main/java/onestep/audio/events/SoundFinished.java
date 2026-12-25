package onestep.audio.events;

import onestep.audio.Sound;

/** Emitted on the main thread when a voice stops naturally or explicitly. */
public final class SoundFinished {
    public final Sound sound;
    public SoundFinished(Sound sound) { this.sound = sound; }
}
