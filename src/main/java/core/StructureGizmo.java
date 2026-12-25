package core;

import game.ecs.Vec3f;
import onestep.world.BlockType;
import onestep.world.Grid;
import onestep.world.Structure;
import onestep.world.StructureSource;
import onestep.math.Vec3;

import java.nio.file.Path;

/**
 * One in-engine structure wireframe. Its origin and size are integer voxel coordinates snapped
 * to one engine block (64 voxels = 1 world unit), so moving and resizing always land on the
 * same grid the voxel world uses.
 */
public final class StructureGizmo {
    private static final int MAX_SIZE = Grid.VOXELS_PER_UNIT * 64;

    private String name;
    private int vx, vy, vz;
    private int sx, sy, sz;
    private final BlockType fillType;
    private Structure structure;
    private Path sourcePath;
    private String status = "";

    // Reused by ray picking so viewport input does not allocate per frame.
    private final float[] rayOrigin = new float[3];
    private final float[] rayDirection = new float[3];
    private final float[] boxMin = new float[3];
    private final float[] boxMax = new float[3];

    public StructureGizmo(String name, int vx, int vy, int vz, int sx, int sy, int sz,
                          BlockType fillType, Path sourcePath) {
        this.name = name == null || name.isBlank() ? "structure" : name;
        this.vx = vx;
        this.vy = vy;
        this.vz = vz;
        this.sx = clampSize(sx);
        this.sy = clampSize(sy);
        this.sz = clampSize(sz);
        this.fillType = fillType;
        this.sourcePath = sourcePath;
        rebuild();
    }

    public String name() { return name; }
    public void setName(String name) {
        if (name != null && !name.isBlank()) {
            this.name = name;
            refreshStatus();
        }
    }

    public int vx() { return vx; }
    public int vy() { return vy; }
    public int vz() { return vz; }
    public int sx() { return sx; }
    public int sy() { return sy; }
    public int sz() { return sz; }

    public int[] region() { return new int[]{vx, vy, vz, vx + sx, vy + sy, vz + sz}; }

    public Structure structure() { return structure; }
    public void structure(Structure loaded) {
        if (loaded != null) {
            structure = loaded;
            refreshStatus();
        }
    }

    public void setRegionVoxel(int minX, int minY, int minZ, int sizeX, int sizeY, int sizeZ) {
        vx = minX; vy = minY; vz = minZ;
        sx = clampSize(sizeX); sy = clampSize(sizeY); sz = clampSize(sizeZ);
        refreshStatus();
    }

    public BlockType fillType() { return fillType; }
    public Path sourcePath() { return sourcePath; }
    public void sourcePath(Path sourcePath) { this.sourcePath = sourcePath; }

    public void moveBy(int dvx, int dvy, int dvz) {
        vx += dvx;
        vy += dvy;
        vz += dvz;
        refreshStatus();
    }

    /** Sets the minimum corner from world-unit coordinates, snapped to one voxel. */
    public void setWorldMin(float x, float y, float z) {
        vx = Grid.toVoxel(x);
        vy = Grid.toVoxel(y);
        vz = Grid.toVoxel(z);
        refreshStatus();
    }

    /** Sets the size from world-unit coordinates, snapped to one voxel. */
    public void setWorldSize(float x, float y, float z) {
        sx = clampSize(Grid.toVoxel(x));
        sy = clampSize(Grid.toVoxel(y));
        sz = clampSize(Grid.toVoxel(z));
        rebuild();
    }

