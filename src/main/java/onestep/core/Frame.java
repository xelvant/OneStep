package onestep.core;

import onestep.gfx.Camera;
import onestep.gfx.RenderFeatures;
import onestep.gfx.Scene;
import onestep.gfx2d.Canvas;
import onestep.world.World;

/** Per-frame view of the live engine state handed to {@link Game#loop}. */
public final class Frame {
    private RenderFeatures features;

    public World world() { return World.current(); }
    public Scene scene() { return Scene.current(); }
    public Canvas canvas() { return onestep.internal.gpu.FrameGpu.canvas(); }
    public Camera camera() { return Camera.current(); }

    /** Code-facing renderer switches; initialised once by {@link Game#run()}. */
    public RenderFeatures features() { return features; }

    void features(RenderFeatures value) { features = value; }
}
