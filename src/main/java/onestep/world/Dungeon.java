package onestep.world;

import onestep.core.GameException;
import onestep.math.Random;
import onestep.math.Vec3;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Deterministic connected dungeon layout.
 *
 * <p>Rooms are placed on a coarse grid, then each room except the first is joined to an earlier
 * room by a hashed parent link and an L-shaped corridor. Because every link points to a lower
 * room index, the resulting graph is a tree and all rooms are connected before any optional
 * extra links. Start/goal/doors are exposed in grid coordinates (y=1 is the doorway level).
 */
public final class Dungeon {
    /** Axis-aligned room rectangle in grid cells (x/z horizontal). */
    public static final class RoomBox {
        public final int x, z, w, h;
        RoomBox(int x, int z, int w, int h) { this.x = x; this.z = z; this.w = w; this.h = h; }
        public int x() { return x; }
        public int z() { return z; }
        public int width() { return w; }
        public int height() { return h; }
        public int centerX() { return x + w / 2; }
        public int centerZ() { return z + h / 2; }
        public Vec3 center() { return new Vec3(centerX(), 0f, centerZ()); }
        public int maxX() { return x + w - 1; }
        public int maxZ() { return z + h - 1; }
        @Override public String toString() { return "RoomBox(" + x + "," + z + " " + w + "x" + h + ")"; }
    }

    private static final long CORRIDOR_SALT = 0x434F525249444F52L;
    private static final int[][] NEIGHBORS = {
            {-1,-1},{0,-1},{1,-1},{-1,0},{1,0},{-1,1},{0,1},{1,1}
    };

    private final int gridW, gridH, roomCount, roomW, roomH;
    private final long seed;
    private final List<RoomBox> rooms = new ArrayList<>();
    private final List<Vec3> doors = new ArrayList<>();
    private final boolean[][] floor;
    private final boolean[][] wall;
    private final Vec3 start, goal;

    private Dungeon(int roomCount, int w, int h, long seed) {
        if (roomCount <= 0 || w <= 0 || h <= 0) {
            throw new GameException("Dungeon size must be positive: rooms=" + roomCount + " " + w + "x" + h);
        }
        this.roomCount = roomCount; this.roomW = w; this.roomH = h; this.seed = seed;
        int cols = (int) Math.ceil(Math.sqrt(roomCount));
        int spacing = Math.max(w, h) + 2;
        for (int i = 0; i < roomCount; i++) {
            int col = i % cols, row = i / cols;
            rooms.add(new RoomBox(2 + col * spacing, 2 + row * spacing, w, h));
        }
        int maxX = 4, maxZ = 4;
        for (RoomBox r : rooms) { maxX = Math.max(maxX, r.maxX() + 2); maxZ = Math.max(maxZ, r.maxZ() + 2); }
        gridW = maxX; gridH = maxZ;
        floor = new boolean[gridW][gridH];
        wall = new boolean[gridW][gridH];
        for (RoomBox r : rooms) carveRect(r.x, r.z, r.maxX(), r.maxZ());
        carveCorridors();
        buildWalls();
        Vec3 s = rooms.get(0).center(), g = rooms.get(rooms.size() - 1).center();
        start = new Vec3(s.x, 1f, s.z);
        goal = new Vec3(g.x, 1f, g.z);
    }

    public static Dungeon generate(int rooms, int w, int h, long seed) { return new Dungeon(rooms, w, h, seed); }

    /** Defensive list copy of room rectangles. */
    public List<RoomBox> rooms() { return roomList(); }

    public int roomCount() { return roomCount; }
    public int roomWidth() { return roomW; }
    public int roomHeight() { return roomH; }
    public int width() { return gridW; }
    public int height() { return gridH; }
    public long seed() { return seed; }

    /** Defensive list copy of room rectangles. */
    public List<RoomBox> roomList() { return new ArrayList<>(rooms); }

    /** Alias that matches the API wording; returns the same defensive copy. */
    public List<RoomBox> layout() { return roomList(); }

    public Vec3 start() { return new Vec3(start); }
    public Vec3 goal() { return new Vec3(goal); }
    public List<Vec3> doors() {
        List<Vec3> copy = new ArrayList<>(doors.size());
        for (Vec3 d : doors) copy.add(new Vec3(d));
        return copy;
    }

    /** Alias for {@link #walls()}. */
    public boolean[][] occupancy() { return walls(); }

    public boolean floorAt(int x, int z) { return x >= 0 && z >= 0 && x < gridW && z < gridH && floor[x][z]; }
    public boolean wallAt(int x, int z) { return x >= 0 && z >= 0 && x < gridW && z < gridH && wall[x][z]; }

