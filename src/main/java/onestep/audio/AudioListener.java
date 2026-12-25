package onestep.audio;

import onestep.gfx.Camera;
import onestep.gfx.Component;
import onestep.gfx.Entity;

/** Turns the active camera into the audio listener while attached. */
public final class AudioListener implements Component {
    private boolean velocityFromEntity;

    public static AudioListener create() { return new AudioListener(); }
    public AudioListener velocityFromEntity(boolean value) { velocityFromEntity = value; return this; }

    @Override public void onAttach(Entity entity) {
        Audio.listenerFromCamera(Camera.current());
    }
    @Override public void update(Entity entity, float dt) {
        Audio.listenerFromCamera(Camera.current());
        if (velocityFromEntity) {
            onestep.internal.audio.AudioEngine.get().listenerVelocity(entity.velocity());
        }
    }
}
