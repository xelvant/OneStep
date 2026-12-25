package onestep.gfx;

import onestep.internal.gfx3d.Draw3DQueue;
import onestep.math.Aabb;
import onestep.math.Color;
import onestep.math.Mat4;
import onestep.math.Quat;
import onestep.math.Vec2;
import onestep.math.Vec3;

/**
 * Immediate-mode 3D drawing. Calls queue CPU geometry for the current frame; the
 * renderer expands lines into shaded cylindrical tubes and submits them in the HDR pass.
 * {@link #setLineWidth(float)} is the cylinder diameter in world units. Solid
 * primitives use a neutral lit material and respond to scene lights unless
 * {@link #setUnlit(boolean)} is enabled; use {@link #box(onestep.math.Aabb, Material)}
 * when roughness, metallic or albedo tint must be controlled per shape.
 *
 * <p>State is frame-scoped: set it again after each {@code frame.canvas()} reset.</p>
 */
public final class Draw3D {
    public static final int BLEND_NONE = Draw3DQueue.BLEND_NONE;
    public static final int BLEND_ALPHA = Draw3DQueue.BLEND_ALPHA;
    public static final int BLEND_ADD = Draw3DQueue.BLEND_ADD;

    public static final int CULL_NONE = Draw3DQueue.CULL_NONE;
    public static final int CULL_BACK = Draw3DQueue.CULL_BACK;
    public static final int CULL_FRONT = Draw3DQueue.CULL_FRONT;

    private Draw3D() { }

    public static void setLayer(int layer) { Draw3DQueue.setLayer(layer); }
    public static void setBlend(int mode) { Draw3DQueue.setBlend(mode); }
    public static void setDepthTest(boolean enabled) { Draw3DQueue.setDepthTest(enabled); }
    public static void setCull(int mode) { Draw3DQueue.setCull(mode); }
    public static void setUnlit(boolean enabled) { Draw3DQueue.setUnlit(enabled); }
    public static void setLineWidth(float width) { Draw3DQueue.setLineWidth(width); }
    public static void resetState() { Draw3DQueue.resetState(); }

    public static void line(Vec3 a, Vec3 b, Color color) { Draw3DQueue.line(a, b, color); }
    public static void line(Vec3 a, Vec3 b, Color color, float width) { Draw3DQueue.line(a, b, color, width); }
    public static void line(float ax, float ay, float az, float bx, float by, float bz,
                            Color color, float width) {
        Draw3DQueue.line(ax, ay, az, bx, by, bz, color.r, color.g, color.b, color.a, width);
    }
    public static void ray(Vec3 origin, Vec3 direction, float length, Color color) {
        Draw3DQueue.ray(origin, direction, length, color);
    }

    public static void triangle(Vec3 a, Vec3 b, Vec3 c, Color color) { Draw3DQueue.triangle(a, b, c, color); }
    public static void quad(Vec3 a, Vec3 b, Vec3 c, Vec3 d, Color color) {
        Draw3DQueue.quad(a, b, c, d, color);
    }
    public static void polygon(Vec3[] points, int count, Color color) { Draw3DQueue.polygon(points, count, color); }

    public static void box(Aabb box, Color color) { Draw3DQueue.box(box, color); }

    /**
     * Queues a box with an explicit PBR material. Unlike {@link #box(Aabb, Color)},
     * which uses a neutral lit material, this overload forwards roughness, metallic,
     * AO and albedo to the shared HDR batch.
     */
    public static void box(Aabb box, Material material) {
        if (box == null) return;
        BOX_CENTER.set((box.minX + box.maxX) * 0.5f,
                (box.minY + box.maxY) * 0.5f,
                (box.minZ + box.maxZ) * 0.5f);
        BOX_SIZE.set(Math.abs(box.maxX - box.minX),
                Math.abs(box.maxY - box.minY),
                Math.abs(box.maxZ - box.minZ));
        Mat4.compose(BOX_CENTER, IDENTITY_ROTATION, BOX_SIZE, BOX_MATRIX);
        mesh(UNIT_CUBE, material, BOX_MATRIX);
    }
    public static void wireBox(Aabb box, Color color) { Draw3DQueue.wireBox(box, color); }
    public static void sphere(Vec3 center, float radius, int segments, Color color) {
        Draw3DQueue.sphere(center, radius, segments, color);
    }
    public static void wireSphere(Vec3 center, float radius, int segments, Color color) {
        Draw3DQueue.wireSphere(center, radius, segments, color);
    }
    public static void disc(Vec3 center, Vec3 normal, float radius, int segments, Color color) {
        Draw3DQueue.disc(center, normal, radius, segments, color);
    }

