package onestep.gfx;

import onestep.math.Mat4;

import java.util.HashMap;
import java.util.Map;

/** An instance of shared {@link Model} geometry with its own transform and overrides. */
public final class ModelInstance {
    private final Model model;
    private final Transform transform = new Transform();
    private final Map<Integer, Material> overrides = new HashMap<>();
    private String animation;
    private float animationTime;
    private boolean playing;

    ModelInstance(Model model) { this.model = model; }

    public Model model() { return model; }
    public Transform transform() { return transform; }
    public Mat4 worldMatrix() { return transform.worldMatrix(); }
    public Material material(int index) {
        Material m = overrides.get(index);
        return m != null ? m : model.material(index);
    }
    public void material(int index, Material value) { overrides.put(index, value); }
    public String animation() { return animation; }
    public float animationTime() { return animationTime; }
    public boolean playing() { return playing; }
    public void play(String name) {
        animation = name;
        animationTime = 0f;
        playing = name != null && model.animations().contains(name);
    }
    public void stop() { playing = false; }
    public void update(float dt) { if (playing) animationTime += dt; }

    /** Draws the instance into the shared HDR batch. */
    public void draw() {
        for (int i = 0; i < model.meshes().size(); i++) Draw3D.mesh(model.meshes().get(i), material(i), transform.worldMatrix());
    }
}
