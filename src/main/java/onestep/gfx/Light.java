package onestep.gfx;

import game.ecs.LightEntity;
import game.ecs.Vec3f;
import onestep.assets.Texture;
import onestep.math.Color;
import onestep.math.Curve;
import onestep.math.Vec3;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/** Public light descriptor. Point/spot lights register with the current scene backend. */
public final class Light {
    public enum Type { POINT, SPOT, SUN, AMBIENT, HEMISPHERE, AREA }

    private static int maxActive = 128;
    /** Backend light -> public descriptor, so editor edits can be copied back. */
    private static final Map<LightEntity, Light> BY_BACKEND = new ConcurrentHashMap<>();

    private static boolean pendingSun;
    private static final Color pendingSunColor = new Color(1f, 1f, 1f, 1f);
    private static final Vec3 pendingSunDirection = new Vec3(0f, 1f, 0f);
    private static float pendingSunIntensity = 1f;

    private Type type;
    private final Color color = new Color(1f, 1f, 1f, 1f);
    private final Color secondary = new Color(0.35f, 0.45f, 0.6f, 1f);
    private final Vec3 position = new Vec3();
    private final Vec3 direction = new Vec3(0f, -1f, 0f);
    private LightEntity backend;
    private String name;
    private float intensity = 1f, radius = 12f;
    private float innerDeg = 20f, outerDeg = 45f, focusDistance = 8f;
    /** Last flicker/animation multiplier applied to the backend; used to avoid drift on sync. */
    private float appliedFactor = 1f;
    private boolean enabled = true, castShadows, volumetric;
    private float shadowBias = 0.002f, shadowResolution = 1024f;
    private float flickerSpeed, flickerAmount;
    private float elapsed;
    private Curve animation;
    private Texture cookie;
    private Scene scene;

    private Light(Type type, String name) { this.type = type; this.name = name == null ? type.name().toLowerCase() : name; }

    public static Light point(float x, float y, float z, Color color, float intensity, float radius) {
        Light light = new Light(Type.POINT, "point_light");
        light.position.set(x, y, z);
        return light.configure(color, intensity, radius, false);
    }
    public static Light point(Vec3 pos, Color color, float intensity, float radius) {
        return point(pos.x, pos.y, pos.z, color, intensity, radius);
    }
    public static Light spot(Vec3 pos, Vec3 dir, float innerDeg, float outerDeg,
                             Color color, float intensity, float radius) {
        Light light = new Light(Type.SPOT, "spot_light");
        light.position.set(pos);
        light.direction.set(dir);
        light.innerDeg = innerDeg;
        light.outerDeg = outerDeg;
        return light.configure(color, intensity, radius, true);
    }
    public static Light sun(Vec3 dir, Color color, float intensity) {
        Light light = new Light(Type.SUN, "sun");
        if (dir != null) light.direction.set(dir);
        light.configure(color, intensity, 0f, false);
        core.Renderer renderer = core.Renderer.current();
        if (renderer != null) {
            renderer.setSun(color == null ? 1f : color.r,
                    color == null ? 1f : color.g,
                    color == null ? 1f : color.b,
                    intensity, dir);
            renderer.settings().directionalLight = true;
        } else {
            // Game.create() does not construct the renderer; game.run() does.
            pendingSun = true;
            if (color != null) pendingSunColor.set(color);
            if (dir != null) pendingSunDirection.set(dir);
            pendingSunIntensity = intensity;
        }
        return light;
    }