    /** Resizes while keeping the opposite corner anchored. Bits 1/2/4 select min X/Y/Z. */
    public void resizeCorner(int corner, float worldX, float worldY, float worldZ) {
        int nx = Grid.toVoxel(worldX);
        int ny = Grid.toVoxel(worldY);
        int nz = Grid.toVoxel(worldZ);
        int oldMaxX = vx + sx, oldMaxY = vy + sy, oldMaxZ = vz + sz;
        if ((corner & 1) != 0) {
            vx = Math.min(nx, oldMaxX - 1);
            sx = clampSize(oldMaxX - vx);
        } else sx = clampSize(nx - vx);
        if ((corner & 2) != 0) {
            vy = Math.min(ny, oldMaxY - 1);
            sy = clampSize(oldMaxY - vy);
        } else sy = clampSize(ny - vy);
        if ((corner & 4) != 0) {
            vz = Math.min(nz, oldMaxZ - 1);
            sz = clampSize(oldMaxZ - vz);
        } else sz = clampSize(nz - vz);
        rebuild();
    }

    /** Rebuilds the authored block fill from the current region. */
    public void rebuild() {
        Structure next = Structure.create(name);
        if (fillType != null) {
            next.fill(fillType, new Vec3(0, 0, 0),
                    new Vec3(sx - 1, sy - 1, sz - 1));
        }
        next.connector("origin", new Vec3(0, 0, 0), 4);
        structure = next;
        refreshStatus();
    }

    /** Saves source JSON and compiles the sibling {@code .struct} cache. */
    public String save(Path source) {
        Path target = source == null ? sourcePath : source;
        if (target == null) return "No save path set for " + name;
        sourcePath = target;
        Path cache = StructureEditor.cachePath(target);
        String json = StructureSource.toJson(structure, region());
        StructureSource.saveJson(target, json);
        StructureSource.compile(json, cache, target.toString());
        return structure.blockCount() + " blocks -> " + target + " + " + cache;
    }

    /** Entry distance in world units, or -1 when the ray misses the wireframe box. */
    public float intersect(Camera.Ray ray) {
        rayOrigin[0] = ray.origin.x; rayOrigin[1] = ray.origin.y; rayOrigin[2] = ray.origin.z;
        rayDirection[0] = ray.direction.x; rayDirection[1] = ray.direction.y;
        rayDirection[2] = ray.direction.z;
        boxMin[0] = Grid.toUnit(vx); boxMin[1] = Grid.toUnit(vy); boxMin[2] = Grid.toUnit(vz);
        boxMax[0] = Grid.toUnit(vx + sx); boxMax[1] = Grid.toUnit(vy + sy);
        boxMax[2] = Grid.toUnit(vz + sz);
        float tMin = 0f, tMax = Float.MAX_VALUE;
        for (int i = 0; i < 3; i++) {
            if (Math.abs(rayDirection[i]) < 1e-7f) {
                if (rayOrigin[i] < boxMin[i] || rayOrigin[i] > boxMax[i]) return -1f;
                continue;
            }
            float t1 = (boxMin[i] - rayOrigin[i]) / rayDirection[i];
            float t2 = (boxMax[i] - rayOrigin[i]) / rayDirection[i];
            if (t1 > t2) { float t = t1; t1 = t2; t2 = t; }
            tMin = Math.max(tMin, t1);
            tMax = Math.min(tMax, t2);
            if (tMin > tMax) return -1f;
        }
        return tMin;
    }

    public Vec3f center() { return center(new Vec3f()); }

    /** Fills an existing vector with the box center for allocation-free editor math. */
    public Vec3f center(Vec3f out) {
        float inv = 1f / Grid.VOXELS_PER_UNIT;
        return out.set((vx + sx * 0.5f) * inv, (vy + sy * 0.5f) * inv,
                (vz + sz * 0.5f) * inv);
    }

    public float boundingRadius() {
        return Math.max(Grid.toUnit(Math.max(sx, Math.max(sy, sz))) * 0.5f, 1f);
    }

    public String status() { return status; }

    private void refreshStatus() {
        status = name + "  [" + vx + "," + vy + "," + vz + "] vox  "
                + sx + "x" + sy + "x" + sz + " vox  "
                + structure.blockCount() + " blocks authored";
    }

    private static int clampSize(int v) { return Math.max(1, Math.min(MAX_SIZE, v)); }
}
