package onestep.audio;

import onestep.gfx.Component;
import onestep.gfx.Entity;
import onestep.world.World;

/** Enables world raycast occlusion while attached. The world reference is game-owned. */
public final class AudioOcclusion implements Component {
    private final World world;

    private AudioOcclusion(World world) { this.world = world; }

    public static AudioOcclusion create(World world) { return new AudioOcclusion(world); }
    @Override public void onAttach(Entity entity) { Audio.occlusionRaycast(world); }
    @Override public void onDetach(Entity entity) { Audio.occlusion(false); }
}
