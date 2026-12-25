package game.ecs;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * Owns all entities, the hot LIVE list, the point lights, and the occupancy grid.
 *
 * Rendering never reads the grid; it iterates the entity list (optionally limited to
 * nearby chunks). The grid exists only for placement validation and collision.
 */
public final class Scene {
    private final Map<Integer, Entity> byId = new HashMap<>();
    private final List<Entity> all = new ArrayList<>();
    private final List<Entity> live = new ArrayList<>();
    private final List<LightEntity> lights = new ArrayList<>();
    private final List<LightEntity> spotLights = new ArrayList<>();
    /** Chunk coord -> entities overlapping that chunk (may appear in several chunks). */
    private final Map<GridCell, List<Entity>> chunkEntities = new HashMap<>();
    private final Map<Integer, List<GridCell>> entityChunks = new HashMap<>();
    /** Entities too large to enumerate into chunks; always considered nearby. */
    private final List<Entity> largeEntities = new ArrayList<>();

    // Reused by hot visibility queries so rendering does not allocate lookup keys or sets.
    private final GridCell.Key lookupCell = new GridCell.Key();
    private final LinkedHashSet<Entity> visibleSet = new LinkedHashSet<>();
    private final List<Entity> visibleList = new ArrayList<>();

    public final OccupancyGrid grid = new OccupancyGrid();

    public Entity create(EntityKind kind, String modelId, Vec3f position, AABB localBounds) {
        Entity e = new Entity(kind, modelId);
        e.position.set(position);
        e.setLocalBounds(localBounds);
        return e;
    }

    /** Rounds a position to the nearest grid cell (used for small, snap-aligned blocks). */
    public static Vec3f snapToGrid(Vec3f p) {
        return new Vec3f(Math.round(p.x), Math.round(p.y), Math.round(p.z));
    }

    /**
     * Places an entity at a position, optionally snapping to the grid.
     * Small blocks snap; large assets pass {@code false} for free placement.
     */
    public boolean place(Entity e, Vec3f position, boolean snapToGrid) {
        e.position.set(snapToGrid ? snapToGrid(position) : position);
        e.recomputeWorldBounds();
        return add(e);
    }

    /** Returns false if the entity's bounds overlap something already placed. */
    public boolean add(Entity e) {
        if (byId.containsKey(e.id)) return false;
        e.recomputeWorldBounds();
        if (e.collision) {
            if (!grid.canPlace(e)) return false;
            grid.add(e);
        }
        byId.put(e.id, e);
        all.add(e);
        if (e.kind == EntityKind.LIVE) live.add(e);
        addToChunks(e);
        return true;
    }

    public boolean remove(Entity e) {
        grid.remove(e);
        removeFromChunks(e);
        boolean removedId = byId.remove(e.id) != null;
        all.remove(e);
        live.remove(e);
        return removedId;
    }

    /** Switch an entity between hot and cold update lists without touching its mesh or occupancy. */
    public void setKind(Entity e, EntityKind kind) {
        if (e.kind == kind) return;
        if (kind == EntityKind.LIVE) {
            if (!live.contains(e)) live.add(e);
        } else {
            live.remove(e);
        }
        e.kind = kind;
    }

    public void setLive(Entity e, boolean liveNow) {
        setKind(e, liveNow ? EntityKind.LIVE : EntityKind.DEAD);
    }

    /** Only LIVE entities are visited here. DEAD entities cost zero per frame. */
    public void update(float dt) {
        for (int i = 0; i < live.size(); i++) {
            Entity e = live.get(i);
            Vec3f oldPos = e.position.copy();
            Vec3f oldRot = e.rotation.copy();
            Vec3f oldScale = e.scale.copy();

            e.update(dt); // updater callback + world bounds recompute

            boolean same = e.position.distanceSq(oldPos) == 0f
                    && e.rotation.distanceSq(oldRot) == 0f
                    && e.scale.distanceSq(oldScale) == 0f;
            if (!same) {
                if (e.collision) {
                    grid.reclaim(e, oldPos, oldRot, oldScale); // blocked moves are reverted
                }
                updateChunks(e);
            }
        }
    }

    /** Explicit move for DEAD or LIVE entities; validates occupancy atomically. */
    public boolean moveTo(Entity e, Vec3f newPosition) {
        if (e.collision) {
            if (!grid.move(e, newPosition)) return false;
        } else {
            e.position.set(newPosition);
            e.recomputeWorldBounds();
        }
        updateChunks(e);
        return true;
    }

    /** Applies a full transform from an editor gizmo, reverting it if occupancy is blocked. */
    public boolean applyTransform(Entity e, Vec3f position, Vec3f rotation, Vec3f scale) {
        Vec3f oldPos = e.position.copy();
        Vec3f oldRot = e.rotation.copy();
        Vec3f oldScale = e.scale.copy();
        e.position.set(position);
        e.rotation.set(rotation);
        e.scale.set(scale);
        // DEAD entities do not run Entity.update(), so nothing else refreshes the
        // cached world bounds after a gizmo scale/rotate. Recompute before the
        // occupancy test uses them.
        e.recomputeWorldBounds();
        if (e.collision && !grid.reclaim(e, oldPos, oldRot, oldScale)) return false;
        updateChunks(e);
        return true;
    }

