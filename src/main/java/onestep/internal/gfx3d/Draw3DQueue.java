package onestep.internal.gfx3d;

import onestep.assets.Texture;
import onestep.assets.TextureRegion;
import onestep.math.Aabb;
import onestep.math.Color;
import onestep.math.Mat4;
import onestep.math.Vec3;
import onestep.shader.Shader;

import java.util.Arrays;

/**
 * CPU-side immediate geometry queue for the public {@code Draw3D}/{@code Debug} facades.
 *
 * <p>Two frames are kept so that game code can keep appending while the render thread
 * records the previous frame. Every buffer is preallocated and reused; growth happens
 * only when a frame exceeds the previous largest frame. No Vulkan object or file IO is
 * touched here.</p>
 */
public final class Draw3DQueue {
    public static final int SOLID_VERTEX_FLOATS = 12; // pos3 normal3 uv2 color4
    public static final int LINE_FLOATS = 11;        // a3 b3 rgba4 width1
    public static final int TEXT_FLOATS = 9;         // pos3 size width rgba4

    public static final int BLEND_NONE = 0;
    public static final int BLEND_ALPHA = 1;
    public static final int BLEND_ADD = 2;

    public static final int CULL_NONE = 0;
    public static final int CULL_BACK = 1;
    public static final int CULL_FRONT = 2;

    /** How a textured solid's UVs are mapped into the texture atlas. */
    public static final int UV_NONE = 0;
    public static final int UV_FACE = 1;
    public static final int UV_MESH = 2;

    /** Per-command PBR maps, in descriptor binding order. */
    public static final int MAP_ALBEDO = 0;
    public static final int MAP_NORMAL = 1;
    public static final int MAP_ROUGHNESS = 2;
    public static final int MAP_METALLIC = 3;
    public static final int MAP_AO = 4;
    public static final int MAP_EMISSIVE = 5;
    public static final int MAP_COUNT = 6;

    /** Solid surface modes. Frosted glass is drawn in the dedicated scene-refraction pass. */
    public static final int FX_NONE = 0;
    public static final int FX_FROSTED_GLASS = 1;

    private static final Draw3DQueue INSTANCE = new Draw3DQueue();

    private FrameData active = new FrameData();
    private FrameData render = new FrameData();

    public static Draw3DQueue instance() { return INSTANCE; }

    /** Frame currently being filled by game code. */
    public static FrameData active() { return INSTANCE.active; }

    /** Immutable-for-this-frame snapshot consumed by the GPU pass. */
    public static FrameData renderData() { return INSTANCE.render; }

    /** Monotonic id of the current render snapshot; distinguishes frames that reuse a buffer slot. */
    private static long frameSerial;
    public static long frameSerial() { return frameSerial; }

    /** Called once at FrameGpu.beginFrame; swaps snapshots and clears the new active frame. */
    public static void swap() {
        FrameData t = INSTANCE.active;
        INSTANCE.active = INSTANCE.render;
        INSTANCE.render = t;
        INSTANCE.active.clear();
        frameSerial++;
    }

    /** Drops commands queued for a frame that the renderer skipped (for example, while minimized). */
    public static void discardActiveFrame() { INSTANCE.active.clear(); }

    /** Public render-state and geometry storage for one frame. */
    public static final class FrameData {
        public float[] solidVertices = new float[SOLID_VERTEX_FLOATS * 512];
        public int[] solidIndices = new int[2048];
        public int solidVertexCount, solidIndexCount;

        public int[] solidStart = new int[128];
        public int[] solidCount = new int[128];
        /** First vertex owned by this command; used to atlas-remap whole-mesh UVs. */
        public int[] solidVertexStart = new int[128];
        /** Number of vertices owned by this command (0 for welded face quads). */
        public int[] solidVertexCounts = new int[128];
        public int[] solidVariant = new int[128];
        public int[] solidLayer = new int[128];
        /** roughness, metallic, ao, emissive per solid command. */
        public float[] solidMaterial = new float[128 * 4];
        /** M5 compiled surface shader per solid command; {@code null} uses the shared pipeline. */
        public Shader[] solidShader = new Shader[128];
        /** Material name retained only for custom-shader error reporting. */
        public String[] solidMaterialName = new String[128];
        /** Non-null for textured geometry; drives the textured solid pipeline and atlas UVs. */
        public TextureRegion[] solidRegion = new TextureRegion[128];
        /** Six PBR maps per command in {@link #MAP_COUNT} order; {@code null} means neutral. */
        public Texture[] solidMaps = new Texture[128 * MAP_COUNT];
        /** Alpha cutoff and mode (0 opaque, 1 cutout, 2 blend) for the shared solid shader. */
        public float[] solidCutoff = new float[128];
        public int[] solidAlphaMode = new int[128];
        /** {@link #UV_FACE} for welded decal quads, {@link #UV_MESH} for full imported meshes. */
        public int[] solidUvMode = new int[128];
        /** Canonical 0..1 UVs for the four face vertices, copied before atlas remapping. */
        public float[] solidFaceUv = new float[128 * 8];
        /** {@link #FX_FROSTED_GLASS} commands are deferred until the opaque scene is complete. */
        public int[] solidFxMode = new int[128];
        /** Per-command refraction and frost blur radius in screen UV units. */
        public float[] solidFx = new float[128 * 2];
        /** Frost pattern sampled by the glass pass; independent from the face atlas UV region. */
        public Texture[] solidFxTexture = new Texture[128];
        /** Back-to-front command order and squared camera distance for the deferred glass pass. */
        public int[] glassOrder = new int[128];
        public float[] glassDistance = new float[128];
        public int glassCommands;
        public int solidCommands;

        public float[] lines = new float[LINE_FLOATS * 512];
        public int[] lineVariant = new int[256];
        public int[] lineLayer = new int[256];
        public int lineCount;

        public float[] text = new float[TEXT_FLOATS * 96];
        public String[] textValue = new String[96];
        public int[] textVariant = new int[96];
        public int[] textLayer = new int[96];
        public int textCount;

