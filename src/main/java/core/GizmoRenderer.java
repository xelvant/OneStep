package core;

import game.ecs.AABB;
import game.ecs.Entity;
import game.ecs.LightEntity;
import game.ecs.Scene;
import game.ecs.Vec3f;
import onestep.core.Log;
import onestep.gfx.Light;
import onestep.world.Grid;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkCommandBuffer;
import vulkan.Buffer;
import vulkan.GraphicsPipeline;
import vulkan.ShaderManager;
import vulkan.VulkanContext;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

import static org.lwjgl.glfw.GLFW.GLFW_MOUSE_BUTTON_LEFT;
import static org.lwjgl.vulkan.VK10.*;

/**
 * Renders and drives the CryoTheatre-style transform gizmo. The host-side interaction lives in
 * {@link TransformGizmo}; this class supplies entity/light targets and draws the arrow, cube
 * and ring handle meshes plus the selection outline.
 */
public final class GizmoRenderer {
    public enum Mode { TRANSLATE, ROTATE, SCALE }

    private static final int VERTS_PER_LINE = 2;
    private static final int FLOATS_PER_VERTEX = 7; // pos3 + color4
    private static final int MAX_FLOATS = 1 << 18;

    /** Undo hooks invoked when a gizmo drag starts and finishes. */
    public interface HistoryHooks {
        void begin();
        void commit();
    }

    private VulkanContext ctx;
    private GraphicsPipeline linePipeline;
    private GraphicsPipeline meshPipeline;
    private float lineWidth = 1f;
    private final Buffer[] vertexBuffers = new Buffer[VulkanContext.MAX_FRAMES_IN_FLIGHT];
    private final List<Float> vertices = new ArrayList<>(2048);

    private Buffer arrowVb, arrowIb, cubeVb, cubeIb, ringVb, ringIb;
    private int arrowIndexCount, cubeIndexCount, ringIndexCount;

    private final TransformGizmo transform = new TransformGizmo();
    private Scene scene;
    private Object selection;
    private LightEntity locatorTarget;
    private HistoryHooks historyHooks;
    private StructureEditor structureEditor;

    public void init(VulkanContext context, long hdrRenderPass) {
        this.ctx = context;
        linePipeline = GraphicsPipeline.create(ctx.device, hdrRenderPass, 0,
                ShaderManager.loadSpv("shaders/gizmo_vert.spv"),
                ShaderManager.loadSpv("shaders/gizmo_frag.spv"),
                GraphicsPipeline.VertexFormat.LINE,
                false, false, true, VK_COMPARE_OP_ALWAYS, VK_PRIMITIVE_TOPOLOGY_LINE_LIST);
        meshPipeline = GraphicsPipeline.create(ctx.device, hdrRenderPass, 0,
                ShaderManager.loadSpv("shaders/gizmo_vert.spv"),
                ShaderManager.loadSpv("shaders/gizmo_frag.spv"),
                GraphicsPipeline.VertexFormat.LINE,
                false, false, true, VK_COMPARE_OP_ALWAYS, VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST);

        lineWidth = chooseLineWidth();
        if (!ctx.wideLinesAvailable) Log.warn("GizmoRenderer: wideLines unsupported; wireframes fall back to width 1");

        for (int i = 0; i < vertexBuffers.length; i++) {
            vertexBuffers[i] = Buffer.create(ctx.device, ctx.physicalDevice, MAX_FLOATS * Float.BYTES,
                    VK_BUFFER_USAGE_VERTEX_BUFFER_BIT,
                    VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT);
        }

        GizmoMeshes.MeshData arrow = GizmoMeshes.arrow();
        GizmoMeshes.MeshData cube = GizmoMeshes.cubeTip();
        GizmoMeshes.MeshData ring = GizmoMeshes.ring();
        arrowIndexCount = arrow.indices().length;
        cubeIndexCount = cube.indices().length;
        ringIndexCount = ring.indices().length;
        arrowVb = uploadVertices(arrow);
        arrowIb = uploadIndices(arrow);
        cubeVb = uploadVertices(cube);
        cubeIb = uploadIndices(cube);
        ringVb = uploadVertices(ring);
        ringIb = uploadIndices(ring);
    }

