package core;

import game.ecs.Vec3f;
import onestep.core.Log;
import onestep.world.BlockType;
import onestep.world.Connector;
import onestep.world.Grid;
import onestep.world.Structure;
import onestep.world.StructureSource;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.lwjgl.glfw.GLFW.*;

/**
 * Owns the in-engine structure wireframes. Only the small 3D boxes at the eight corners are
 * interactive: drag a box to resize by one voxel, or Shift-drag it to move the whole region by
 * one-voxel steps. Clicks inside a wireframe fall through to normal entity picking.
 */
public final class StructureEditor {
    private static final int DRAG_NONE = 0, DRAG_MOVE = 1, DRAG_RESIZE = 2;
    private static final float HANDLE_PX = 13f;
    private static final float HANDLE_HALF = 0.12f;
    private static final float[] CYAN = {0.25f, 0.9f, 1f, 0.85f};
    private static final float[] YELLOW = {1f, 0.88f, 0.25f, 0.95f};
    private static final float[] GRID = {0.25f, 0.9f, 1f, 0.24f};
    private static final float[] CORNER = {1f, 0.55f, 0.2f, 1f};
    private static final float[] CORNER_ACTIVE = {1f, 0.9f, 0.3f, 1f};
    private static final float[] CORNER_HOT = {1f, 1f, 0.88f, 1f};

    private static final Path SOURCE_DIR = Path.of("src", "main", "resources", "structures");
    private static final Path CACHE_DIR = Path.of("build", "generated", "structure-cache");