    /** Library hook: applies a sun created before {@code Game.run()} supplied a renderer. */
    public static void applyPendingSun() {
        core.Renderer renderer = core.Renderer.current();
        if (!pendingSun || renderer == null) return;
        renderer.setSun(pendingSunColor.r, pendingSunColor.g, pendingSunColor.b,
                pendingSunIntensity, pendingSunDirection);
        renderer.settings().directionalLight = true;
        pendingSun = false;
    }
    public static Light ambient(Color color, float intensity) {
        Light light = new Light(Type.AMBIENT, "ambient");
        return light.configure(color, intensity, 0f, false);
    }
    public static Light hemisphere(Color sky, Color ground, float intensity) {
        Light light = new Light(Type.HEMISPHERE, "hemisphere");
        if (sky != null) light.color.set(sky);
        if (ground != null) light.secondary.set(ground);
        return light.configure(sky, intensity, 0f, false);
    }
    /** Area lights are accepted for forward compatibility; the legacy backend approximates them as points. */
    public static Light area(Vec3 pos, Vec3 size, Color color, float intensity) {
        Light light = point(pos, color, intensity, Math.max(size.x, Math.max(size.y, size.z)) * 2f);
        light.name = "area_light";
        light.type = Type.AREA;
        return light;
    }

    private Light configure(Color c, float i, float r, boolean spot) {
        if (c != null) color.set(c);
        intensity = i;
        radius = r;
        // Register through the public scene so pre-run lights are adopted when
        // Renderer.init() binds Scene.current() to the live renderer scene.
        Scene target = Scene.current();
        if (target != null) target.add(this);
        else attach(null);
        return this;
    }

    private boolean needsBackend() {
        return type == Type.POINT || type == Type.SPOT || type == Type.AREA;
    }

    private LightEntity createBackend() {
        if (!needsBackend()) return null;
        if (type == Type.SPOT) {
            LightEntity entity = LightEntity.spot(toLegacy(position), color.r, color.g, color.b,
                    radius, intensity);
            syncSpot(entity);
            return entity;
        }
        return new LightEntity(toLegacy(position), color.r, color.g, color.b, radius, intensity);
    }

    private void syncSpot(LightEntity entity) {
        float len = (float) Math.sqrt(direction.x * direction.x
                + direction.y * direction.y + direction.z * direction.z);
        if (len < 1e-5f) len = 1f;
        float dx = direction.x / len * focusDistance;
        float dy = direction.y / len * focusDistance;
        float dz = direction.z / len * focusDistance;
        entity.locator.set(position.x + dx, position.y + dy, position.z + dz);
        float distance = Math.max(0.001f, focusDistance);
        float outer = Math.max(1f, Math.min(89f, outerDeg));
        if (outer <= innerDeg) outer = Math.min(89f, innerDeg + 1f);
        entity.locatorRadius = Math.max(0.1f,
                (float) Math.tan(Math.toRadians(outer)) * distance);
        entity.recomputeSpot();
    }

    /** Moves backend registration to {@code target}; package-private for Scene. */
    void attach(Scene target) {
        if (this.scene == target && (backend != null || !needsBackend())) return;
        if (this.scene != null && backend != null) this.scene.backend().removeLight(backend);
        this.scene = target;
        backend = null;
        if (target == null || !needsBackend()) return;
        backend = createBackend();
        target.backend().addLight(backend);
        BY_BACKEND.put(backend, this);
        if (target.backend().getAllLights().size() > maxActive) {
            target.backend().removeLight(backend);
            BY_BACKEND.remove(backend);
        }
    }

    /** Removes backend registration from {@code from}; package-private for Scene. */
    void detach(Scene from) {
        if (this.scene != from) return;
        if (backend != null) {
            from.backend().removeLight(backend);
            BY_BACKEND.remove(backend);
        }
        backend = null;
        this.scene = null;
    }

    Scene owner() { return scene; }

    public static void maxActive(int n) { maxActive = Math.max(1, n); }
    public static int maxActive() { return maxActive; }

    public Type type() { return type; }
    public String name() { return name; }
    public Color color() { return color; }
    public Vec3 position() { return position; }
    public Vec3 direction() { return direction; }
    public float intensity() { return intensity; }
    public float radius() { return radius; }
    public float innerDeg() { return innerDeg; }
    public float outerDeg() { return outerDeg; }
    public boolean enabled() { return enabled; }
    public LightEntity backend() { return backend; }

