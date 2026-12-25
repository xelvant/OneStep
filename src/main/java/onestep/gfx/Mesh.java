package onestep.gfx;

import onestep.assets.TextureRegion;
import onestep.math.Aabb;
import onestep.math.Color;
import onestep.math.Transform;
import onestep.math.Vec3;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * CPU-side indexed triangle mesh.
 *
 * <p>The packed vertex layout is 12 floats per vertex — position (3), normal (3),
 * UV (2), colour (4) — matching {@code Draw3DQueue.SOLID_VERTEX_FLOATS}. No GPU
 * object is created here; this is pure data that render passes can upload.</p>
 *
 * <p>Textured decals attached to the mesh are stored separately from the lit
 * geometry as {@link Face} batches. They are queued by {@code Draw3D.mesh} with
 * the same transform as the mesh, so an image on a cube face cannot lag behind
 * the cube itself.</p>
 */
public final class Mesh {
    /** Floats per packed vertex: pos3, normal3, uv2, color4. */
    public static final int VERTEX_FLOATS = 12;

    /**
     * A textured quad welded to the mesh in local space. Corner winding marks
     * the outside: corners are top-left, top-right, bottom-left and bottom-right
     * as seen from outside the surface.
     */
    public static final class Face {
        public final TextureRegion region;
        /** Four packed 12-float vertices (pos3, normal3, uv2, color4). */
        public final float[] vertices;
        /** Six indices in outside-facing winding order. */
        public final int[] indices;

        private Face(TextureRegion region, float[] vertices, int[] indices) {
            this.region = region;
            this.vertices = vertices;
            this.indices = indices;
        }

        /** Returns a copy with positions/normals baked through {@code transform}. */
        public Face transformed(Transform transform) {
            if (transform == null) return this;
            float[] m = transform.matrix().m;
            float[] out = vertices.clone();
            for (int i = 0; i < 4; i++) {
                int o = i * Mesh.VERTEX_FLOATS;
                float x = out[o], y = out[o + 1], z = out[o + 2];
                out[o]     = m[0] * x + m[4] * y + m[8]  * z + m[12];
                out[o + 1] = m[1] * x + m[5] * y + m[9]  * z + m[13];
                out[o + 2] = m[2] * x + m[6] * y + m[10] * z + m[14];
                float nx = out[o + 3], ny = out[o + 4], nz = out[o + 5];
                float wx = m[0] * nx + m[4] * ny + m[8]  * nz;
                float wy = m[1] * nx + m[5] * ny + m[9]  * nz;
                float wz = m[2] * nx + m[6] * ny + m[10] * nz;
                float len = (float) Math.sqrt(wx * wx + wy * wy + wz * wz);
                if (len > 1e-8f) { wx /= len; wy /= len; wz /= len; }
                else { wx = 0f; wy = 1f; wz = 0f; }
                out[o + 3] = wx; out[o + 4] = wy; out[o + 5] = wz;
            }
            return new Face(region, out, indices.clone());
        }
    }

    private float[] vertices;
    private int vertexCount;
    private int[] indices;
    private int indexCount;
    private float[] tangents; // optional auxiliary data: 4 floats per vertex (xyz + handedness)
    private Aabb bounds;
    private final boolean dynamic;
    private final List<Face> faces = new ArrayList<>();
    private final List<Face> faceView = Collections.unmodifiableList(faces);

    Mesh(float[] vertices, int vertexCount, int[] indices, int indexCount,
         float[] tangents, Aabb bounds, boolean dynamic) {
        this(vertices, vertexCount, indices, indexCount, tangents, bounds, dynamic, null);
    }

    Mesh(float[] vertices, int vertexCount, int[] indices, int indexCount,
         float[] tangents, Aabb bounds, boolean dynamic, List<Face> faces) {
        if (vertices == null || vertices.length % VERTEX_FLOATS != 0) {
            throw new IllegalArgumentException("vertices must contain groups of 12 floats");
        }
        if (indices == null) indices = new int[0];
        this.vertices = vertices;
        this.vertexCount = Math.min(Math.max(vertexCount, 0), vertices.length / VERTEX_FLOATS);
        this.indices = indices;
        this.indexCount = Math.min(Math.max(indexCount, 0), indices.length);
        this.tangents = tangents;
        this.bounds = bounds;
        this.dynamic = dynamic;
        if (faces != null) for (Face face : faces) if (face != null) this.faces.add(face);
    }

    /** Empty static mesh; fluent setup via {@link #vertices(float...)}, {@link #indices(int...)} and {@link #bounds(Aabb)}. */
    public static Mesh create() {
        return new Mesh(new float[0], 0, new int[0], 0, null, null, false);
    }

