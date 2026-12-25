package onestep.world;

import onestep.core.Game;
import onestep.core.GameException;
import onestep.core.Log;
import onestep.internal.world.ChunkMesher;
import onestep.internal.world.ChunkMesh;
import onestep.math.Aabb;
import onestep.math.Color;
import onestep.math.Mathf;
import onestep.math.Vec3;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * Sparse voxel world. Blocks are stored at their minimum voxel corner; one voxel is 1/64
 * unit and a chunk edge is 1024 voxels. Game-thread edits are serialized; meshing, disk IO
 * and world generation run on worker threads from immutable snapshots.
 *
 * <p>M3b additions: transformation/editing tools, clipboard, compact undo/redo, change and
 * chunk events, content hashing, region persistence and chunk streaming. All buffer-style
 * coordinates passed to editing APIs are <em>voxel</em> coordinates (use {@link Grid#toVoxel}
 * to convert world units); the render thread never performs disk IO.</p>
 */
public final class World {
    public enum OverlapRule { REJECT, REPLACE, ALLOW }
    public enum LightingMode { FLAT, AO, PROPAGATED }

    /** Package-visible so headless tests can restore the ambient world after isolated worlds close. */
    static volatile World current;
    private static final AtomicLong GLOBAL_REVISION = new AtomicLong(1);
    private static final Vec3 UP = new Vec3(0f, 1f, 0f);
    private static final Vec3 DOWN = new Vec3(0f, -1f, 0f);
    private static final int[][] FACE_DELTA = {
            {1,0,0}, {-1,0,0}, {0,1,0}, {0,-1,0}, {0,0,1}, {0,0,-1}
    };

    private final LinkedHashMap<Long, PlacedBlock> blocks = new LinkedHashMap<>();
    private final LinkedHashMap<Long, Chunk> chunks = new LinkedHashMap<>();
    private final ArrayList<Chunk> chunkList = new ArrayList<>();
    private final ChunkMesher mesher;
    private final ArrayList<PlacedBlock> queryScratch = new ArrayList<>();
    private final Aabb scratchAabb = new Aabb();
    private final Aabb scratchAabb2 = new Aabb();
    private final Aabb scratchExpanded = new Aabb();
    private final Aabb scratchMoved = new Aabb();
    private final RayHit scratchHit = new RayHit();
    private final Vec3 scratchDir = new Vec3();
    private final Vec3 scratchDir2 = new Vec3();
    private final List<PlacedBlock> sweepScratch = new ArrayList<>();
    private final ArrayList<PlacedBlock> snapshotScratch = new ArrayList<>();
    private final ArrayList<PlacedBlock> haloScratch = new ArrayList<>();
    private final Aabb snapshotBox = new Aabb();
    private final Aabb snapshotHaloBox = new Aabb();
    private java.util.function.Consumer<ChunkMesh> meshSink;
    private long revision = 1;
    private int editDepth;
    private final HashSet<Long> pendingDirty = new HashSet<>();
    /** Separate from Chunk's meshing dirty flag: only real content edits set these bits. */
    private final HashSet<Long> userModified = new HashSet<>();
    private OverlapRule overlapRule = OverlapRule.REJECT;
    private LightingMode lighting = LightingMode.FLAT;
    private final LightingField lightField = new LightingField();
    private final HashSet<Integer> pendingLightCells = new HashSet<>();
    private final ConcurrentLinkedQueue<LightingJob> lightingResults = new ConcurrentLinkedQueue<>();
    private final ExecutorService lightingExecutor = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "onestep-lighting");
        t.setDaemon(true);
        return t;
    });
    private boolean lightingDirty = true, lightingScheduled, lightingFull = true;
    private long lightingGeneration = 1, lightingAppliedGeneration;
    private int lightingBuilds;
    private double lightingLastMs;
    private float lightCurve = 2.2f;
    private float skyLightStrength = 1f;
    private Color blockLightColor = Color.rgb(1f, 0.72f, 0.42f);
    private float meshBudgetMs = 1.5f;
    private long currentMeshBytes;
    private int sizeVx = Integer.MAX_VALUE, sizeVy = Integer.MAX_VALUE, sizeVz = Integer.MAX_VALUE;

    private final WorldHistory history = new WorldHistory();
    private final WorldHistory.Applier historyApplier = this::applyHistoryState;
    private final ArrayList<Consumer<BlockChange>> blockChangedListeners = new ArrayList<>();
    private final ArrayList<Consumer<Chunk>> chunkLoadedListeners = new ArrayList<>();
    private final ArrayList<Consumer<Chunk>> chunkUnloadedListeners = new ArrayList<>();
    private final ArrayList<Consumer<ChunkMesh>> chunkMeshedListeners = new ArrayList<>();

    private final ExecutorService ioExecutor = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "onestep-world-io");
        t.setDaemon(true);
        return t;
    });
    private ScheduledExecutorService autosaveExecutor;
    private ScheduledFuture<?> autosaveTask;
    private Path saveDir;

    private ChunkStreamer streamer;
    private WorldGen generator;
    private int streamRadius = 4;
    private final Vec3 streamCenter = new Vec3();
    private float centerVx, centerVy, centerVz;
    private int centerCx = Integer.MIN_VALUE, centerCy, centerCz;
    private boolean useCameraCenter = true;
    private final ConcurrentLinkedQueue<Object> pendingApply = new ConcurrentLinkedQueue<>();
    private final AtomicBoolean mainScheduled = new AtomicBoolean();
    private final ConcurrentHashMap<Long, Boolean> streamInflight = new ConcurrentHashMap<>();

    private World() {
        BlockType.freezeRegistry();
        mesher = new ChunkMesher(Executors.newFixedThreadPool(
                Math.max(2, Math.min(4, Runtime.getRuntime().availableProcessors())), r -> {
            Thread t = new Thread(r, "onestep-chunk-mesher");
            t.setDaemon(true);
            return t;
        }));
    }

    public static World create() { return create(Grid.CHUNK_VOXELS * 4, 8 * Grid.VOXELS_PER_UNIT,
            Grid.CHUNK_VOXELS * 4); }

    public static World create(int sizeVx, int sizeVy, int sizeVz) {
        World w = new World();
        w.sizeVx = Math.max(1, sizeVx);
        w.sizeVy = Math.max(1, sizeVy);
        w.sizeVz = Math.max(1, sizeVz);
        w.lightField.configure(w.sizeVx, w.sizeVy, w.sizeVz);
        w.lightingFull = true;
        attach(w);
        Log.info("World created: %dx%dx%d voxels, %d block types",
                w.sizeVx, w.sizeVy, w.sizeVz, BlockType.all().size());
        return w;
    }

    private static void attach(World w) {
        current = w;
        if (onestep.internal.gpu.FrameGpu.isInitialized()) onestep.internal.gpu.FrameGpu.attachWorld(w);
    }

    public static World current() { return current; }

    // ---------------------------------------------------------------- editing

    public PlacedBlock place(BlockType type, int vx, int vy, int vz) {
        return place(BlockState.of(type), vx, vy, vz);
    }

    public PlacedBlock placeBlock(BlockType type, int bx, int by, int bz) {
        return place(type, bx * Grid.VOXELS_PER_UNIT, by * Grid.VOXELS_PER_UNIT, bz * Grid.VOXELS_PER_UNIT);
    }

    public PlacedBlock placeUnit(BlockType type, float ux, float uy, float uz) {
        return place(type, Grid.toVoxel(ux), Grid.toVoxel(uy), Grid.toVoxel(uz));
    }

    public PlacedBlock place(BlockState state, int vx, int vy, int vz) {
        beginApi("place");
        try { return placeChecked(state, vx, vy, vz); }
        finally { commitApi(); }
    }

    private PlacedBlock placeChecked(BlockState state, int vx, int vy, int vz) {
        if (state == null || state.type() == BlockType.AIR) return null;
        BlockType type = state.type();
        if (!inBounds(vx, vy, vz, type.sizeX(), type.sizeY(), type.sizeZ())) return null;
        if (overlapRule == OverlapRule.REJECT && !canPlace(type, vx, vy, vz)) return null;
        if (overlapRule == OverlapRule.REPLACE) removeOverlapping(vx, vy, vz, type);

        long key = key(vx, vy, vz);
        PlacedBlock old = blocks.get(key);
        if (old != null && overlapRule == OverlapRule.REJECT) return null;
        if (old != null) removeBlock(key, old, false, true, true, true);

        PlacedBlock block = new PlacedBlock(type, vx, vy, vz, state.rotation(), state.variant(),
                GLOBAL_REVISION.getAndIncrement());
        block.state = state.copy();
        blocks.put(key, block);
        revision++;
        recordChange(key, vx, vy, vz, block.sx, block.sy, block.sz,
                old == null ? null : old.state.copy(), block.state.copy());
        markDirtyFor(block, true);
        fireBlockChanged(vx, vy, vz, old, block);
        type.notifyPlace(block);
        return block;
    }

    public boolean remove(int vx, int vy, int vz) {
        beginApi("remove");
        try {
            long key = key(vx, vy, vz);
            PlacedBlock b = blocks.get(key);
            return b != null && removeBlock(key, b, true, true, true, true);
        } finally { commitApi(); }
    }

    public boolean removeAt(Vec3 point) {
        beginApi("removeAt");
        try {
            int vx = (int) Math.floor(point.x * Grid.VOXELS_PER_UNIT);
            int vy = (int) Math.floor(point.y * Grid.VOXELS_PER_UNIT);
            int vz = (int) Math.floor(point.z * Grid.VOXELS_PER_UNIT);
            for (PlacedBlock b : blocks.values()) {
                if (vx >= b.vx && vx < b.maxVx() && vy >= b.vy && vy < b.maxVy()
                        && vz >= b.vz && vz < b.maxVz()) {
                    return removeBlock(key(b.vx, b.vy, b.vz), b, true, true, true, true);
                }
            }
            return false;
        } finally { commitApi(); }
    }

    public int removeIn(Aabb aabb) {
        beginApi("removeIn");
        try {
            Aabb v = unitToVoxel(aabb, new Aabb());
            List<PlacedBlock> found = overlapVoxel(v, null);
            PlacedBlock[] snapshot = found.toArray(new PlacedBlock[0]);
            int removed = 0;
            for (PlacedBlock b : snapshot)
                if (removeBlock(key(b.vx, b.vy, b.vz), b, true, true, true, true)) removed++;
            return removed;
        } finally { commitApi(); }
    }

    public void clear() {
        beginApi("clear");
        try {
            for (PlacedBlock b : blocks.values()) {
                recordChange(key(b.vx, b.vy, b.vz), b.vx, b.vy, b.vz, b.sx, b.sy, b.sz,
                        b.state.copy(), null);
                fireBlockChanged(b.vx, b.vy, b.vz, b, null);
                b.type.notifyBreak(b);
                userModified.add(chunkKey(Grid.chunkOfVoxel(b.vx), Grid.chunkOfVoxel(b.vy),
                        Grid.chunkOfVoxel(b.vz)));
            }
            blocks.clear();
            revision++;
            lightingFull = true;
            lightingDirty = true;
            for (Chunk c : chunkList) markChunkDirty(c);
        } finally { commitApi(); }
    }

    public boolean replace(int vx, int vy, int vz, BlockType type) {
        beginApi("replace");
        try {
            if (remove(vx, vy, vz)) return place(type, vx, vy, vz) != null;
            return place(type, vx, vy, vz) != null;
        } finally { commitApi(); }
    }

    public boolean swap(PlacedBlock a, PlacedBlock b) {
        beginApi("swap");
        try {
            if (a == null || b == null) return false;
            int ax=a.vx, ay=a.vy, az=a.vz, bx=b.vx, by=b.vy, bz=b.vz;
            BlockState sa=a.state.copy(), sb=b.state.copy();
            remove(ax, ay, az); remove(bx, by, bz);
            boolean ok1 = place(sb, ax, ay, az) != null;
            boolean ok2 = place(sa, bx, by, bz) != null;
            return ok1 && ok2;
        } finally { commitApi(); }
    }

    public PlacedBlock move(PlacedBlock block, int dvx, int dvy, int dvz) {
        beginApi("move");
        try {
            if (block == null) return null;
            BlockState s = block.state.copy();
            BlockType t = block.type;
            remove(block.vx, block.vy, block.vz);
            return place(s, block.vx + dvx, block.vy + dvy, block.vz + dvz);
        } finally { commitApi(); }
    }

    public boolean rotate(PlacedBlock block, int rotation) {
        beginApi("rotate");
        try {
            if (block == null) return false;
            BlockState s = block.state.copy().rotation(rotation);
            int x=block.vx, y=block.vy, z=block.vz;
            remove(x, y, z);
            return place(s, x, y, z) != null;
        } finally { commitApi(); }
    }

    public boolean setState(PlacedBlock block, String key, String value) {
        beginApi("setState");
        try {
            if (block == null) return false;
            PlacedBlock before = new PlacedBlock();
            before.copyFrom(block);
            BlockState beforeState = before.state.copy();
            block.state.data(key, value);
            recordChange(key(block.vx, block.vy, block.vz), block.vx, block.vy, block.vz,
                    block.sx, block.sy, block.sz, beforeState, block.state.copy());
            markDirtyFor(block, true);
            fireBlockChanged(block.vx, block.vy, block.vz, before, block);
            return true;
        } finally { commitApi(); }
    }

    /** Groups edits into one gameplay-callback suppression scope and one undo step. */
    public void batch(Runnable edits) {
        beginEdit();
        try { edits.run(); } finally { commitEdit(); }
    }

    public void beginEdit() { beginApi("edit"); }
    public void commitEdit() { commitApi(); }

    // ---------------------------------------------------------------- queries

    public PlacedBlock at(int vx, int vy, int vz) {
        PlacedBlock out = new PlacedBlock();
        return at(vx, vy, vz, out) ? out : null;
    }

    public boolean at(int vx, int vy, int vz, PlacedBlock out) {
        PlacedBlock exact = blocks.get(key(vx, vy, vz));
        if (exact != null) {
            out.copyFrom(exact);
            return true;
        }
        for (PlacedBlock b : blocks.values()) {
            if (vx >= b.vx && vx < b.maxVx() && vy >= b.vy && vy < b.maxVy()
                    && vz >= b.vz && vz < b.maxVz()) {
                out.copyFrom(b);
                return true;
            }
        }
        return false;
    }

    public boolean isSolid(Vec3 point) {
        for (PlacedBlock b : blocks.values()) {
            if (!b.type.solid()) continue;
            b.boundsInto(scratchAabb2);
            if (point.x >= scratchAabb2.minX && point.x < scratchAabb2.maxX
                    && point.y >= scratchAabb2.minY && point.y < scratchAabb2.maxY
                    && point.z >= scratchAabb2.minZ && point.z < scratchAabb2.maxZ) return true;
        }
        return false;
    }

    public boolean isEmpty(Aabb aabb) {
        Aabb v = unitToVoxel(aabb, scratchAabb);
        List<PlacedBlock> found = overlapVoxel(v, null);
        for (int i = 0; i < found.size(); i++) if (found.get(i).type.solid()) return false;
        return true;
    }

    public boolean canPlace(BlockType type, int vx, int vy, int vz) {
        if (type == null || type == BlockType.AIR) return false;
        if (!inBounds(vx, vy, vz, type.sizeX(), type.sizeY(), type.sizeZ())) return false;
        List<PlacedBlock> found = overlapVoxel(vx, vy, vz,
                vx + type.sizeX(), vy + type.sizeY(), vz + type.sizeZ(), null);
        for (int i = 0; i < found.size(); i++) if (found.get(i).type.solid()) return false;
        return true;
    }

    public List<PlacedBlock> overlap(Aabb aabb) {
        List<PlacedBlock> out = new ArrayList<>();
        overlap(aabb, out);
        return out;
    }

    public int overlap(Aabb aabb, List<PlacedBlock> out) {
        out.clear();
        List<PlacedBlock> found = overlapVoxel(unitToVoxel(aabb, scratchAabb), null);
        for (int i = 0; i < found.size(); i++) out.add(found.get(i));
        return out.size();
    }

    public List<PlacedBlock> blocksInRadius(Vec3 center, float radius) {
        List<PlacedBlock> out = new ArrayList<>();
        Aabb box = new Aabb(center.x-radius, center.y-radius, center.z-radius,
                center.x+radius, center.y+radius, center.z+radius);
        overlap(box, out);
        return out;
    }

    public int count() { return blocks.size(); }
    /** World size in voxels; navigation and lighting use cell counts derived from these. */
    public int sizeVx() { return sizeVx; }
    public int sizeVy() { return sizeVy; }
    public int sizeVz() { return sizeVz; }
    public Aabb bounds() {
        return new Aabb(0f, 0f, 0f, Grid.toUnit(sizeVx), Grid.toUnit(sizeVy), Grid.toUnit(sizeVz));
    }

    public boolean replaceAll(BlockType from, BlockType to) {
        beginApi("replaceAll");
        try {
            boolean changed = false;
            for (PlacedBlock b : new ArrayList<>(blocks.values())) {
                if (b.type == from) {
                    int x=b.vx,y=b.vy,z=b.vz; BlockState s=b.state.copy();
                    remove(x,y,z); place(BlockState.of(to).rotation(s.rotation()).variant(s.variant()), x,y,z);
                    changed = true;
                }
            }
            return changed;
        } finally { commitApi(); }
    }

    // ------------------------------------------------------- physics / queries

    /** Nearest block hit along a unit-space ray, or null when nothing is hit. */
    public RayHit raycast(Vec3 origin, Vec3 direction, float maxDist) {
        RayHit out = new RayHit();
        return raycast(origin, direction, maxDist, out) ? out : null;
    }

    /** Fills a reusable {@link RayHit}; returns whether anything was hit. */
    public boolean raycast(Vec3 origin, Vec3 direction, float maxDist, RayHit out) {
        out.clear();
        normalizeInto(direction, scratchDir);
        Vec3 d = scratchDir;
        if (d.lenSq() < 1e-12f || maxDist <= 0f) return false;
        float best = maxDist;
        int hitFace = 0;
        PlacedBlock hitBlock = null;
        float[] t = new float[2];
        int[] face = new int[1];
        for (PlacedBlock b : blocks.values()) {
            if (!rayBox(b, origin, d, best, t, face)) continue;
            if (t[0] >= 0f && t[0] < best) {
                best = t[0];
                hitFace = face[0];
                hitBlock = b;
            }
        }
        if (hitBlock == null) return false;
        out.hit = true;
        out.distance = best;
        out.block.copyFrom(hitBlock);
        out.face = hitFace;
        out.point.set(origin.x + d.x * best, origin.y + d.y * best, origin.z + d.z * best);
        setNormal(out.normal, hitFace);
        out.cell.set((int) Math.floor(out.point.x * Grid.VOXELS_PER_UNIT),
                (int) Math.floor(out.point.y * Grid.VOXELS_PER_UNIT),
                (int) Math.floor(out.point.z * Grid.VOXELS_PER_UNIT));
        return true;
    }

    /** All blocks intersected by a ray, sorted by distance. */
    public List<RayHit> raycastAll(Vec3 origin, Vec3 direction, float maxDist) {
        ArrayList<RayHit> hits = new ArrayList<>();
        normalizeInto(direction, scratchDir);
        Vec3 d = scratchDir;
        float[] t = new float[2];
        int[] face = new int[1];
        for (PlacedBlock b : blocks.values()) {
            if (!rayBox(b, origin, d, maxDist, t, face)) continue;
            if (t[0] < 0f) continue;
            RayHit hit = new RayHit();
            hit.hit = true;
            hit.distance = t[0];
            hit.block.copyFrom(b);
            hit.face = face[0];
            hit.point.set(origin.x + d.x * t[0], origin.y + d.y * t[0], origin.z + d.z * t[0]);
            setNormal(hit.normal, hit.face);
            hits.add(hit);
        }
        hits.sort((a, b) -> Float.compare(a.distance, b.distance));
        return hits;
    }

    /** Conservative AABB sweep against solid blocks, allocating a fresh result. */
    public SweepResult sweepAabb(Aabb body, Vec3 motion) {
        SweepResult out = new SweepResult();
        sweepAabb(body, motion, out);
        return out;
    }

    /** Conservative AABB sweep; fills a reusable result and reports whether it collided. */
    public boolean sweepAabb(Aabb body, Vec3 motion, SweepResult out) {
        out.clear();
        scratchExpanded.set(body.minX, body.minY, body.minZ, body.maxX, body.maxY, body.maxZ);
        scratchExpanded.minX += Math.min(0f, motion.x);
        scratchExpanded.maxX += Math.max(0f, motion.x);
        scratchExpanded.minY += Math.min(0f, motion.y);
        scratchExpanded.maxY += Math.max(0f, motion.y);
        scratchExpanded.minZ += Math.min(0f, motion.z);
        scratchExpanded.maxZ += Math.max(0f, motion.z);
        overlap(scratchExpanded, sweepScratch);
        if (sweepScratch.isEmpty()) return false;

        float lo = 0f, hi = 1f;
        for (int i = 0; i < 14; i++) {
            float mid = (lo + hi) * 0.5f;
            translate(body, motion, mid, scratchMoved);
            if (overlapsSolid(sweepScratch, scratchMoved)) hi = mid;
            else lo = mid;
        }
        if (lo >= 0.999f) return false;

        out.hit = true;
        out.time = lo;
        translate(body, motion, lo, scratchMoved);
        float penX = Math.min(scratchMoved.maxX - body.minX, body.maxX - scratchMoved.minX);
        float penY = Math.min(scratchMoved.maxY - body.minY, body.maxY - scratchMoved.minY);
        float penZ = Math.min(scratchMoved.maxZ - body.minZ, body.maxZ - scratchMoved.minZ);
        if (penX <= penY && penX <= penZ) out.normal.set(motion.x > 0f ? -1f : 1f, 0f, 0f);
        else if (penY <= penZ) out.normal.set(0f, motion.y > 0f ? -1f : 1f, 0f);
        else out.normal.set(0f, 0f, motion.z > 0f ? -1f : 1f);

        for (int i = 0; i < sweepScratch.size(); i++) {
            PlacedBlock b = sweepScratch.get(i);
            b.boundsInto(scratchAabb2);
            if (scratchMoved.minX < scratchAabb2.maxX && scratchMoved.maxX > scratchAabb2.minX
                    && scratchMoved.minY < scratchAabb2.maxY && scratchMoved.maxY > scratchAabb2.minY
                    && scratchMoved.minZ < scratchAabb2.maxZ && scratchMoved.maxZ > scratchAabb2.minZ) {
                out.block.copyFrom(b);
                break;
            }
        }
        return true;
    }

    private boolean overlapsSolid(List<PlacedBlock> candidates, Aabb box) {
        for (int i = 0; i < candidates.size(); i++) {
            PlacedBlock b = candidates.get(i);
            if (!b.type.solid()) continue;
            b.boundsInto(scratchAabb2);
            if (box.minX < scratchAabb2.maxX && box.maxX > scratchAabb2.minX
                    && box.minY < scratchAabb2.maxY && box.maxY > scratchAabb2.minY
                    && box.minZ < scratchAabb2.maxZ && box.maxZ > scratchAabb2.minZ) return true;
        }
        return false;
    }

    /** A* over the 1-unit navigation grid. Returns world-unit cell centres. */
    public List<Vec3> findPath(Vec3 start, Vec3 goal, onestep.ai.PathOptions options) {
        onestep.ai.PathResult result = onestep.ai.Path.find(this, start, goal, options);
        return java.util.Arrays.asList(result.points());
    }

    public List<Vec3> findPath(Vec3 start, Vec3 goal) {
        return findPath(start, goal, onestep.ai.PathOptions.defaults());
    }

    /** True when no solid block lies between the two points. */
    public boolean lineOfSight(Vec3 from, Vec3 to) {
        scratchDir2.set(to.x - from.x, to.y - from.y, to.z - from.z);
        float dist = scratchDir2.len();
        if (dist < 1e-6f) return true;
        scratchDir2.set(scratchDir2.x / dist, scratchDir2.y / dist, scratchDir2.z / dist);
        return !raycast(from, scratchDir2, dist - 1e-4f, scratchHit);
    }

    /** First solid surface below a point, or null. */
    public RayHit groundBelow(Vec3 point, float maxDist) {
        RayHit out = new RayHit();
        return groundBelow(point, maxDist, out) ? out : null;
    }

    public boolean groundBelow(Vec3 point, float maxDist, RayHit out) {
        scratchDir2.set(point.x, point.y - 1e-4f, point.z);
        return raycast(scratchDir2, DOWN, maxDist, out);
    }

    /** First solid surface above a point, or null. */
    public RayHit ceilingAbove(Vec3 point, float maxDist) {
        RayHit out = new RayHit();
        return ceilingAbove(point, maxDist, out) ? out : null;
    }

    public boolean ceilingAbove(Vec3 point, float maxDist, RayHit out) {
        scratchDir2.set(point.x, point.y + 1e-4f, point.z);
        return raycast(scratchDir2, UP, maxDist, out);
    }

    /** Topmost solid surface height at a column, or zero for an empty column. */
    public float surfaceHeight(float x, float z) {
        RayHit hit = groundBelow(new Vec3(x, Grid.toUnit(sizeVy) + 1f, z),
                Grid.toUnit(sizeVy) + 2f);
        return hit == null ? 0f : hit.point.y;
    }

    public PlacedBlock topBlock(float x, float z) {
        RayHit hit = groundBelow(new Vec3(x, Grid.toUnit(sizeVy) + 1f, z),
                Grid.toUnit(sizeVy) + 2f);
        return hit == null ? null : hit.block;
    }

    public boolean columnSolid(float x, float z) { return surfaceHeight(x, z) > 0f; }

    // ---------------------------------------------------------------- fills

    public int fill(BlockType type, int x1, int y1, int z1, int x2, int y2, int z2) {
        int loX=Math.min(x1,x2), hiX=Math.max(x1,x2);
        int loY=Math.min(y1,y2), hiY=Math.max(y1,y2);
        int loZ=Math.min(z1,z2), hiZ=Math.max(z1,z2);
        int sx = type == null ? 1 : Math.max(1, type.sizeX());
        int sy = type == null ? 1 : Math.max(1, type.sizeY());
        int sz = type == null ? 1 : Math.max(1, type.sizeZ());
        int n = 0;
        beginApi("fill");
        try {
            // Step by the block footprint. The old per-voxel loop produced the same
            // layout through REJECT overlaps but was O(area * placedBlocks).
            for (int y=loY; y<=hiY; y+=sy)
                for (int z=loZ; z<=hiZ; z+=sz)
                    for (int x=loX; x<=hiX; x+=sx)
                        if (place(type, x, y, z) != null) n++;
        } finally { commitApi(); }
        return n;
    }

    public int fillFloor(BlockType type, int x1, int z1, int x2, int z2, int y) {
        return fill(type, x1, y, z1, x2, y, z2);
    }

    public int fillHollow(BlockType type, int x1,int y1,int z1,int x2,int y2,int z2) {
        int loX=Math.min(x1,x2), hiX=Math.max(x1,x2);
        int loY=Math.min(y1,y2), hiY=Math.max(y1,y2);
        int loZ=Math.min(z1,z2), hiZ=Math.max(z1,z2);
        int sx = type == null ? 1 : Math.max(1, type.sizeX());
        int sy = type == null ? 1 : Math.max(1, type.sizeY());
        int sz = type == null ? 1 : Math.max(1, type.sizeZ());
        int n = 0;
        beginApi("fillHollow");
        try {
            for (int y=loY; y<=hiY; y+=sy) for (int z=loZ; z<=hiZ; z+=sz) for (int x=loX; x<=hiX; x+=sx) {
                boolean shell = x==loX || x+sx>hiX || y==loY || y+sy>hiY || z==loZ || z+sz>hiZ;
                if (shell && place(type,x,y,z)!=null) n++;
            }
        } finally { commitApi(); }
        return n;
    }

    public int fillWalls(BlockType type, int x1,int y1,int z1,int x2,int y2,int z2) {
        int loX=Math.min(x1,x2), hiX=Math.max(x1,x2);
        int loY=Math.min(y1,y2), hiY=Math.max(y1,y2);
        int loZ=Math.min(z1,z2), hiZ=Math.max(z1,z2);
        int sx = type == null ? 1 : Math.max(1, type.sizeX());
        int sy = type == null ? 1 : Math.max(1, type.sizeY());
        int sz = type == null ? 1 : Math.max(1, type.sizeZ());
        int n=0;
        beginApi("fillWalls");
        try {
            for (int y=loY; y<=hiY; y+=sy) for (int z=loZ; z<=hiZ; z+=sz) for (int x=loX; x<=hiX; x+=sx)
                if ((x==loX || x+sx>hiX || z==loZ || z+sz>hiZ) && place(type,x,y,z)!=null) n++;
        } finally { commitApi(); }
        return n;
    }

    public int fillSphere(BlockType type, Vec3 center, float radiusVoxels) {
        return fillEllipsoid(type, center, radiusVoxels, radiusVoxels, radiusVoxels);
    }

    public int fillCylinder(BlockType type, Vec3 center, float radiusVoxels, float heightVoxels) {
        return fillEllipsoid(type, center, radiusVoxels, heightVoxels * 0.5f, radiusVoxels);
    }

    public int fillCone(BlockType type, Vec3 center, float radiusVoxels, float heightVoxels) {
        int n=0;
        int cx=(int)center.x, cy=(int)center.y, cz=(int)center.z;
        int r=(int)radiusVoxels, h=(int)heightVoxels;
        beginApi("fillCone");
        try {
            for (int y=0; y<=h; y++) {
                float rr = r * (1f - (float)y / Math.max(1,h));
                for (int z=-r; z<=r; z++) for (int x=-r; x<=r; x++)
                    if (x*x+z*z <= rr*rr && place(type,cx+x,cy+y,cz+z)!=null) n++;
            }
        } finally { commitApi(); }
        return n;
    }

    public int fillEllipsoid(BlockType type, Vec3 center, float rx, float ry, float rz) {
        int n=0;
        int cx=(int)center.x, cy=(int)center.y, cz=(int)center.z;
        int ix=(int)Math.ceil(rx), iy=(int)Math.ceil(ry), iz=(int)Math.ceil(rz);
        beginApi("fillEllipsoid");
        try {
            for (int y=-iy;y<=iy;y++) for (int z=-iz;z<=iz;z++) for (int x=-ix;x<=ix;x++) {
                float d=x*x/(rx*rx)+y*y/(ry*ry)+z*z/(rz*rz);
                if (d<=1f && place(type,cx+x,cy+y,cz+z)!=null) n++;
            }
        } finally { commitApi(); }
        return n;
    }

    public int fillLine(BlockType type, Vec3 a, Vec3 b, int thicknessVoxels) {
        int n=0;
        int steps=(int)Math.ceil(a.distance(b)*2f);
        beginApi("fillLine");
        try {
            for (int i=0;i<=steps;i++) {
                float t=steps==0?0f:(float)i/steps;
                int x=(int)Mathf.lerp(a.x,b.x,t), y=(int)Mathf.lerp(a.y,b.y,t), z=(int)Mathf.lerp(a.z,b.z,t);
                int r=Math.max(0,thicknessVoxels/2);
                for (int dy=-r;dy<=r;dy++) for (int dz=-r;dz<=r;dz++) for (int dx=-r;dx<=r;dx++)
                    if (place(type,x+dx,y+dy,z+dz)!=null) n++;
            }
        } finally { commitApi(); }
        return n;
    }

    /** Pattern function receives voxel coordinates and returns null to skip. */
    public int fillPattern(GridPatternFn fn, int x1,int y1,int z1,int x2,int y2,int z2) {
        int loX=Math.min(x1,x2), hiX=Math.max(x1,x2);
        int loY=Math.min(y1,y2), hiY=Math.max(y1,y2);
        int loZ=Math.min(z1,z2), hiZ=Math.max(z1,z2);
        int n=0;
        beginApi("fillPattern");
        try {
            for (int y=loY;y<=hiY;y++) for (int z=loZ;z<=hiZ;z++) for (int x=loX;x<=hiX;x++) {
                BlockType t=fn.typeAt(x,y,z);
                if (t!=null && place(t,x,y,z)!=null) n++;
            }
        } finally { commitApi(); }
        return n;
    }

    public interface GridPatternFn { BlockType typeAt(int vx,int vy,int vz); }

    public int tile(BlockType type, int x1,int z1,int nx,int nz,int y) {
        return fillFloor(type, x1, z1, x1+nx-1, z1+nz-1, y);
    }

    public int carve(Aabb aabb) { return removeIn(aabb); }
    public int carveSphere(Vec3 center, float radiusVoxels) {
        Aabb box = new Aabb(Grid.toUnit((int) (center.x - radiusVoxels)), Grid.toUnit((int) (center.y - radiusVoxels)),
                Grid.toUnit((int) (center.z - radiusVoxels)), Grid.toUnit((int) (center.x + radiusVoxels)),
                Grid.toUnit((int) (center.y + radiusVoxels)), Grid.toUnit((int) (center.z + radiusVoxels)));
        return carve(box);
    }

    public int replaceIn(Aabb aabb, BlockType from, BlockType to) {
        beginApi("replaceIn");
        try {
            List<PlacedBlock> found = overlap(aabb);
            int n=0;
            for (PlacedBlock b : found) if (b.type==from) {
                int x=b.vx,y=b.vy,z=b.vz; BlockState s=b.state.copy();
                remove(x,y,z);
                if (place(BlockState.of(to).rotation(s.rotation()),x,y,z)!=null) n++;
            }
            return n;
        } finally { commitApi(); }
    }

    /** 6-connected flood through empty voxels. One undo step and one dirty-mark per chunk. */
    public int floodFill(Vec3 start, BlockType type, int limit) {
        beginApi("floodFill");
        try {
            int sx=(int)start.x, sy=(int)start.y, sz=(int)start.z;
            ArrayDeque<long[]> queue = new ArrayDeque<>();
            java.util.HashSet<Long> seen = new java.util.HashSet<>();
            queue.add(new long[]{sx,sy,sz});
            int n=0;
            while (!queue.isEmpty() && n<limit) {
                long[] p=queue.poll();
                long k=key((int)p[0],(int)p[1],(int)p[2]);
                if (!seen.add(k)) continue;
                if (!canPlace(type,(int)p[0],(int)p[1],(int)p[2])) continue;
                if (place(type,(int)p[0],(int)p[1],(int)p[2])==null) continue;
                n++;
                queue.add(new long[]{p[0]+1,p[1],p[2]}); queue.add(new long[]{p[0]-1,p[1],p[2]});
                queue.add(new long[]{p[0],p[1]+1,p[2]}); queue.add(new long[]{p[0],p[1]-1,p[2]});
                queue.add(new long[]{p[0],p[1],p[2]+1}); queue.add(new long[]{p[0],p[1],p[2]-1});
            }
            return n;
        } finally { commitApi(); }
    }

    // ------------------------------------------------------- M3b transformations

    /** Extrudes the hit block outward along the hit face by {@code length} blocks. */
    public int extrude(RayHit face, int length) {
        if (face == null || !face.hit) return 0;
        return extrude(face.block, face.face, length);
    }

    /** Extrudes a block outward along face: 0=+X,1=-X,2=+Y,3=-Y,4=+Z,5=-Z. */
    public int extrude(PlacedBlock block, int face, int length) {
        if (block == null || block.type == null || block.type == BlockType.AIR || length <= 0) return 0;
        int[] d = FACE_DELTA[Math.floorMod(face, 6)];
        beginApi("extrude");
        try {
            int n = 0;
            for (int i = 1; i <= length; i++) {
                PlacedBlock placed = putBlock(block.state.copy(),
                        block.vx + d[0] * i, block.vy + d[1] * i, block.vz + d[2] * i,
                        block.sx, block.sy, block.sz, true, true, true, true);
                if (placed != null) n++;
            }
            return n;
        } finally { commitApi(); }
    }

    /** Mirrors occupied blocks inside voxel bounds about axis 0=X, 1=Y or 2=Z. */
    public int mirror(Aabb voxelBounds, int axis) {
        if (axis < 0 || axis > 2) return 0;
        Aabb v = voxelBounds(voxelBounds, new Aabb());
        int loX=(int)v.minX, loY=(int)v.minY, loZ=(int)v.minZ;
        int hiX=(int)v.maxX, hiY=(int)v.maxY, hiZ=(int)v.maxZ;
        List<PlacedBlock> found = overlapVoxel(loX,loY,loZ,hiX,hiY,hiZ,null);
        ArrayList<PlacedBlock> inside = new ArrayList<>();
        for (PlacedBlock b : found) {
            if (b.vx>=loX && b.vy>=loY && b.vz>=loZ
                    && b.maxVx()<=hiX && b.maxVy()<=hiY && b.maxVz()<=hiZ) inside.add(b);
        }
        PlacedBlock[] snapshot = inside.toArray(new PlacedBlock[0]);
        beginApi("mirror");
        try {
            for (PlacedBlock b : snapshot)
                removeBlock(key(b.vx,b.vy,b.vz), b, false, true, true, true);
            int changed = 0;
            for (PlacedBlock b : snapshot) {
                int nx=b.vx, ny=b.vy, nz=b.vz;
                if (axis==0) nx = loX + hiX - b.sx - b.vx;
                else if (axis==1) ny = loY + hiY - b.sy - b.vy;
                else nz = loZ + hiZ - b.sz - b.vz;
                BlockState s = transformState(b.state, 0, axis);
                putBlock(s, nx, ny, nz, b.sx, b.sy, b.sz, false, true, true, true);
                if (nx!=b.vx || ny!=b.vy || nz!=b.vz) changed++;
            }
            return changed;
        } finally { commitApi(); }
    }

    /** Removes blocks fully inside the box, leaving a one-voxel shell. */
    public int hollow(Aabb voxelBounds) {
        Aabb v = voxelBounds(voxelBounds, new Aabb());
        int loX=(int)v.minX+1, loY=(int)v.minY+1, loZ=(int)v.minZ+1;
        int hiX=(int)v.maxX-1, hiY=(int)v.maxY-1, hiZ=(int)v.maxZ-1;
        if (loX>=hiX || loY>=hiY || loZ>=hiZ) return 0;
        List<PlacedBlock> found = overlapVoxel(loX,loY,loZ,hiX,hiY,hiZ,null);
        ArrayList<PlacedBlock> inside = new ArrayList<>();
        for (PlacedBlock b : found)
            if (b.vx>=loX && b.vy>=loY && b.vz>=loZ
                    && b.maxVx()<=hiX && b.maxVy()<=hiY && b.maxVz()<=hiZ) inside.add(b);
        PlacedBlock[] snapshot = inside.toArray(new PlacedBlock[0]);
        beginApi("hollow");
        try {
            int n=0;
            for (PlacedBlock b : snapshot)
                if (removeBlock(key(b.vx,b.vy,b.vz), b, false, true, true, true)) n++;
            return n;
        } finally { commitApi(); }
    }

    // ------------------------------------------------------------ clipboard

    /** Copies the blocks inside voxel bounds into a detached clipboard. */
    public Clipboard copy(Aabb voxelBounds) {
        Aabb v = voxelBounds(voxelBounds, new Aabb());
        int loX=(int)v.minX, loY=(int)v.minY, loZ=(int)v.minZ;
        int hiX=(int)v.maxX, hiY=(int)v.maxY, hiZ=(int)v.maxZ;
        List<PlacedBlock> found = overlapVoxel(loX,loY,loZ,hiX,hiY,hiZ,null);
        Clipboard clip = new Clipboard();
        for (PlacedBlock b : found) {
            if (b.vx>=loX && b.vy>=loY && b.vz>=loZ
                    && b.maxVx()<=hiX && b.maxVy()<=hiY && b.maxVz()<=hiZ) {
                clip.add(b.state.copy(), b.vx, b.vy, b.vz, b.sx, b.sy, b.sz);
            }
        }
        clip.finish();
        return clip;
    }

    public int paste(Clipboard clip, Vec3 origin) { return paste(clip, origin, 0, -1, false); }

    public int paste(Clipboard clip, Vec3 origin, int rotation, boolean mirror) {
        return paste(clip, origin, rotation, 0, mirror);
    }

    /**
     * Pastes a clipboard at a voxel origin. Rotation 0..3 is a quarter-turn about +Y;
     * mirror is applied afterwards about axis 0=X,1=Y,2=Z (negative axis = no mirror).
     */
    public int paste(Clipboard clip, Vec3 origin, int rotation, int axis, boolean mirror) {
        if (clip == null || clip.isEmpty() || origin == null) return 0;
        int q = Math.floorMod(rotation, 4);
        int mirrorAxis = mirror ? Math.max(0, Math.min(2, axis)) : -1;
        int ox=(int)origin.x, oy=(int)origin.y, oz=(int)origin.z;
        int w=clip.widthVoxels(), h=clip.heightVoxels(), d=clip.depthVoxels();
        int nw = (q & 1)==0 ? w : d;
        int nd = (q & 1)==0 ? d : w;
        beginApi("paste");
        try {
            int n = 0;
            for (Clipboard.Entry e : clip.blocks()) {
                // Exact min-corner transforms: use the block footprint extents, never
                // "-1 voxel", so a 64-voxel cube stays on the integer voxel grid and
                // mirrors/rotations agree with Structure.rotate()/mirror().
                int sx=(q & 1)==0 ? e.sx : e.sz;
                int sy=e.sy;
                int sz=(q & 1)==0 ? e.sz : e.sx;
                int x=e.rx, y=e.ry, z=e.rz;
                switch (q) {
                    case 1 -> { int tx=d-e.sz-e.rz; z=e.rx; x=tx; }
                    case 2 -> { x=w-e.sx-e.rx; z=d-e.sz-e.rz; }
                    case 3 -> { x=e.rz; z=w-e.sx-e.rx; }
                    default -> { }
                }
                if (mirrorAxis==0) x=nw-sx-x;
                else if (mirrorAxis==1) y=h-sy-y;
                else if (mirrorAxis==2) z=nd-sz-z;
                BlockState s = transformState(e.state, q, mirrorAxis);
                if (putBlock(s, ox+x, oy+y, oz+z, sx, sy, sz, false, true, true, true) != null) n++;
            }
            return n;
        } finally { commitApi(); }
    }

    /** Stamps a Structure in one undo step; rotations/mirrors match {@link #paste}. */
    public int stamp(Structure structure, Vec3 origin) { return stamp(structure, origin, 0, false); }

    public int stamp(Structure structure, Vec3 origin, int rotation, boolean mirror) {
        if (structure == null || origin == null) return 0;
        Clipboard clip = new Clipboard();
        // `var` avoids coupling to whether StructureBlock is nested or top-level.
        for (var sb : structure.blocks()) {
            if (sb == null || sb.state == null) continue;
            BlockType t = sb.state.type();
            if (t == null || t == BlockType.AIR) continue;
            BlockState s = sb.state.copy();
            // StructureBlock.face(slot) is "original face drawn on this slot", the same
            // convention as BlockState.face(), so the remap carries straight over.
            s.clearFaces();
            for (int f = 0; f < 6; f++) if (sb.face(f) != f) s.face(f, sb.face(f));
            clip.add(s, sb.vx, sb.vy, sb.vz, sb.sx, sb.sy, sb.sz);
        }
        clip.finish();
        return paste(clip, origin, rotation, 0, mirror);
    }

    // ---------------------------------------------------------- undo / redo

    public boolean undo() {
        editDepth++;
        try { return history.undo(historyApplier); }
        finally { if (--editDepth == 0) flushDirty(); }
    }

    public boolean redo() {
        editDepth++;
        try { return history.redo(historyApplier); }
        finally { if (--editDepth == 0) flushDirty(); }
    }

    public List<String> history(int limit) { return history.history(limit); }

    public void checkpoint(String name) { history.checkpoint(name); }

    public boolean revert(String name) {
        editDepth++;
        try { return history.revert(name, historyApplier); }
        finally { if (--editDepth == 0) flushDirty(); }
    }

    public void setHistoryLimits(int steps, long bytes) { history.setLimits(steps, bytes); }
    public long historyBytes() { return history.bytes(); }
    public void clearHistory() { history.clear(); }

    private void applyHistoryState(int vx, int vy, int vz, int sx, int sy, int sz, BlockState state) {
        long key = key(vx, vy, vz);
        PlacedBlock old = blocks.get(key);
        if (state == null) {
            if (old != null) removeBlock(key, old, false, false, true, true);
        } else {
            putBlock(state.copy(), vx, vy, vz, sx, sy, sz, false, false, true, true);
        }
    }

    // ----------------------------------------------------------- content hash

    /** Order-independent 64-bit hash of all block content, including all state data. */
    public long contentHash() {
        long acc = 0x9E3779B97F4A7C15L;
        for (Map.Entry<Long, PlacedBlock> e : blocks.entrySet()) {
            PlacedBlock b = e.getValue();
            long h = mix(0x243F6A8885A308D3L ^ b.type.name.hashCode());
            h = mix(h ^ mixInts(b.vx, b.vy, b.vz));
            h = mix(h ^ mixInts(b.sx, b.sy, b.sz));
            h = mix(h ^ mixInts(b.state.rotation(), b.state.variant(), b.state.type().id));
            for (Map.Entry<String, String> d : new TreeMap<>(b.state.data()).entrySet()) {
                h = mix(h ^ stringHash(d.getKey()));
                h = mix(h ^ stringHash(d.getValue()));
            }
            if (b.state.hasFaceRemap()) {
                for (int f = 0; f < 6; f++) h = mix(h ^ mixInts(f, b.state.face(f)));
            }
            acc ^= mix(h); // XOR is commutative: insertion order cannot affect the result.
        }
        return mix(acc ^ mixInts(blocks.size()) ^ mixInts(sizeVx, sizeVy, sizeVz));
    }

    private static long stringHash(String s) {
        long h = 0xcbf29ce484222325L;
        for (byte b : s.getBytes(StandardCharsets.UTF_8)) { h ^= b & 0xFFL; h *= 0x100000001B3L; }
        return h;
    }

    private static long mixInts(int... values) {
        long h = 0x9E3779B97F4A7C15L;
        for (int v : values) h = mix(h ^ (v & 0xFFFFFFFFL));
        return h;
    }

    private static long mix(long z) {
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    // ---------------------------------------------------------------- events

    public void onBlockChanged(Consumer<BlockChange> cb) { if (cb != null) blockChangedListeners.add(cb); }
    public void onChunkLoaded(Consumer<Chunk> cb) { if (cb != null) chunkLoadedListeners.add(cb); }
    public void onChunkUnloaded(Consumer<Chunk> cb) { if (cb != null) chunkUnloadedListeners.add(cb); }
    public void onChunkMeshed(Consumer<ChunkMesh> cb) { if (cb != null) chunkMeshedListeners.add(cb); }

    private void fireBlockChanged(int vx, int vy, int vz, PlacedBlock before, PlacedBlock after) {
        if (blockChangedListeners.isEmpty()) return;
        BlockChange change = new BlockChange(vx, vy, vz, before, after);
        for (int i = 0; i < blockChangedListeners.size(); i++) blockChangedListeners.get(i).accept(change);
    }

    private void fireChunkLoaded(Chunk c) {
        for (int i = 0; i < chunkLoadedListeners.size(); i++) chunkLoadedListeners.get(i).accept(c);
    }

    private void fireChunkUnloaded(Chunk c) {
        for (int i = 0; i < chunkUnloadedListeners.size(); i++) chunkUnloadedListeners.get(i).accept(c);
    }

    private void fireChunkMeshed(ChunkMesh mesh) {
        for (int i = 0; i < chunkMeshedListeners.size(); i++) chunkMeshedListeners.get(i).accept(mesh);
    }

    // ----------------------------------------------------------- persistence

    /** Snapshots modified chunks on the caller thread, then writes on a worker. */
    public void save(Path dir) {
        if (dir == null) return;
        saveDir = dir;
        WorldSaveFormat.Meta meta = WorldSaveFormat.defaultMeta(sizeVx, sizeVy, sizeVz, overlapRule, lighting);
        List<ChunkData> snapshot = captureModifiedChunks();
        enqueueIo(() -> {
            try { WorldSaveFormat.save(dir, meta, snapshot); }
            catch (IOException e) { throw new GameException("Save failed: " + dir, e); }
        });
    }

    /** Writes blocks inside voxel bounds to a standalone CRC-protected region snapshot. */
    public void saveRegion(Aabb voxelBounds, Path file) {
        if (file == null) return;
        Aabb v = voxelBounds(voxelBounds, new Aabb());
        int loX=(int)v.minX, loY=(int)v.minY, loZ=(int)v.minZ;
        int hiX=(int)v.maxX, hiY=(int)v.maxY, hiZ=(int)v.maxZ;
        List<ChunkData.Block> out = new ArrayList<>();
        for (PlacedBlock b : blocks.values())
            if (b.vx>=loX && b.vy>=loY && b.vz>=loZ
                    && b.maxVx()<=hiX && b.maxVy()<=hiY && b.maxVz()<=hiZ)
                out.add(new ChunkData.Block(b.state.copy(), b.vx, b.vy, b.vz, b.sx, b.sy, b.sz));
        enqueueIo(() -> {
            try { WorldSaveFormat.saveRegionFile(out, file); }
            catch (IOException e) { throw new GameException("Save region failed: " + file, e); }
        });
    }

    /** Frame + deflated palette boxes + sparse state table for one chunk. */
    public byte[] exportChunk(Chunk c) {
        if (c == null) return new byte[0];
        List<PlacedBlock> found = overlapVoxel(c.minVx(), c.minVy(), c.minVz(),
                c.maxVx(), c.maxVy(), c.maxVz(), null);
        return WorldSaveFormat.encodeChunk(ChunkData.of(c.cx(), c.cy(), c.cz(), found));
    }

    /** Loads a saved world. This is an initialisation API, not a per-frame call. */
    public static World load(Path dir) {
        if (dir == null) throw new GameException("World load path is null");
        WorldSaveFormat.Loaded loaded;
        try { loaded = WorldSaveFormat.load(dir); }
        catch (IOException e) { throw new GameException("Cannot load world: " + dir, e); }
        World w = new World();
        w.sizeVx = Math.max(1, loaded.meta.sizeX);
        w.sizeVy = Math.max(1, loaded.meta.sizeY);
        w.sizeVz = Math.max(1, loaded.meta.sizeZ);
        w.lightField.configure(w.sizeVx, w.sizeVy, w.sizeVz);
        w.lightingFull = true;
        w.overlapRule = loaded.meta.overlapRule;
        w.lighting = loaded.meta.lighting;
        w.saveDir = dir;
        attach(w);
        for (ChunkData cd : loaded.chunks) {
            Chunk c = w.ensureChunk(cd.cx(), cd.cy(), cd.cz(), false);
            for (ChunkData.Block b : cd.blocks())
                w.putBlock(b.state.copy(), b.vx, b.vy, b.vz, b.sx, b.sy, b.sz, false, false, false, false);
            c.markDirty();
        }
        w.relight();
        Log.info("World loaded from %s: %d chunks", dir.toString(), w.chunkCount());
        return w;
    }

    /** Periodically saves to the last save/stream directory; cancel with seconds<=0 or on close. */
    public void autosave(int seconds) {
        if (autosaveTask != null) { autosaveTask.cancel(false); autosaveTask = null; }
        if (seconds <= 0) return;
        if (autosaveExecutor == null) autosaveExecutor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "onestep-world-autosave");
            t.setDaemon(true);
            return t;
        });
        autosaveTask = autosaveExecutor.scheduleAtFixedRate(this::autosaveTick,
                seconds, seconds, TimeUnit.SECONDS);
    }

    private void autosaveTick() {
        Path dir = saveDir;
        if (dir == null) return;
        Game game = Game.current();
        if (game != null) {
            // Snapshot on the game thread (live block data is not thread-safe), then
            // hand only immutable ChunkData to the IO worker.
            game.runOnRenderThread(() -> {
                WorldSaveFormat.Meta meta = WorldSaveFormat.defaultMeta(
                        sizeVx, sizeVy, sizeVz, overlapRule, lighting);
                List<ChunkData> snapshot = captureModifiedChunks();
                enqueueIo(() -> writeAutosave(dir, meta, snapshot));
            });
        } else {
            // Headless: no game thread exists, so the scheduler thread is the owner.
            writeAutosave(dir, WorldSaveFormat.defaultMeta(sizeVx, sizeVy, sizeVz, overlapRule, lighting),
                    captureModifiedChunks());
        }
    }

    private static void writeAutosave(Path dir, WorldSaveFormat.Meta meta, List<ChunkData> snapshot) {
        try { WorldSaveFormat.save(dir, meta, snapshot); }
        catch (IOException e) { Log.error("Autosave failed for %s", dir, e); }
    }

    public static void registerMigration(int fromVersion, java.util.function.Function<String, String> fn) {
        WorldSaveFormat.registerMigration(fromVersion, fn);
    }

    private List<ChunkData> captureModifiedChunks() {
        ArrayList<ChunkData> out = new ArrayList<>();
        for (Long k : userModified) {
            Chunk c = chunks.get(k);
            if (c != null) out.add(captureChunk(c));
        }
        return out;
    }

    private ChunkData captureChunk(Chunk c) {
        List<PlacedBlock> found = overlapVoxel(c.minVx(), c.minVy(), c.minVz(),
                c.maxVx(), c.maxVy(), c.maxVz(), null);
        return ChunkData.of(c.cx(), c.cy(), c.cz(), found);
    }

    // -------------------------------------------------------------- streaming

    public void setStreamer(ChunkStreamer s) {
        streamer = s;
        if (s != null) { centerCx = Integer.MIN_VALUE; requestChunksFromCameraOrCenter(); }
    }

    public void setChunkLoadRadius(int r) {
        streamRadius = Math.max(0, r);
        if (streamer != null) { centerCx = Integer.MIN_VALUE; requestChunksFromCameraOrCenter(); }
    }

    public void setStreamCenter(Vec3 centerVoxels) {
        if (centerVoxels == null) return;
        streamCenter.set(centerVoxels);
        centerVx = streamCenter.x; centerVy = streamCenter.y; centerVz = streamCenter.z;
        useCameraCenter = false;
        centerCx = Grid.chunkOfVoxel((int) centerVx);
        centerCy = Grid.chunkOfVoxel((int) centerVy);
        centerCz = Grid.chunkOfVoxel((int) centerVz);
        requestChunks();
    }

    /** Installs a disk-or-generator streamer rooted at {@code saveDir}. */
    public void streamFrom(Path saveDir, WorldGen generator) {
        this.saveDir = saveDir;
        this.generator = generator;
        setStreamer(new ChunkStreamer() {
            @Override public void load(int cx, int cy, int cz, Consumer<PlacedBlock> sink) {
                // Disk first; the default worker path falls back to the generator when
                // this sink stays empty (see loadChunkWorker).
                if (saveDir != null) WorldSaveFormat.readChunk(saveDir, cx, cy, cz, sink);
            }
            @Override public void save(ChunkData data) {
                if (saveDir == null) return;
                try { WorldSaveFormat.saveChunk(saveDir, data); }
                catch (IOException e) { throw new GameException("Stream save failed: " + saveDir, e); }
            }
        });
    }

    /** Saves modified chunks before unloading chunks beyond the given voxel distance. */
    public void unloadFar(float distanceVoxels) {
        if (streamer == null) return;
        updateCameraStreamCenter();
        ArrayList<Chunk> victims = new ArrayList<>();
        float limit = Math.max(0f, distanceVoxels);
        for (Chunk c : chunkList) {
            float dx = Math.max(0f, Math.max(c.minVx() - centerVx, centerVx - c.maxVx()));
            float dy = Math.max(0f, Math.max(c.minVy() - centerVy, centerVy - c.maxVy()));
            float dz = Math.max(0f, Math.max(c.minVz() - centerVz, centerVz - c.maxVz()));
            if (Math.sqrt(dx*dx + dy*dy + dz*dz) > limit) victims.add(c);
        }
        for (Chunk c : victims) {
            long k = chunkKey(c.cx(), c.cy(), c.cz());
            ChunkData data = captureChunk(c);
            boolean modified = userModified.remove(k);
            chunks.remove(k);
            chunkList.remove(c);
            ChunkMesh mesh = c.mesh();
            if (mesh != null) currentMeshBytes = Math.max(0L, currentMeshBytes - mesh.bytes);
            fireChunkUnloaded(c);
            if (modified) {
                ChunkStreamer s = streamer;
                enqueueIo(() -> s.save(data));
            }
        }
    }

    /**
     * Applies worker-produced stream results on the game thread. When {@link Game} exists,
     * results are also posted with {@code runOnRenderThread}; otherwise (headless tests,
     * or a game loop that does not drain that queue) {@link #processMeshes(float)} calls
     * this method directly. This is the documented explicit fallback.
     */
    public void applyPending() {
        Object job;
        while ((job = pendingApply.poll()) != null) {
            if (job instanceof ChunkLoadJob load) applyLoadJob(load);
        }
        mainScheduled.set(false);
    }

    private void requestChunksFromCameraOrCenter() {
        if (streamer == null) return;
        if (useCameraCenter) updateCameraStreamCenter();
        else requestChunks();
    }

    private void updateCameraStreamCenter() {
        if (!useCameraCenter || streamer == null) return;
        onestep.internal.CameraState camera = onestep.internal.CameraState.current();
        float vx = camera.cameraPos.x * Grid.VOXELS_PER_UNIT;
        float vy = camera.cameraPos.y * Grid.VOXELS_PER_UNIT;
        float vz = camera.cameraPos.z * Grid.VOXELS_PER_UNIT;
        int ccx = Grid.chunkOfVoxel((int) vx), ccy = Grid.chunkOfVoxel((int) vy),
                ccz = Grid.chunkOfVoxel((int) vz);
        if (ccx == centerCx && ccy == centerCy && ccz == centerCz) return;
        centerVx = vx; centerVy = vy; centerVz = vz;
        centerCx = ccx; centerCy = ccy; centerCz = ccz;
        requestChunks();
    }

    private void requestChunks() {
        ChunkStreamer s = streamer;
        if (s == null || centerCx == Integer.MIN_VALUE) return;
        int r = streamRadius;
        for (int dy=-r; dy<=r; dy++) for (int dz=-r; dz<=r; dz++) for (int dx=-r; dx<=r; dx++) {
            int cx=centerCx+dx, cy=centerCy+dy, cz=centerCz+dz;
            if (chunk(cx, cy, cz) != null) continue;
            long k = chunkKey(cx, cy, cz);
            if (streamInflight.putIfAbsent(k, Boolean.TRUE) != null) continue;
            enqueueIo(() -> loadChunkWorker(s, cx, cy, cz, k));
        }
    }

    private void loadChunkWorker(ChunkStreamer s, int cx, int cy, int cz, long k) {
        ArrayList<PlacedBlock> found = new ArrayList<>();
        try { s.load(cx, cy, cz, found::add); }
        catch (RuntimeException e) { Log.error("Chunk stream load failed for %d,%d,%d", cx, cy, cz, e); }
        if (found.isEmpty() && generator != null) {
            try {
                List<PlacedBlock> generated = generator.generateChunk(cx, cy, cz);
                if (generated != null) found.addAll(generated);
            } catch (RuntimeException e) { Log.error("Chunk generation failed for %d,%d,%d", cx, cy, cz, e); }
        }
        pendingApply.add(new ChunkLoadJob(ChunkData.of(cx, cy, cz, found)));
        streamInflight.remove(k);
        if (Game.current() != null && mainScheduled.compareAndSet(false, true)) {
            Game.current().runOnRenderThread(this::applyPending);
        }
    }

    private void applyLoadJob(ChunkLoadJob job) {
        ChunkData data = job.data;
        if (chunk(data.cx(), data.cy(), data.cz()) != null) return;
        Chunk c = ensureChunk(data.cx(), data.cy(), data.cz(), false);
        for (ChunkData.Block b : data.blocks())
            putBlock(b.state.copy(), b.vx, b.vy, b.vz, b.sx, b.sy, b.sz, false, false, false, false);
        c.markDirty();
        if (lightingDirty && !lightingScheduled) queueLighting();
        fireChunkLoaded(c);
    }

    private static final class ChunkLoadJob {
        final ChunkData data;
        ChunkLoadJob(ChunkData data) { this.data = data; }
    }

    private void enqueueIo(Runnable task) {
        Game game = Game.current();
        if (game != null) game.runAsync(() -> { task.run(); return null; });
        else ioExecutor.execute(task);
    }

    // ---------------------------------------------------------------- chunks

    public Chunk chunk(int cx, int cy, int cz) { return chunks.get(chunkKey(cx, cy, cz)); }

    public int chunkCount() { return chunkList.size(); }

    public int chunksDirty() {
        int n=0;
        for (Chunk c : chunkList) if (c.isDirty()) n++;
        return n;
    }

    public List<Chunk> chunks() { return java.util.Collections.unmodifiableList(chunkList); }

    public void remeshAll() { for (Chunk c : chunkList) c.markDirty(); }

    public void setMeshBudgetPerFrame(float ms) { meshBudgetMs = Math.max(0f, ms); }
    public float meshBudgetPerFrame() { return meshBudgetMs; }

    public String meshStats() {
        return mesher.stats() + " | currentMeshBytes=" + currentMeshBytes
                + " | chunks=" + chunkList.size() + " dirty=" + chunksDirty();
    }

    public float meshMsAvg() { return mesher.averageMs(); }
    public float meshMsP99() { return mesher.p99Ms(); }
    /** Bytes in the currently installed chunk meshes. */
    public long meshBytes() { return currentMeshBytes; }
    /** Cumulative bytes emitted by the worker mesher since world creation. */
    public long totalMeshBytesBuilt() { return mesher.totalBytes(); }

    public float bytesPerPlacedBlock() {
        return blocks.isEmpty() ? 0f : (float) currentMeshBytes / blocks.size();
    }

    /** Called on the render thread with a frame budget; never performs meshing inline. */
    public int processMeshes(float budgetMs) {
        applyPending();
        if (lightingDirty && !lightingScheduled) queueLighting();
        applyLighting();
        if (streamer != null && useCameraCenter) updateCameraStreamCenter();
        int submitted = 0, applied = 0;
        long deadline = System.nanoTime() + (long) (Math.max(0f, budgetMs) * 1_000_000f);
        for (Chunk c : chunkList) {
            if (System.nanoTime() > deadline) break;
            if (!c.isDirty() || c.isMeshing()) continue;
            c.beginMeshing();
            mesher.submit(snapshot(c), null);
            submitted++;
        }
        while (applied < 8) {
            ChunkMesh mesh = mesher.poll();
            if (mesh == null) break;
            Chunk c = chunk(mesh.cx, mesh.cy, mesh.cz);
            if (c != null) {
                long oldBytes = c.mesh() == null ? 0L : c.mesh().bytes;
                c.install(mesh, mesh.blocks.length, hasTransparent(mesh), meshSink);
                if (c.mesh() == mesh) {
                    currentMeshBytes += mesh.bytes - oldBytes;
                    fireChunkMeshed(mesh);
                }
            }
            applied++;
        }
        return applied;
    }

    /** Internal GPU hook; called on the render thread only. */
    public void setMeshSink(java.util.function.Consumer<ChunkMesh> sink) { meshSink = sink; }

    private static boolean hasTransparent(ChunkMesh mesh) {
        return mesh.transparent != null && mesh.transparent.parts.length > 0;
    }

    public void shutdownMesher() {
        mesher.shutdown();
        lightingExecutor.shutdownNow();
        lightingResults.clear();
        ioExecutor.shutdownNow();
        if (autosaveTask != null) autosaveTask.cancel(false);
        if (autosaveExecutor != null) autosaveExecutor.shutdownNow();
        if (current == this) current = null;
    }

    public void setBounds(Aabb voxelBounds) {
        sizeVx = Math.max(1, (int) voxelBounds.maxX);
        sizeVy = Math.max(1, (int) voxelBounds.maxY);
        sizeVz = Math.max(1, (int) voxelBounds.maxZ);
    }

    public void setSize(int vx, int vy, int vz) { sizeVx=vx; sizeVy=vy; sizeVz=vz; }

    public OverlapRule overlapRule() { return overlapRule; }
    public void overlapRule(OverlapRule rule) { overlapRule = rule == null ? OverlapRule.REJECT : rule; }

    public LightingMode lighting() { return lighting; }

    /** Runtime mode switch. Meshes are rebuilt so the change appears on the next frame. */
    public void lighting(LightingMode mode) {
        LightingMode next = mode == null ? LightingMode.FLAT : mode;
        if (lighting == next) return;
        lighting = next;
        remeshAll();
    }

    public void bakeAo(boolean on) { lighting(on ? LightingMode.AO : LightingMode.FLAT); }

    /** Enables true propagated sky/block light. Turning it off returns to AO shading. */
    public void propagateLight(boolean on) {
        if (on) lighting(LightingMode.PROPAGATED);
        else if (lighting == LightingMode.PROPAGATED) lighting(LightingMode.AO);
    }

    /** Sets a manual block-light emitter. Coordinates are voxels; level is 0..15. */
    public void setBlockLight(int vx, int vy, int vz, int level) {
        int cx = Math.floorDiv(vx, Grid.VOXELS_PER_UNIT);
        int cy = Math.floorDiv(vy, Grid.VOXELS_PER_UNIT);
        int cz = Math.floorDiv(vz, Grid.VOXELS_PER_UNIT);
        if (cx < 0 || cy < 0 || cz < 0 || cx >= lightField.cellsX
                || cy >= lightField.cellsY || cz >= lightField.cellsZ) return;
        beginApi("setBlockLight");
        try {
            lightField.setManual(cx, cy, cz, level);
            markLightCell(cx, cy, cz);
        } finally { commitApi(); }
    }

    /** Sky light at a 1-unit cell coordinate (0..15). */
    public int skyLight(int cellX, int cellY, int cellZ) { return lightField.sky(cellX, cellY, cellZ); }
    /** Block light at a 1-unit cell coordinate (0..15). */
    public int blockLight(int cellX, int cellY, int cellZ) { return lightField.block(cellX, cellY, cellZ); }
    /** Stronger of the two channels at a 1-unit cell coordinate. */
    public int lightLevel(int cellX, int cellY, int cellZ) {
        return lightField.combined(cellX, cellY, cellZ);
    }

    /** Gamma applied to the 0..15 light value before it reaches the shader. */
    public void lightCurve(float gamma) { lightCurve = Mathf.clamp(gamma, 0.1f, 8f); remeshAll(); }
    public float lightCurve() { return lightCurve; }
    public void skyLightStrength(float strength) {
        skyLightStrength = Mathf.clamp(strength, 0f, 4f); remeshAll();
    }
    public float skyLightStrength() { return skyLightStrength; }
    public void blockLightColor(Color color) {
        blockLightColor = color == null ? Color.rgb(1f, 0.72f, 0.42f)
                : Color.rgb(color.r, color.g, color.b);
        remeshAll();
    }
    public Color blockLightColor() { return blockLightColor; }

    /** Requests a complete relight on a worker. Returns the generation of that request. */
    public long relight() {
        lightingFull = true;
        pendingLightCells.clear();
        return queueLighting();
    }

    /** Polls worker relight results on the render thread. Never blocks. */
    public boolean applyLighting() {
        boolean applied = false;
        LightingJob job;
        while ((job = lightingResults.poll()) != null) {
            lightingScheduled = false;
            if (job.generation < lightingAppliedGeneration) continue;
            lightField.copyResultsFrom(job.field);
            lightingAppliedGeneration = job.generation;
            lightingLastMs = job.ms;
            lightingBuilds++;
            remeshAll();
            applied = true;
        }
        if (lightingDirty && !lightingScheduled) queueLighting();
        return applied;
    }

    /** Generation of the last published lighting result; package-private for deterministic tests. */
    long lightingAppliedGeneration() { return lightingAppliedGeneration; }

    public String lightingStats() {
        return String.format("light cells=%dx%dx%d gen=%d builds=%d last=%.2fms bytes=%d",
                lightField.cellsX, lightField.cellsY, lightField.cellsZ, lightingAppliedGeneration,
                lightingBuilds, lightingLastMs, lightField.chunkMemoryBytes());
    }

    /** Test-only snapshot accessor kept package-private so lighting stays an internal detail. */
    LightingField lightSnapshot() { return lightField.snapshot(); }

    public long revision() { return revision; }

    // ---------------------------------------------------------------- internals

    private ChunkMesh snapshot(Chunk c) {
        snapshotScratch.clear();
        snapshotBox.set(Grid.toUnit(c.minVx()), Grid.toUnit(c.minVy()), Grid.toUnit(c.minVz()),
                Grid.toUnit(c.maxVx()), Grid.toUnit(c.maxVy()), Grid.toUnit(c.maxVz()));
        overlap(snapshotBox, snapshotScratch);
        PlacedBlock[] copy = snapshotScratch.toArray(new PlacedBlock[0]);

        haloScratch.clear();
        snapshotHaloBox.set(c.minVx() - 1, c.minVy() - 1, c.minVz() - 1,
                c.maxVx() + 1, c.maxVy() + 1, c.maxVz() + 1);
        overlapVoxel(snapshotHaloBox, haloScratch);
        PlacedBlock[] halo = haloScratch.toArray(new PlacedBlock[0]);

        int n = ChunkMesh.HALO_CELLS;
        byte[] sky = new byte[n * n * n];
        byte[] block = new byte[n * n * n];
        int bx = c.cx() * LightingField.CHUNK_CELLS - 1;
        int by = c.cy() * LightingField.CHUNK_CELLS - 1;
        int bz = c.cz() * LightingField.CHUNK_CELLS - 1;
        int i = 0;
        for (int y = 0; y < n; y++) for (int z = 0; z < n; z++) for (int x = 0; x < n; x++) {
            int p = lightField.packed(bx + x, by + y, bz + z);
            sky[i] = (byte) (p & 0x0F);
            block[i] = (byte) ((p >> 4) & 0x0F);
            i++;
        }
        return new ChunkMesh(c.cx(), c.cy(), c.cz(), c.generation(), lighting, copy, halo,
                sky, block, lightCurve, skyLightStrength,
                blockLightColor.r, blockLightColor.g, blockLightColor.b,
                null, null, 0, 0, 0);
    }

    private void beginApi(String description) {
        if (editDepth == 0) history.begin(description);
        editDepth++;
    }

    private void commitApi() {
        if (editDepth > 0 && --editDepth == 0) {
            flushDirty();
            if (lightingDirty && !lightingScheduled) queueLighting();
            history.end();
        }
    }

    private void flushDirty() {
        if (pendingDirty.isEmpty()) return;
        for (Long k : pendingDirty) {
            Chunk c = chunks.get(k);
            if (c != null) c.markDirty();
        }
        pendingDirty.clear();
    }

    private void markChunkDirty(Chunk c) {
        long k = chunkKey(c.cx(), c.cy(), c.cz());
        if (editDepth > 0) pendingDirty.add(k);
        else c.markDirty();
    }

    private void markDirtyFor(PlacedBlock b, boolean userEdit) {
        int minCx=Grid.chunkOfVoxel(b.vx), minCy=Grid.chunkOfVoxel(b.vy), minCz=Grid.chunkOfVoxel(b.vz);
        int maxCx=Grid.chunkOfVoxel(b.maxVx()-1), maxCy=Grid.chunkOfVoxel(b.maxVy()-1),
                maxCz=Grid.chunkOfVoxel(b.maxVz()-1);
        for (int cy=minCy;cy<=maxCy;cy++) for (int cz=minCz;cz<=maxCz;cz++) for (int cx=minCx;cx<=maxCx;cx++) {
            Chunk chunk = ensureChunk(cx,cy,cz, userEdit);
            markChunkDirty(chunk);
        }
        markLightDirtyFor(b);
    }

    // ------------------------------------------------------------ lighting internals

    private void markLightDirtyFor(PlacedBlock b) {
        int minX = Math.floorDiv(b.vx, Grid.VOXELS_PER_UNIT) - 1;
        int minY = Math.floorDiv(b.vy, Grid.VOXELS_PER_UNIT) - 1;
        int minZ = Math.floorDiv(b.vz, Grid.VOXELS_PER_UNIT) - 1;
        int maxX = Math.floorDiv(b.maxVx() - 1, Grid.VOXELS_PER_UNIT) + 1;
        int maxY = Math.floorDiv(b.maxVy() - 1, Grid.VOXELS_PER_UNIT) + 1;
        int maxZ = Math.floorDiv(b.maxVz() - 1, Grid.VOXELS_PER_UNIT) + 1;
        for (int y = minY; y <= maxY; y++)
            for (int z = minZ; z <= maxZ; z++)
                for (int x = minX; x <= maxX; x++) markLightCell(x, y, z);
    }

    private void markLightCell(int cellX, int cellY, int cellZ) {
        int i = LightingSolver.index(cellX, cellY, cellZ,
                lightField.cellsX, lightField.cellsY, lightField.cellsZ);
        if (i < 0) return;
        lightingDirty = true;
        if (pendingLightCells.size() < 64 * 1024) pendingLightCells.add(i);
        else lightingFull = true;
    }

    private PlacedBlock[] snapshotLightingBlocks() {
        PlacedBlock[] copy = new PlacedBlock[blocks.size()];
        int i = 0;
        for (PlacedBlock b : blocks.values()) {
            PlacedBlock c = new PlacedBlock();
            c.copyFrom(b);
            copy[i++] = c;
        }
        return copy;
    }

    private long queueLighting() {
        int[] cells = null;
        if (!lightingFull && !pendingLightCells.isEmpty()) {
            cells = new int[pendingLightCells.size()];
            int i = 0;
            for (int c : pendingLightCells) cells[i++] = c;
        }
        final int[] lightCells = cells;
        boolean full = lightingFull || lightCells == null;
        long generation = ++lightingGeneration;
        PlacedBlock[] blocksSnapshot = snapshotLightingBlocks();
        LightingField previous = lightField.snapshot();
        int sx = sizeVx, sy = sizeVy, sz = sizeVz;
        pendingLightCells.clear();
        lightingFull = false;
        lightingDirty = false;
        lightingScheduled = true;
        lightingExecutor.execute(() -> {
            long t0 = System.nanoTime();
            LightingSolver.Sources actual = LightingSolver.Sources.capture(
                    blocksSnapshot, previous, full ? null : lightCells, sx, sy, sz);
            LightingField result = LightingSolver.solve(actual);
            double ms = (System.nanoTime() - t0) / 1_000_000.0;
            lightingResults.add(new LightingJob(generation, result, ms));
        });
        return generation;
    }

    private static final class LightingJob {
        final long generation;
        final LightingField field;
        final double ms;
        LightingJob(long generation, LightingField field, double ms) {
            this.generation = generation; this.field = field; this.ms = ms;
        }
    }

    private Chunk ensureChunk(int cx, int cy, int cz, boolean userEdit) {
        long k = chunkKey(cx,cy,cz);
        Chunk chunk = chunks.get(k);
        if (chunk == null) {
            chunk = new Chunk(cx,cy,cz);
            chunk.attachLighting(lightField);
            chunks.put(k,chunk);
            chunkList.add(chunk);
        }
        if (userEdit) userModified.add(k);
        return chunk;
    }

    private void recordChange(long key, int vx,int vy,int vz,int sx,int sy,int sz,
                              BlockState before, BlockState after) {
        history.record(key, vx, vy, vz, sx, sy, sz, before, after);
    }

    /** Core placement with explicit footprint; used by edits, undo/redo and streaming. */
    private PlacedBlock putBlock(BlockState state, int vx, int vy, int vz,
                                 int sx, int sy, int sz, boolean gameplay,
                                 boolean record, boolean events, boolean userEdit) {
        if (state == null || state.type() == null || state.type() == BlockType.AIR) return null;
        if (!inBounds(vx, vy, vz, sx, sy, sz)) return null;
        long key = key(vx, vy, vz);
        PlacedBlock old = blocks.get(key);
        if (old != null) removeBlock(key, old, false, record, events, userEdit);
        PlacedBlock b = new PlacedBlock(state.type(), vx, vy, vz, state.rotation(), state.variant(),
                GLOBAL_REVISION.getAndIncrement());
        b.state = state.copy();
        b.sx = sx; b.sy = sy; b.sz = sz;
        blocks.put(key, b);
        revision++;
        if (record) recordChange(key, vx, vy, vz, sx, sy, sz,
                old == null ? null : old.state.copy(), b.state.copy());
        markDirtyFor(b, userEdit);
        if (events) fireBlockChanged(vx, vy, vz, old, b);
        if (gameplay) b.type.notifyPlace(b);
        return b;
    }

    private boolean removeBlock(long key, PlacedBlock b, boolean notify, boolean record,
                                boolean events, boolean userEdit) {
        if (!blocks.remove(key, b)) return false;
        revision++;
        if (record) recordChange(key, b.vx, b.vy, b.vz, b.sx, b.sy, b.sz,
                b.state.copy(), null);
        markDirtyFor(b, userEdit);
        if (events) fireBlockChanged(b.vx, b.vy, b.vz, b, null);
        if (notify) b.type.notifyBreak(b);
        return true;
    }

    private boolean remove(long key, PlacedBlock b, boolean notify) {
        return removeBlock(key, b, notify, true, true, true);
    }

    private void removeOverlapping(int vx,int vy,int vz, BlockType type) {
        List<PlacedBlock> found = overlapVoxel(vx,vy,vz,vx+type.sizeX(),vy+type.sizeY(),vz+type.sizeZ(),null);
        for (PlacedBlock b : found) remove(key(b.vx,b.vy,b.vz), b, true);
    }

    /** Applies a rotation/mirror transform to state and face remap on the 1/64 grid. */
    private static BlockState transformState(BlockState source, int rotation, int mirrorAxis) {
        BlockState s = source.copy().rotation((source.rotation() + rotation) & 3);
        int q = Math.floorMod(rotation, 4);
        if (q == 0 && mirrorAxis < 0) return s;
        int[] mapped = new int[6];
        for (int f = 0; f < 6; f++) {
            int t = rotateFaceY(f, q);
            if (mirrorAxis >= 0) t = mirrorFace(t, mirrorAxis);
            int srcFace = source.face(f);
            if (mirrorAxis >= 0) srcFace = mirrorFace(srcFace, mirrorAxis);
            mapped[t] = srcFace;
        }
        s.clearFaces();
        for (int f = 0; f < 6; f++) if (mapped[f] != f) s.face(f, mapped[f]);
        return s;
    }

    /** Quarter turns about +Y: +X -> +Z -> -X -> -Z -> +X; top/bottom unchanged. */
    private static int rotateFaceY(int face, int q) {
        if ((q & 3) == 0 || face == 2 || face == 3) return face;
        final int[] once = {4, 5, 2, 3, 1, 0};
        int f = face;
        for (int i = 0; i < (q & 3); i++) f = once[f];
        return f;
    }

    private static int mirrorFace(int face, int axis) {
        return switch (axis) {
            case 0 -> face == 0 ? 1 : face == 1 ? 0 : face;
            case 2 -> face == 4 ? 5 : face == 5 ? 4 : face;
            default -> face == 2 ? 3 : face == 3 ? 2 : face;
        };
    }

    private boolean inBounds(int vx,int vy,int vz,int sx,int sy,int sz) {
        return vx>=0 && vy>=0 && vz>=0 && vx+sx<=sizeVx && vy+sy<=sizeVy && vz+sz<=sizeVz;
    }

    private List<PlacedBlock> overlapVoxel(Aabb v, List<PlacedBlock> out) {
        return overlapVoxel((int)v.minX,(int)v.minY,(int)v.minZ,(int)v.maxX,(int)v.maxY,(int)v.maxZ,out);
    }

    private List<PlacedBlock> overlapVoxel(int minX,int minY,int minZ,int maxX,int maxY,int maxZ,
                                           List<PlacedBlock> out) {
        if (out == null) out = queryScratch;
        out.clear();
        for (PlacedBlock b : blocks.values()) {
            if (b.maxVx() > minX && b.vx < maxX && b.maxVy() > minY && b.vy < maxY
                    && b.maxVz() > minZ && b.vz < maxZ) out.add(b);
        }
        return out;
    }

    private static Aabb unitToVoxel(Aabb unit, Aabb out) {
        out.minX=(int)Math.floor(unit.minX*Grid.VOXELS_PER_UNIT);
        out.minY=(int)Math.floor(unit.minY*Grid.VOXELS_PER_UNIT);
        out.minZ=(int)Math.floor(unit.minZ*Grid.VOXELS_PER_UNIT);
        out.maxX=(int)Math.ceil(unit.maxX*Grid.VOXELS_PER_UNIT);
        out.maxY=(int)Math.ceil(unit.maxY*Grid.VOXELS_PER_UNIT);
        out.maxZ=(int)Math.ceil(unit.maxZ*Grid.VOXELS_PER_UNIT);
        return out;
    }

    /** M3b editing bounds are already voxel-space; max is exclusive. */
    private static Aabb voxelBounds(Aabb voxels, Aabb out) {
        out.minX=(int)Math.floor(voxels.minX);
        out.minY=(int)Math.floor(voxels.minY);
        out.minZ=(int)Math.floor(voxels.minZ);
        out.maxX=(int)Math.ceil(voxels.maxX);
        out.maxY=(int)Math.ceil(voxels.maxY);
        out.maxZ=(int)Math.ceil(voxels.maxZ);
        return out;
    }

    private static boolean rayBox(PlacedBlock b, Vec3 o, Vec3 d, float maxDist, float[] t, int[] face) {
        float minX=Grid.toUnit(b.vx), minY=Grid.toUnit(b.vy), minZ=Grid.toUnit(b.vz);
        float maxX=Grid.toUnit(b.maxVx()), maxY=Grid.toUnit(b.maxVy()), maxZ=Grid.toUnit(b.maxVz());
        float tmin=0f, tmax=maxDist;
        int axis=-1, entryFace=-1;

        if (Math.abs(d.x) < 1e-8f) {
            if (o.x < minX || o.x > maxX) return false;
        } else {
            float inv=1f/d.x;
            float t1=(minX-o.x)*inv, t2=(maxX-o.x)*inv;
            boolean swapped = t1 > t2;
            if (swapped) { float tmp=t1; t1=t2; t2=tmp; }
            if (t1>tmin) { tmin=t1; axis=0; entryFace=swapped ? 0 : 1; }
            tmax=Math.min(tmax,t2);
            if (tmin>tmax) return false;
        }
        if (Math.abs(d.y) < 1e-8f) {
            if (o.y < minY || o.y > maxY) return false;
        } else {
            float inv=1f/d.y;
            float t1=(minY-o.y)*inv, t2=(maxY-o.y)*inv;
            boolean swapped = t1 > t2;
            if (swapped) { float tmp=t1; t1=t2; t2=tmp; }
            if (t1>tmin) { tmin=t1; axis=1; entryFace=swapped ? 2 : 3; }
            tmax=Math.min(tmax,t2);
            if (tmin>tmax) return false;
        }
        if (Math.abs(d.z) < 1e-8f) {
            if (o.z < minZ || o.z > maxZ) return false;
        } else {
            float inv=1f/d.z;
            float t1=(minZ-o.z)*inv, t2=(maxZ-o.z)*inv;
            boolean swapped = t1 > t2;
            if (swapped) { float tmp=t1; t1=t2; t2=tmp; }
            if (t1>tmin) { tmin=t1; axis=2; entryFace=swapped ? 4 : 5; }
            tmax=Math.min(tmax,t2);
            if (tmin>tmax) return false;
        }
        if (tmin>maxDist) return false;
        if (axis<0) {
            // Origin started inside the block: report the face behind the motion.
            float ax=Math.abs(d.x), ay=Math.abs(d.y), az=Math.abs(d.z);
            if (ax>=ay && ax>=az) entryFace = d.x > 0f ? 1 : 0;
            else if (ay>=az) entryFace = d.y > 0f ? 3 : 2;
            else entryFace = d.z > 0f ? 5 : 4;
            tmin = 0f;
        }
        t[0]=tmin; t[1]=tmax;
        face[0]=entryFace;
        return true;
    }

    private static void setNormal(Vec3 n, int face) {
        switch (face) {
            case 0 -> n.set(1f,0f,0f);
            case 1 -> n.set(-1f,0f,0f);
            case 2 -> n.set(0f,1f,0f);
            case 3 -> n.set(0f,-1f,0f);
            case 4 -> n.set(0f,0f,1f);
            default -> n.set(0f,0f,-1f);
        }
    }

    private static void normalizeInto(Vec3 v, Vec3 out) {
        float len=(float)Math.sqrt(v.x*v.x+v.y*v.y+v.z*v.z);
        if (len<1e-8f) out.set(0f,0f,0f);
        else out.set(v.x/len,v.y/len,v.z/len);
    }

    private static void translate(Aabb src, Vec3 motion, float t, Aabb out) {
        out.minX=src.minX+motion.x*t; out.minY=src.minY+motion.y*t; out.minZ=src.minZ+motion.z*t;
        out.maxX=src.maxX+motion.x*t; out.maxY=src.maxY+motion.y*t; out.maxZ=src.maxZ+motion.z*t;
    }

    private static long key(int x,int y,int z) {
        return (((long)x & 0x1FFFFFL) << 42) | (((long)y & 0x1FFFFFL) << 21) | ((long)z & 0x1FFFFFL);
    }

    private static long chunkKey(int x,int y,int z) { return key(x,y,z); }

    /** Iterate blocks without allocation for internal systems. */
    public void forEachBlock(java.util.function.Consumer<PlacedBlock> cb) { blocks.values().forEach(cb); }
}
