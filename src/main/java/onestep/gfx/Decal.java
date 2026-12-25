package onestep.gfx;

import onestep.assets.Texture;
import onestep.math.Color;
import onestep.math.Vec3;

/** Flat projected sprite. The shared HDR batch draws it as a coloured oriented quad. */
public final class Decal {
    private final Texture texture;
    private final Vec3 position = new Vec3();
    private final Vec3 size = new Vec3(1f, 1f, 1f);
    private final Vec3 normal = new Vec3(0f, 1f, 0f);
    private final Color color = new Color(1f, 1f, 1f, 1f);
    private final Color drawColor = new Color(1f, 1f, 1f, 1f);
    private final Vec3 corner0 = new Vec3(), corner1 = new Vec3();
    private final Vec3 corner2 = new Vec3(), corner3 = new Vec3();
    private float fadeTime, fadeLeft, angle;

    private Decal(Texture texture, Vec3 position, Vec3 size, Vec3 normal) {
        this.texture = texture;
        if (position != null) this.position.set(position);
        if (size != null) this.size.set(size);
        if (normal != null) this.normal.set(normal);
    }

    public static Decal create(Texture texture, Vec3 position, Vec3 size, Vec3 normal) {
        return new Decal(texture, position, size, normal);
    }
    public Decal fadeOut(float seconds) { fadeTime = Math.max(0f, seconds); fadeLeft = fadeTime; return this; }
    public Decal color(Color value) { if (value != null) color.set(value); return this; }
    public Decal angle(float radians) { angle = radians; return this; }
    public Decal position(Vec3 value) { if (value != null) position.set(value); return this; }
    public Texture texture() { return texture; }
    public Vec3 position() { return position; }
    public Vec3 size() { return size; }
    public Vec3 normal() { return normal; }
    public boolean expired() { return fadeTime > 0f && fadeLeft <= 0f; }

    public void update(float dt) { if (fadeLeft > 0f) fadeLeft -= dt; }

    /** Queues an oriented quad using reusable scratch vectors and no heap allocation. */
    public void draw() {
        float alpha = fadeTime > 0f ? Math.max(0f, fadeLeft / fadeTime) : 1f;
        float nx = normal.x, ny = normal.y, nz = normal.z;
        float nl = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (nl > 1e-6f) { nx /= nl; ny /= nl; nz /= nl; }
        else { nx = 0f; ny = 1f; nz = 0f; }

        float hx, hy, hz;
        if (Math.abs(ny) < 0.9f) { hx = 0f; hy = 1f; hz = 0f; }
        else { hx = 1f; hy = 0f; hz = 0f; }

        float ux = hy * nz - hz * ny;
        float uy = hz * nx - hx * nz;
        float uz = hx * ny - hy * nx;
        float ul = (float) Math.sqrt(ux * ux + uy * uy + uz * uz);
        if (ul > 1e-6f) { ux /= ul; uy /= ul; uz /= ul; }
        else { ux = 1f; uy = 0f; uz = 0f; }

        float vx = ny * uz - nz * uy;
        float vy = nz * ux - nx * uz;
        float vz = nx * uy - ny * ux;
        float vl = (float) Math.sqrt(vx * vx + vy * vy + vz * vz);
        if (vl > 1e-6f) { vx /= vl; vy /= vl; vz /= vl; }
        else { vx = 0f; vy = 0f; vz = 1f; }

        float ca = (float) Math.cos(angle), sa = (float) Math.sin(angle);
        float halfW = size.x * 0.5f, halfH = size.y * 0.5f;
        float ax = (ux * ca + vx * sa) * halfW;
        float ay = (uy * ca + vy * sa) * halfW;
        float az = (uz * ca + vz * sa) * halfW;
        float bx = (vx * ca - ux * sa) * halfH;
        float by = (vy * ca - uy * sa) * halfH;
        float bz = (vz * ca - uz * sa) * halfH;
        float px = position.x, py = position.y, pz = position.z;
        corner0.set(px - ax - bx, py - ay - by, pz - az - bz);
        corner1.set(px + ax - bx, py + ay - by, pz + az - bz);
        corner2.set(px + ax + bx, py + ay + by, pz + az + bz);
        corner3.set(px - ax + bx, py - ay + by, pz - az + bz);
        drawColor.set(color.r, color.g, color.b, color.a * alpha);
        Draw3D.quad(corner0, corner1, corner2, corner3, drawColor);
    }
}