    public static void axes(Vec3 origin, float length) { Draw3DQueue.axes(origin, length); }
    public static void arrow(Vec3 from, Vec3 to, Color color) { Draw3DQueue.arrow(from, to, color); }
    public static void arrow(Vec3 from, Vec3 to, Color color, float width) {
        Draw3DQueue.arrow(from, to, color, width);
    }
    public static void point(Vec3 pos, Color color, float size) { Draw3DQueue.point(pos, color, size); }
    public static void point(float x, float y, float z, Color color, float size) {
        Draw3DQueue.point(x, y, z, color, size);
    }
    public static void point(float x, float y, float z,
                             float r, float g, float b, float a, float size) {
        Draw3DQueue.point(x, y, z, r, g, b, a, size);
    }
    public static void text(String value, Vec3 pos, Color color, float size) {
        Draw3DQueue.text(value, pos, color, size);
    }
    public static void grid(Vec3 center, float extent, int divisions, Color color) {
        Draw3DQueue.grid(center, extent, divisions, color);
    }
    public static void frustum(Vec3 eye, Vec3 forward, Vec3 up, float fovY, float aspect,
                               float near, float far, Color color) {
        Draw3DQueue.frustum(eye, forward, up, fovY, aspect, near, far, color);
    }

    /** Queues a static/dynamic mesh into the shared HDR batch. Texture slots are recorded on the material. */
    public static void mesh(Mesh mesh, Material material, Mat4 transform) {
        if (mesh == null) return;
        boolean faceOnly = mesh.vertexCount() == 0;
        if (faceOnly && mesh.faces().isEmpty()) return;
        Material m = material == null ? DEFAULT_MATERIAL : material;
        onestep.math.Vec2 uvScale = m.uvScale();
        onestep.math.Vec2 uvOffset = m.uvOffset();
        int blend = m.alphaMode() == Material.AlphaMode.BLEND ? BLEND_ALPHA
                : m.alphaMode() == Material.AlphaMode.ADDITIVE ? BLEND_ADD : BLEND_NONE;
        int previous = setBlendForMaterial(blend);
        int previousCull = Draw3DQueue.active().cull();
        int previousFx = Draw3DQueue.active().fxMode();
        float previousRefraction = Draw3DQueue.active().refraction();
        float previousFrost = Draw3DQueue.active().frost();
        onestep.assets.Texture previousFrostTexture = Draw3DQueue.active().fxTexture();
        Draw3DQueue.setCull(m.doubleSided() ? CULL_NONE : CULL_BACK);
        Draw3DQueue.setFrostedGlass(m.frostedGlass(), m.refraction(), m.frost());
        Draw3DQueue.setFrostTexture(m.normalTexture() != null ? m.normalTexture() : m.albedoTexture());
        MATERIAL_TINT.set(m.albedoColor());
        MATERIAL_TINT.a *= m.alpha();
        float emissive = m.emissiveIntensity() == 0f ? 0f : m.emissiveIntensity();
        int alphaMode = switch (m.alphaMode()) {
            case CUTOUT -> 1;
            case BLEND, ADDITIVE -> 2;
            default -> 0;
        };
        if (!faceOnly) {
            // Imported/PBR meshes sample their full map set through the shared textured
            // pipeline. A material with a custom M5 shader keeps full control of its
            // own bindings, so only attach the shared atlas region otherwise.
            boolean shared = m.shader() == null;
            onestep.assets.TextureRegion albedo = shared ? m.albedoRegion() : null;
            onestep.assets.Texture normal = shared ? m.normalTexture() : null;
            onestep.assets.Texture roughness = shared ? m.roughnessTexture() : null;
            onestep.assets.Texture metallic = shared ? m.metallicTexture() : null;
            onestep.assets.Texture ao = shared ? m.aoTexture() : null;
            onestep.assets.Texture emissiveMap = shared ? m.emissiveTexture() : null;
            Draw3DQueue.mesh(mesh.vertices(), mesh.indices(), mesh.vertexCount(), mesh.indexCount(),
                    transform, MATERIAL_TINT, m.roughness(), m.metallic(), m.ao(), emissive,
                    uvScale.x, uvScale.y, uvOffset.x, uvOffset.y, m.shader(), m.name(),
                    albedo, albedo == null ? Draw3DQueue.UV_NONE : Draw3DQueue.UV_MESH,
                    normal, roughness, metallic, ao, emissiveMap, m.cutoff(), alphaMode);
        }
        // Faces ride the exact same transform and double-buffered queue as the mesh,
        // so textured decals can never be one frame behind the geometry that owns them.
        for (Mesh.Face face : mesh.faces()) {
            Draw3DQueue.setFrostTexture(face.region.texture);
            Draw3DQueue.mesh(face.vertices, face.indices, 4, 6, transform,
                    MATERIAL_TINT, m.roughness(), m.metallic(), m.ao(), emissive,
                    uvScale.x, uvScale.y, uvOffset.x, uvOffset.y,
                    null, null, face.region, Draw3DQueue.UV_FACE,
                    null, null, null, null, null, m.cutoff(), alphaMode);
        }
        Draw3DQueue.setFrostTexture(previousFrostTexture);
        Draw3DQueue.setFrostedGlass(previousFx == Draw3DQueue.FX_FROSTED_GLASS,
                previousRefraction, previousFrost);
        Draw3DQueue.setCull(previousCull);
        Draw3D.setBlend(previous);
    }