        private int layer;
        private int blend = BLEND_NONE;
        private boolean depthTest = true;
        private boolean unlit;
        private int cull = CULL_NONE;
        private int fxMode = FX_NONE;
        private float fxRefraction = 0.018f, fxFrost = 0.4f;
        private Texture fxTexture;
        private float lineWidth = 0.03f;

        public void clear() {
            solidVertexCount = 0;
            solidIndexCount = 0;
            for (int i = 0; i < solidCommands; i++) {
                solidShader[i] = null;
                solidMaterialName[i] = null;
                solidRegion[i] = null;
                solidFxTexture[i] = null;
                solidFxMode[i] = FX_NONE;
                for (int m = 0; m < MAP_COUNT; m++) solidMaps[i * MAP_COUNT + m] = null;
            }
            solidCommands = 0;
            glassCommands = 0;
            lineCount = 0;
            textCount = 0;
            resetState();
        }

        public final void resetState() {
            layer = 0;
            blend = BLEND_NONE;
            depthTest = true;
            unlit = false;
            cull = CULL_NONE;
            fxMode = FX_NONE;
            fxRefraction = 0.018f;
            fxFrost = 0.4f;
            fxTexture = null;
            lineWidth = 0.03f;
        }

        public int layer() { return layer; }
        public int blend() { return blend; }
        public boolean depthTest() { return depthTest; }
        public boolean unlit() { return unlit; }
        public int cull() { return cull; }
        public int fxMode() { return fxMode; }
        public float refraction() { return fxRefraction; }
        public float frost() { return fxFrost; }
        public Texture fxTexture() { return fxTexture; }
        public float lineWidth() { return lineWidth; }

        public void setFx(int mode, float refraction, float frost) {
            fxMode = mode == FX_FROSTED_GLASS ? FX_FROSTED_GLASS : FX_NONE;
            fxRefraction = Math.max(0f, Math.min(0.1f, refraction));
            fxFrost = Math.max(0f, Math.min(0.05f, frost));
        }

        /** depth bit 0, blend bits 1-2, cull bits 3-4, unlit bit 5. */
        public int variant() {
            return (depthTest ? 1 : 0) | (blend << 1) | (cull << 3) | (unlit ? 32 : 0);
        }

        private void ensureSolid(int vertices, int indices) {
            int needV = (solidVertexCount + vertices) * SOLID_VERTEX_FLOATS;
            if (solidVertices.length < needV) solidVertices = Arrays.copyOf(solidVertices, Math.max(needV, solidVertices.length * 2));
            int needI = solidIndexCount + indices;
            if (solidIndices.length < needI) solidIndices = Arrays.copyOf(solidIndices, Math.max(needI, solidIndices.length * 2));
        }

        private void ensureSolidCommand() {
            if (solidCommands < solidStart.length) return;
            int n = solidCommands * 2;
            solidStart = Arrays.copyOf(solidStart, n);
            solidCount = Arrays.copyOf(solidCount, n);
            solidVertexStart = Arrays.copyOf(solidVertexStart, n);
            solidVertexCounts = Arrays.copyOf(solidVertexCounts, n);
            solidVariant = Arrays.copyOf(solidVariant, n);
            solidLayer = Arrays.copyOf(solidLayer, n);
            solidMaterial = Arrays.copyOf(solidMaterial, n * 4);
            solidShader = Arrays.copyOf(solidShader, n);
            solidMaterialName = Arrays.copyOf(solidMaterialName, n);
            solidRegion = Arrays.copyOf(solidRegion, n);
            solidMaps = Arrays.copyOf(solidMaps, n * MAP_COUNT);
            solidCutoff = Arrays.copyOf(solidCutoff, n);
            solidAlphaMode = Arrays.copyOf(solidAlphaMode, n);
            solidUvMode = Arrays.copyOf(solidUvMode, n);
            solidFaceUv = Arrays.copyOf(solidFaceUv, n * 8);
            solidFxMode = Arrays.copyOf(solidFxMode, n);
            solidFx = Arrays.copyOf(solidFx, n * 2);
            solidFxTexture = Arrays.copyOf(solidFxTexture, n);
            glassOrder = Arrays.copyOf(glassOrder, n);
            glassDistance = Arrays.copyOf(glassDistance, n);
        }

        private void ensureLine() {
            int need = (lineCount + 1) * LINE_FLOATS;
            if (lines.length < need) lines = Arrays.copyOf(lines, Math.max(need, lines.length * 2));
            if (lineCount < lineVariant.length) return;
            int n = lineVariant.length * 2;
            lineVariant = Arrays.copyOf(lineVariant, n);
            lineLayer = Arrays.copyOf(lineLayer, n);
        }

        private void ensureText() {
            int need = (textCount + 1) * TEXT_FLOATS;
            if (this.text.length < need) this.text = Arrays.copyOf(this.text, Math.max(need, this.text.length * 2));
            if (textCount < textValue.length) return;
            int n = textValue.length * 2;
            textValue = Arrays.copyOf(textValue, n);
            textVariant = Arrays.copyOf(textVariant, n);
            textLayer = Arrays.copyOf(textLayer, n);
        }
    }

    private Draw3DQueue() { }

    // ------------------------------------------------------------------ state

    public static void setLayer(int layer) { active().layer = layer; }
    public static void setBlend(int mode) {
        active().blend = mode == Draw3DQueue.BLEND_ADD ? Draw3DQueue.BLEND_ADD
                : mode == Draw3DQueue.BLEND_ALPHA ? Draw3DQueue.BLEND_ALPHA : Draw3DQueue.BLEND_NONE;
    }
    public static void setDepthTest(boolean enabled) { active().depthTest = enabled; }
    public static void setCull(int mode) {
        active().cull = mode == Draw3DQueue.CULL_FRONT ? Draw3DQueue.CULL_FRONT
                : mode == Draw3DQueue.CULL_BACK ? Draw3DQueue.CULL_BACK : Draw3DQueue.CULL_NONE;
    }
    public static void setUnlit(boolean enabled) { active().unlit = enabled; }
    /** Marks subsequently queued solids as deferred frosted-glass draws. */
    public static void setFrostedGlass(boolean enabled, float refraction, float frost) {
        active().setFx(enabled ? FX_FROSTED_GLASS : FX_NONE, refraction, frost);
    }
    /** Selects the RG/B/A frost pattern for subsequently queued glass commands. */
    public static void setFrostTexture(Texture texture) { active().fxTexture = texture; }
    public static void setLineWidth(float width) { active().lineWidth = Math.max(0.001f, width); }
    public static void resetState() { active().resetState(); }

