package onestep.gfx;

import onestep.math.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** A named scene-graph object with components and lifecycle callbacks. */
public final class Entity {
    public interface UpdateCallback { void update(Entity entity, float dt); }
    public interface FixedCallback { void fixed(Entity entity, float dt); }
    public interface CollisionCallback { void collision(Entity entity, Entity other); }
    public interface DestroyCallback { void destroy(Entity entity); }

    private static long nextId = 1;

    private final long id = nextId++;
    private String name;
    private String tag = "";
    private String prefab = "";
    private int layer;
    private boolean visible = true, enabled = true, destroyed;
    private float life = Float.POSITIVE_INFINITY;

    private final Transform transform = new Transform();
    private final List<Entity> children = new ArrayList<>(4);
    private final List<Component> components = new ArrayList<>(4);
    private final List<UpdateCallback> updateCallbacks = new ArrayList<>(2);
    private final List<FixedCallback> fixedCallbacks = new ArrayList<>(2);
    private final List<CollisionCallback> collisionCallbacks = new ArrayList<>(2);
    private final List<DestroyCallback> destroyCallbacks = new ArrayList<>(2);

    private final Vec3 velocity = new Vec3();
    private Mesh mesh;
    private Material material;
    private Model model;
    private ModelInstance modelInstance;

    private Scene scene;

    private Entity(String name) { this.name = name == null || name.isBlank() ? "entity" : name; transform.owner(this); }

    public static Entity create() { return create("entity"); }
    public static Entity create(String name) {
        Entity e = new Entity(name);
        Scene active = Scene.current();
        if (active != null) active.add(e);
        return e;
    }

    public long id() { return id; }
    public String name() { return name; }
    public Entity name(String value) { name = value == null ? "entity" : value; return this; }
    public String tag() { return tag; }
    public Entity tag(String value) { tag = value == null ? "" : value; return this; }
    public String prefab() { return prefab; }
    Entity prefab(String value) { prefab = value == null ? "" : value; return this; }
    public int layer() { return layer; }
    public Entity layer(int value) { layer = value; return this; }
    public boolean visible() { return visible; }
    public Entity visible(boolean value) { visible = value; return this; }
    public boolean enabled() { return enabled; }
    public Entity enabled(boolean value) { enabled = value; return this; }
    public boolean destroyed() { return destroyed; }
    public float life() { return life; }
    public Entity lifetime(float seconds) { life = seconds; return this; }

    public Transform transform() { return transform; }
    public Vec3 position() { return transform.position(); }
    public Vec3 velocity() { return velocity; }
    public List<Entity> children() { return children; }
    public List<Component> components() { return components; }
    public Scene scene() { return scene; }
    void scene(Scene value) { scene = value; }

    public Entity parent(Entity value) {
        if (value == null) {
            transform.parent(null);
            if (scene != null && !scene.contains(this)) scene.add(this);
            return this;
        }
        transform.parent(value.transform());
        children.remove(value);
        if (!value.children.contains(this)) value.children.add(this);
        if (scene != null) scene.add(value);
        return this;
    }
    public Entity parent() { Transform p = transform.parent(); return p == null ? null : (Entity) p.owner(); }
    public Entity child(Entity value) {
        if (value != null) value.parent(this);
        return this;
    }
    public Entity child(String name) {
        for (Entity e : children) if (e.name.equals(name)) return e;
        return null;
    }

    public <T extends Component> Entity add(T component) {
        Objects.requireNonNull(component, "component");
        for (int i = 0; i < components.size(); i++) {
            if (components.get(i).getClass() == component.getClass()) {
                components.set(i, component);
                component.onAttach(this);
                return this;
            }
        }
        components.add(component);
        component.onAttach(this);
        return this;
    }

    @SuppressWarnings("unchecked")
    public <T extends Component> T get(Class<T> type) {
        for (Component c : components) if (type.isInstance(c)) return (T) c;
        return null;
    }
    public <T extends Component> boolean has(Class<T> type) { return get(type) != null; }
    public <T extends Component> Entity remove(Class<T> type) {
        for (int i = components.size() - 1; i >= 0; i--) {
            if (type.isInstance(components.get(i))) {
                components.get(i).onDetach(this);
                components.remove(i);
            }
        }
        return this;
    }

    public Entity onUpdate(UpdateCallback cb) { if (cb != null) updateCallbacks.add(cb); return this; }
    public Entity onFixedUpdate(FixedCallback cb) { if (cb != null) fixedCallbacks.add(cb); return this; }
    public Entity onCollision(CollisionCallback cb) { if (cb != null) collisionCallbacks.add(cb); return this; }
    public Entity onDestroy(DestroyCallback cb) { if (cb != null) destroyCallbacks.add(cb); return this; }