    public boolean[][] floor() {
        boolean[][] copy = new boolean[gridW][];
        for (int i = 0; i < gridW; i++) copy[i] = floor[i].clone();
        return copy;
    }

    public boolean[][] walls() {
        boolean[][] copy = new boolean[gridW][];
        for (int i = 0; i < gridW; i++) copy[i] = wall[i].clone();
        return copy;
    }

    /** Builds floors at the origin height and doorway-height walls one block step above. */
    public void build(World world, BlockType wallType, BlockType floorType, Vec3 originVoxels) {
        build(world, wallType, floorType, originVoxels, Grid.VOXELS_PER_UNIT);
    }

    public void build(World world, BlockType wallType, BlockType floorType, Vec3 originVoxels, int voxelStep) {
        if (world == null || originVoxels == null) throw new GameException("Dungeon.build requires a world and origin");
        if (voxelStep <= 0) throw new GameException("Dungeon voxel step must be positive");
        int ox = Math.round(originVoxels.x), oy = Math.round(originVoxels.y), oz = Math.round(originVoxels.z);
        if (floorType != null && floorType != BlockType.AIR) {
            for (int x = 0; x < gridW; x++)
                for (int z = 0; z < gridH; z++)
                    if (floor[x][z]) world.place(floorType, ox + x * voxelStep, oy, oz + z * voxelStep);
        }
        if (wallType == null || wallType == BlockType.AIR) return;
        for (int x = 0; x < gridW; x++) {
            for (int z = 0; z < gridH; z++) {
                if (!wall[x][z]) continue;
                world.place(wallType, ox + x * voxelStep, oy + voxelStep, oz + z * voxelStep);
            }
        }
    }

    private void carveCorridors() {
        Set<Long> seenDoors = new HashSet<>();
        for (int i = 1; i < rooms.size(); i++) {
            RoomBox child = rooms.get(i);
            int parentIndex = Math.floorMod(Random.hash(i, 0, 0, seed ^ CORRIDOR_SALT), i);
            RoomBox parent = rooms.get(parentIndex);
            int sx = parent.centerX(), sz = parent.centerZ(), ex = child.centerX(), ez = child.centerZ();
            boolean xFirst = (Random.hash(i, 1, 0, seed ^ CORRIDOR_SALT) & 1) == 0;
            if (xFirst) {
                carveLine(sx, sz, ex, sz);
                carveLine(ex, sz, ex, ez);
            } else {
                carveLine(sx, sz, sx, ez);
                carveLine(sx, ez, ex, ez);
            }
            addDoor(parent, ex, sz, seenDoors);
            addDoor(child, ex, sz, seenDoors);
        }
    }

    private void addDoor(RoomBox r, int tx, int tz, Set<Long> seen) {
        int dx = Math.max(r.x, Math.min(r.maxX(), tx));
        int dz = Math.max(r.z, Math.min(r.maxZ(), tz));
        long key = (((long) dx & 0xFFFFF) << 20) | ((long) dz & 0xFFFFF);
        if (seen.add(key)) doors.add(new Vec3(dx, 1f, dz));
    }

    private void carveLine(int x1, int z1, int x2, int z2) {
        int steps = Math.max(Math.abs(x2 - x1), Math.abs(z2 - z1));
        for (int i = 0; i <= steps; i++) {
            float t = steps == 0 ? 0f : (float) i / steps;
            int x = Math.round(x1 + (x2 - x1) * t), z = Math.round(z1 + (z2 - z1) * t);
            carveRect(x, z, x, z);
        }
    }

    private void carveRect(int x1, int z1, int x2, int z2) {
        int loX = Math.max(0, Math.min(x1, x2)), hiX = Math.min(gridW - 1, Math.max(x1, x2));
        int loZ = Math.max(0, Math.min(z1, z2)), hiZ = Math.min(gridH - 1, Math.max(z1, z2));
        for (int x = loX; x <= hiX; x++) for (int z = loZ; z <= hiZ; z++) floor[x][z] = true;
    }

    private void buildWalls() {
        for (int x = 0; x < gridW; x++) {
            for (int z = 0; z < gridH; z++) {
                if (floor[x][z]) continue;
                boolean adjacent = false;
                for (int[] d : NEIGHBORS) {
                    int nx = x + d[0], nz = z + d[1];
                    if (nx >= 0 && nz >= 0 && nx < gridW && nz < gridH && floor[nx][nz]) { adjacent = true; break; }
                }
                wall[x][z] = adjacent;
            }
        }
    }

    @Override public String toString() {
        return "Dungeon(rooms=" + roomCount + ", grid=" + gridW + "x" + gridH + ", seed=" + seed + ")";
    }
}