    // ------------------------------------------------------------------- lines

    public static void line(float ax, float ay, float az, float bx, float by, float bz,
                            Color color, float width) {
        FrameData f = active();
        f.ensureLine();
        int o = f.lineCount * Draw3DQueue.LINE_FLOATS;
        f.lines[o] = ax; f.lines[o + 1] = ay; f.lines[o + 2] = az;
        f.lines[o + 3] = bx; f.lines[o + 4] = by; f.lines[o + 5] = bz;
        f.lines[o + 6] = color.r; f.lines[o + 7] = color.g;
        f.lines[o + 8] = color.b; f.lines[o + 9] = color.a;
        f.lines[o + 10] = Math.max(0.001f, width);
        addLineCommand(f, f.variant(), f.layer);
    }

    public static void line(float ax, float ay, float az, float bx, float by, float bz,
                            float r, float g, float b, float a, float width) {
        FrameData f = active();
        f.ensureLine();
        int o = f.lineCount * Draw3DQueue.LINE_FLOATS;
        f.lines[o] = ax; f.lines[o + 1] = ay; f.lines[o + 2] = az;
        f.lines[o + 3] = bx; f.lines[o + 4] = by; f.lines[o + 5] = bz;
        f.lines[o + 6] = r; f.lines[o + 7] = g; f.lines[o + 8] = b; f.lines[o + 9] = a;
        f.lines[o + 10] = Math.max(0.001f, width);
        addLineCommand(f, f.variant(), f.layer);
    }

    public static void line(Vec3 a, Vec3 b, Color color) {
        line(a, b, color, active().lineWidth);
    }

    public static void line(Vec3 a, Vec3 b, Color color, float width) {
        line(a.x, a.y, a.z, b.x, b.y, b.z, color, width);
    }

    public static void ray(Vec3 origin, Vec3 direction, float length, Color color) {
        ray(origin, direction, length, color, active().lineWidth);
    }

    public static void ray(Vec3 origin, Vec3 direction, float length, Color color, float width) {
        float n = (float) Math.sqrt(direction.x * direction.x + direction.y * direction.y + direction.z * direction.z);
        if (n < 1e-8f || length <= 0f) return;
        line(origin.x, origin.y, origin.z,
                origin.x + direction.x / n * length,
                origin.y + direction.y / n * length,
                origin.z + direction.z / n * length, color, width);
    }

    // --------------------------------------------------------------- polygons

    public static void triangle(Vec3 a, Vec3 b, Vec3 c, Color color) {
        triangle(a.x, a.y, a.z, b.x, b.y, b.z, c.x, c.y, c.z, color);
    }

    public static void triangle(float ax, float ay, float az, float bx, float by, float bz,
                                float cx, float cy, float cz, Color color) {
        float ux = bx - ax, uy = by - ay, uz = bz - az;
        float vx = cx - ax, vy = cy - ay, vz = cz - az;
        float nx = uy * vz - uz * vy, ny = uz * vx - ux * vz, nz = ux * vy - uy * vx;
        float n = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (n < 1e-8f) return;
        nx /= n; ny /= n; nz /= n;
        FrameData f = active();
        f.ensureSolid(3, 3);
        int base = f.solidVertexCount;
        putSolidVertex(f, ax, ay, az, nx, ny, nz, 0f, 0f, color);
        putSolidVertex(f, bx, by, bz, nx, ny, nz, 1f, 0f, color);
        putSolidVertex(f, cx, cy, cz, nx, ny, nz, 0.5f, 1f, color);
        f.solidIndices[f.solidIndexCount++] = base;
        f.solidIndices[f.solidIndexCount++] = base + 1;
        f.solidIndices[f.solidIndexCount++] = base + 2;
        addSolidCommand(f, f.solidIndexCount - 3, 3, f.variant(), f.layer);
    }

    public static void quad(Vec3 a, Vec3 b, Vec3 c, Vec3 d, Color color) {
        triangle(a, b, c, color);
        triangle(a, c, d, color);
    }

    /** Convex planar polygon as a triangle fan; concave polygons need caller subdivision. */
    public static void polygon(Vec3[] points, int count, Color color) {
        if (points == null || count < 3) return;
        for (int i = 1; i + 1 < count; i++) triangle(points[0], points[i], points[i + 1], color);
    }

    // ------------------------------------------------------------ solid shapes

    public static void box(Aabb box, Color color) {
        float x0 = box.minX, y0 = box.minY, z0 = box.minZ;
        float x1 = box.maxX, y1 = box.maxY, z1 = box.maxZ;
        quad(x0, y0, z1, x1, y0, z1, x1, y1, z1, x0, y1, z1, color);
        quad(x1, y0, z0, x0, y0, z0, x0, y1, z0, x1, y1, z0, color);
        quad(x1, y0, z1, x1, y0, z0, x1, y1, z0, x1, y1, z1, color);
        quad(x0, y0, z0, x0, y0, z1, x0, y1, z1, x0, y1, z0, color);
        quad(x0, y1, z1, x1, y1, z1, x1, y1, z0, x0, y1, z0, color);
        quad(x0, y0, z0, x1, y0, z0, x1, y0, z1, x0, y0, z1, color);
    }