    /** Clamps the requested 3px wireframe width to the device's supported wide-line range. */
    private float chooseLineWidth() {
        if (!ctx.wideLinesAvailable) return 1f;
        float granularity = Math.max(1e-6f, ctx.lineWidthGranularity);
        float wanted = Math.round(3f / granularity) * granularity;
        return Math.max(1f, Math.min(ctx.maxLineWidth, wanted));
    }

    private Buffer uploadVertices(GizmoMeshes.MeshData data) {
        ByteBuffer host = MemoryUtil.memAlloc(data.vertices().length * Float.BYTES);
        host.asFloatBuffer().put(data.vertices());
        host.position(0).limit(data.vertices().length * Float.BYTES);
        Buffer buffer = Buffer.create(ctx.device, ctx.physicalDevice, host.remaining(),
                VK_BUFFER_USAGE_VERTEX_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT,
                VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);
        Buffer.upload(ctx.device, ctx.physicalDevice, ctx.commandPool, ctx.graphicsQueue, buffer, host);
        MemoryUtil.memFree(host);
        return buffer;
    }

    private Buffer uploadIndices(GizmoMeshes.MeshData data) {
        ByteBuffer host = MemoryUtil.memAlloc(data.indices().length * Integer.BYTES);
        host.asIntBuffer().put(data.indices());
        host.position(0).limit(data.indices().length * Integer.BYTES);
        Buffer buffer = Buffer.create(ctx.device, ctx.physicalDevice, host.remaining(),
                VK_BUFFER_USAGE_INDEX_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT,
                VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);
        Buffer.upload(ctx.device, ctx.physicalDevice, ctx.commandPool, ctx.graphicsQueue, buffer, host);
        MemoryUtil.memFree(host);
        return buffer;
    }

    /** Handles gizmo interaction. Call once per frame before rendering. */
    public void update(Input input, Camera camera, Scene currentScene, int width, int height,
                       boolean overUI) {
        this.scene = currentScene;

        TransformGizmo.Target target = targetFor(selection);
        transform.update(input, camera, width, height, target, overUI);

        if (!overUI && !transform.dragging && input.wasClicked(GLFW_MOUSE_BUTTON_LEFT)) {
            Camera.Ray ray = camera.ray((float) input.mouseX, (float) input.mouseY, width, height);
            Pick picked = pick(currentScene, ray);
            if (picked.locator) setLocatorTarget((LightEntity) picked.target);
            else setSelected(picked.target);
        }
    }