    /** Mesh with space for {@code maxVerts} vertices that can be rewritten with {@link #update(float[])}. */
    public static Mesh dynamic(int maxVerts) {
        if (maxVerts < 0) throw new IllegalArgumentException("maxVerts must be >= 0");
        return new Mesh(new float[maxVerts * VERTEX_FLOATS], 0, new int[0], 0,
                new float[maxVerts * 4], null, true);
    }

    /** Built-in primitive mesh (unit-sized, centred on the origin where applicable). */
    public static Mesh primitive(Primitive primitive) {
        return PrimitiveMeshes.create(primitive);
    }

    /**
     * Builds a textured face from corners in top-left, top-right, bottom-left,
     * bottom-right order as seen from outside the surface. The UVs are canonical
     * 0..1; the texture region's atlas rectangle is applied by the render pass.
     */
    public static Face createFace(TextureRegion region, Color tint,
                                  Vec3 topLeft, Vec3 topRight, Vec3 bottomLeft, Vec3 bottomRight) {
        if (region == null) throw new IllegalArgumentException("face texture region must not be null");
        if (topLeft == null || topRight == null || bottomLeft == null || bottomRight == null) {
            throw new IllegalArgumentException("face corners must not be null");
        }
        float rx = topRight.x - topLeft.x, ry = topRight.y - topLeft.y, rz = topRight.z - topLeft.z;
        float dx = bottomLeft.x - topLeft.x, dy = bottomLeft.y - topLeft.y, dz = bottomLeft.z - topLeft.z;
        // down x right is the outward normal for the documented corner order.
        float nx = dy * rz - dz * ry, ny = dz * rx - dx * rz, nz = dx * ry - dy * rx;
        float len = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (len > 1e-8f) { nx /= len; ny /= len; nz /= len; }
        else { nx = 0f; ny = 1f; nz = 0f; }
        Color c = tint == null ? Color.WHITE : tint;
        float[] out = new float[4 * VERTEX_FLOATS];
        putFaceVertex(out, 0, topLeft, nx, ny, nz, 0f, 0f, c);
        putFaceVertex(out, 1, topRight, nx, ny, nz, 1f, 0f, c);
        putFaceVertex(out, 2, bottomLeft, nx, ny, nz, 0f, 1f, c);
        putFaceVertex(out, 3, bottomRight, nx, ny, nz, 1f, 1f, c);
        return new Face(region, out, new int[]{0, 2, 1, 1, 2, 3});
    }

    private static void putFaceVertex(float[] out, int i, Vec3 p, float nx, float ny, float nz,
                                      float u, float v, Color c) {
        int o = i * VERTEX_FLOATS;
        out[o] = p.x; out[o + 1] = p.y; out[o + 2] = p.z;
        out[o + 3] = nx; out[o + 4] = ny; out[o + 5] = nz;
        out[o + 6] = u; out[o + 7] = v;
        out[o + 8] = c.r; out[o + 9] = c.g; out[o + 10] = c.b; out[o + 11] = c.a;
    }

    public Mesh vertices(float... packed) {
        if (packed == null || packed.length % VERTEX_FLOATS != 0) {
            throw new IllegalArgumentException("vertices must contain groups of 12 floats");
        }
        return update(packed);
    }

    /** Convenience for position-only vertices; normals/UVs/colours get neutral defaults. */
    public Mesh vertices(Vec3... positions) {
        if (positions == null) throw new IllegalArgumentException("positions must not be null");
        float[] packed = new float[positions.length * VERTEX_FLOATS];
        for (int i = 0; i < positions.length; i++) {
            Vec3 p = positions[i];
            if (p == null) throw new IllegalArgumentException("position must not be null");
            int o = i * VERTEX_FLOATS;
            packed[o] = p.x; packed[o + 1] = p.y; packed[o + 2] = p.z;
            packed[o + 4] = 1f; // default normal +Y
            packed[o + 8] = 1f; packed[o + 9] = 1f; packed[o + 10] = 1f; packed[o + 11] = 1f;
        }
        return update(packed);
    }

    public Mesh indices(int... values) {
        if (values == null) throw new IllegalArgumentException("indices must not be null");
        if (dynamic) {
            if (values.length > indices.length) {
                throw new IllegalArgumentException("indices exceed the capacity of this dynamic mesh");
            }
            System.arraycopy(values, 0, indices, 0, values.length);
        } else {
            indices = values.clone();
        }
        indexCount = values.length;
        return this;
    }

    public Mesh bounds(Aabb box) {
        bounds = box == null ? null : new Aabb().set(box);
        return this;
    }

