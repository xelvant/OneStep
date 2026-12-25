package onestep.world;

import onestep.internal.world.ChunkMesh;
import onestep.math.Aabb;

import java.util.function.Consumer;

/** One 16x16x16-block sparse region. Public handle; mesh data is internal. */
public final class Chunk {
    private static final Object NO_LOCK = new Object();

    private final int cx, cy, cz;
    private final Object lock = new Object();
    private final Aabb bounds;
    private ChunkMesh mesh;
    private long generation = 1;
    private int blockCount;
    private int layer;
    private boolean dirty = true, meshing, transparent;
    private LightingField lights;

    Chunk(int cx, int cy, int cz) {
        this.cx = cx; this.cy = cy; this.cz = cz;
        this.bounds = new Aabb(
                Grid.toUnit(cx * Grid.CHUNK_VOXELS), Grid.toUnit(cy * Grid.CHUNK_VOXELS),
                Grid.toUnit(cz * Grid.CHUNK_VOXELS),
                Grid.toUnit((cx + 1) * Grid.CHUNK_VOXELS), Grid.toUnit((cy + 1) * Grid.CHUNK_VOXELS),
                Grid.toUnit((cz + 1) * Grid.CHUNK_VOXELS));
    }

    public int cx() { return cx; }
    public int cy() { return cy; }
    public int cz() { return cz; }
    public Aabb bounds() { return bounds; }
    public Object lock() { return lock; }
    public int layer() { return layer; }
    public void setLayer(int n) { layer = n; }

    public long generation() { return generation; }
    public boolean isDirty() { return dirty; }
    public boolean isMeshed() { return mesh != null && !dirty; }
    public boolean isMeshing() { return meshing; }
    public boolean hasTransparent() { return transparent; }
    public int blockCount() { return blockCount; }
    public ChunkMesh mesh() { return mesh; }

    public void markDirty() {
        synchronized (lock) {
            dirty = true;
            generation++;
        }
    }

    void beginMeshing() { synchronized (lock) { meshing = true; } }

    void install(ChunkMesh built, int count, boolean hasTransparent, Consumer<ChunkMesh> sink) {
        synchronized (lock) {
            meshing = false;
            if (built.generation != generation) {
                dirty = true;
                return;
            }
            mesh = built;
            blockCount = count;
            transparent = hasTransparent;
            dirty = false;
        }
        if (sink != null) sink.accept(built);
    }

    public void forEachBlock(Consumer<PlacedBlock> cb) {
        if (cb == null || mesh == null) return;
        for (int i = 0; i < mesh.blocks.length; i++) cb.accept(mesh.blocks[i]);
    }

    /** Chunks are rebuilt from the world snapshot, so this only drops stale CPU cache data. */
    public void compact() {
        synchronized (lock) {
            if (mesh != null) mesh.releaseCpuCache();
        }
    }

    void attachLighting(LightingField field) { lights = field; }

    /** Combined light at a cell local to this chunk (0..15 on each axis). */
    public int lightLevel(int x, int y, int z) {
        if (lights == null) return 15;
        return lights.combined(cx * LightingField.CHUNK_CELLS + x,
                cy * LightingField.CHUNK_CELLS + y,
                cz * LightingField.CHUNK_CELLS + z);
    }

    public int minVx() { return cx * Grid.CHUNK_VOXELS; }
    public int minVy() { return cy * Grid.CHUNK_VOXELS; }
    public int minVz() { return cz * Grid.CHUNK_VOXELS; }
    public int maxVx() { return minVx() + Grid.CHUNK_VOXELS; }
    public int maxVy() { return minVy() + Grid.CHUNK_VOXELS; }
    public int maxVz() { return minVz() + Grid.CHUNK_VOXELS; }

    @Override public String toString() {
        return "Chunk(" + cx + "," + cy + "," + cz + ")";
    }
}
