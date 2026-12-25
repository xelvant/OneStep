package onestep.gfx;

import core.Json;
import game.ecs.AABB;
import game.ecs.EntityKind;
import game.ecs.LightEntity;
import game.ecs.Vec3f;
import onestep.internal.gfx3d.Draw3DQueue;
import onestep.math.Aabb;
import onestep.math.Color;
import onestep.math.Ray;
import onestep.math.Vec3;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Predicate;

/**
 * Public scene API. A scene created with {@link #create()} is empty: no editor blocks,
 * no starter lights, no water plane and no UI. The legacy renderer scene remains the
 * backing store so imported assets keep working.
 */
public final class Scene {
    private static Scene active = new Scene(new game.ecs.Scene(), "scratch_scene");

    private final game.ecs.Scene backend;
    private final String name;
    private final List<Entity> entities = new ArrayList<>(64);
    private final List<Light> lights = new ArrayList<>(16);
    private final List<Particles> particles = new ArrayList<>(8);
    private final List<Decal> decals = new ArrayList<>(16);
    private final List<Trail> trails = new ArrayList<>(8);
    private final List<Beam> beams = new ArrayList<>(8);
    private final List<Lightning> bolts = new ArrayList<>(4);
    private final List<onestep.sprite.Sprite> sprites = new ArrayList<>(16);
    private final List<onestep.sprite.Decal> legacyDecals = new ArrayList<>(16);
    private final SceneQuery queryResult = new SceneQuery();
    private float elapsed;

    private Scene(game.ecs.Scene backend, String name) {
        this.backend = Objects.requireNonNull(backend, "backend");
        this.name = name == null || name.isBlank() ? "scratch_scene" : name;
    }

    public static Scene current() { return active; }
    public static void setActive(Scene scene) { active = Objects.requireNonNull(scene, "scene"); }

    /** Binds the public view to the renderer's live scene. Library use only. */
    public static Scene bind(game.ecs.Scene backend, String name) {
        Scene next = new Scene(backend, name);
        if (active != null && active != next) active.adoptInto(next);
        active = next;
        return active;
    }

    /** Rehomes code-authored content created before the renderer supplied its live backend. */
    private void adoptInto(Scene target) {
        for (Light light : lights) light.attach(target);
        target.lights.addAll(lights);
        lights.clear();
        for (Entity entity : entities) {
            target.entities.add(entity);
            entity.scene(target);
        }
        entities.clear();
        target.particles.addAll(particles);
        particles.clear();
        target.decals.addAll(decals);
        decals.clear();
        target.trails.addAll(trails);
        trails.clear();
        target.beams.addAll(beams);
        beams.clear();
        target.bolts.addAll(bolts);
        bolts.clear();
        target.sprites.addAll(sprites);
        sprites.clear();
        target.legacyDecals.addAll(legacyDecals);
        legacyDecals.clear();
    }
    public static Scene create() { return new Scene(new game.ecs.Scene(), "scratch_scene"); }
    public static Scene create(String name) { return new Scene(new game.ecs.Scene(), name); }

    public String name() { return name; }
    public game.ecs.Scene backend() { return backend; }

    public Scene clear() {
        for (Light light : lights) light.detach(this);
        backend.clear();
        for (Entity e : entities) e.scene(null);
        entities.clear();
        lights.clear();
        particles.clear();
        decals.clear();
        trails.clear();
        beams.clear();
        bolts.clear();
        sprites.clear();
        legacyDecals.clear();
        elapsed = 0f;
        return this;
    }

    public int entityCount() { return backend.size() + entities.size(); }
    public int lightCount() { return backend.getAllLights().size() + lights.size(); }
    public List<Entity> entities() { return entities; }
    public List<Particles> particles() { return particles; }
    public float elapsed() { return elapsed; }

    // ------------------------------------------------------------------ adding

    public Scene add(Entity entity) {
        if (entity == null || entity.destroyed() || entities.contains(entity)) return this;
        entities.add(entity);
        entity.scene(this);
        return this;
    }