    public static void wireBox(Aabb box, Color color) {
        float x0 = box.minX, y0 = box.minY, z0 = box.minZ;
        float x1 = box.maxX, y1 = box.maxY, z1 = box.maxZ;
        line(x0, y0, z0, x1, y0, z0, color, active().lineWidth);
        line(x1, y0, z0, x1, y0, z1, color, active().lineWidth);
        line(x1, y0, z1, x0, y0, z1, color, active().lineWidth);
        line(x0, y0, z1, x0, y0, z0, color, active().lineWidth);
        line(x0, y1, z0, x1, y1, z0, color, active().lineWidth);
        line(x1, y1, z0, x1, y1, z1, color, active().lineWidth);
        line(x1, y1, z1, x0, y1, z1, color, active().lineWidth);
        line(x0, y1, z1, x0, y1, z0, color, active().lineWidth);
        line(x0, y0, z0, x0, y1, z0, color, active().lineWidth);
        line(x1, y0, z0, x1, y1, z0, color, active().lineWidth);
        line(x1, y0, z1, x1, y1, z1, color, active().lineWidth);
        line(x0, y0, z1, x0, y1, z1, color, active().lineWidth);
    }

    public static void sphere(Vec3 center, float radius, int segments, Color color) {
        if (radius <= 0f) return;
        int slices = Math.max(6, Math.min(64, segments));
        int rings = Math.max(4, slices / 2);
        FrameData f = active();
        f.ensureSolid((rings + 1) * (slices + 1), rings * slices * 6);
        int base = f.solidVertexCount;
        int indexStart = f.solidIndexCount;
        for (int y = 0; y <= rings; y++) {
            float v = (float) y / rings;
            float phi = v * (float) Math.PI;
            float sy = (float) Math.cos(phi), rr = (float) Math.sin(phi);
            for (int x = 0; x <= slices; x++) {
                float u = (float) x / slices;
                float theta = u * (float) (2.0 * Math.PI);
                float sx = (float) Math.cos(theta) * rr, sz = (float) Math.sin(theta) * rr;
                putSolidVertex(f, center.x + sx * radius, center.y + sy * radius, center.z + sz * radius,
                        sx, sy, sz, u, v, color);
            }
        }
        int row = slices + 1;
        for (int y = 0; y < rings; y++) {
            for (int x = 0; x < slices; x++) {
                int a = base + y * row + x;
                int b = a + 1;
                int c = a + row;
                int d = c + 1;
                f.solidIndices[f.solidIndexCount++] = a;
                f.solidIndices[f.solidIndexCount++] = c;
                f.solidIndices[f.solidIndexCount++] = b;
                f.solidIndices[f.solidIndexCount++] = b;
                f.solidIndices[f.solidIndexCount++] = c;
                f.solidIndices[f.solidIndexCount++] = d;
            }
        }
        addSolidCommand(f, indexStart, f.solidIndexCount - indexStart, f.variant(), f.layer);
    }

    public static void wireSphere(Vec3 center, float radius, int segments, Color color) {
        if (radius <= 0f) return;
        int slices = Math.max(6, Math.min(96, segments));
        circle(center, 1f, 0f, 0f, radius, slices, color);
        circle(center, 0f, 1f, 0f, radius, slices, color);
        circle(center, 0f, 0f, 1f, radius, slices, color);
    }

    public static void disc(Vec3 center, Vec3 normal, float radius, int segments, Color color) {
        int n = Math.max(3, Math.min(128, segments));
        float nl = (float) Math.sqrt(normal.x * normal.x + normal.y * normal.y + normal.z * normal.z);
        if (nl < 1e-8f) return;
        float nx = normal.x / nl, ny = normal.y / nl, nz = normal.z / nl;
        float ux = Math.abs(ny) < 0.9f ? 0f : 1f;
        float uy = Math.abs(ny) < 0.9f ? 1f : 0f;
        float uz = 0f;
        float ax = uy * nz - uz * ny, ay = uz * nx - ux * nz, az = ux * ny - uy * nx;
        float al = (float) Math.sqrt(ax * ax + ay * ay + az * az);
        ax /= al; ay /= al; az /= al;
        float bx = ny * az - nz * ay, by = nz * ax - nx * az, bz = nx * ay - ny * ax;
        for (int i = 0; i < n; i++) {
            float t0 = (float) (2.0 * Math.PI * i / n);
            float t1 = (float) (2.0 * Math.PI * (i + 1) / n);
            float c0 = (float) Math.cos(t0) * radius, s0 = (float) Math.sin(t0) * radius;
            float c1 = (float) Math.cos(t1) * radius, s1 = (float) Math.sin(t1) * radius;
            triangle(center.x, center.y, center.z,
                    center.x + ax * c0 + bx * s0, center.y + ay * c0 + by * s0, center.z + az * c0 + bz * s0,
                    center.x + ax * c1 + bx * s1, center.y + ay * c1 + by * s1, center.z + az * c1 + bz * s1,
                    color);
        }
    }

    private static void circle(Vec3 center, float nx, float ny, float nz, float radius,
                               int segments, Color color) {
        float px = Math.abs(ny) < 0.9f ? 0f : 1f;
        float py = Math.abs(ny) < 0.9f ? 1f : 0f;
        float pz = 0f;
        float ax = py * nz - pz * ny, ay = pz * nx - px * nz, az = px * ny - py * nx;
        float al = (float) Math.sqrt(ax * ax + ay * ay + az * az);
        ax /= al; ay /= al; az /= al;
        float bx = ny * az - nz * ay, by = nz * ax - nx * az, bz = nx * ay - ny * ax;
        float prevX = center.x + ax * radius, prevY = center.y + ay * radius, prevZ = center.z + az * radius;
        float width = active().lineWidth;
        for (int i = 1; i <= segments; i++) {
            float t = (float) (2.0 * Math.PI * i / segments);
            float c = (float) Math.cos(t) * radius, s = (float) Math.sin(t) * radius;
            float x = center.x + ax * c + bx * s;
            float y = center.y + ay * c + by * s;
            float z = center.z + az * c + bz * s;
            line(prevX, prevY, prevZ, x, y, z, color, width);
            prevX = x; prevY = y; prevZ = z;
        }
    }

    // ------------------------------------------------------------- mesh batches