    /** Finds the public descriptor that owns an editor-selected backend light, if any. */
    public static Light of(LightEntity entity) { return entity == null ? null : BY_BACKEND.get(entity); }

    /**
     * Copies editor-driven backend changes (transform gizmo or light markers) back into this
     * public descriptor. Without this, the next {@link #update(float, float)} would overwrite
     * the moved position from the stale public fields.
     */
    public void syncFromBackend() {
        if (backend == null) return;
        position.set(backend.position.x, backend.position.y, backend.position.z);
        color.set(backend.colorR, backend.colorG, backend.colorB, color.a);
        intensity = appliedFactor > 1e-5f ? backend.intensity / appliedFactor : backend.intensity;
        radius = backend.radius;
        enabled = backend.enabled;
        if (backend.isSpot()) {
            float dx = backend.locator.x - backend.position.x;
            float dy = backend.locator.y - backend.position.y;
            float dz = backend.locator.z - backend.position.z;
            float distance = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (distance > 1e-4f) {
                direction.set(dx / distance, dy / distance, dz / distance);
                focusDistance = distance;
            }
            // Keep the cone half-angle consistent with the dragged focus ring radius
            // at the dragged focus distance so the next update restores this locator.
            float outer = (float) Math.toDegrees(
                    Math.atan2(backend.locatorRadius, Math.max(0.001f, focusDistance)));
            outerDeg = Math.max(innerDeg + 1f, Math.min(89f, outer));
        }
    }

    public Light name(String value) { name = value; return this; }
    public Light enabled(boolean value) {
        enabled = value;
        if (backend != null) backend.enabled = value;
        return this;
    }
    public Light intensity(float value) {
        intensity = value;
        if (backend != null) backend.intensity = value;
        if (type == Type.SUN) {
            core.Renderer renderer = core.Renderer.current();
            if (renderer != null) renderer.setSun(color.r, color.g, color.b, value, direction);
        }
        return this;
    }
    public Light castShadows(boolean value) {
        castShadows = value;
        core.Renderer renderer = core.Renderer.current();
        if (renderer != null) {
            core.RenderSettings s = renderer.settings();
            s.shadows = value;
            if (type == Type.SUN) s.sunShadows = value;
            else if (type == Type.SPOT) s.spotShadows = value;
            else s.pointShadows = value;
        }
        return this;
    }
    public Light shadowBias(float value) { shadowBias = value; return this; }
    public Light shadowResolution(float value) { shadowResolution = Math.max(64f, value); return this; }
    public Light flicker(float speed, float amount) { flickerSpeed = speed; flickerAmount = amount; return this; }
    public Light cookie(Texture value) { cookie = value; return this; }
    public Light volumetric(boolean value) {
        volumetric = value;
        core.Renderer renderer = core.Renderer.current();
        if (renderer != null && value) renderer.settings().volumetric = true;
        return this;
    }
    public Light animate(Curve curve) { animation = curve; return this; }

    /** Called by the scene each frame to advance flicker and curve animation. */
    public void update(float dt, float time) {
        if (!enabled) return;
        elapsed += dt;
        float factor = 1f;
        if (flickerAmount > 0f && flickerSpeed > 0f)
            factor *= 1f + flickerAmount * (float) Math.sin(elapsed * flickerSpeed * 6.2831853f);
        if (animation != null) factor *= Math.max(0f, animation.sample((time * 0.25f) % 1f));
        appliedFactor = factor;
        if (backend != null) {
            backend.position.set(position.x, position.y, position.z);
            if (backend.isSpot()) syncSpot(backend);
            backend.intensity = intensity * appliedFactor;
        }
    }

    private static Vec3f toLegacy(Vec3 v) { return new Vec3f(v.x, v.y, v.z); }

    @Override public String toString() { return "Light(" + name + ")"; }
}