    public Scene add(Model model) {
        if (model == null) return this;
        Entity e = Entity.create(model.name()).model(model);
        return add(e);
    }

    public Scene add(Light light) {
        if (light == null || lights.contains(light)) return this;
        light.attach(this);
        lights.add(light);
        return this;
    }

    public Scene add(Particles system) {
        if (system == null || particles.contains(system)) return this;
        particles.add(system);
        return this;
    }

    public Scene add(Decal decal) {
        if (decal == null || decals.contains(decal)) return this;
        decals.add(decal);
        return this;
    }

    public Scene add(Trail trail) {
        if (trail != null && !trails.contains(trail)) trails.add(trail);
        return this;
    }
    public Scene add(Beam beam) {
        if (beam != null && !beams.contains(beam)) beams.add(beam);
        return this;
    }
    public Scene add(Lightning bolt) {
        if (bolt != null && !bolts.contains(bolt)) bolts.add(bolt);
        return this;
    }
    public Scene add(onestep.sprite.Sprite sprite) {
        if (sprite != null && !sprites.contains(sprite)) sprites.add(sprite);
        return this;
    }
    public Scene add(onestep.sprite.Decal decal) {
        if (decal != null && !legacyDecals.contains(decal)) legacyDecals.add(decal);
        return this;
    }

    public Scene remove(Object value) {
        if (value instanceof Entity e) return remove(e);
        if (value instanceof Light l) return remove(l);
        if (value instanceof Particles p) return remove(p);
        if (value instanceof Decal d) return remove(d);
        if (value instanceof Trail t) return remove(t);
        if (value instanceof Beam b) return remove(b);
        if (value instanceof Lightning l) return remove(l);
        if (value instanceof onestep.sprite.Sprite s) { sprites.remove(s); return this; }
        if (value instanceof onestep.sprite.Decal d) { legacyDecals.remove(d); return this; }
        return this;
    }
    public Scene remove(Entity entity) {
        if (entity == null) return this;
        if (!entity.destroyed()) entity.destroy();
        else removeEntityInternal(entity);
        return this;
    }
    private void removeEntityInternal(Entity entity) {
        entities.remove(entity);
        entity.scene(null);
    }
    public Scene remove(Light light) {
        if (light == null) return this;
        lights.remove(light);
        light.detach(this);
        return this;
    }
    public Scene remove(Particles system) { if (system != null) particles.remove(system); return this; }
    public Scene remove(Decal decal) { if (decal != null) decals.remove(decal); return this; }
    public Scene remove(Trail trail) { if (trail != null) trails.remove(trail); return this; }
    public Scene remove(Beam beam) { if (beam != null) beams.remove(beam); return this; }
    public Scene remove(Lightning bolt) { if (bolt != null) bolts.remove(bolt); return this; }

    public boolean contains(Entity entity) { return entity != null && entities.contains(entity); }

    // ------------------------------------------------------------------ queries

    public Entity find(String name) {
        if (name == null) return null;
        for (Entity e : entities) if (name.equals(e.name())) return e;
        return null;
    }
    public List<Entity> findByTag(String tag) {
        List<Entity> result = new ArrayList<>();
        for (Entity e : entities) if (Objects.equals(tag, e.tag())) result.add(e);
        return result;
    }
    public List<Entity> query(Predicate<Entity> predicate) {
        List<Entity> result = new ArrayList<>();
        if (predicate == null) return result;
        for (Entity e : entities) if (predicate.test(e)) result.add(e);
        return result;
    }

    /** AABB-based picking over mesh entities. Reuses one result object; copy it if retaining. */
    public SceneQuery raycast(Ray ray, float maxDist) {
        queryResult.reset();
        if (ray == null || maxDist <= 0f) return queryResult;
        float best = maxDist;
        for (Entity e : entities) {
            if (!e.visible() || e.destroyed()) continue;
            Mesh mesh = e.mesh();
            if (mesh == null) continue;
            worldBounds(mesh.bounds(), e.transform(), scratchBounds);
            if (!ray.hitAabb(scratchBounds, hitT)) continue;
            float t = ray.hitT;
            if (t < 0f || t > best) continue;
            best = t;
            queryResult.entity = e;
            queryResult.distance = t;
            ray.at(t, queryResult.point);
            queryResult.normal.set(0f, 1f, 0f);
        }
        return queryResult;
    }