    public Entity mesh(Mesh value) { mesh = value; return this; }
    public Mesh mesh() { return mesh; }
    public Entity material(Material value) { material = value; return this; }
    public Material material() { return material; }
    public Entity model(Model value) { model = value; modelInstance = value == null ? null : value.instance(); return this; }
    public Model model() { return model; }
    public ModelInstance modelInstance() { return modelInstance; }

    /** Called by the scene once per frame; callbacks and lifetime are processed in insertion order. */
    public void update(float dt) {
        if (!enabled || destroyed) return;
        for (int i = 0; i < components.size(); i++) components.get(i).update(this, dt);
        for (int i = 0; i < updateCallbacks.size(); i++) updateCallbacks.get(i).update(this, dt);
        for (int i = 0; i < children.size(); i++) children.get(i).update(dt);
        if (life != Float.POSITIVE_INFINITY) {
            life -= dt;
            if (life <= 0f) destroy();
        }
    }

    public void fixedUpdate(float dt) {
        if (!enabled || destroyed) return;
        for (int i = 0; i < components.size(); i++) components.get(i).fixedUpdate(this, dt);
        for (int i = 0; i < fixedCallbacks.size(); i++) fixedCallbacks.get(i).fixed(this, dt);
        for (int i = 0; i < children.size(); i++) children.get(i).fixedUpdate(dt);
    }

    public void collision(Entity other) {
        if (!enabled || destroyed) return;
        for (int i = 0; i < collisionCallbacks.size(); i++) collisionCallbacks.get(i).collision(this, other);
    }

    /** Removes this entity from its scene and detaches all components exactly once. */
    public Entity destroy() {
        if (destroyed) return this;
        destroyed = true;
        for (int i = 0; i < destroyCallbacks.size(); i++) destroyCallbacks.get(i).destroy(this);
        for (int i = 0; i < components.size(); i++) components.get(i).onDetach(this);
        components.clear();
        if (scene != null) scene.remove(this);
        for (Entity child : new ArrayList<>(children)) child.destroy();
        children.clear();
        transform.parent(null);
        return this;
    }

    /** Stable unique identifier for debug and serialization use. */
    public String uid() { return Long.toUnsignedString(id); }

    @Override public String toString() { return "Entity(" + name + ")"; }

    /** Serialization helper used by Scene.save; no public JSON dependency. */
    public java.util.Map<String, Object> toData() {
        java.util.Map<String, Object> data = new java.util.LinkedHashMap<>();
        data.put("name", name);
        data.put("tag", tag);
        data.put("layer", layer);
        data.put("visible", visible);
        data.put("enabled", enabled);
        data.put("prefab", prefab);
        onestep.math.Vec3 p = transform.position();
        data.put("position", new double[]{p.x, p.y, p.z});
        onestep.math.Quat r = transform.rotation();
        data.put("rotation", new double[]{r.x, r.y, r.z, r.w});
        onestep.math.Vec3 s = transform.scale();
        data.put("scale", new double[]{s.x, s.y, s.z});
        Entity parent = parent();
        data.put("parent", parent == null ? null : parent.uid());
        if (material != null) data.put("material", material.name());
        return data;
    }

    public static Entity fromData(java.util.Map<String, Object> data) {
        Entity e = create(text(data.get("name"), "entity"));
        e.tag = text(data.get("tag"), "");
        e.prefab = text(data.get("prefab"), "");
        e.layer = (int) number(data.get("layer"), 0);
        e.visible = bool(data.get("visible"), true);
        e.enabled = bool(data.get("enabled"), true);
        double[] p = doubles(data.get("position"), new double[3]);
        double[] r = doubles(data.get("rotation"), new double[]{0, 0, 0, 1});
        double[] s = doubles(data.get("scale"), new double[]{1, 1, 1});
        e.transform.position((float) p[0], (float) p[1], (float) p[2]);
        e.transform.rotation(new onestep.math.Quat((float) r[0], (float) r[1], (float) r[2], (float) r[3]));
        e.transform.scale((float) s[0], (float) s[1], (float) s[2]);
        return e;
    }

    private static String text(Object v, String fallback) { return v instanceof String s ? s : fallback; }
    private static float number(Object v, float fallback) { return v instanceof Number n ? n.floatValue() : fallback; }
    private static boolean bool(Object v, boolean fallback) { return v instanceof Boolean b ? b : fallback; }
    private static double[] doubles(Object v, double[] fallback) {
        if (!(v instanceof java.util.List<?> l)) return fallback;
        double[] out = new double[fallback.length];
        for (int i = 0; i < out.length && i < l.size(); i++) out[i] = ((Number) l.get(i)).doubleValue();
        return out;
    }
}
