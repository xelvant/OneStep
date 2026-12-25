package onestep.gfx;

import onestep.assets.Texture;
import onestep.math.Color;
import onestep.math.Curve;
import onestep.math.Vec3;

import java.util.Random;

/** Polyline ribbon following an entity, stored in a fixed ring buffer. */
public final class Trail {
    private static final int MAX_POINTS = 256;
    private final float[] points = new float[MAX_POINTS * 3];
    private final float[] times = new float[MAX_POINTS];
    private int head, count;
    private float elapsed;

    private final Entity entity;
    private Texture texture;
    private Curve widthCurve;
    private Color[] colors = {Color.WHITE};
    private float width = 0.12f, length = 1f;

    private Trail(Entity entity) { this.entity = entity; }

    public static Trail create(Entity entity) { return new Trail(entity); }
    public Trail width(Curve curve) { widthCurve = curve; return this; }
    public Trail width(float value) { width = Math.max(0.001f, value); return this; }
    public Trail color(Color... values) { if (values != null && values.length > 0) colors = values.clone(); return this; }
    public Trail length(float seconds) { length = Math.max(0.01f, seconds); return this; }
    public Trail texture(Texture value) { texture = value; return this; }

    public void update(float dt) {
        elapsed += dt;
        if (entity != null) {
            Vec3 p = entity.position();
            int slot = (head + count) % MAX_POINTS;
            points[slot * 3] = p.x; points[slot * 3 + 1] = p.y; points[slot * 3 + 2] = p.z;
            times[slot] = elapsed;
            if (count < MAX_POINTS) count++; else head = (head + 1) % MAX_POINTS;
        }
        while (count > 0 && elapsed - times[head] > length) {
            head = (head + 1) % MAX_POINTS;
            count--;
        }
    }

    public void draw() {
        for (int n = 1; n < count; n++) {
            int a = (head + n - 1) % MAX_POINTS, b = (head + n) % MAX_POINTS;
            float t = (elapsed - times[b]) / length;
            float w = widthCurve != null ? Math.max(0.001f, widthCurve.sample(Math.min(0.9999f, t))) : width;
            Color c = colors[Math.min(colors.length - 1, (int) (t * colors.length))];
            Draw3D.line(points[a * 3], points[a * 3 + 1], points[a * 3 + 2],
                    points[b * 3], points[b * 3 + 1], points[b * 3 + 2], c, w);
        }
    }

    public int pointCount() { return count; }
    public Texture texture() { return texture; }
}