    public List<Entity> overlapAabb(Aabb box) {
        List<Entity> result = new ArrayList<>();
        if (box == null) return result;
        for (Entity e : entities) {
            Mesh mesh = e.mesh();
            if (mesh == null) continue;
            worldBounds(mesh.bounds(), e.transform(), scratchBounds);
            if (scratchBounds.intersects(box)) result.add(e);
        }
        return result;
    }

    private final Aabb scratchBounds = new Aabb();
    private final float[] hitT = new float[2];
    private final Vec3 corner = new Vec3();

    private void worldBounds(Aabb local, Transform transform, Aabb out) {
        out.set(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY,
                Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY);
        for (int i = 0; i < 8; i++) {
            corner.set((i & 1) == 0 ? local.minX : local.maxX,
                    (i & 2) == 0 ? local.minY : local.maxY,
                    (i & 4) == 0 ? local.minZ : local.maxZ);
            transform.transformPoint(corner, corner);
            out.minX = Math.min(out.minX, corner.x);
            out.minY = Math.min(out.minY, corner.y);
            out.minZ = Math.min(out.minZ, corner.z);
            out.maxX = Math.max(out.maxX, corner.x);
            out.maxY = Math.max(out.maxY, corner.y);
            out.maxZ = Math.max(out.maxZ, corner.z);
        }
    }

    // ------------------------------------------------------------------ lifecycle

    /** Advances scene simulation. Called once per frame by {@link onestep.core.Game}. */
    public void update(float dt) {
        elapsed += dt;
        for (int i = entities.size() - 1; i >= 0; i--) {
            Entity e = entities.get(i);
            if (e.destroyed()) { removeEntityInternal(e); continue; }
            e.update(dt);
        }
        for (int i = lights.size() - 1; i >= 0; i--) lights.get(i).update(dt, elapsed);
        for (int i = particles.size() - 1; i >= 0; i--) particles.get(i).update(dt);
        for (int i = decals.size() - 1; i >= 0; i--) {
            decals.get(i).update(dt);
            if (decals.get(i).expired()) decals.remove(i);
        }
        for (int i = trails.size() - 1; i >= 0; i--) trails.get(i).update(dt);
        for (int i = beams.size() - 1; i >= 0; i--) {
            beams.get(i).update(dt);
            if (beams.get(i).expired()) beams.remove(i);
        }
        for (int i = bolts.size() - 1; i >= 0; i--) {
            bolts.get(i).update(dt);
            if (bolts.get(i).expired()) bolts.remove(i);
        }
        Weather.update(dt, null);
        Effects.update(dt, onestep.core.Time.frameMsAvg());
    }

    public void fixedUpdate(float dt) {
        for (Entity e : entities) e.fixedUpdate(dt);
    }

    /** Queues visible scene contents into the shared HDR batch. No file IO or GPU work. */
    public void draw() {
        int layer = Draw3DQueue.active().layer();
        int blend = Draw3DQueue.active().blend();
        boolean depth = Draw3DQueue.active().depthTest();
        int cull = Draw3DQueue.active().cull();
        boolean unlit = Draw3DQueue.active().unlit();
        for (Entity e : entities) {
            if (!e.visible() || e.destroyed()) continue;
            Draw3D.setLayer(e.layer());
            if (e.modelInstance() != null) e.modelInstance().draw();
            else if (e.mesh() != null) Draw3D.mesh(e.mesh(), e.material(), e.transform());
        }
        Draw3D.setLayer(layer);
        for (Particles p : particles) if (p.playing()) p.draw(null);
        for (Decal d : decals) d.draw();
        for (Trail t : trails) t.draw();
        for (Beam b : beams) b.draw();
        for (Lightning l : bolts) l.draw();
        Draw3D.setBlend(blend);
        Draw3D.setDepthTest(depth);
        Draw3D.setCull(cull);
        Draw3D.setUnlit(unlit);
    }

