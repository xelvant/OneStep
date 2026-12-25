package game.ecs;

/** Scene data for one light. Point lights and spotlights share the same colour/range fields. */
public class LightEntity {
    public enum Type { POINT, SPOT }

    public final Type type;
    public final Vec3f position = new Vec3f();
    public float colorR = 1f, colorG = 1f, colorB = 1f;
    public float radius = 12f;
    public float intensity = 1f;
    public boolean enabled = true;

    // ---------------------------------------------------------- spotlight data
    /** Normalised cone axis; recomputed from position -> locator. */
    public final Vec3f direction = new Vec3f(0f, -1f, 0f);
    /** World-space focus point dragged by the spotlight gizmo. */
    public final Vec3f locator = new Vec3f(0f, -5f, 0f);
    /** World-space radius of the focus ring. */
    public float locatorRadius = 1.5f;
    /** cos(half cone angle), recomputed from locatorRadius / distance. */
    public float coneCos = -1f;

    public LightEntity() {
        this(Type.POINT);
    }

    public LightEntity(Type type) {
        this.type = type == null ? Type.POINT : type;
        recomputeSpot();
    }

    public LightEntity(Vec3f position, float r, float g, float b, float radius, float intensity) {
        this(Type.POINT, position, r, g, b, radius, intensity);
    }

    public LightEntity(Type type, Vec3f position, float r, float g, float b,
                       float radius, float intensity) {
        this(type);
        this.position.set(position);
        this.colorR = r;
        this.colorG = g;
        this.colorB = b;
        this.radius = radius;
        this.intensity = intensity;
        if (this.type == Type.SPOT) {
            this.locator.set(position.x, position.y - 8f, position.z);
            recomputeSpot();
        }
    }

    public static LightEntity point(Vec3f position, float r, float g, float b,
                                    float radius, float intensity) {
        return new LightEntity(Type.POINT, position, r, g, b, radius, intensity);
    }

    public static LightEntity spot(Vec3f position, float r, float g, float b,
                                   float radius, float intensity) {
        LightEntity light = new LightEntity(Type.SPOT, position, r, g, b, radius, intensity);
        light.locatorRadius = 1.5f;
        light.recomputeSpot();
        return light;
    }

    /** Returns true when this light is a spotlight. */
    public boolean isSpot() { return type == Type.SPOT; }

    /** Recomputes direction and cone cosine after the source, focus or focus radius changes. */
    public void recomputeSpot() {
        if (type != Type.SPOT) return;
        float dx = locator.x - position.x;
        float dy = locator.y - position.y;
        float dz = locator.z - position.z;
        float length = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (length > 1e-4f) {
            direction.set(dx / length, dy / length, dz / length);
        }
        locatorRadius = Math.max(0.1f, locatorRadius);
        float halfAngle = (float) Math.atan2(locatorRadius, Math.max(0.001f, length));
        coneCos = (float) Math.cos(halfAngle);
    }

    public LightEntity copy() {
        LightEntity copy = new LightEntity(type, position, colorR, colorG, colorB, radius, intensity);
        copy.enabled = enabled;
        copy.direction.set(direction);
        copy.locator.set(locator);
        copy.locatorRadius = locatorRadius;
        copy.coneCos = coneCos;
        return copy;
    }
}
