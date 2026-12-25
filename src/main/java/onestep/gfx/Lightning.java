package onestep.gfx;

import onestep.math.Color;
import onestep.math.Vec3;

import java.util.Random;

/** Procedural lightning bolt drawn as a jittered polyline. */
public final class Lightning {
    private final Vec3 from = new Vec3(), to = new Vec3();
    private final float[] points = new float[(32 + 1) * 3];
    private final Random random;
    private Color color = new Color(0.75f, 0.85f, 1f, 1f);
    private float width = 0.05f, life;

    private Lightning(Vec3 from, Vec3 to, int segments, float jitter, long seed) {
        this.from.set(from);
        this.to.set(to);
        this.random = new Random(seed);
        rebuild(segments, jitter);
    }

    public static Lightning bolt(Vec3 from, Vec3 to, int segments, float jitter) {
        return new Lightning(from, to, segments, jitter, 0x4C0F1E);
    }

    private void rebuild(int segments, float jitter) {
        int n = Math.max(2, Math.min(32, segments));
        for (int i = 0; i <= n; i++) {
            float t = (float) i / n;
            float jx = i == 0 || i == n ? 0f : (random.nextFloat() * 2f - 1f) * jitter;
            float jy = i == 0 || i == n ? 0f : (random.nextFloat() * 2f - 1f) * jitter;
            float jz = i == 0 || i == n ? 0f : (random.nextFloat() * 2f - 1f) * jitter;
            points[i * 3] = from.x + (to.x - from.x) * t + jx;
            points[i * 3 + 1] = from.y + (to.y - from.y) * t + jy;
            points[i * 3 + 2] = from.z + (to.z - from.z) * t + jz;
        }
        pointCount = n + 1;
    }
    private int pointCount;

    public Lightning color(Color value) { if (value != null) color = value; return this; }
    public Lightning width(float value) { width = Math.max(0.001f, value); return this; }
    public Lightning life(float seconds) { life = Math.max(0f, seconds); return this; }
    public void update(float dt) { life -= dt; }
    public boolean expired() { return life <= 0f; }

    public void draw() {
        for (int i = 1; i < pointCount; i++) {
            Draw3D.line(points[(i - 1) * 3], points[(i - 1) * 3 + 1], points[(i - 1) * 3 + 2],
                    points[i * 3], points[i * 3 + 1], points[i * 3 + 2], color, width);
        }
    }
}