    /** Attaches a textured face to this mesh using local-space corner positions. */
    public Mesh face(TextureRegion region, Vec3 topLeft, Vec3 topRight,
                     Vec3 bottomLeft, Vec3 bottomRight) {
        return face(region, Color.WHITE, topLeft, topRight, bottomLeft, bottomRight);
    }

    /** Attaches a tinted textured face to this mesh using local-space corner positions. */
    public Mesh face(TextureRegion region, Color tint, Vec3 topLeft, Vec3 topRight,
                     Vec3 bottomLeft, Vec3 bottomRight) {
        faces.add(createFace(region, tint, topLeft, topRight, bottomLeft, bottomRight));
        return this;
    }

    /** Replace the packed vertex data; legal for both static and dynamic meshes. */
    public Mesh update(float[] packed) {
        if (packed == null || packed.length % VERTEX_FLOATS != 0) {
            throw new IllegalArgumentException("vertices must contain groups of 12 floats");
        }
        int needed = packed.length / VERTEX_FLOATS;
        if (dynamic) {
            if (needed > vertices.length / VERTEX_FLOATS) {
                throw new IllegalArgumentException("vertex data exceeds the capacity of this dynamic mesh");
            }
            System.arraycopy(packed, 0, vertices, 0, packed.length);
            vertexCount = needed;
            if (tangents != null) Arrays.fill(tangents, 0, needed * 4, 0f);
        } else {
            vertices = packed.clone();
            vertexCount = needed;
            tangents = null;
        }
        return this;
    }

    /** Finalise a mesh assembled through the fluent API (returns this instance). */
    public Mesh build() {
        return this;
    }

    /** Copy this mesh into a dynamic mesh with room to grow up to {@code maxVerts}. */
    public Mesh buildDynamic(int maxVerts) {
        if (maxVerts < vertexCount) throw new IllegalArgumentException("maxVerts is below the current vertex count");
        Mesh copy = dynamic(maxVerts);
        System.arraycopy(vertices, 0, copy.vertices, 0, vertexCount * VERTEX_FLOATS);
        System.arraycopy(indices, 0, copy.indices, 0, indexCount);
        if (tangents != null) System.arraycopy(tangents, 0, copy.tangents, 0, vertexCount * 4);
        copy.vertexCount = vertexCount;
        copy.indexCount = indexCount;
        copy.faces.addAll(faces);
        if (bounds != null) copy.bounds = new Aabb().set(bounds);
        return copy;
    }

    public float[] vertices() { return vertices; }
    public int[] indices() { return indices; }
    public float[] tangents() { return tangents; }
    /** Textured faces welded to the mesh in local space; each is one batched quad. */
    public List<Face> faces() { return faceView; }
    public int vertexCount() { return vertexCount; }
    public int indexCount() { return indexCount; }
    public boolean isDynamic() { return dynamic; }

    /** Explicit bounds when supplied, otherwise bounds computed from the current vertices. */
    public Aabb bounds() {
        if (bounds != null) return bounds;
        if (vertexCount == 0 && faces.isEmpty()) return new Aabb();
        float minX = Float.POSITIVE_INFINITY, minY = Float.POSITIVE_INFINITY, minZ = Float.POSITIVE_INFINITY;
        float maxX = Float.NEGATIVE_INFINITY, maxY = Float.NEGATIVE_INFINITY, maxZ = Float.NEGATIVE_INFINITY;
        for (int v = 0; v < vertexCount; v++) {
            int o = v * VERTEX_FLOATS;
            float x = vertices[o], y = vertices[o + 1], z = vertices[o + 2];
            minX = Math.min(minX, x); minY = Math.min(minY, y); minZ = Math.min(minZ, z);
            maxX = Math.max(maxX, x); maxY = Math.max(maxY, y); maxZ = Math.max(maxZ, z);
        }
        for (Face item : faces) {
            for (int v = 0; v < 4; v++) {
                int o = v * VERTEX_FLOATS;
                float x = item.vertices[o], y = item.vertices[o + 1], z = item.vertices[o + 2];
                minX = Math.min(minX, x); minY = Math.min(minY, y); minZ = Math.min(minZ, z);
                maxX = Math.max(maxX, x); maxY = Math.max(maxY, y); maxZ = Math.max(maxZ, z);
            }
        }
        if (minX == Float.POSITIVE_INFINITY) return new Aabb();
        return new Aabb(minX, minY, minZ, maxX, maxY, maxZ);
    }

    public int triangleCount() {
        int used = indexCount > 0 ? indexCount : vertexCount;
        return used / 3;
    }
}