    public void endFrame(VkCommandBuffer cmd, Matrix4f view, Matrix4f proj) {
        Matrix4f viewProj = new Matrix4f(proj).mul(view);
        buildGeometry();

        if (selection != null) drawHandles(cmd, viewProj);

        int count = Math.min(vertices.size(), MAX_FLOATS);
        if (count > 0) {
            int frame = ctx.currentFrame;
            Buffer buffer = vertexBuffers[frame];
            try (MemoryStack stack = MemoryStack.stackPush()) {
                org.lwjgl.PointerBuffer pp = stack.mallocPointer(1);
                vkMapMemory(ctx.device, buffer.memory, 0, (long) count * Float.BYTES, 0, pp);
                ByteBuffer mapped = MemoryUtil.memByteBuffer(pp.get(0), count * Float.BYTES);
                for (int i = 0; i < count; i++) mapped.putFloat(i * Float.BYTES, vertices.get(i));
                vkUnmapMemory(ctx.device, buffer.memory);

                long[] offsets = {0};
                vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, linePipeline.pipeline);
                vkCmdSetLineWidth(cmd, lineWidth);
                ByteBuffer pc = stack.malloc(80);
                viewProj.get(0, pc);
                pc.putFloat(64, 1f).putFloat(68, 1f).putFloat(72, 1f).putFloat(76, 1f);
                pc.position(80).flip();
                vkCmdPushConstants(cmd, linePipeline.layout,
                        VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT, 0, pc);
                vkCmdBindVertexBuffers(cmd, 0, new long[]{buffer.buffer}, offsets);
                vkCmdDraw(cmd, count / FLOATS_PER_VERTEX, 1, 0, 0);
            }
        }
    }

    private void drawHandles(VkCommandBuffer cmd, Matrix4f viewProj) {
        Buffer vertexBuffer;
        Buffer indexBuffer;
        int indexCount;
        switch (transform.mode) {
            case ROTATE -> { vertexBuffer = ringVb; indexBuffer = ringIb; indexCount = ringIndexCount; }
            case SCALE -> { vertexBuffer = cubeVb; indexBuffer = cubeIb; indexCount = cubeIndexCount; }
            default -> { vertexBuffer = arrowVb; indexBuffer = arrowIb; indexCount = arrowIndexCount; }
        }

        try (MemoryStack stack = MemoryStack.stackPush()) {
            vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, meshPipeline.pipeline);
            for (TransformGizmo.Axis axis : TransformGizmo.Axis.values()) {
                boolean highlight = transform.hoveredAxis == axis || transform.activeAxis == axis;
                boolean dimmed = transform.dragging && transform.activeAxis != axis;
                float[] color = axisColor(axis);
                float intensity = highlight ? 1f : (dimmed ? 0.12f : 0.55f);

                Matrix4f model = new Matrix4f()
                        .translate(transform.origin)
                        .scale(transform.size)
                        .mul(axisAlignment(axis));
                ByteBuffer pc = stack.malloc(80);
                new Matrix4f(viewProj).mul(model).get(0, pc);
                pc.putFloat(64, color[0] * intensity);
                pc.putFloat(68, color[1] * intensity);
                pc.putFloat(72, color[2] * intensity);
                pc.putFloat(76, 1f);
                pc.position(80).flip();
                vkCmdPushConstants(cmd, meshPipeline.layout,
                        VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT, 0, pc);
                vkCmdBindVertexBuffers(cmd, 0, stack.longs(vertexBuffer.buffer), stack.longs(0));
                vkCmdBindIndexBuffer(cmd, indexBuffer.buffer, 0, VK_INDEX_TYPE_UINT32);
                vkCmdDrawIndexed(cmd, indexCount, 1, 0, 0, 0);
            }
        }
    }

    public void cleanup() {
        vkDeviceWaitIdle(ctx.device);
        for (Buffer b : vertexBuffers) if (b != null) b.destroy(ctx.device);
        destroyMeshBuffers();
        linePipeline.destroy(ctx.device);
        meshPipeline.destroy(ctx.device);
    }

    private void destroyMeshBuffers() {
        Buffer[] all = {arrowVb, arrowIb, cubeVb, cubeIb, ringVb, ringIb};
        for (Buffer b : all) if (b != null) b.destroy(ctx.device);
    }

    // ------------------------------------------------------------- selection

    public Object getSelection() { return selection; }
    /** Backwards-compatible alias used by the HUD and scene tree. */
    public Entity getSelected() { return getSelectedEntity(); }
    public Entity getSelectedEntity() { return selection instanceof Entity e ? e : null; }
    public LightEntity getSelectedLight() { return selection instanceof LightEntity l ? l : null; }
    public LightEntity getSelectedSpotlight() {
        LightEntity l = getSelectedLight();
        return l != null && l.isSpot() ? l : null;
    }
    public LightEntity getLocatorTarget() { return locatorTarget; }
    public Mode getMode() { return switch (transform.mode) {
        case ROTATE -> Mode.ROTATE;
        case SCALE -> Mode.SCALE;
        default -> Mode.TRANSLATE;
    }; }
    public void setMode(Mode mode) {
        transform.mode = switch (mode) {
            case ROTATE -> TransformGizmo.Mode.ROTATE;
            case SCALE -> TransformGizmo.Mode.SCALE;
            default -> TransformGizmo.Mode.TRANSLATE;
        };
    }
    public void setSelected(Object value) {
        selection = value;
        if (!(value instanceof LightEntity)) locatorTarget = null;
        else if (locatorTarget != value) locatorTarget = null;
    }
    public void setLocatorTarget(LightEntity light) {
        selection = light;
        locatorTarget = light != null && light.isSpot() ? light : null;
    }
    public void setHistoryHooks(HistoryHooks hooks) { this.historyHooks = hooks; }
    public void setStructureEditor(StructureEditor editor) { this.structureEditor = editor; }

    /** Adds one immediate line; used by the in-engine structure wireframes. */
    void addLine(Vec3f a, Vec3f b, float[] color) { line(a, b, color); }

    /** Allocation-free immediate line overload for per-frame wireframes. */
    void addLine(float ax, float ay, float az, float bx, float by, float bz, float[] color) {
        if (vertices.size() + VERTS_PER_LINE * FLOATS_PER_VERTEX > MAX_FLOATS) return;
        vertex(ax, ay, az, color);
        vertex(bx, by, bz, color);
    }

    private TransformGizmo.Target targetFor(Object value) {
        if (value instanceof Entity e) return new EntityTarget(e);
        if (value instanceof LightEntity l) {
            boolean locator = l == locatorTarget && l.isSpot();
            return new LightTarget(l, locator);
        }
        if (value instanceof StructureGizmo s) return new StructureTarget(s);
        return null;
    }

    private final class EntityTarget implements TransformGizmo.Target {
        final Entity entity;
        EntityTarget(Entity entity) { this.entity = entity; }

        public Vector3f position() {
            return new Vector3f(entity.position.x, entity.position.y, entity.position.z);
        }
        public Vector3f rotation() {
            return new Vector3f(entity.rotation.x, entity.rotation.y, entity.rotation.z);
        }
        public Vector3f scale() {
            return new Vector3f(entity.scale.x, entity.scale.y, entity.scale.z);
        }
        public void setPosition(Vector3f p) {
            scene.applyTransform(entity, new Vec3f(p.x, p.y, p.z),
                    entity.rotation.copy(), entity.scale.copy());
        }
        public void setRotation(Vector3f r) {
            scene.applyTransform(entity, entity.position.copy(),
                    new Vec3f(r.x, r.y, r.z), entity.scale.copy());
        }
        public void setScale(Vector3f s) {
            scene.applyTransform(entity, entity.position.copy(),
                    entity.rotation.copy(), new Vec3f(s.x, s.y, s.z));
        }
        public boolean allowRotateScale() { return true; }
        public void beginEdit() { if (historyHooks != null) historyHooks.begin(); }
        public void endEdit() { if (historyHooks != null) historyHooks.commit(); }
    }

    private final class LightTarget implements TransformGizmo.Target {
        final LightEntity light;
        final boolean locator;
        LightTarget(LightEntity light, boolean locator) {
            this.light = light;
            this.locator = locator;
        }

        private Vec3f storage() { return locator ? light.locator : light.position; }

        public Vector3f position() {
            Vec3f p = storage();
            return new Vector3f(p.x, p.y, p.z);
        }
        public Vector3f rotation() { return new Vector3f(); }
        public Vector3f scale() { return new Vector3f(1f, 1f, 1f); }
        public void setPosition(Vector3f p) {
            storage().set(p.x, p.y, p.z);
            light.recomputeSpot();
            Light publicLight = Light.of(light);
            if (publicLight != null) publicLight.syncFromBackend();
        }
        public void setRotation(Vector3f ignored) {}
        public void setScale(Vector3f ignored) {}
        public boolean allowRotateScale() { return false; }
        public void beginEdit() { if (historyHooks != null) historyHooks.begin(); }
        public void endEdit() {
            if (historyHooks != null) historyHooks.commit();
            Light publicLight = Light.of(light);
            if (publicLight != null) publicLight.syncFromBackend();
        }
    }

    /** Voxel structures translate and scale; rotation is accepted but has no visual effect. */
    private final class StructureTarget implements TransformGizmo.Target {
        final StructureGizmo structure;
        final Vec3f scratchCenter = new Vec3f();

        StructureTarget(StructureGizmo structure) { this.structure = structure; }

        public Vector3f position() {
            structure.center(scratchCenter);
            return new Vector3f(scratchCenter.x, scratchCenter.y, scratchCenter.z);
        }
        public Vector3f rotation() { return new Vector3f(); }
        public Vector3f scale() {
            return new Vector3f(Grid.toUnit(structure.sx()), Grid.toUnit(structure.sy()),
                    Grid.toUnit(structure.sz()));
        }
        public void setPosition(Vector3f p) {
            structure.setWorldMin(p.x - Grid.toUnit(structure.sx()) * 0.5f,
                    p.y - Grid.toUnit(structure.sy()) * 0.5f,
                    p.z - Grid.toUnit(structure.sz()) * 0.5f);
        }
        public void setRotation(Vector3f ignored) {}
        public void setScale(Vector3f s) { structure.setWorldSize(s.x, s.y, s.z); }
        public boolean allowRotateScale() { return true; }
        public void beginEdit() { if (historyHooks != null) historyHooks.begin(); }
        public void endEdit() { if (historyHooks != null) historyHooks.commit(); }
    }

    // ------------------------------------------------------------- geometry

    private static final class Pick {
        Object target;
        boolean locator;
        float t;

        Pick(Object target, boolean locator, float t) {
            this.target = target;
            this.locator = locator;
            this.t = t;
        }
    }

    /** Picks entities, lights (and spotlight locators), and structure regions. */
    private Pick pick(Scene currentScene, Camera.Ray ray) {
        Pick best = null;

        for (Entity e : currentScene.getAll()) {
            if (!e.visible) continue;
            float t = intersection(ray, e.worldBounds);
            if (t >= 0f && (best == null || t < best.t)) best = new Pick(e, false, t);
        }

        for (LightEntity l : currentScene.getAllLights()) {
            if (!l.enabled) continue;
            if (l.isSpot()) {
                float t = sphere(ray, l.locator, Math.max(0.35f, l.locatorRadius * 0.35f));
                if (t >= 0f && (best == null || t < best.t)) best = new Pick(l, true, t);
            }
            float t = sphere(ray, l.position, 0.5f);
            if (t >= 0f && (best == null || t < best.t)) best = new Pick(l, false, t);
        }

        if (structureEditor != null) {
            for (StructureGizmo s : structureEditor.gizmos()) {
                float t = s.intersect(ray);
                if (t >= 0f && (best == null || t < best.t)) best = new Pick(s, false, t);
            }
        }

        return best == null ? new Pick(null, false, Float.MAX_VALUE) : best;
    }

    /** Ray/sphere entry distance, or -1 when the ray misses. */
    private static float sphere(Camera.Ray ray, Vec3f center, float radius) {
        float ox = ray.origin.x - center.x;
        float oy = ray.origin.y - center.y;
        float oz = ray.origin.z - center.z;
        float b = ox * ray.direction.x + oy * ray.direction.y + oz * ray.direction.z;
        float c = ox * ox + oy * oy + oz * oz - radius * radius;
        float disc = b * b - c;
        if (disc < 0f) return -1f;
        float root = (float) Math.sqrt(disc);
        float t = -b - root;
        return t >= 0f ? t : (-b + root >= 0f ? 0f : -1f);
    }

    /** Slab test for the engine's entity bounds; returns entry distance or -1. */
    private static float intersection(Camera.Ray ray, AABB b) {
        if (b.isEmpty()) return -1f;
        float tmin = 0f, tmax = Float.MAX_VALUE;
        float[] o = {ray.origin.x, ray.origin.y, ray.origin.z};
        float[] d = {ray.direction.x, ray.direction.y, ray.direction.z};
        float[] lo = {b.minX, b.minY, b.minZ};
        float[] hi = {b.maxX, b.maxY, b.maxZ};
        for (int i = 0; i < 3; i++) {
            if (Math.abs(d[i]) < 1e-7f) {
                if (o[i] < lo[i] || o[i] > hi[i]) return -1f;
                continue;
            }
            float t1 = (lo[i] - o[i]) / d[i];
            float t2 = (hi[i] - o[i]) / d[i];
            if (t1 > t2) { float tmp = t1; t1 = t2; t2 = tmp; }
            tmin = Math.max(tmin, t1);
            tmax = Math.min(tmax, t2);
            if (tmin > tmax) return -1f;
        }
        return tmin;
    }

    private void buildGeometry() {
        vertices.clear();
        line(new Vec3f(), new Vec3f(3f, 0f, 0f), new float[]{1f, 0.22f, 0.22f, 0.9f});
        line(new Vec3f(), new Vec3f(0f, 3f, 0f), new float[]{0.25f, 1f, 0.3f, 0.9f});
        line(new Vec3f(), new Vec3f(0f, 0f, 3f), new float[]{0.3f, 0.55f, 1f, 0.9f});

        if (structureEditor != null) structureEditor.drawWireframe(this);

        if (selection == null) return;
        float[] yellow = {1f, 0.9f, 0.25f, 0.85f};
        if (selection instanceof Entity e) {
            box(e.worldBounds.center(), scaleHalf(e.worldBounds.size()), yellow);
        } else if (selection instanceof LightEntity l) {
            Vec3f p = l == locatorTarget ? l.locator : l.position;
            float r = l.isSpot() ? 0.35f : 0.25f;
            line(new Vec3f(p.x - r, p.y, p.z), new Vec3f(p.x + r, p.y, p.z), yellow);
            line(new Vec3f(p.x, p.y - r, p.z), new Vec3f(p.x, p.y + r, p.z), yellow);
            line(new Vec3f(p.x, p.y, p.z - r), new Vec3f(p.x, p.y, p.z + r), yellow);
            if (l.isSpot()) {
                Vec3f t = l.locator;
                line(l.position, new Vec3f(t.x, t.y, t.z), new float[]{1f, 0.8f, 0.25f, 0.55f});
            }
        } else if (selection instanceof StructureGizmo s) {
            Vec3f c = s.center(new Vec3f());
            float hx = Grid.toUnit(s.sx()) * 0.5f;
            float hy = Grid.toUnit(s.sy()) * 0.5f;
            float hz = Grid.toUnit(s.sz()) * 0.5f;
            box(c, new Vec3f(hx, hy, hz), yellow);
        }
    }

    private static Vec3f scaleHalf(Vec3f s) {
        return new Vec3f(Math.max(0.02f, s.x * 0.5f),
                         Math.max(0.02f, s.y * 0.5f),
                         Math.max(0.02f, s.z * 0.5f));
    }

    private void box(Vec3f center, Vec3f half, float[] color) {
        Vec3f[] c = new Vec3f[8];
        for (int i = 0; i < 8; i++) {
            c[i] = new Vec3f(center.x + ((i & 1) != 0 ? half.x : -half.x),
                             center.y + ((i & 2) != 0 ? half.y : -half.y),
                             center.z + ((i & 4) != 0 ? half.z : -half.z));
        }
        int[][] edges = {{0,1},{1,3},{3,2},{2,0},{4,5},{5,7},{7,6},{6,4},{0,4},{1,5},{2,6},{3,7}};
        for (int[] e : edges) line(c[e[0]], c[e[1]], color);
    }

    private void line(Vec3f a, Vec3f b, float[] color) {
        if (vertices.size() + VERTS_PER_LINE * FLOATS_PER_VERTEX > MAX_FLOATS) return;
        vertex(a, color);
        vertex(b, color);
    }

    private void vertex(Vec3f p, float[] color) {
        vertex(p.x, p.y, p.z, color);
    }

    private void vertex(float x, float y, float z, float[] color) {
        vertices.add(x); vertices.add(y); vertices.add(z);
        vertices.add(color[0]); vertices.add(color[1]); vertices.add(color[2]); vertices.add(color[3]);
    }

    private static Matrix4f axisAlignment(TransformGizmo.Axis axis) {
        return switch (axis) {
            case X -> new Matrix4f();
            case Y -> new Matrix4f().rotateZ((float) Math.PI / 2f);
            case Z -> new Matrix4f().rotateY(-(float) Math.PI / 2f);
        };
    }

    private static float[] axisColor(TransformGizmo.Axis axis) {
        return switch (axis) {
            case X -> new float[]{1f, 0.2f, 0.2f};
            case Y -> new float[]{0.2f, 1f, 0.2f};
            case Z -> new float[]{0.2f, 0.45f, 1f};
        };
    }
}