    public static void mesh(Mesh mesh, Material material, onestep.gfx.Transform transform) {
        mesh(mesh, material, transform == null ? null : transform.worldMatrix());
    }

    public static void mesh(Mesh mesh, Material material) { mesh(mesh, material, (Mat4) null); }

    public static void model(Model model, Mat4 transform) {
        if (model == null) return;
        for (int i = 0; i < model.meshes().size(); i++)
            mesh(model.meshes().get(i), model.material(i), transform);
    }
    public static void model(Model model, onestep.gfx.Transform transform) {
        model(model, transform == null ? null : transform.worldMatrix());
    }

    /** Draws every transform with one queued geometry append per mesh (one GPU draw per material variant). */
    public static void instanced(Mesh mesh, Material material, java.util.List<onestep.gfx.Transform> transforms) {
        if (mesh == null || transforms == null) return;
        for (int i = 0; i < transforms.size(); i++) mesh(mesh, material, transforms.get(i).worldMatrix());
    }

    public static void sprite(onestep.assets.Texture texture, Vec3 pos, Vec2 size, int billboardMode) {
        if (texture == null || size == null) return;
        float w = Math.max(0f, size.x) * 0.5f, h = Math.max(0f, size.y) * 0.5f;
        Color c = Color.rgba(1f, 1f, 1f, 1f);
        quad(new Vec3(pos.x - w, pos.y - h, pos.z), new Vec3(pos.x + w, pos.y - h, pos.z),
                new Vec3(pos.x + w, pos.y + h, pos.z), new Vec3(pos.x - w, pos.y + h, pos.z), c);
    }

    public static void text(String value, Vec3 pos, Object font, float size) {
        text(value, pos, Color.WHITE, size);
    }

    private static int setBlendForMaterial(int mode) {
        int previous = onestep.internal.gfx3d.Draw3DQueue.active().blend();
        setBlend(mode);
        return previous;
    }

    public static String stats() { return Draw3DQueue.stats(); }

    private static final Material DEFAULT_MATERIAL = Material.create("draw3d_default");

    /** Reused by {@link #box(Aabb, Material)} so the draw path allocates nothing per frame. */
    private static final Mesh UNIT_CUBE = Mesh.primitive(Primitive.CUBE);
    private static final Color MATERIAL_TINT = new Color();
    private static final Mat4 BOX_MATRIX = new Mat4();
    private static final Vec3 BOX_CENTER = new Vec3();
    private static final Vec3 BOX_SIZE = new Vec3();
    private static final Quat IDENTITY_ROTATION = new Quat();
}