    private final List<StructureGizmo> gizmos = new ArrayList<>();
    private StructureGizmo selected;
    private StructureGizmo dragGizmo;
    private int dragMode = DRAG_NONE, dragCorner;
    private final Vec3f dragStartHit = new Vec3f();
    private final Vec3f dragHit = new Vec3f();
    private final Vec3f dragCenter = new Vec3f();
    private int dragStartVx, dragStartVy, dragStartVz, dragStartSx, dragStartSy, dragStartSz;
    private final Vector3f planeNormal = new Vector3f(0f, 0f, 1f);
    private final Vector3f planePoint = new Vector3f();
    private final Camera.Ray scratchRay = new Camera.Ray(new Vec3f(), new Vec3f());
    private final Matrix4f viewScratch = new Matrix4f();
    private final Matrix4f projScratch = new Matrix4f();
    private final Vector4f clipScratch = new Vector4f();
    private final float[] cornerTmp = new float[3];
    private final float[] screenTmp = new float[2];
    private StructureGizmo handleGizmo, hoverGizmo;
    private int handleCorner = -1, hoverCorner = -1;
    private volatile String status = "";
    private final ExecutorService ioWorker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "onestep-structure-io");
        t.setDaemon(true);
        return t;
    });
    private final ConcurrentLinkedQueue<StructureGizmo> loadedQueue = new ConcurrentLinkedQueue<>();

    /** Spawns a new wireframe in front of the camera. */
    public StructureGizmo spawn(Camera camera) {
        Vector3f f = camera == null ? new Vector3f(0f, 0f, -1f) : camera.forward();
        float px = camera == null ? 0f : camera.position.x + f.x * 6f;
        float py = camera == null ? 1f : Math.max(0f, camera.position.y + f.y * 6f);
        float pz = camera == null ? -6f : camera.position.z + f.z * 6f;
        return spawn("structure_" + (gizmos.size() + 1), px, py, pz, 4f, 3f, 4f);
    }

    /** Spawns a wireframe at a world-unit position with a world-unit size. */
    public StructureGizmo spawn(String name, float x, float y, float z,
                                float sizeX, float sizeY, float sizeZ) {
        BlockType type = defaultType();
        StructureGizmo g = new StructureGizmo(name, Grid.toVoxel(x), Grid.toVoxel(y), Grid.toVoxel(z),
                Grid.toVoxel(sizeX), Grid.toVoxel(sizeY), Grid.toVoxel(sizeZ),
                type, sourcePath(name));
        gizmos.add(g);
        selected = g;
        status = "Spawned " + g.status();
        Log.info("StructureEditor: spawned %s", g.status());
        return g;
    }

    /** Default authoring path for a structure JSON source inside {@code resources/structures}. */
    public static Path sourcePath(String name) {
        return SOURCE_DIR.resolve(safeName(name) + ".structure.json");
    }

    /** Private generated-cache path; compiled {@code .struct} files never live in resources. */
    static Path cachePath(Path source) {
        String name = source.getFileName().toString();
        String base;
        if (name.endsWith(".structure.json")) {
            base = name.substring(0, name.length() - ".structure.json".length());
        } else {
            int i = name.lastIndexOf('.');
            base = i > 0 ? name.substring(0, i) : name;
        }
        return CACHE_DIR.resolve(base + ".struct");
    }

    /** Loads a JSON source (recompiling its cache when stale) as an editable wireframe. */
    public StructureGizmo load(Path source, Path cache) {
        StructureGizmo g = loadFromSource(source, cache);
        if (g != null) {
            gizmos.add(g);
            selected = g;
        }
        return g;
    }

    /**
     * Queues a JSON source load on the structure worker. The finished wireframe is inserted on
     * the next editor update, so scene state is only touched on the render thread.
     */
    public void loadAsync(Path source, Path cache) {
        if (source == null) return;
        ioWorker.execute(() -> {
            try {
                StructureGizmo g = loadFromSource(source, cache);
                if (g != null) loadedQueue.offer(g);
            } catch (RuntimeException e) {
                status = "Load failed: " + e.getMessage();
                Log.warn("StructureEditor: load failed: %s", e.getMessage());
            }
        });
    }

    private StructureGizmo loadFromSource(Path source, Path cache) {
        if (source == null) return null;
        Path compiled = cache != null ? cache : cachePath(source);
        Structure loaded = StructureSource.loadOrCompile(source, compiled);
        int[] region = null;
        try {
            region = StructureSource.region(Files.readString(source, StandardCharsets.UTF_8));
        } catch (IOException ignored) { }
        if (region == null) {
            onestep.math.Aabb b = loaded.bounds();
            region = new int[]{(int) b.minX, (int) b.minY, (int) b.minZ,
                    (int) b.maxX, (int) b.maxY, (int) b.maxZ};
        }
        StructureGizmo g = new StructureGizmo(loaded.name(), region[0], region[1], region[2],
                Math.max(1, region[3] - region[0]),
                Math.max(1, region[4] - region[1]),
                Math.max(1, region[5] - region[2]), defaultType(), source);
        g.structure(loaded);
        status = "Loaded " + source;
        Log.info("StructureEditor: loaded %s (%d blocks)", source, loaded.blockCount());
        return g;
    }

    /**
     * Queues JSON + {@code .struct} compilation on the structure worker. The render thread only
     * snapshots the structure in memory; no disk IO happens in the UI callback.
     */
    public void saveAsync(StructureGizmo g, Path source) {
        if (g == null) return;
        Path target = source != null ? source : g.sourcePath();
        if (target == null) {
            status = "No save path set for " + g.name();
            return;
        }
        g.sourcePath(target);
        String json = StructureSource.toJson(g.structure(), g.region());
        int blockCount = g.structure().blockCount();
        status = "Queued save " + target;
        ioWorker.execute(() -> {
            try {
                Path cache = cachePath(target);
                StructureSource.saveJson(target, json);
                StructureSource.compile(json, cache, target.toString());
                status = "Saved " + blockCount + " blocks -> " + target + " + " + cache;
            } catch (RuntimeException e) {
                status = "Save failed: " + e.getMessage();
                Log.warn("StructureEditor: save failed: %s", e.getMessage());
            }
        });
    }

    /** Shuts down the structure IO worker; call during renderer cleanup. */
    public void shutdown() {
        ioWorker.shutdown();
        try {
            ioWorker.awaitTermination(2, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    public List<StructureGizmo> gizmos() { return gizmos; }
    public StructureGizmo selected() { return selected; }
    public void select(StructureGizmo g) { selected = g; }
    public boolean dragging() { return dragMode != DRAG_NONE; }
    public String status() { return status; }

    public void deleteSelected() {
        if (selected == null) return;
        StructureGizmo victim = selected;
        gizmos.remove(victim);
        selected = null;
        if (dragGizmo == victim) cancelDrag();
        if (hoverGizmo == victim) { hoverGizmo = null; hoverCorner = -1; }
        if (handleGizmo == victim) { handleGizmo = null; handleCorner = -1; }
        status = "Deleted region " + victim.name();
        Log.info("StructureEditor: %s", status);
    }

    /**
     * Handles viewport interaction. Only corner boxes consume input; clicks inside a wireframe
     * return false so the standard entity picker can select whatever is inside it.
     */
    public boolean update(Input input, Camera camera, int width, int height, boolean overGui) {
        StructureGizmo loaded;
        while ((loaded = loadedQueue.poll()) != null) {
            gizmos.add(loaded);
            selected = loaded;
        }
        if (dragMode != DRAG_NONE) return updateDrag(input, camera, width, height);

        if (overGui || camera == null) {
            clearHover();
            return false;
        }

        pickBoxes(input, camera, width, height);
        hoverGizmo = handleGizmo;
        hoverCorner = handleCorner;

        if (input.wasClicked(GLFW_MOUSE_BUTTON_LEFT)) {
            if (handleGizmo == null) return false;
            selected = handleGizmo;
            if (input.isKeyDown(GLFW_KEY_LEFT_SHIFT) || input.isKeyDown(GLFW_KEY_RIGHT_SHIFT)) {
                beginMove(handleGizmo, input, camera, width, height);
            } else {
                beginResize(handleGizmo, handleCorner, input, camera, width, height);
            }
            input.consumeClick(GLFW_MOUSE_BUTTON_LEFT);
            return true;
        }
        return false;
    }

    private boolean updateDrag(Input input, Camera camera, int width, int height) {
        if (input.wasClicked(GLFW_MOUSE_BUTTON_RIGHT) || input.wasKeyPressed(GLFW_KEY_ESCAPE)) {
            cancelDrag();
            if (input.wasClicked(GLFW_MOUSE_BUTTON_RIGHT)) input.consumeClick(GLFW_MOUSE_BUTTON_RIGHT);
            return true;
        }
        if (!input.isMouseDown(GLFW_MOUSE_BUTTON_LEFT)) {
            status = (dragMode == DRAG_MOVE ? "Moved " : "Resized ") + dragGizmo.status();
            dragMode = DRAG_NONE;
            dragGizmo = null;
            return true;
        }
        if (!intersectPlane(input, camera, width, height, dragHit)) return true;
        if (dragMode == DRAG_MOVE) {
            int dvx = Grid.toVoxel(dragHit.x - dragStartHit.x);
            int dvy = Grid.toVoxel(dragHit.y - dragStartHit.y);
            int dvz = Grid.toVoxel(dragHit.z - dragStartHit.z);
            dragGizmo.setRegionVoxel(dragStartVx + dvx, dragStartVy + dvy, dragStartVz + dvz,
                    dragStartSx, dragStartSy, dragStartSz);
        } else {
            dragGizmo.resizeCorner(dragCorner, dragHit.x, dragHit.y, dragHit.z);
        }
        return true;
    }

    private void beginMove(StructureGizmo g, Input input, Camera camera, int width, int height) {
        dragGizmo = g;
        dragMode = DRAG_MOVE;
        g.center(dragCenter);
        planeNormal.set(camera.forward());
        planePoint.set(dragCenter.x, dragCenter.y, dragCenter.z);
        if (!intersectPlane(input, camera, width, height, dragStartHit)) dragStartHit.set(dragCenter);
        rememberRegion(g);
    }

    private void beginResize(StructureGizmo g, int corner, Input input, Camera camera,
                             int width, int height) {
        dragGizmo = g;
        dragMode = DRAG_RESIZE;
        dragCorner = corner;
        cornerWorld(g, corner, cornerTmp);
        planeNormal.set(camera.forward());
        planePoint.set(cornerTmp[0], cornerTmp[1], cornerTmp[2]);
        rememberRegion(g);
    }

    private void rememberRegion(StructureGizmo g) {
        dragStartVx = g.vx(); dragStartVy = g.vy(); dragStartVz = g.vz();
        dragStartSx = g.sx(); dragStartSy = g.sy(); dragStartSz = g.sz();
    }

    private void cancelDrag() {
        if (dragGizmo != null) {
            dragGizmo.setRegionVoxel(dragStartVx, dragStartVy, dragStartVz,
                    dragStartSx, dragStartSy, dragStartSz);
        }
        dragMode = DRAG_NONE;
        dragGizmo = null;
        status = "Drag cancelled";
    }

    private void clearHover() {
        handleGizmo = null;
        handleCorner = -1;
        hoverGizmo = null;
        hoverCorner = -1;
    }

    private boolean intersectPlane(Input input, Camera camera, int width, int height, Vec3f out) {
        camera.ray((float) input.mouseX, (float) input.mouseY, width, height, scratchRay);
        Vec3f o = scratchRay.origin, d = scratchRay.direction;
        float denom = planeNormal.x * d.x + planeNormal.y * d.y + planeNormal.z * d.z;
        if (Math.abs(denom) < 1e-5f) return false;
        float t = (planeNormal.x * (planePoint.x - o.x)
                + planeNormal.y * (planePoint.y - o.y)
                + planeNormal.z * (planePoint.z - o.z)) / denom;
        out.set(o.x + d.x * t, o.y + d.y * t, o.z + d.z * t);
        return true;
    }

    /** Finds the nearest projected corner box; writes the hit into {@code handle*}. */
    private boolean pickBoxes(Input input, Camera camera, int width, int height) {
        handleGizmo = null;
        handleCorner = -1;
        camera.view(viewScratch);
        camera.projection(projScratch, (float) width / Math.max(1, height));
        float bestD = HANDLE_PX;
        for (StructureGizmo g : gizmos) {
            for (int corner = 0; corner < 8; corner++) {
                cornerWorld(g, corner, cornerTmp);
                if (!project(cornerTmp[0], cornerTmp[1], cornerTmp[2], viewScratch, projScratch,
                        width, height)) continue;
                float dx = screenTmp[0] - (float) input.mouseX;
                float dy = screenTmp[1] - (float) input.mouseY;
                float d = (float) Math.sqrt(dx * dx + dy * dy);
                if (d < bestD) {
                    bestD = d;
                    handleGizmo = g;
                    handleCorner = corner;
                }
            }
        }
        return handleGizmo != null;
    }

    private static void cornerWorld(StructureGizmo g, int corner, float[] out) {
        float inv = 1f / Grid.VOXELS_PER_UNIT;
        out[0] = (corner & 1) != 0 ? g.vx() * inv : (g.vx() + g.sx()) * inv;
        out[1] = (corner & 2) != 0 ? g.vy() * inv : (g.vy() + g.sy()) * inv;
        out[2] = (corner & 4) != 0 ? g.vz() * inv : (g.vz() + g.sz()) * inv;
    }

    private boolean project(float x, float y, float z, Matrix4f view, Matrix4f proj,
                            int width, int height) {
        clipScratch.set(x, y, z, 1f).mul(view).mul(proj);
        if (clipScratch.w <= 1e-6f) return false;
        screenTmp[0] = (clipScratch.x / clipScratch.w * 0.5f + 0.5f) * width;
        screenTmp[1] = (clipScratch.y / clipScratch.w * 0.5f + 0.5f) * height;
        return true;
    }

    /** Adds all wireframe boxes, grid lines, connector arrows and corner boxes. */
    public void drawWireframe(GizmoRenderer out) {
        for (StructureGizmo g : gizmos) {
            boolean active = g == selected;
            float[] edge = active ? YELLOW : CYAN;
            float minX = Grid.toUnit(g.vx()), minY = Grid.toUnit(g.vy()), minZ = Grid.toUnit(g.vz());
            float maxX = Grid.toUnit(g.vx() + g.sx()), maxY = Grid.toUnit(g.vy() + g.sy()),
                    maxZ = Grid.toUnit(g.vz() + g.sz());
            drawBox(out, minX, minY, minZ, maxX, maxY, maxZ, edge);

            for (int i = Grid.VOXELS_PER_UNIT; i < g.sx(); i += Grid.VOXELS_PER_UNIT) {
                float x = minX + Grid.toUnit(i);
                line(out, x, maxY, minZ, x, maxY, maxZ, GRID);
                line(out, x, minY, maxZ, x, maxY, maxZ, GRID);
            }
            for (int i = Grid.VOXELS_PER_UNIT; i < g.sz(); i += Grid.VOXELS_PER_UNIT) {
                float z = minZ + Grid.toUnit(i);
                line(out, minX, maxY, z, maxX, maxY, z, GRID);
                line(out, minX, minY, z, maxX, minY, z, GRID);
            }
            for (int i = Grid.VOXELS_PER_UNIT; i < g.sy(); i += Grid.VOXELS_PER_UNIT) {
                float y = minY + Grid.toUnit(i);
                line(out, minX, y, maxZ, maxX, y, maxZ, GRID);
            }

            for (Connector c : g.structure().connectors()) {
                float ox = minX + c.rel.x / (float) Grid.VOXELS_PER_UNIT;
                float oy = minY + c.rel.y / (float) Grid.VOXELS_PER_UNIT;
                float oz = minZ + c.rel.z / (float) Grid.VOXELS_PER_UNIT;
                switch (Math.floorMod(c.facing, 6)) {
                    case 0 -> line(out, ox, oy, oz, ox + 0.6f, oy, oz, CORNER);
                    case 1 -> line(out, ox, oy, oz, ox - 0.6f, oy, oz, CORNER);
                    case 2 -> line(out, ox, oy, oz, ox, oy + 0.6f, oz, CORNER);
                    case 3 -> line(out, ox, oy, oz, ox, oy - 0.6f, oz, CORNER);
                    case 4 -> line(out, ox, oy, oz, ox, oy, oz + 0.6f, CORNER);
                    default -> line(out, ox, oy, oz, ox, oy, oz - 0.6f, CORNER);
                }
            }

            for (int corner = 0; corner < 8; corner++) {
                cornerWorld(g, corner, cornerTmp);
                boolean hot = (g == hoverGizmo && corner == hoverCorner)
                        || (g == dragGizmo && corner == dragCorner && dragMode != DRAG_NONE);
                float[] color = hot ? CORNER_HOT : active ? CORNER_ACTIVE : CORNER;
                drawCornerBox(out, cornerTmp[0], cornerTmp[1], cornerTmp[2], HANDLE_HALF, color);
            }
        }
    }

    private static void line(GizmoRenderer out, float ax, float ay, float az,
                             float bx, float by, float bz, float[] color) {
        out.addLine(ax, ay, az, bx, by, bz, color);
    }

    private static void drawCornerBox(GizmoRenderer out, float x, float y, float z,
                                      float half, float[] color) {
        float x0 = x - half, x1 = x + half;
        float y0 = y - half, y1 = y + half;
        float z0 = z - half, z1 = z + half;
        line(out, x0,y0,z0, x1,y0,z0, color);
        line(out, x1,y0,z0, x1,y0,z1, color);
        line(out, x1,y0,z1, x0,y0,z1, color);
        line(out, x0,y0,z1, x0,y0,z0, color);
        line(out, x0,y1,z0, x1,y1,z0, color);
        line(out, x1,y1,z0, x1,y1,z1, color);
        line(out, x1,y1,z1, x0,y1,z1, color);
        line(out, x0,y1,z1, x0,y1,z0, color);
        line(out, x0,y0,z0, x0,y1,z0, color);
        line(out, x1,y0,z0, x1,y1,z0, color);
        line(out, x1,y0,z1, x1,y1,z1, color);
        line(out, x0,y0,z1, x0,y1,z1, color);
    }

    private static void drawBox(GizmoRenderer out, float x0, float y0, float z0,
                                float x1, float y1, float z1, float[] color) {
        line(out, x0,y0,z0, x1,y0,z0, color);
        line(out, x1,y0,z0, x1,y0,z1, color);
        line(out, x1,y0,z1, x0,y0,z1, color);
        line(out, x0,y0,z1, x0,y0,z0, color);
        line(out, x0,y1,z0, x1,y1,z0, color);
        line(out, x1,y1,z0, x1,y1,z1, color);
        line(out, x1,y1,z1, x0,y1,z1, color);
        line(out, x0,y1,z1, x0,y1,z0, color);
        line(out, x0,y0,z0, x0,y1,z0, color);
        line(out, x1,y0,z0, x1,y1,z0, color);
        line(out, x1,y0,z1, x1,y1,z1, color);
        line(out, x0,y0,z1, x0,y1,z1, color);
    }

    private static BlockType defaultType() {
        BlockType t = BlockType.byName("wire_stone");
        if (t != null) return t;
        for (BlockType candidate : BlockType.all()) {
            if (candidate != BlockType.AIR) return candidate;
        }
        return null;
    }

    private static String safeName(String name) {
        return name.replaceAll("[^A-Za-z0-9_-]", "_");
    }
}