    /** Re-claim grid cells after an external transform change. */
    public void refreshOccupancy(Entity e) {
        grid.remove(e);
        e.recomputeWorldBounds();
        if (e.collision) {
            if (!grid.canPlace(e)) {
                System.err.println("[Scene] refreshOccupancy blocked for " + e);
            }
            grid.add(e);
        }
        updateChunks(e);
    }

    public Entity get(int id) {
        return byId.get(id);
    }

    public List<Entity> getAll() {
        return Collections.unmodifiableList(all);
    }

    /** Hot list only; safe to iterate while updating. */
    public List<Entity> getLive() {
        return Collections.unmodifiableList(live);
    }

    /** Point lights only; spotlights are kept in their own list for the shader UBO/SSBO. */
    public List<LightEntity> getLights() {
        return Collections.unmodifiableList(lights);
    }

    public List<LightEntity> getSpotLights() {
        return Collections.unmodifiableList(spotLights);
    }

    /** Point lights followed by spotlights, for editor lists and markers. */
    public List<LightEntity> getAllLights() {
        List<LightEntity> allLights = new ArrayList<>(lights.size() + spotLights.size());
        allLights.addAll(lights);
        allLights.addAll(spotLights);
        return allLights;
    }

    public void addLight(LightEntity light) {
        if (light == null) return;
        light.recomputeSpot();
        (light.isSpot() ? spotLights : lights).add(light);
    }

    public boolean removeLight(LightEntity light) {
        if (light == null) return false;
        return (light.isSpot() ? spotLights : lights).remove(light);
    }

    /**
     * Entities in chunks within a Chebyshev radius of the camera chunk.
     * This is only a visibility optimisation; callers still iterate entities, never cells.
     */
    public List<Entity> getEntitiesNear(Vec3f point, int chunkRadius) {
        List<Entity> out = new ArrayList<>();
        collectEntitiesNear(point, chunkRadius, out);
        return out;
    }

    /**
     * Allocation-free variant for the render loop. {@code out} is cleared and filled
     * with the same de-duplicated result as {@link #getEntitiesNear(Vec3f, int)}.
     */
    public void collectEntitiesNear(Vec3f point, int chunkRadius, List<Entity> out) {
        visibleSet.clear();
        visibleList.clear();
        for (int i = 0; i < largeEntities.size(); i++) addVisible(largeEntities.get(i));
        if (chunkRadius >= 0) {
            int cx = Math.floorDiv((int) Math.floor(point.x), OccupancyGrid.CHUNK_SIZE);
            int cy = Math.floorDiv((int) Math.floor(point.y), OccupancyGrid.CHUNK_SIZE);
            int cz = Math.floorDiv((int) Math.floor(point.z), OccupancyGrid.CHUNK_SIZE);
            for (int dx = -chunkRadius; dx <= chunkRadius; dx++) {
                for (int dy = -chunkRadius; dy <= chunkRadius; dy++) {
                    for (int dz = -chunkRadius; dz <= chunkRadius; dz++) {
                        List<Entity> bucket = chunkEntities.get(
                                lookupCell.set(cx + dx, cy + dy, cz + dz));
                        if (bucket == null) continue;
                        for (int i = 0; i < bucket.size(); i++) addVisible(bucket.get(i));
                    }
                }
            }
        }
        out.clear();
        out.addAll(visibleList);
    }

    private void addVisible(Entity e) {
        if (visibleSet.add(e)) visibleList.add(e);
    }

    public int size() {
        return all.size();
    }

    public int chunkCount() {
        return chunkEntities.size();
    }

    public void clear() {
        grid.clear();
        byId.clear();
        all.clear();
        live.clear();
        lights.clear();
        spotLights.clear();
        chunkEntities.clear();
        entityChunks.clear();
        largeEntities.clear();
    }

    // ------------------------------------------------------------- chunk helpers

    private void addToChunks(Entity e) {
        List<GridCell> range = OccupancyGrid.chunkRange(e.worldBounds);
        if (range == null) {
            largeEntities.add(e);
            entityChunks.put(e.id, Collections.emptyList());
            return;
        }
        List<GridCell> refs = new ArrayList<>(range);
        entityChunks.put(e.id, refs);
        for (GridCell cc : refs) {
            chunkEntities.computeIfAbsent(cc, k -> new ArrayList<>()).add(e);
        }
    }

    private void removeFromChunks(Entity e) {
        largeEntities.remove(e);
        List<GridCell> refs = entityChunks.remove(e.id);
        if (refs == null) return;
        for (GridCell cc : refs) {
            List<Entity> bucket = chunkEntities.get(cc);
            if (bucket == null) continue;
            bucket.remove(e);
            if (bucket.isEmpty()) chunkEntities.remove(cc);
        }
    }

    private void updateChunks(Entity e) {
        removeFromChunks(e);
        addToChunks(e);
    }

}