    /**
     * Appends a packed 12-float mesh (pos3 normal3 uv2 color4) transformed by a row-major
     * matrix. The tint colour multiplies per-vertex colour; material factors are passed to
     * the solid shader push constant. No GPU resource is created here.
     */
    public static void mesh(float[] vertices, int[] indices, int vertexCount, int indexCount,
                            Mat4 transform, Color tint, float roughness, float metallic,
                            float ao, float emissive, float uvScaleX, float uvScaleY,
                            float uvOffsetX, float uvOffsetY) {
        mesh(vertices, indices, vertexCount, indexCount, transform, tint, roughness, metallic,
                ao, emissive, uvScaleX, uvScaleY, uvOffsetX, uvOffsetY, null, null, null);
    }

    /** M5 overload that carries only the compiled shader (material name omitted from logs). */
    public static void mesh(float[] vertices, int[] indices, int vertexCount, int indexCount,
                            Mat4 transform, Color tint, float roughness, float metallic,
                            float ao, float emissive, float uvScaleX, float uvScaleY,
                            float uvOffsetX, float uvOffsetY, Shader shader) {
        mesh(vertices, indices, vertexCount, indexCount, transform, tint, roughness, metallic,
                ao, emissive, uvScaleX, uvScaleY, uvOffsetX, uvOffsetY, shader, null, null);
    }

    /**
     * M5 overload: carries the material's compiled shader and name on the command slot.
     * Both references are stored directly in preallocated arrays; no per-frame allocation.
     */
    public static void mesh(float[] vertices, int[] indices, int vertexCount, int indexCount,
                            Mat4 transform, Color tint, float roughness, float metallic,
                            float ao, float emissive, float uvScaleX, float uvScaleY,
                            float uvOffsetX, float uvOffsetY, Shader shader, String materialName) {
        mesh(vertices, indices, vertexCount, indexCount, transform, tint, roughness, metallic,
                ao, emissive, uvScaleX, uvScaleY, uvOffsetX, uvOffsetY,
                shader, materialName, null);
    }

    /**
     * Textured welded-face overload. The region is resolved to the texture atlas by
     * the GPU pass; it also selects the texture-sampling lit pipeline. No GPU work
     * or allocation happens here.
     */
    public static void mesh(float[] vertices, int[] indices, int vertexCount, int indexCount,
                            Mat4 transform, Color tint, float roughness, float metallic,
                            float ao, float emissive, float uvScaleX, float uvScaleY,
                            float uvOffsetX, float uvOffsetY, Shader shader, String materialName,
                            TextureRegion region) {
        mesh(vertices, indices, vertexCount, indexCount, transform, tint, roughness, metallic,
                ao, emissive, uvScaleX, uvScaleY, uvOffsetX, uvOffsetY,
                shader, materialName, region, UV_FACE);
    }

    /**
     * Textured mesh overload. {@code uvMode} selects how the canonical UVs are mapped
     * into the atlas: {@link #UV_FACE} remaps the four welded decal corners, while
     * {@link #UV_MESH} remaps every vertex of a full imported mesh. No GPU work or
     * allocation happens here.
     */
    public static void mesh(float[] vertices, int[] indices, int vertexCount, int indexCount,
                            Mat4 transform, Color tint, float roughness, float metallic,
                            float ao, float emissive, float uvScaleX, float uvScaleY,
                            float uvOffsetX, float uvOffsetY, Shader shader, String materialName,
                            TextureRegion region, int uvMode) {
        mesh(vertices, indices, vertexCount, indexCount, transform, tint, roughness, metallic,
                ao, emissive, uvScaleX, uvScaleY, uvOffsetX, uvOffsetY,
                shader, materialName, region, uvMode,
                null, null, null, null, null, 0.5f, 0);
    }

    /**
     * Full PBR textured mesh overload. The six maps are stored per command and bound as a
     * cached descriptor set; {@code null} slots fall back to neutral 1x1 textures in the
     * GPU pass. No GPU work or allocation happens here.
     */
    public static void mesh(float[] vertices, int[] indices, int vertexCount, int indexCount,
                            Mat4 transform, Color tint, float roughness, float metallic,
                            float ao, float emissive, float uvScaleX, float uvScaleY,
                            float uvOffsetX, float uvOffsetY, Shader shader, String materialName,
                            TextureRegion region, int uvMode,
                            Texture normalMap, Texture roughnessMap, Texture metallicMap,
                            Texture aoMap, Texture emissiveMap, float cutoff, int alphaMode) {
        if (vertices == null || indices == null || vertexCount <= 0 || indexCount < 3) return;
        FrameData f = active();
        f.ensureSolid(vertexCount, indexCount);
        int base = f.solidVertexCount;
        int indexStart = f.solidIndexCount;
        float tr = tint == null ? 1f : tint.r;
        float tg = tint == null ? 1f : tint.g;
        float tb = tint == null ? 1f : tint.b;
        float ta = tint == null ? 1f : tint.a;
        float[] m = transform == null ? IDENTITY : transform.m;
        for (int v = 0; v < vertexCount; v++) {
            int s = v * SOLID_VERTEX_FLOATS;
            float x = vertices[s], y = vertices[s + 1], z = vertices[s + 2];
            float wx = m[0] * x + m[4] * y + m[8] * z + m[12];
            float wy = m[1] * x + m[5] * y + m[9] * z + m[13];
            float wz = m[2] * x + m[6] * y + m[10] * z + m[14];
            float nx = vertices[s + 3], ny = vertices[s + 4], nz = vertices[s + 5];
            float wnx = m[0] * nx + m[4] * ny + m[8] * nz;
            float wny = m[1] * nx + m[5] * ny + m[9] * nz;
            float wnz = m[2] * nx + m[6] * ny + m[10] * nz;
            float nl = (float) Math.sqrt(wnx * wnx + wny * wny + wnz * wnz);
            if (nl > 1e-8f) { wnx /= nl; wny /= nl; wnz /= nl; }
            else { wnx = 0f; wny = 1f; wnz = 0f; }
            putSolidVertex(f, wx, wy, wz, wnx, wny, wnz,
                    vertices[s + 6] * uvScaleX + uvOffsetX,
                    vertices[s + 7] * uvScaleY + uvOffsetY,
                    vertices[s + 8] * tr, vertices[s + 9] * tg,
                    vertices[s + 10] * tb, vertices[s + 11] * ta);
        }
        for (int i = 0; i < indexCount; i++) f.solidIndices[f.solidIndexCount++] = base + indices[i];
        if (region != null && uvMode == UV_FACE) {
            // Keep the face's canonical 0..1 UVs here. Material uvScale/uvOffset still
            // affect the solid geometry, but the atlas remap must start from the face's
            // own rectangle or it could bleed into a neighbouring atlas entry.
            for (int v = 0; v < 4; v++) {
                int s = v * SOLID_VERTEX_FLOATS;
                scratchFaceUv[v * 2] = vertices[s + 6];
                scratchFaceUv[v * 2 + 1] = vertices[s + 7];
            }
        }
        int variant = f.variant();
        if (region != null && uvMode == UV_FACE) variant = (variant & ~(3 << 3)) | (CULL_BACK << 3);
        addSolidCommand(f, indexStart, indexCount, base, vertexCount, variant, f.layer,
                roughness, metallic, ao, emissive, region == null ? shader : null,
                materialName, region, region == null ? UV_NONE : uvMode,
                normalMap, roughnessMap, metallicMap, aoMap, emissiveMap, cutoff, alphaMode);
    }
    private static final float[] scratchFaceUv = new float[8];
    private static final float[] IDENTITY = {
            1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f
    };

