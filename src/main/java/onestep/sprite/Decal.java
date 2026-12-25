package onestep.sprite;

import onestep.assets.Texture;
import onestep.assets.TextureRegion;
import onestep.gfx2d.Canvas;
import onestep.internal.gfx2d.SpriteQueue;
import onestep.math.Color;
import onestep.math.Mathf;
import onestep.math.Vec2;
import onestep.math.Vec3;

/**
 * CPU-side decal description: a textured quad placed at a world position with a surface normal.
 * The planar corner basis and fade are fully implemented; clipping the quad against actual world
 * geometry needs the M4 mesh-query pipeline, so {@link #project(Object)} deliberately throws
 * instead of pretending to wrap geometry. A decal can still be submitted as a world sprite or
 * drawn as a 2D overlay through {@link #draw(Canvas, float, float)}.
 */
public final class Decal {
    private final TextureRegion region;
    private final Vec3 position = new Vec3();
    private final Vec3 normal = new Vec3(0f, 1f, 0f);
    private final Vec2 size = new Vec2(1f, 1f);
    private final Color tint = new Color(1f, 1f, 1f, 1f);
    private float rotation;
    private float opacity = 1f;
    private float fadeSeconds;
    private float age;
    private boolean alive = true;
    private int sortLayer;
    private BlendModeHolder blend = BlendModeHolder.ALPHA;

    /** Internal blend tag avoids dragging the gfx2d enum into the decal's public shape. */
    private enum BlendModeHolder { ALPHA, ADD, MULTIPLY, SCREEN }

    private Decal(TextureRegion region) { this.region = region; }

    public static Decal sprite(Texture tex, Vec3 pos, Vec3 normal, float size) {
        return sprite(tex == null ? null : new TextureRegion(tex), pos, normal, new Vec2(size, size));
    }

    public static Decal sprite(Texture tex, Vec3 pos, Vec3 normal, Vec2 size) {
        return sprite(tex == null ? null : new TextureRegion(tex), pos, normal, size);
    }

    public static Decal sprite(TextureRegion region, Vec3 pos, Vec3 normal, Vec2 size) {
        Decal d = new Decal(region);
        if (pos != null) d.position.set(pos);
        if (normal != null) d.normal.set(normal);
        if (d.normal.lenSq() < 1e-8f) d.normal.set(0f, 1f, 0f);
        d.normal.set(d.normal.norm());
        if (size != null) d.size.set(Math.abs(size.x), Math.abs(size.y));
        return d;
    }

    /** Alias for the section-5 spelling. */
    public static Decal create(Texture tex, Vec3 pos, float size, Vec3 normal) {
        return sprite(tex, pos, normal, size);
    }

    public Decal fadeOut(float seconds) { this.fadeSeconds = Math.max(0f, seconds); return this; }
    public Decal tint(Color c) {
        if (c != null) { tint.r = c.r; tint.g = c.g; tint.b = c.b; }
        return this;
    }
    public Decal alpha(float a) { this.opacity = Mathf.saturate(a); return this; }
    public Decal rotation(float radians) { this.rotation = radians; return this; }
    public Decal size(float w, float h) { this.size.set(Math.abs(w), Math.abs(h)); return this; }
    public Decal layer(int l) { this.sortLayer = l; return this; }
    public Decal blend(onestep.gfx2d.BlendMode b) {
        if (b != null) blend = switch (b) {
            case ADD -> BlendModeHolder.ADD;
            case MULTIPLY -> BlendModeHolder.MULTIPLY;
            case SCREEN -> BlendModeHolder.SCREEN;
            default -> BlendModeHolder.ALPHA;
        };
        return this;
    }

    /** Advances the fade timer; use this once per frame before drawing. */
    public void update(float dt) {
        if (!alive) return;
        age += Math.max(0f, dt);
        if (fadeSeconds > 0f) {
            float a = 1f - age / fadeSeconds;
            opacity = Mathf.saturate(a);
            if (a <= 0f) alive = false;
        }
    }
    public boolean alive() { return alive; }
    public boolean expired() { return !alive; }
    public float alpha() { return opacity; }
    public Vec3 position() { return position; }
    public Vec3 normal() { return normal; }
    public Vec2 size() { return size; }
    public TextureRegion region() { return region; }

    /** Writes the four world-space corners of the decal's planar quad into {@code out}. */
    public void corners(Vec3[] out) {
        if (out == null || out.length < 4) return;
        Vec3 up = Math.abs(normal.y) > 0.95f ? new Vec3(0f, 0f, 1f) : new Vec3(0f, 1f, 0f);
        Vec3 tangent = up.cross(normal).norm();
        Vec3 bitangent = normal.cross(tangent).norm();
        float c = (float) Math.cos(rotation), s = (float) Math.sin(rotation);
        Vec3 tx = tangent.mul(c).add(bitangent.mul(s));
        Vec3 ty = tangent.mul(-s).add(bitangent.mul(c));
        float hw = size.x * 0.5f, hh = size.y * 0.5f;
        out[0] = position.sub(tx.mul(hw)).sub(ty.mul(hh));
        out[1] = position.add(tx.mul(hw)).sub(ty.mul(hh));
        out[2] = position.add(tx.mul(hw)).add(ty.mul(hh));
        out[3] = position.sub(tx.mul(hw)).add(ty.mul(hh));
    }

    public Vec3[] corners() {
        Vec3[] out = new Vec3[4];
        corners(out);
        return out;
    }

    /** Builds a reusable sprite carrying the same transform, useful for {@code Canvas.drawSprite}. */
    public Sprite sprite() {
        onestep.gfx2d.BlendMode mode = switch (blend) {
            case ADD -> onestep.gfx2d.BlendMode.ADD;
            case MULTIPLY -> onestep.gfx2d.BlendMode.MULTIPLY;
            case SCREEN -> onestep.gfx2d.BlendMode.SCREEN;
            default -> onestep.gfx2d.BlendMode.ALPHA;
        };
        Sprite s = Sprite.create(region).position(position.x, position.y, position.z)
                .size(size.x, size.y).rotation(rotation)
                .billboard(BillboardMode.FULL).sortLayer(sortLayer).blend(mode);
        s.tint(new Color(tint.r, tint.g, tint.b, tint.a * opacity));
        return s;
    }

    /** Submits the decal into the world sprite queue with its normal as the fixed billboard axis. */
    public void submit(Object queue) {
        if (!(queue instanceof SpriteQueue q) || !alive || region == null) return;
        Sprite s = sprite().billboard(BillboardMode.FIXED_AXIS).fixedAxis(normal.x, normal.y, normal.z);
        s.submit(q);
    }

    /** 2D fallback: draws the decal texture at screen coordinates with the current fade/tint. */
    public void draw(Canvas c, float x, float y) {
        if (c == null || !alive || region == null || opacity <= 0f) return;
        c.pushState();
        c.setColor(tint.r, tint.g, tint.b, tint.a * opacity);
        c.translate(x, y).rotate(rotation).scale(1f, 1f);
        c.drawImage(region, -size.x * 0.5f, -size.y * 0.5f, size.x, size.y);
        c.popState();
    }

    /**
     * Projects the quad onto a voxel/mesh surface. This requires surface queries from the M4
     * world renderer; M2 only exposes the planar basis above and the world-sprite submission.
     */
    public Decal project(Object world) {
        throw new UnsupportedOperationException("Decal.project requires M4 world geometry queries (NOT DONE)");
    }
}
