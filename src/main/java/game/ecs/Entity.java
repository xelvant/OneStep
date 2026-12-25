package game.ecs;

import java.util.ArrayList;
import java.util.List;

/** A renderable thing in the world. The grid stores references to these, never block types. */
public final class Entity {
    private static int NEXT_ID = 1;

    public final int id;
    public EntityKind kind;
    public final Vec3f position = new Vec3f();
    public final Vec3f rotation = new Vec3f(); // Euler radians
    public final Vec3f scale = new Vec3f(1f, 1f, 1f);

    /** Model/asset identifier; resolved by the renderer to a mesh + material. */
    public String modelId;
    public boolean visible = true;
    /** Render this entity as a camera-facing billboard. Persisted in the model manifest. */
    public boolean billboard;
    /** Whether this entity participates in editor placement occupancy and snap validation. */
    public boolean collision = true;

    /** Local-space bounds of the model this entity uses. */
    public final AABB localBounds = new AABB();
    /** Cached world-space bounds, recomputed on change (and every update for LIVE entities). */
    public final AABB worldBounds = new AABB();

    /** Chunk coordinates currently claimed in the occupancy grid. Managed by OccupancyGrid. */
    public final List<GridCell> occupiedChunks = new ArrayList<>();

    /** Optional per-entity behavior; only invoked for LIVE entities. */
    public UpdateCallback updater;

    public Entity(EntityKind kind, String modelId) {
        this.id = NEXT_ID++;
        this.kind = kind;
        this.modelId = modelId;
    }

    /** Recreates an entity with a previously used id (editor undo/history restore). */
    public static Entity restore(int id, EntityKind kind, String modelId) {
        NEXT_ID = Math.max(NEXT_ID, id + 1);
        return new Entity(id, kind, modelId);
    }

    private Entity(int id, EntityKind kind, String modelId) {
        this.id = id;
        this.kind = kind;
        this.modelId = modelId;
    }

    public void setLocalBounds(AABB bounds) {
        localBounds.set(bounds);
        recomputeWorldBounds();
    }

    public AABB recomputeWorldBounds() {
        worldBounds.set(localBounds.transformed(position, rotation, scale));
        return worldBounds;
    }

    public void markChanged() {
        recomputeWorldBounds();
    }

    /** Called by Scene only for LIVE entities. */
    public void update(float dt) {
        if (kind == EntityKind.LIVE && updater != null) {
            updater.update(this, dt);
        }
        recomputeWorldBounds();
    }

    public boolean isLive() {
        return kind == EntityKind.LIVE;
    }

    /** Switch kinds through Scene.setLive() so its hot update list stays in sync. */

    @FunctionalInterface
    public interface UpdateCallback {
        void update(Entity entity, float dt);
    }

    @Override
    public String toString() {
        return "Entity#" + id + "[" + kind + ", model=" + modelId + ", pos=" + position + "]";
    }
}
