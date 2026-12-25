package onestep.audio;

import onestep.gfx.Component;
import onestep.gfx.Entity;
import onestep.math.Aabb;
import onestep.math.Vec3;

/** Attaches an acoustic zone to an entity. The preset is supplied by the game. */
public final class AudioReverbZone implements Component {
    private final Aabb box = new Aabb();
    private ReverbPreset preset = ReverbPreset.GENERIC;

    private AudioReverbZone() { }

    public static AudioReverbZone create() { return new AudioReverbZone(); }
    public AudioReverbZone size(float halfX, float halfY, float halfZ) {
        box.set(-halfX, -halfY, -halfZ, halfX, halfY, halfZ);
        return this;
    }
    public AudioReverbZone preset(ReverbPreset value) {
        preset = value == null ? ReverbPreset.GENERIC : value;
        return this;
    }
    @Override public void onAttach(Entity entity) {
        if (entity.position() != null) {
            Vec3 p = entity.position();
            box.set(p.x + box.minX, p.y + box.minY, p.z + box.minZ,
                    p.x + box.maxX, p.y + box.maxY, p.z + box.maxZ);
        }
        Audio.reverbZone(box, preset);
    }
    @Override public void onDetach(Entity entity) { Audio.clearReverbZones(); }
}