    // --------------------------------------------------------- legacy box/light API

    /** Adds a unit cube mesh at the given centre. Returns the entity id for move/remove. */
    public int addBox(Vec3 center, Vec3 size) {
        game.ecs.Entity e = backend.create(EntityKind.DEAD, "block", new Vec3f(),
                new AABB(0f, 0f, 0f, 1f, 1f, 1f));
        e.collision = false;
        e.scale.set(size.x, size.y, size.z);
        e.recomputeWorldBounds();
        return backend.place(e, toLegacy(center), false) ? e.id : -1;
    }
    public int addBox(Vec3 center) { return addBox(center, new Vec3(1f, 1f, 1f)); }
    public Scene move(int entityId, Vec3 position) {
        game.ecs.Entity e = backend.get(entityId);
        if (e != null) backend.moveTo(e, toLegacy(position));
        return this;
    }
    /** Removes a legacy box id. */
    public Scene remove(int entityId) {
        game.ecs.Entity e = backend.get(entityId);
        if (e != null) backend.remove(e);
        return this;
    }

    public Scene pointLight(Vec3 position, Color color, float radius, float intensity) {
        backend.addLight(new LightEntity(toLegacy(position), color.r, color.g, color.b, radius, intensity));
        enablePointLights();
        return this;
    }
    public Scene pointLight(Vec3 position, Color color) { return pointLight(position, color, 12f, 8f); }
    public Scene spotLight(Vec3 position, Vec3 target, Color color, float radius, float intensity) {
        LightEntity light = LightEntity.spot(toLegacy(position), color.r, color.g, color.b, radius, intensity);
        light.locator.set(toLegacy(target));
        light.recomputeSpot();
        backend.addLight(light);
        enableSpotLights();
        return this;
    }
    public Scene sun(Color color, float intensity) {
        core.Renderer renderer = core.Renderer.current();
        if (renderer != null) {
            renderer.setSun(color.r, color.g, color.b, intensity, null);
            renderer.settings().directionalLight = true;
        }
        return this;
    }
    public Scene sun(Color color, float intensity, Vec3 direction) {
        core.Renderer renderer = core.Renderer.current();
        if (renderer != null) {
            renderer.setSun(color.r, color.g, color.b, intensity, direction);
            renderer.settings().directionalLight = true;
        }
        return this;
    }
    private static void enablePointLights() {
        core.Renderer renderer = core.Renderer.current();
        if (renderer != null) renderer.settings().pointLights = true;
    }
    private static void enableSpotLights() {
        core.Renderer renderer = core.Renderer.current();
        if (renderer != null) renderer.settings().spotLights = true;
    }

    /** Loads an explicit scene file. A blank scene never implies implicit demo content. */
    public Scene load(String path) {
        if (path == null || path.isBlank()) return clear();
        try {
            Path file = Path.of(path);
            if (!Files.isRegularFile(file)) return clear();
            Map<String, Object> json = Json.parseObject(Files.readString(file));
            clear();
            Object sun = json.get("sun");
            if (sun instanceof Map<?, ?> s) {
                Color color = color(s.get("color"), Color.WHITE);
                float intensity = number(s.get("intensity"), 1f);
                Vec3 direction = vec(s.get("direction"), new Vec3(0.38f, 0.86f, 0.34f));
                this.sun(color, intensity, direction);
            }
            for (Object o : array(json.get("boxes"))) {
                if (o instanceof Map<?, ?> box)
                    addBox(vec(box.get("position"), new Vec3()), vec(box.get("size"), new Vec3(1, 1, 1)));
            }
            for (Object o : array(json.get("pointLights"))) {
                if (o instanceof Map<?, ?> light)
                    pointLight(vec(light.get("position"), new Vec3()), color(light.get("color"), Color.WHITE),
                            number(light.get("radius"), 12f), number(light.get("intensity"), 8f));
            }
            for (Object o : array(json.get("spotLights"))) {
                if (o instanceof Map<?, ?> light)
                    spotLight(vec(light.get("position"), new Vec3()), vec(light.get("target"), new Vec3()),
                            color(light.get("color"), Color.WHITE),
                            number(light.get("radius"), 20f), number(light.get("intensity"), 12f));
            }
            for (Object o : array(json.get("entities"))) {
                if (o instanceof Map<?, ?> data) add(Entity.fromData((Map<String, Object>) data));
            }
            if (json.get("camera") instanceof Map<?, ?> data) {
                Camera.current().readState((Map<String, Object>) data);
            }
        } catch (IOException | RuntimeException e) {
            throw new IllegalStateException("Failed to load scene " + path, e);
        }
        return this;
    }

