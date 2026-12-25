package game.ecs;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Sparse chunked occupancy grid. Chunks hold Entity references, never block types.
 * The grid is only for placement validation and collision queries; rendering never reads it.
 *
 * <p>Entities are indexed by the chunks their AABB touches, and collision is an
 * AABB-overlap test against nearby entities. Huge assets (thousands of chunks)
 * are kept in a separate global set instead of expanding an unbounded list of
 * cells, which used to exhaust the heap on models with very large bounds.</p>
 */
public final class OccupancyGrid {
    public static final int CHUNK_SIZE = 16;
    /** Above this many chunks an entity is treated as spatially global. */
    public static final long MAX_CHUNKS_PER_ENTITY = 4096;

    private final Map<GridCell, Set<Entity>> chunks = new HashMap<>();
    private final Set<Entity> allEntities = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<Entity> largeEntities = Collections.newSetFromMap(new IdentityHashMap<>());

    private static GridCell chunkCoord(GridCell cell) {
        return GridCell.of(Math.floorDiv(cell.x, CHUNK_SIZE),
                           Math.floorDiv(cell.y, CHUNK_SIZE),
                           Math.floorDiv(cell.z, CHUNK_SIZE));
    }

    /**
     * Chunk coordinates overlapped by bounds, or {@code null} when the entity is
     * too large to enumerate safely.
     */
    public static List<GridCell> chunkRange(AABB bounds) {
        if (bounds.isEmpty()) return Collections.emptyList();
        GridCell min = chunkCoord(bounds.minCell());
        GridCell max = chunkCoord(bounds.maxCell());
        long sx = (long) max.x - min.x + 1;
        long sy = (long) max.y - min.y + 1;
        long sz = (long) max.z - min.z + 1;
        long count = sx * sy * sz;
        if (count > MAX_CHUNKS_PER_ENTITY) return null;

        List<GridCell> out = new ArrayList<>((int) count);
        for (int x = min.x; x <= max.x; x++) {
            for (int y = min.y; y <= max.y; y++) {
                for (int z = min.z; z <= max.z; z++) {
                    out.add(GridCell.of(x, y, z));
                }
            }
        }
        return out;
    }

    /** Strict AABB overlap: boxes that merely touch on a boundary do not share a cell. */
    private static boolean overlaps(AABB a, AABB b) {
        if (a.isEmpty() || b.isEmpty()) return false;
        return a.minX < b.maxX && a.maxX > b.minX
            && a.minY < b.maxY && a.maxY > b.minY
            && a.minZ < b.maxZ && a.maxZ > b.minZ;
    }

    private static boolean containsCell(AABB bounds, GridCell cell) {
        return overlaps(bounds, new AABB(cell.x, cell.y, cell.z,
                cell.x + 1f, cell.y + 1f, cell.z + 1f));
    }

    private Set<Entity> candidates(AABB bounds) {
        Set<Entity> out = Collections.newSetFromMap(new IdentityHashMap<>());
        List<GridCell> range = chunkRange(bounds);
        if (range == null) {
            // A global entity may overlap anything, so test against every entity.
            out.addAll(allEntities);
        } else {
            out.addAll(largeEntities);
            for (GridCell cc : range) {
                Set<Entity> bucket = chunks.get(cc);
                if (bucket != null) out.addAll(bucket);
            }
        }
        return out;
    }

    /** True when no other entity overlaps this one. */
    public boolean canPlace(Entity e) {
        return canPlace(e, null);
    }

    /** As canPlace, but the supplied entity's own cells are treated as free (used when moving). */
    public boolean canPlaceIgnoringSelf(Entity e) {
        return canPlace(e, e);
    }

    private boolean canPlace(Entity e, Entity ignore) {
        if (!e.collision) return true; // non-colliding entities do not consume occupancy
        if (e.worldBounds.isEmpty()) return false;
        for (Entity other : candidates(e.worldBounds)) {
            if (!other.collision || other == ignore || other == e) continue;
            if (overlaps(e.worldBounds, other.worldBounds)) return false;
        }
        return true;
    }

    /** Claims the entity's chunk references. Caller must check canPlace() first. */
    public void add(Entity e) {
        e.recomputeWorldBounds();
        allEntities.add(e);
        e.occupiedChunks.clear();

        List<GridCell> range = chunkRange(e.worldBounds);
        if (range == null) {
            largeEntities.add(e);
            return;
        }
        largeEntities.remove(e);
        for (GridCell cc : range) {
            chunks.computeIfAbsent(cc, k -> Collections.newSetFromMap(new IdentityHashMap<>())).add(e);
            e.occupiedChunks.add(cc);
        }
    }

    /** Releases every chunk reference currently attributed to this entity. */
    public void remove(Entity e) {
        allEntities.remove(e);
        largeEntities.remove(e);
        for (GridCell cc : e.occupiedChunks) {
            Set<Entity> bucket = chunks.get(cc);
            if (bucket == null) continue;
            bucket.remove(e);
            if (bucket.isEmpty()) chunks.remove(cc);
        }
        e.occupiedChunks.clear();
    }

    /**
     * Re-claims chunks after a move. On failure the entity is restored to its old
     * position and its original references are reclaimed, so a blocked move is atomic.
     */
    public boolean move(Entity e, Vec3f newPosition) {
        Vec3f old = e.position.copy();
        remove(e);
        e.position.set(newPosition);
        e.recomputeWorldBounds();
        if (!canPlace(e)) {
            e.position.set(old);
            e.recomputeWorldBounds();
            add(e);
            return false;
        }
        add(e);
        return true;
    }

    /** Re-claims chunks after a live entity modified its own transform. Atomic on failure. */
    public boolean reclaim(Entity e, Vec3f oldPos, Vec3f oldRot, Vec3f oldScale) {
        remove(e);
        if (canPlace(e)) {
            add(e);
            return true;
        }
        e.position.set(oldPos);
        e.rotation.set(oldRot);
        e.scale.set(oldScale);
        e.recomputeWorldBounds();
        add(e);
        return false;
    }

    public Entity get(GridCell cell) {
        Set<Entity> bucket = chunks.get(chunkCoord(cell));
        if (bucket != null) {
            for (Entity e : bucket) {
                if (containsCell(e.worldBounds, cell)) return e;
            }
        }
        for (Entity e : largeEntities) {
            if (containsCell(e.worldBounds, cell)) return e;
        }
        return null;
    }

    /** Number of stored entity-to-chunk references (an entity may occupy several). */
    public int occupiedCellCount() {
        int n = largeEntities.size();
        for (Set<Entity> bucket : chunks.values()) n += bucket.size();
        return n;
    }

    public int chunkCount() {
        return chunks.size();
    }

    public void clear() {
        chunks.clear();
        allEntities.clear();
        largeEntities.clear();
    }
}
