package onestep.gfx;

import onestep.assets.Texture;
import onestep.math.Color;
import onestep.math.Vec3;

/** Straight scrolling beam between two world points. */
public final class Beam {
    private final Vec3 from = new Vec3(), to = new Vec3();
    private Color color = new Color(0.3f, 0.8f, 1f, 1f);
    private Texture texture;
    private float width = 0.08f, scroll, scrollSpeed;
    private float life;

    private Beam(Vec3 from, Vec3 to) { this.from.set(from); this.to.set(to); }

    public static Beam create(Vec3 from, Vec3 to) { return new Beam(from, to); }
    public Beam width(float value) { width = Math.max(0.001f, value); return this; }
    public Beam color(Color value) { if (value != null) color = value; return this; }
    public Beam scroll(float speed) { scrollSpeed = speed; return this; }
    public Beam texture(Texture value) { texture = value; return this; }
    public Beam life(float seconds) { life = seconds; return this; }
    public void update(float dt) { scroll += scrollSpeed * dt; life -= dt; }
    public boolean expired() { return life < 0f; }
    public Texture texture() { return texture; }
    public float scroll() { return scroll; }

    public void draw() { Draw3D.line(from, to, color, width); }
}