    /** Saves boxes, lights and public entities in the simple scene JSON format understood by load(). */
    public Scene save(String path) {
        Map<String, Object> root = new LinkedHashMap<>();
        core.Renderer renderer = core.Renderer.current();
        if (renderer != null) {
            Map<String, Object> sun = new LinkedHashMap<>();
            sun.put("color", new double[]{renderer.sunColor().r, renderer.sunColor().g, renderer.sunColor().b});
            sun.put("intensity", renderer.sunIntensity());
            sun.put("direction", new double[]{renderer.sunDirection().x, renderer.sunDirection().y, renderer.sunDirection().z});
            root.put("sun", sun);
        }
        List<Object> boxes = new ArrayList<>();
        for (game.ecs.Entity e : backend.getAll()) {
            Map<String, Object> box = new LinkedHashMap<>();
            box.put("size", new double[]{e.worldBounds.maxX - e.worldBounds.minX,
                    e.worldBounds.maxY - e.worldBounds.minY, e.worldBounds.maxZ - e.worldBounds.minZ});
            box.put("position", new double[]{e.position.x, e.position.y, e.position.z});
            boxes.add(box);
        }
        root.put("boxes", boxes);
        List<Object> points = new ArrayList<>(), spots = new ArrayList<>();
        for (LightEntity l : backend.getAllLights()) {
            Map<String, Object> light = new LinkedHashMap<>();
            light.put("position", new double[]{l.position.x, l.position.y, l.position.z});
            light.put("color", new double[]{l.colorR, l.colorG, l.colorB});
            light.put("radius", l.radius);
            light.put("intensity", l.intensity);
            if (l.isSpot()) {
                light.put("target", new double[]{l.locator.x, l.locator.y, l.locator.z});
                spots.add(light);
            } else points.add(light);
        }
        root.put("pointLights", points);
        root.put("spotLights", spots);
        List<Object> entityData = new ArrayList<>();
        for (Entity e : entities) entityData.add(e.toData());
        root.put("entities", entityData);
        Map<String, Object> cameraState = new LinkedHashMap<>();
        Camera.current().writeState(cameraState);
        root.put("camera", cameraState);
        try {
            Files.writeString(Path.of(path), Json.stringify(root));
        } catch (IOException e) {
            throw new IllegalStateException("Failed to save scene " + path, e);
        }
        return this;
    }

    private static Vec3f toLegacy(Vec3 v) { return new Vec3f(v.x, v.y, v.z); }
    private static List<Object> array(Object value) {
        return value instanceof List<?> list ? (List<Object>) list : List.of();
    }
    private static float number(Object value, float fallback) { return value instanceof Number n ? n.floatValue() : fallback; }
    private static Vec3 vec(Object value, Vec3 fallback) {
        if (!(value instanceof List<?> list) || list.size() < 3) return fallback;
        return new Vec3(number(list.get(0), 0f), number(list.get(1), 0f), number(list.get(2), 0f));
    }
    private static Color color(Object value, Color fallback) {
        if (!(value instanceof List<?> list) || list.size() < 3) return fallback;
        return Color.rgb(number(list.get(0), 1f), number(list.get(1), 1f), number(list.get(2), 1f));
    }
}