    // ------------------------------------------------------------ debug helpers

    public static void axes(Vec3 origin, float length) {
        float w = active().lineWidth;
        line(origin.x, origin.y, origin.z, origin.x + length, origin.y, origin.z, Color.rgb(1f, 0.25f, 0.25f), w);
        line(origin.x, origin.y, origin.z, origin.x, origin.y + length, origin.z, Color.rgb(0.25f, 1f, 0.25f), w);
        line(origin.x, origin.y, origin.z, origin.x, origin.y, origin.z + length, Color.rgb(0.25f, 0.5f, 1f), w);
    }

    public static void arrow(Vec3 from, Vec3 to, Color color) {
        arrow(from, to, color, active().lineWidth);
    }

    public static void arrow(Vec3 from, Vec3 to, Color color, float width) {
        line(from, to, color, width);
        float dx = to.x - from.x, dy = to.y - from.y, dz = to.z - from.z;
        float n = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (n < 1e-8f) return;
        dx /= n; dy /= n; dz /= n;
        float px = -dy, py = dx, pz = 0f;
        float pl = (float) Math.sqrt(px * px + py * py);
        if (pl < 1e-6f) { px = 0f; py = -dz; pz = dy; pl = (float) Math.sqrt(py * py + pz * pz); }
        if (pl < 1e-6f) return;
        px /= pl; py /= pl; pz /= pl;
        float qx = dy * pz - dz * py, qy = dz * px - dx * pz, qz = dx * py - dy * px;
        float h = Math.min(0.25f, n * 0.5f);
        for (int i = 0; i < 4; i++) {
            float a = (float) (i * Math.PI / 2.0);
            float c = (float) Math.cos(a), s = (float) Math.sin(a);
            float wx = (px * c + qx * s) * h * 0.5f;
            float wy = (py * c + qy * s) * h * 0.5f;
            float wz = (pz * c + qz * s) * h * 0.5f;
            line(to.x, to.y, to.z,
                    to.x - dx * h + wx, to.y - dy * h + wy, to.z - dz * h + wz, color, width);
        }
    }

    public static void point(Vec3 pos, Color color, float size) {
        point(pos.x, pos.y, pos.z, color, size);
    }

    /** Allocation-free point marker used by high-count systems such as particles. */
    public static void point(float x, float y, float z, Color color, float size) {
        point(x, y, z, color.r, color.g, color.b, color.a, size);
    }

    public static void point(float x, float y, float z,
                             float r, float g, float b, float a, float size) {
        float h = Math.max(0.001f, size) * 0.5f;
        float w = active().lineWidth;
        line(x - h, y, z, x + h, y, z, r, g, b, a, w);
        line(x, y - h, z, x, y + h, z, r, g, b, a, w);
        line(x, y, z - h, x, y, z + h, r, g, b, a, w);
    }

    /** Stores a billboard command; glyph strokes are expanded on the render thread. */
    public static void text(String value, Vec3 pos, Color color, float size) {
        if (value == null || value.isEmpty()) return;
        FrameData f = active();
        f.ensureText();
        int o = f.textCount * TEXT_FLOATS;
        f.text[o] = pos.x; f.text[o + 1] = pos.y; f.text[o + 2] = pos.z;
        f.text[o + 3] = Math.max(0.01f, size);
        f.text[o + 4] = f.lineWidth;
        f.text[o + 5] = color.r; f.text[o + 6] = color.g; f.text[o + 7] = color.b; f.text[o + 8] = color.a;
        f.textValue[f.textCount] = value;
        addTextCommand(f, f.variant(), f.layer);
    }

    public static void grid(Vec3 center, float extent, int divisions, Color color) {
        int n = Math.max(1, divisions);
        float half = extent * 0.5f;
        float w = active().lineWidth;
        for (int i = 0; i <= n; i++) {
            float t = -half + extent * i / n;
            line(center.x + t, center.y, center.z - half,
                    center.x + t, center.y, center.z + half, color, w);
            line(center.x - half, center.y, center.z + t,
                    center.x + half, center.y, center.z + t, color, w);
        }
    }

