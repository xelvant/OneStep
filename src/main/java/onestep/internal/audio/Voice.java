package onestep.internal.audio;

import onestep.audio.Bus;
import onestep.audio.Sound;
import onestep.audio.SoundInstance;
import onestep.gfx.Entity;

import java.util.function.Consumer;

/** Pooled playback slot. Reused without allocation. */
public final class Voice {
    public int generation;
    public boolean active, playing, paused, looping, spatial, virtual;
    public Sound sound;
    public SoundInstance instance;
    public Bus bus;
    public float gain = 1f, pitch = 1f, pan;
    public float px, py, pz, vx, vy, vz, dx, dy, dz;
    public float refDistance = 1f, maxDistance = 1000f, rolloff = 1f;
    public float coneInner = 360f, coneOuter = 360f, coneOuterGain = 1f;
    public float lowpassHz, highpassHz, occlusion;
    public float fadeFrom = 1f, fadeTo = 1f, fadeTime, fadeElapsed;
    public float age, virtualOffset, playbackPosition, occlusionTimer;
    public int priority = 1;
    public int source, filter;
    public Entity follow;
    public Consumer<SoundInstance> onFinish;
    public float audibility;

    public void reset() {
        active = playing = paused = looping = spatial = virtual = false;
        sound = null; instance = null; bus = null; follow = null; onFinish = null;
        gain = 1f; pitch = 1f; pan = 0f;
        px = py = pz = vx = vy = vz = dx = dy = dz = 0f;
        occlusion = lowpassHz = highpassHz = fadeTime = fadeElapsed = age = virtualOffset
                = playbackPosition = occlusionTimer = 0f;
        refDistance = 1f; maxDistance = 1000f; rolloff = 0f;
        dx = dy = 0f; dz = -1f;
        coneInner = 360f; coneOuter = 360f; coneOuterGain = 1f;
        fadeFrom = fadeTo = 1f;
        priority = 1;
        source = 0; filter = 0;
        audibility = 0f;
    }
}
