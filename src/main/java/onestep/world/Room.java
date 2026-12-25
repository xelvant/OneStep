package onestep.world;

import onestep.core.GameException;
import onestep.math.Random;
import onestep.math.Vec3;

import java.util.ArrayList;
import java.util.List;

/**
 * Deterministic hollow room with seeded doorways.
 *
 * <p>Coordinates are grid cells: x/y/z are horizontal/vertical/depth indices starting at zero.
 * Layer {@code y=0} is the floor, {@code y>=1} walls are solid unless carved for a door.
 * Doors are picked from position/seed hashes, so the same seed always produces the same room.
 */
public final class Room {
    private static final long DOOR_SALT = 0x444F4F5253414C54L;

    private final int w, h, d;
    private final boolean[][][] wall;
    private final List<Vec3> doors = new ArrayList<>();

    private Room(int w, int h, int d, long seed) {
        if (w <= 0 || h <= 0 || d <= 0) throw new GameException("Room size must be positive: " + w + "x" + h + "x" + d);
        this.w = w; this.h = h; this.d = d;
        wall = new boolean[w][h][d];
        for (int x = 0; x < w; x++)
            for (int y = 0; y < h; y++)
                for (int z = 0; z < d; z++) wall[x][y][z] = true;
        for (int x = 1; x < w - 1; x++)
            for (int y = 1; y < h - 1; y++)
                for (int z = 1; z < d - 1; z++) wall[x][y][z] = false;
        carveDoors(seed);
    }

    public static Room generate(int w, int h, int d, long seed) { return new Room(w, h, d, seed); }

    public int width() { return w; }
    public int height() { return h; }
    public int depth() { return d; }

    /** Defensive copy indexed [x][y][z]; true means solid wall/floor cell. */
    public boolean[][][] walls() {
        boolean[][][] copy = new boolean[w][h][];
        for (int x = 0; x < w; x++)
            for (int y = 0; y < h; y++) copy[x][y] = wall[x][y].clone();
        return copy;
    }

    /** Alias for {@link #walls()}. */
    public boolean[][][] occupancy() { return walls(); }

    public boolean isWall(int x, int y, int z) {
        return x < 0 || y < 0 || z < 0 || x >= w || y >= h || z >= d || wall[x][y][z];
    }

    public boolean isFloor(int x, int y, int z) {
        return x >= 0 && y == 0 && z >= 0 && x < w && z < d;
    }

    public boolean isDoor(int x, int y, int z) {
        for (Vec3 p : doors) if (p.x == x && p.y == y && p.z == z) return true;
        return false;
    }

    public List<Vec3> doors() {
        List<Vec3> copy = new ArrayList<>(doors.size());
        for (Vec3 p : doors) copy.add(new Vec3(p));
        return copy;
    }

    public int doorCount() { return doors.size(); }

    /** Wall/floor helper: opens a cell and records it as a door. */
    public Room carveDoor(int x, int y, int z) {
        if (x < 0 || y < 0 || z < 0 || x >= w || y >= h || z >= d) {
            throw new GameException("Door outside room: " + x + "," + y + "," + z);
        }
        wall[x][y][z] = false;
        if (!isDoor(x, y, z)) doors.add(new Vec3(x, y, z));
        return this;
    }

    /** Wall/floor helper: explicitly sets a wall cell. */
    public Room setWall(int x, int y, int z, boolean solid) {
        if (x < 0 || y < 0 || z < 0 || x >= w || y >= h || z >= d) {
            throw new GameException("Wall outside room: " + x + "," + y + "," + z);
        }
        wall[x][y][z] = solid;
        if (solid) doors.removeIf(p -> p.x == x && p.y == y && p.z == z);
        return this;
    }

    /** Builds with one block step per grid cell (64 voxels for normal blocks). */
    public void build(World world, BlockType wallType, BlockType floorType, Vec3 originVoxels) {
        build(world, wallType, floorType, originVoxels, Grid.VOXELS_PER_UNIT);
    }

    public void build(World world, BlockType wallType, BlockType floorType, Vec3 originVoxels, int voxelStep) {
        if (world == null || originVoxels == null) throw new GameException("Room.build requires a world and origin");
        if (voxelStep <= 0) throw new GameException("Room voxel step must be positive");
        int ox = Math.round(originVoxels.x), oy = Math.round(originVoxels.y), oz = Math.round(originVoxels.z);
        if (floorType != null && floorType != BlockType.AIR) {
            for (int x = 0; x < w; x++)
                for (int z = 0; z < d; z++) world.place(floorType, ox + x * voxelStep, oy, oz + z * voxelStep);
        }
        if (wallType == null || wallType == BlockType.AIR) return;
        for (int y = 1; y < h; y++) {
            for (int x = 0; x < w; x++) {
                for (int z = 0; z < d; z++) {
                    if (wall[x][y][z]) world.place(wallType, ox + x * voxelStep, oy + y * voxelStep, oz + z * voxelStep);
                }
            }
        }
    }

    private void carveDoors(long seed) {
        if (w < 3 || h < 3 || d < 3) return;
        int doorY = 1;
        int zWest = 1 + Math.floorMod(Random.hash(0, doorY, 0, seed ^ DOOR_SALT), Math.max(1, d - 2));
        int zEast = 1 + Math.floorMod(Random.hash(1, doorY, 0, seed ^ DOOR_SALT), Math.max(1, d - 2));
        carveDoor(0, doorY, zWest);
        carveDoor(w - 1, doorY, zEast);
        if (d >= 5 && h >= 3) {
            int xNorth = 1 + Math.floorMod(Random.hash(2, doorY, 0, seed ^ DOOR_SALT), Math.max(1, w - 2));
            carveDoor(xNorth, doorY, 0);
        }
    }

    @Override public String toString() { return "Room(" + w + "x" + h + "x" + d + ", doors=" + doors.size() + ")"; }
}