    public static void frustum(Vec3 eye, Vec3 forward, Vec3 up, float fovY, float aspect,
                               float near, float far, Color color) {
        float fn = (float) Math.sqrt(forward.x * forward.x + forward.y * forward.y + forward.z * forward.z);
        float un = (float) Math.sqrt(up.x * up.x + up.y * up.y + up.z * up.z);
        if (fn < 1e-8f || un < 1e-8f || near <= 0f || far <= near) return;
        float fx = forward.x / fn, fy = forward.y / fn, fz = forward.z / fn;
        float ux = up.x / un, uy = up.y / un, uz = up.z / un;
        float rx = fy * uz - fz * uy, ry = fz * ux - fx * uz, rz = fx * uy - fy * ux;
        float rn = (float) Math.sqrt(rx * rx + ry * ry + rz * rz);
        if (rn < 1e-8f) return;
        rx /= rn; ry /= rn; rz /= rn;
        ux = ry * fz - rz * fy; uy = rz * fx - rx * fz; uz = rx * fy - ry * fx;

        float tan = (float) Math.tan(Math.max(0.01f, Math.min(3f, fovY)) * 0.5f);
        float wNear = near * tan, hNear = wNear * Math.max(0.01f, aspect);
        float wFar = far * tan, hFar = wFar * Math.max(0.01f, aspect);
        for (int i = 0; i < 4; i++) {
            float sx = (i & 1) == 0 ? -1f : 1f;
            float sy = (i & 2) == 0 ? -1f : 1f;
            int n = i * 3, f = (i + 4) * 3;
            frustumCorners[n] = eye.x + fx * near + rx * sx * wNear + ux * sy * hNear;
            frustumCorners[n + 1] = eye.y + fy * near + ry * sx * wNear + uy * sy * hNear;
            frustumCorners[n + 2] = eye.z + fz * near + rz * sx * wNear + uz * sy * hNear;
            frustumCorners[f] = eye.x + fx * far + rx * sx * wFar + ux * sy * hFar;
            frustumCorners[f + 1] = eye.y + fy * far + ry * sx * wFar + uy * sy * hFar;
            frustumCorners[f + 2] = eye.z + fz * far + rz * sx * wFar + uz * sy * hFar;
        }
        float w = active().lineWidth;
        for (int i = 0; i < 4; i++) {
            int j = (i + 1) & 3;
            int a = i * 3, b = j * 3;
            line(frustumCorners[a], frustumCorners[a + 1], frustumCorners[a + 2],
                    frustumCorners[b], frustumCorners[b + 1], frustumCorners[b + 2], color, w);
            line(frustumCorners[a + 12], frustumCorners[a + 13], frustumCorners[a + 14],
                    frustumCorners[b + 12], frustumCorners[b + 13], frustumCorners[b + 14], color, w);
            line(frustumCorners[a], frustumCorners[a + 1], frustumCorners[a + 2],
                    frustumCorners[a + 12], frustumCorners[a + 13], frustumCorners[a + 14], color, w);
        }
    }
    private static final float[] frustumCorners = new float[24];

    // ------------------------------------------------------------------ storage

    private static void putSolidVertex(FrameData f, float x, float y, float z,
                                       float nx, float ny, float nz, float u, float v, Color c) {
        putSolidVertex(f, x, y, z, nx, ny, nz, u, v, c.r, c.g, c.b, c.a);
    }

    private static void putSolidVertex(FrameData f, float x, float y, float z,
                                       float nx, float ny, float nz, float u, float v,
                                       float r, float g, float b, float a) {
        int o = f.solidVertexCount * SOLID_VERTEX_FLOATS;
        f.solidVertices[o] = x; f.solidVertices[o + 1] = y; f.solidVertices[o + 2] = z;
        f.solidVertices[o + 3] = nx; f.solidVertices[o + 4] = ny; f.solidVertices[o + 5] = nz;
        f.solidVertices[o + 6] = u; f.solidVertices[o + 7] = v;
        f.solidVertices[o + 8] = r; f.solidVertices[o + 9] = g;
        f.solidVertices[o + 10] = b; f.solidVertices[o + 11] = a;
        f.solidVertexCount++;
    }

    private static void quad(float ax, float ay, float az, float bx, float by, float bz,
                             float cx, float cy, float cz, float dx, float dy, float dz, Color color) {
        triangle(ax, ay, az, bx, by, bz, cx, cy, cz, color);
        triangle(ax, ay, az, cx, cy, cz, dx, dy, dz, color);
    }

    private static void addSolidCommand(FrameData f, int start, int count, int variant, int layer) {
        addSolidCommand(f, start, count, 0, 0, variant, layer, 0.7f, 0f, 1f, 0f,
                null, null, null, UV_NONE, null, null, null, null, null, 0.5f, 0);
    }

    private static void addSolidCommand(FrameData f, int start, int count, int variant, int layer,
                                        float roughness, float metallic, float ao, float emissive) {
        addSolidCommand(f, start, count, 0, 0, variant, layer, roughness, metallic, ao, emissive,
                null, null, null, UV_NONE, null, null, null, null, null, 0.5f, 0);
    }

    private static void addSolidCommand(FrameData f, int start, int count, int variant, int layer,
                                        float roughness, float metallic, float ao, float emissive,
                                        Shader shader, String materialName) {
        addSolidCommand(f, start, count, 0, 0, variant, layer, roughness, metallic, ao, emissive,
                shader, materialName, null, UV_NONE, null, null, null, null, null, 0.5f, 0);
    }

    private static void addSolidCommand(FrameData f, int start, int count, int variant, int layer,
                                        float roughness, float metallic, float ao, float emissive,
                                        Shader shader, String materialName, TextureRegion region) {
        addSolidCommand(f, start, count, 0, 0, variant, layer, roughness, metallic, ao, emissive,
                shader, materialName, region, region == null ? UV_NONE : UV_FACE,
                null, null, null, null, null, 0.5f, 0);
    }

