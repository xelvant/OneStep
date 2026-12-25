package core;

import game.ecs.AABB;
import game.ecs.Entity;
import game.ecs.EntityKind;
import game.ecs.LightEntity;
import game.ecs.Scene;
import game.ecs.Vec3f;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Last-five-changes undo buffer. Snapshots include entities, lights and imported-model metadata. */
public final class EditorHistory {
    public static final int MAX_STEPS = 5;

    public static final class EntityData {
        public final int id;
        public final EntityKind kind;
        public final String modelId;
        public final Vec3f position;
        public final Vec3f rotation;
        public final Vec3f scale;
        public final AABB localBounds;
        public final boolean visible;
        public final boolean billboard;
        public final boolean collision;
        public final Entity.UpdateCallback updater;

        EntityData(Entity e) {
            id = e.id;
            kind = e.kind;
            modelId = e.modelId;
            position = e.position.copy();
            rotation = e.rotation.copy();
            scale = e.scale.copy();
            localBounds = new AABB();
            localBounds.set(e.localBounds);
            visible = e.visible;
            billboard = e.billboard;
            collision = e.collision;
            updater = e.updater;
        }

        EntityData(int id, EntityKind kind, String modelId, Vec3f position,
                   Vec3f rotation, Vec3f scale, AABB localBounds, boolean visible,
                   boolean billboard, boolean collision, Entity.UpdateCallback updater) {
            this.id = id;
            this.kind = kind;
            this.modelId = modelId;
            this.position = position;
            this.rotation = rotation;
            this.scale = scale;
            this.localBounds = localBounds;
            this.visible = visible;
            this.billboard = billboard;
            this.collision = collision;
            this.updater = updater;
        }
    }

    public static final class Snapshot {
        public final List<EntityData> entities = new ArrayList<>();
        public final List<LightEntity> lights = new ArrayList<>();
        public final List<ModelManifest.Entry> manifest = new ArrayList<>();
        public final Map<Integer, ModelManifest.Entry> entityEntries = new LinkedHashMap<>();
        public float directionalIntensity = 1f;

        String signature() {
            StringBuilder sb = new StringBuilder();
            for (EntityData e : entities) {
                sb.append('E').append(e.id).append(':').append(e.modelId).append(':')
                        .append(vec(e.position)).append(vec(e.rotation)).append(vec(e.scale))
                        .append(e.visible ? '1' : '0')
                        .append(e.billboard ? 'B' : '-')
                        .append(e.collision ? 'C' : '-').append(';');
            }
            for (LightEntity l : lights) {
                sb.append('L').append(l.type).append(':').append(vec(l.position))
                        .append("C").append(l.colorR).append(',').append(l.colorG).append(',')
                        .append(l.colorB).append("I").append(l.intensity)
                        .append("R").append(l.radius).append(l.enabled ? '1' : '0');
                if (l.isSpot()) sb.append(vec(l.locator)).append(l.locatorRadius);
                sb.append(';');
            }
            for (ModelManifest.Entry e : manifest) sb.append('M').append(e.id).append(';');
            sb.append('S').append(directionalIntensity).append(';');
            return sb.toString();
        }
    }

    private final Deque<Snapshot> undoStack = new ArrayDeque<>();
    private Snapshot pending;

    public void begin(Snapshot before) {
        pending = before;
    }

    /** Records the pending snapshot only when the state actually changed. */
    public void commit(Snapshot after) {
        if (pending == null) return;
        if (!pending.signature().equals(after.signature())) push(pending);
        pending = null;
    }

    public void push(Snapshot snapshot) {
        if (snapshot == null) return;
        undoStack.push(snapshot);
        while (undoStack.size() > MAX_STEPS) undoStack.removeLast();
    }

    public Snapshot undo() {
        return undoStack.poll();
    }

    public int size() { return undoStack.size(); }
    public void clear() { undoStack.clear(); pending = null; }

    public static Snapshot capture(Scene scene, ModelManifest manifest,
                                   Map<Integer, ModelManifest.Entry> entityToEntry,
                                   float directionalIntensity) {
        Snapshot snapshot = new Snapshot();
        snapshot.directionalIntensity = directionalIntensity;
        for (Entity e : scene.getAll()) snapshot.entities.add(new EntityData(e));
        for (LightEntity l : scene.getAllLights()) snapshot.lights.add(l.copy());
        if (manifest != null) {
            for (ModelManifest.Entry e : manifest.entries) snapshot.manifest.add(e.copy());
        }
        if (entityToEntry != null) {
            for (Map.Entry<Integer, ModelManifest.Entry> pair : entityToEntry.entrySet()) {
                snapshot.entityEntries.put(pair.getKey(), pair.getValue().copy());
            }
        }
        return snapshot;
    }

    private static String vec(Vec3f v) {
        return v == null ? "()" : "(" + v.x + "," + v.y + "," + v.z + ")";
    }
}