    private static void addSolidCommand(FrameData f, int start, int count,
                                        int vertexStart, int vertexCount,
                                        int variant, int layer,
                                        float roughness, float metallic, float ao, float emissive,
                                        Shader shader, String materialName, TextureRegion region,
                                        int uvMode,
                                        Texture normalMap, Texture roughnessMap, Texture metallicMap,
                                        Texture aoMap, Texture emissiveMap,
                                        float cutoff, int alphaMode) {
        f.ensureSolidCommand();
        int i = f.solidCommands++;
        while (i > 0 && f.solidLayer[i - 1] > layer) {
            f.solidStart[i] = f.solidStart[i - 1];
            f.solidCount[i] = f.solidCount[i - 1];
            f.solidVertexStart[i] = f.solidVertexStart[i - 1];
            f.solidVertexCounts[i] = f.solidVertexCounts[i - 1];
            f.solidVariant[i] = f.solidVariant[i - 1];
            f.solidLayer[i] = f.solidLayer[i - 1];
            System.arraycopy(f.solidMaterial, (i - 1) * 4, f.solidMaterial, i * 4, 4);
            System.arraycopy(f.solidMaps, (i - 1) * MAP_COUNT, f.solidMaps, i * MAP_COUNT, MAP_COUNT);
            f.solidCutoff[i] = f.solidCutoff[i - 1];
            f.solidAlphaMode[i] = f.solidAlphaMode[i - 1];
            Shader shiftedShader = f.solidShader[i - 1];
            String shiftedName = f.solidMaterialName[i - 1];
            TextureRegion shiftedRegion = f.solidRegion[i - 1];
            f.solidShader[i] = shiftedShader;
            f.solidMaterialName[i] = shiftedName;
            f.solidRegion[i] = shiftedRegion;
            f.solidUvMode[i] = f.solidUvMode[i - 1];
            f.solidFxMode[i] = f.solidFxMode[i - 1];
            f.solidFxTexture[i] = f.solidFxTexture[i - 1];
            System.arraycopy(f.solidFx, (i - 1) * 2, f.solidFx, i * 2, 2);
            System.arraycopy(f.solidFaceUv, (i - 1) * 8, f.solidFaceUv, i * 8, 8);
            i--;
        }
        f.solidStart[i] = start;
        f.solidCount[i] = count;
        f.solidVertexStart[i] = vertexStart;
        f.solidVertexCounts[i] = vertexCount;
        f.solidVariant[i] = variant;
        f.solidLayer[i] = layer;
        f.solidMaterial[i * 4] = roughness;
        f.solidMaterial[i * 4 + 1] = metallic;
        f.solidMaterial[i * 4 + 2] = ao;
        f.solidMaterial[i * 4 + 3] = emissive;
        f.solidShader[i] = shader;
        f.solidMaterialName[i] = materialName;
        f.solidRegion[i] = region;
        f.solidCutoff[i] = cutoff;
        f.solidAlphaMode[i] = alphaMode;
        int mapBase = i * MAP_COUNT;
        f.solidMaps[mapBase + MAP_ALBEDO] = region == null ? null : region.texture;
        f.solidMaps[mapBase + MAP_NORMAL] = normalMap;
        f.solidMaps[mapBase + MAP_ROUGHNESS] = roughnessMap;
        f.solidMaps[mapBase + MAP_METALLIC] = metallicMap;
        f.solidMaps[mapBase + MAP_AO] = aoMap;
        f.solidMaps[mapBase + MAP_EMISSIVE] = emissiveMap;
        f.solidUvMode[i] = uvMode;
        f.solidFxMode[i] = f.fxMode;
        f.solidFxTexture[i] = f.fxTexture != null ? f.fxTexture : (region == null ? null : region.texture);
        f.solidFx[i * 2] = f.fxRefraction;
        f.solidFx[i * 2 + 1] = f.fxFrost;
        if (f.fxMode == FX_FROSTED_GLASS) f.glassCommands++;
        if (region != null && uvMode == UV_FACE) System.arraycopy(scratchFaceUv, 0, f.solidFaceUv, i * 8, 8);
    }

    private static void addLineCommand(FrameData f, int variant, int layer) {
        int appended = f.lineCount;
        System.arraycopy(f.lines, appended * LINE_FLOATS, scratchLine, 0, LINE_FLOATS);
        int i = appended;
        f.lineCount++;
        while (i > 0 && f.lineLayer[i - 1] > layer) {
            f.lineVariant[i] = f.lineVariant[i - 1];
            f.lineLayer[i] = f.lineLayer[i - 1];
            System.arraycopy(f.lines, (i - 1) * LINE_FLOATS, f.lines, i * LINE_FLOATS, LINE_FLOATS);
            i--;
        }
        f.lineVariant[i] = variant;
        f.lineLayer[i] = layer;
        System.arraycopy(scratchLine, 0, f.lines, i * LINE_FLOATS, LINE_FLOATS);
    }

    private static void addTextCommand(FrameData f, int variant, int layer) {
        int appended = f.textCount;
        String value = f.textValue[appended];
        System.arraycopy(f.text, appended * TEXT_FLOATS, scratchText, 0, TEXT_FLOATS);
        int i = appended;
        f.textCount++;
        while (i > 0 && f.textLayer[i - 1] > layer) {
            f.textValue[i] = f.textValue[i - 1];
            f.textVariant[i] = f.textVariant[i - 1];
            f.textLayer[i] = f.textLayer[i - 1];
            System.arraycopy(f.text, (i - 1) * TEXT_FLOATS, f.text, i * TEXT_FLOATS, TEXT_FLOATS);
            i--;
        }
        f.textValue[i] = value;
        f.textVariant[i] = variant;
        f.textLayer[i] = layer;
        System.arraycopy(scratchText, 0, f.text, i * TEXT_FLOATS, TEXT_FLOATS);
    }
    private static final float[] scratchLine = new float[LINE_FLOATS];
    private static final float[] scratchText = new float[TEXT_FLOATS];

    /** Allocation-free summary for on-demand logging. */
    public static String stats() {
        FrameData f = renderData();
        return String.format("draw3d: lines=%d text=%d solids=%d glass=%d tris=%d draws=%d",
                f.lineCount, f.textCount, f.solidCommands, f.glassCommands, f.solidIndexCount / 3,
                f.lineCount + f.textCount + f.solidCommands);
    }
}
