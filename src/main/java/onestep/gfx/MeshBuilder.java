package onestep.gfx;

import onestep.assets.TextureRegion;
import onestep.math.Aabb;
import onestep.math.Color;
import onestep.math.Transform;
import onestep.math.Vec2;
import onestep.math.Vec3;
import onestep.math.Vec4;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Fluent, CPU-only mesh construction. Attributes set through {@link #uv(float, float)},
 * {@link #normal(float, float, float)}, {@link #tangent(float, float, float)} and
 * {@link #color(Color)} apply to subsequently added vertices.
 */
public final class MeshBuilder {
    private float[] vertices = new float[Mesh.VERTEX_FLOATS * 64];
    private int vertexCount;
    private int[] indices = new int[256];
    private int indexCount;
    private float[] tangents; // auxiliary 4 floats per vertex; never part of the 12-float layout
    private final List<Mesh.Face> faces = new ArrayList<>();

    private float u, v;
    private float nx = 0f, ny = 1f, nz = 0f;
    private float tx = 1f, ty = 0f, tz = 0f, tw = 1f;
    private float cr = 1f, cg = 1f, cb = 1f, ca = 1f;
    private Aabb bounds;

    private MeshBuilder() { }

    public static MeshBuilder begin() {
        return new MeshBuilder();
    }

    // ---------------------------------------------------------------- attributes

    public MeshBuilder uv(float u, float v) {
        this.u = u;
        this.v = v;
        return this;
    }

    public MeshBuilder uv(Vec2 uv) {
        return uv(uv.x, uv.y);
    }

    public MeshBuilder normal(float x, float y, float z) {
        nx = x; ny = y; nz = z;
        return this;
    }

    public MeshBuilder normal(Vec3 normal) {
        return normal(normal.x, normal.y, normal.z);
    }

    public MeshBuilder tangent(float x, float y, float z) {
        return tangent(x, y, z, 1f);
    }

    public MeshBuilder tangent(float x, float y, float z, float w) {
        ensureTangents();
        tx = x; ty = y; tz = z; tw = w;
        return this;
    }

    public MeshBuilder tangent(Vec3 tangent) {
        return tangent(tangent.x, tangent.y, tangent.z, 1f);
    }

    public MeshBuilder tangent(Vec4 tangent) {
        return tangent(tangent.x, tangent.y, tangent.z, tangent.w);
    }

    public MeshBuilder color(Color c) {
        return color(c.r, c.g, c.b, c.a);
    }

    public MeshBuilder color(float r, float g, float b) {
        return color(r, g, b, 1f);
    }

    public MeshBuilder color(float r, float g, float b, float a) {
        cr = r; cg = g; cb = b; ca = a;
        return this;
    }

    public MeshBuilder bounds(Aabb box) {
        bounds = box == null ? null : new Aabb().set(box);
        return this;
    }

    // ---------------------------------------------------------------- geometry

    /** Append already-packed 12-float vertices. */
    public MeshBuilder vertices(float... packed) {
        if (packed == null || packed.length % Mesh.VERTEX_FLOATS != 0) {
            throw new IllegalArgumentException("vertices must contain groups of 12 floats");
        }
        int add = packed.length / Mesh.VERTEX_FLOATS;
        ensureVertices(add);
        System.arraycopy(packed, 0, vertices, vertexCount * Mesh.VERTEX_FLOATS, packed.length);
        if (tangents != null) {
            for (int i = 0; i < add; i++) {
                int q = (vertexCount + i) * 4;
                tangents[q] = tx; tangents[q + 1] = ty; tangents[q + 2] = tz; tangents[q + 3] = tw;
            }
        }
        vertexCount += add;
        return this;
    }

    /** Append positions using the currently active normal/UV/colour attributes. */
    public MeshBuilder vertices(Vec3... positions) {
        if (positions == null) throw new IllegalArgumentException("positions must not be null");
        for (Vec3 p : positions) {
            if (p == null) throw new IllegalArgumentException("position must not be null");
            putVertex(p.x, p.y, p.z, nx, ny, nz, u, v);
        }
        return this;
    }

    public MeshBuilder indices(int... values) {
        if (values == null) throw new IllegalArgumentException("indices must not be null");
        for (int i : values) {
            if (i < 0) throw new IllegalArgumentException("index must be >= 0");
        }
        ensureIndices(values.length);
        System.arraycopy(values, 0, indices, indexCount, values.length);
        indexCount += values.length;
        return this;
    }

    public MeshBuilder addTriangle(Vec3 a, Vec3 b, Vec3 c) {
        int base = vertexCount;
        putVertex(a.x, a.y, a.z, nx, ny, nz, u, v);
        putVertex(b.x, b.y, b.z, nx, ny, nz, u, v);
        putVertex(c.x, c.y, c.z, nx, ny, nz, u, v);
        pushIndex(base, base + 1, base + 2);
        return this;
    }

    /** Reference three existing vertices. */
    public MeshBuilder addTriangle(int a, int b, int c) {
        pushIndex(a, b, c);
        return this;
    }

    /** Unit-square UVs are assigned to a-b-c-d in order. */
    public MeshBuilder addQuad(Vec3 a, Vec3 b, Vec3 c, Vec3 d) {
        putQuad(a.x, a.y, a.z, b.x, b.y, b.z, c.x, c.y, c.z, d.x, d.y, d.z, nx, ny, nz);
        return this;
    }

    public MeshBuilder addQuad(Vec3 a, Vec3 b, Vec3 c, Vec3 d, Color color) {
        Color old = new Color(cr, cg, cb, ca);
        color(color);
        addQuad(a, b, c, d);
        return color(old);
    }

    /**
     * Attaches a textured face at four local-space corners. Corners are top-left,
     * top-right, bottom-left and bottom-right as seen from outside the surface;
     * the resulting quad is culled only when its outside points away from the eye.
     */
    public MeshBuilder addFace(TextureRegion region, Vec3 topLeft, Vec3 topRight,
                               Vec3 bottomLeft, Vec3 bottomRight) {
        return addFace(region, Color.WHITE, topLeft, topRight, bottomLeft, bottomRight);
    }

    /** Tinted variant of {@link #addFace(TextureRegion, Vec3, Vec3, Vec3, Vec3)}. */
    public MeshBuilder addFace(TextureRegion region, Color tint, Vec3 topLeft, Vec3 topRight,
                               Vec3 bottomLeft, Vec3 bottomRight) {
        faces.add(Mesh.createFace(region, tint, topLeft, topRight, bottomLeft, bottomRight));
        return this;
    }

    public MeshBuilder addBox(Aabb box) {
        Vec3 c = box.center();
        Vec3 s = box.size();
        return addBox(c, s);
    }

    /** Six watertight faces, 24 vertices and 36 indices. */
    public MeshBuilder addBox(Vec3 center, Vec3 size) {
        float cx = center.x, cy = center.y, cz = center.z;
        float hx = Math.abs(size.x) * 0.5f, hy = Math.abs(size.y) * 0.5f, hz = Math.abs(size.z) * 0.5f;
        float x0 = cx - hx, x1 = cx + hx;
        float y0 = cy - hy, y1 = cy + hy;
        float z0 = cz - hz, z1 = cz + hz;
        putQuad(x1, y0, z1, x1, y0, z0, x1, y1, z0, x1, y1, z1, 1f, 0f, 0f);
        putQuad(x0, y0, z0, x0, y0, z1, x0, y1, z1, x0, y1, z0, -1f, 0f, 0f);
        putQuad(x0, y1, z1, x1, y1, z1, x1, y1, z0, x0, y1, z0, 0f, 1f, 0f);
        putQuad(x0, y0, z0, x1, y0, z0, x1, y0, z1, x0, y0, z1, 0f, -1f, 0f);
        putQuad(x0, y0, z1, x1, y0, z1, x1, y1, z1, x0, y1, z1, 0f, 0f, 1f);
        putQuad(x1, y0, z0, x0, y0, z0, x0, y1, z0, x1, y1, z0, 0f, 0f, -1f);
        return this;
    }

    /** XZ plane facing +Y. */
    public MeshBuilder addPlane(Vec3 center, float width, float depth) {
        float hx = width * 0.5f, hz = depth * 0.5f;
        putQuad(center.x - hx, center.y, center.z + hz,
                center.x + hx, center.y, center.z + hz,
                center.x + hx, center.y, center.z - hz,
                center.x - hx, center.y, center.z - hz,
                0f, 1f, 0f);
        return this;
    }

    /** UV sphere with shared seam and pole vertices: 2 * segments * (rings - 1) triangles. */
    public MeshBuilder addSphere(Vec3 center, float radius, int segments, int rings) {
        requireSegments(segments, 3);
        if (rings < 2 || radius < 0f) throw new IllegalArgumentException("invalid sphere parameters");
        int[] row = new int[rings + 1];
        float cx = center.x, cy = center.y, cz = center.z;
        for (int i = 0; i <= rings; i++) {
            if (i == 0 || i == rings) {
                row[i] = vertexCount;
                putVertex(cx, cy + (i == 0 ? radius : -radius), cz,
                        0f, i == 0 ? 1f : -1f, 0f, 0.5f, i == 0 ? 0f : 1f);
                continue;
            }
            float theta = (float) Math.PI * i / rings;
            float st = (float) Math.sin(theta), ct = (float) Math.cos(theta);
            row[i] = vertexCount;
            for (int j = 0; j < segments; j++) {
                float phi = 2f * (float) Math.PI * j / segments;
                float cp = (float) Math.cos(phi), sp = (float) Math.sin(phi);
                float dx = st * cp, dy = ct, dz = st * sp;
                putVertex(cx + radius * dx, cy + radius * dy, cz + radius * dz,
                        dx, dy, dz, (float) j / segments, (float) i / rings);
            }
        }
        int top = row[0];
        for (int j = 0; j < segments; j++) {
            int next = (j + 1) % segments;
            pushIndex(top, row[1] + next, row[1] + j);
        }
        for (int i = 1; i < rings - 1; i++) {
            for (int j = 0; j < segments; j++) {
                int next = (j + 1) % segments;
                int a = row[i] + j, b = row[i] + next;
                int c = row[i + 1] + j, d = row[i + 1] + next;
                pushIndex(a, b, d);
                pushIndex(a, d, c);
            }
        }
        int bottom = row[rings];
        for (int j = 0; j < segments; j++) {
            int next = (j + 1) % segments;
            pushIndex(row[rings - 1] + j, row[rings - 1] + next, bottom);
        }
        return this;
    }

    public MeshBuilder addSphere(Vec3 center, float radius) {
        return addSphere(center, radius, 16, 8);
    }

    /** Capped cylinder: 4 * segments triangles. */
    public MeshBuilder addCylinder(Vec3 center, float radius, float height, int segments) {
        requireSegments(segments, 3);
        if (radius < 0f || height < 0f) throw new IllegalArgumentException("invalid cylinder parameters");
        int[] bottom = new int[segments], top = new int[segments];
        float y0 = center.y - height * 0.5f, y1 = center.y + height * 0.5f;
        for (int j = 0; j < segments; j++) {
            float phi = 2f * (float) Math.PI * j / segments;
            float cp = (float) Math.cos(phi), sp = (float) Math.sin(phi);
            float uu = (float) j / segments;
            bottom[j] = vertexCount;
            putVertex(center.x + radius * cp, y0, center.z + radius * sp, cp, 0f, sp, uu, 0f);
            top[j] = vertexCount;
            putVertex(center.x + radius * cp, y1, center.z + radius * sp, cp, 0f, sp, uu, 1f);
        }
        for (int j = 0; j < segments; j++) {
            int next = (j + 1) % segments;
            pushIndex(bottom[j], top[j], top[next]);
            pushIndex(bottom[j], top[next], bottom[next]);
        }
        int topCenter = vertexCount;
        putVertex(center.x, y1, center.z, 0f, 1f, 0f, 0.5f, 0.5f);
        int bottomCenter = vertexCount;
        putVertex(center.x, y0, center.z, 0f, -1f, 0f, 0.5f, 0.5f);
        for (int j = 0; j < segments; j++) {
            int next = (j + 1) % segments;
            pushIndex(topCenter, top[next], top[j]);
            pushIndex(bottomCenter, bottom[j], bottom[next]);
        }
        return this;
    }

    public MeshBuilder addCylinder(Vec3 center, float radius, float height) {
        return addCylinder(center, radius, height, 16);
    }

    /** Capped cone: 2 * segments triangles. */
    public MeshBuilder addCone(Vec3 center, float radius, float height, int segments) {
        requireSegments(segments, 3);
        if (radius < 0f || height < 0f) throw new IllegalArgumentException("invalid cone parameters");
        int[] side = new int[segments], cap = new int[segments];
        float y0 = center.y - height * 0.5f, y1 = center.y + height * 0.5f;
        float inv = 1f / (float) Math.sqrt(radius * radius + height * height + 1e-12f);
        for (int j = 0; j < segments; j++) {
            float phi = 2f * (float) Math.PI * j / segments;
            float cp = (float) Math.cos(phi), sp = (float) Math.sin(phi);
            float px = center.x + radius * cp, pz = center.z + radius * sp;
            float uu = (float) j / segments;
            side[j] = vertexCount;
            putVertex(px, y0, pz, cp * height * inv, radius * inv, sp * height * inv, uu, 0f);
            cap[j] = vertexCount;
            putVertex(px, y0, pz, 0f, -1f, 0f, uu, 0f);
        }
        int apex = vertexCount;
        putVertex(center.x, y1, center.z, 0f, 1f, 0f, 0.5f, 1f);
        int capCenter = vertexCount;
        putVertex(center.x, y0, center.z, 0f, -1f, 0f, 0.5f, 0.5f);
        for (int j = 0; j < segments; j++) {
            int next = (j + 1) % segments;
            pushIndex(apex, side[next], side[j]);
            pushIndex(capCenter, cap[j], cap[next]);
        }
        return this;
    }

    public MeshBuilder addCone(Vec3 center, float radius, float height) {
        return addCone(center, radius, height, 16);
    }

    /** Cylinder with hemispherical ends; 4 * rings * segments triangles when height >= 2 * radius. */
    public MeshBuilder addCapsule(Vec3 center, float radius, float height, int segments, int rings) {
        requireSegments(segments, 3);
        if (rings < 1 || radius < 0f || height < 0f) throw new IllegalArgumentException("invalid capsule parameters");
        float cylHalf = Math.max(0f, height * 0.5f - radius);
        float bottomY = center.y - cylHalf, topY = center.y + cylHalf;
        int[][] lower = new int[rings + 1][];
        int[][] upper = new int[rings + 1][];

        for (int i = 0; i <= rings; i++) {
            float lat = -0.5f * (float) Math.PI + 0.5f * (float) Math.PI * i / rings;
            float cl = (float) Math.cos(lat), sl = (float) Math.sin(lat);
            lower[i] = addCapRing(center, radius, cl, sl, bottomY, segments, i, rings, true);
        }
        for (int i = 0; i <= rings; i++) {
            float lat = 0.5f * (float) Math.PI * i / rings;
            float cl = (float) Math.cos(lat), sl = (float) Math.sin(lat);
            upper[i] = addCapRing(center, radius, cl, sl, topY, segments, i, rings, false);
        }
        for (int i = 0; i < rings; i++) {
            for (int j = 0; j < segments; j++) {
                int next = (j + 1) % segments;
                if (i == 0) {
                    pushIndex(lower[0][0], lower[1][j], lower[1][next]);
                } else {
                    pushIndex(lower[i][j], lower[i + 1][j], lower[i + 1][next]);
                    pushIndex(lower[i][j], lower[i + 1][next], lower[i][next]);
                }
            }
        }
        if (cylHalf > 0f) {
            for (int j = 0; j < segments; j++) {
                int next = (j + 1) % segments;
                int be = lower[rings][j], bn = lower[rings][next];
                int te = upper[0][j], tn = upper[0][next];
                pushIndex(be, te, tn);
                pushIndex(be, tn, bn);
            }
        }
        for (int i = 0; i < rings; i++) {
            for (int j = 0; j < segments; j++) {
                int next = (j + 1) % segments;
                if (i == rings - 1) {
                    pushIndex(upper[i][j], upper[rings][0], upper[i][next]);
                } else {
                    pushIndex(upper[i][j], upper[i + 1][j], upper[i + 1][next]);
                    pushIndex(upper[i][j], upper[i + 1][next], upper[i][next]);
                }
            }
        }
        return this;
    }

    public MeshBuilder addCapsule(Vec3 center, float radius, float height) {
        return addCapsule(center, radius, height, 16, 4);
    }

    /** One latitude ring of a capsule; poles are a single shared vertex. */
    private int[] addCapRing(Vec3 center, float radius, float cosLat, float sinLat,
                             float baseY, int segments, int row, int rings, boolean lower) {
        int[] result = new int[lower ? (row == 0 ? 1 : segments) : (row == rings ? 1 : segments)];
        if (result.length == 1) {
            result[0] = vertexCount;
            putVertex(center.x, baseY + (lower ? -radius : radius), center.z,
                    0f, lower ? -1f : 1f, 0f, 0.5f, lower ? 0f : 1f);
            return result;
        }
        float v = (float) row / rings;
        for (int j = 0; j < segments; j++) {
            float phi = 2f * (float) Math.PI * j / segments;
            float cp = (float) Math.cos(phi), sp = (float) Math.sin(phi);
            float dx = cosLat * cp, dy = sinLat, dz = cosLat * sp;
            result[j] = vertexCount;
            putVertex(center.x + radius * dx, baseY + radius * dy, center.z + radius * dz,
                    dx, dy, dz, (float) j / segments, lower ? v * 0.5f : 0.5f + v * 0.5f);
        }
        return result;
    }

    // ---------------------------------------------------------------- operations

    /** Accumulate area-weighted face normals and normalise them. */
    public MeshBuilder calculateNormals() {
        float[] accum = new float[vertexCount * 3];
        int triangles = triangleCount();
        for (int t = 0; t < triangles; t++) {
            int ia = vertexAt(t, 0), ib = vertexAt(t, 1), ic = vertexAt(t, 2);
            int oa = ia * Mesh.VERTEX_FLOATS, ob = ib * Mesh.VERTEX_FLOATS, oc = ic * Mesh.VERTEX_FLOATS;
            float ax = vertices[oa], ay = vertices[oa + 1], az = vertices[oa + 2];
            float e1x = vertices[ob] - ax, e1y = vertices[ob + 1] - ay, e1z = vertices[ob + 2] - az;
            float e2x = vertices[oc] - ax, e2y = vertices[oc + 1] - ay, e2z = vertices[oc + 2] - az;
            float cx = e1y * e2z - e1z * e2y;
            float cy = e1z * e2x - e1x * e2z;
            float cz = e1x * e2y - e1y * e2x;
            accum[ia * 3] += cx; accum[ia * 3 + 1] += cy; accum[ia * 3 + 2] += cz;
            accum[ib * 3] += cx; accum[ib * 3 + 1] += cy; accum[ib * 3 + 2] += cz;
            accum[ic * 3] += cx; accum[ic * 3 + 1] += cy; accum[ic * 3 + 2] += cz;
        }
        for (int i = 0; i < vertexCount; i++) {
            int a = i * 3, o = i * Mesh.VERTEX_FLOATS + 3;
            float x = accum[a], y = accum[a + 1], z = accum[a + 2];
            float len2 = x * x + y * y + z * z;
            if (len2 > 1e-16f) {
                float inv = 1f / (float) Math.sqrt(len2);
                vertices[o] = x * inv; vertices[o + 1] = y * inv; vertices[o + 2] = z * inv;
            } else {
                // Isolated/degenerate vertices keep a valid unit normal.
                float oldLen = (float) Math.sqrt(vertices[o] * vertices[o] + vertices[o + 1] * vertices[o + 1]
                        + vertices[o + 2] * vertices[o + 2]);
                if (oldLen > 1e-6f) {
                    float inv = 1f / oldLen;
                    vertices[o] *= inv; vertices[o + 1] *= inv; vertices[o + 2] *= inv;
                } else {
                    vertices[o] = 0f; vertices[o + 1] = 1f; vertices[o + 2] = 0f;
                }
            }
        }
        return this;
    }

    /** Accumulate UV-derived tangents, orthogonalised against each final normal. */
    public MeshBuilder calculateTangents() {
        ensureTangents();
        float[] tanAcc = new float[vertexCount * 3];
        float[] bitAcc = new float[vertexCount * 3];
        int triangles = triangleCount();
        for (int t = 0; t < triangles; t++) {
            int ia = vertexAt(t, 0), ib = vertexAt(t, 1), ic = vertexAt(t, 2);
            int oa = ia * Mesh.VERTEX_FLOATS, ob = ib * Mesh.VERTEX_FLOATS, oc = ic * Mesh.VERTEX_FLOATS;
            float ax = vertices[oa], ay = vertices[oa + 1], az = vertices[oa + 2];
            float e1x = vertices[ob] - ax, e1y = vertices[ob + 1] - ay, e1z = vertices[ob + 2] - az;
            float e2x = vertices[oc] - ax, e2y = vertices[oc + 1] - ay, e2z = vertices[oc + 2] - az;
            float du1 = vertices[ob + 6] - vertices[oa + 6], dv1 = vertices[ob + 7] - vertices[oa + 7];
            float du2 = vertices[oc + 6] - vertices[oa + 6], dv2 = vertices[oc + 7] - vertices[oa + 7];
            float det = du1 * dv2 - du2 * dv1;
            float nxv = vertices[oa + 3] + vertices[ob + 3] + vertices[oc + 3];
            float nyv = vertices[oa + 4] + vertices[ob + 4] + vertices[oc + 4];
            float nzv = vertices[oa + 5] + vertices[ob + 5] + vertices[oc + 5];
            float nl = (float) Math.sqrt(nxv * nxv + nyv * nyv + nzv * nzv);
            if (nl > 1e-8f) { nxv /= nl; nyv /= nl; nzv /= nl; }
            else { nxv = 0f; nyv = 1f; nzv = 0f; }

            float px, py, pz, bx, by, bz;
            if (Math.abs(det) > 1e-8f) {
                float inv = 1f / det;
                px = (dv2 * e1x - dv1 * e2x) * inv;
                py = (dv2 * e1y - dv1 * e2y) * inv;
                pz = (dv2 * e1z - dv1 * e2z) * inv;
                bx = (du1 * e2x - du2 * e1x) * inv;
                by = (du1 * e2y - du2 * e1y) * inv;
                bz = (du1 * e2z - du2 * e1z) * inv;
            } else {
                // Degenerate UVs: fall back to the longer triangle edge projected on the normal plane.
                float l1 = e1x * e1x + e1y * e1y + e1z * e1z;
                float l2 = e2x * e2x + e2y * e2y + e2z * e2z;
                px = l1 >= l2 ? e1x : e2x;
                py = l1 >= l2 ? e1y : e2y;
                pz = l1 >= l2 ? e1z : e2z;
                float d = px * nxv + py * nyv + pz * nzv;
                px -= nxv * d; py -= nyv * d; pz -= nzv * d;
                if (px * px + py * py + pz * pz < 1e-12f) {
                    if (Math.abs(nxv) < 0.9f) { px = 1f; py = 0f; pz = 0f; }
                    else { px = 0f; py = 1f; pz = 0f; }
                    d = px * nxv + py * nyv + pz * nzv;
                    px -= nxv * d; py -= nyv * d; pz -= nzv * d;
                }
                bx = nyv * pz - nzv * py;
                by = nzv * px - nxv * pz;
                bz = nxv * py - nyv * px;
            }
            add3(tanAcc, ia, px, py, pz);
            add3(tanAcc, ib, px, py, pz);
            add3(tanAcc, ic, px, py, pz);
            add3(bitAcc, ia, bx, by, bz);
            add3(bitAcc, ib, bx, by, bz);
            add3(bitAcc, ic, bx, by, bz);
        }
        for (int i = 0; i < vertexCount; i++) {
            int a = i * 3, q = i * 4, o = i * Mesh.VERTEX_FLOATS + 3;
            float nxv = vertices[o], nyv = vertices[o + 1], nzv = vertices[o + 2];
            float nl = (float) Math.sqrt(nxv * nxv + nyv * nyv + nzv * nzv);
            if (nl > 1e-8f) { nxv /= nl; nyv /= nl; nzv /= nl; }
            else { nxv = 0f; nyv = 1f; nzv = 0f; }
            float px = tanAcc[a], py = tanAcc[a + 1], pz = tanAcc[a + 2];
            float d = px * nxv + py * nyv + pz * nzv;
            px -= nxv * d; py -= nyv * d; pz -= nzv * d;
            float tl = (float) Math.sqrt(px * px + py * py + pz * pz);
            if (tl > 1e-8f) { px /= tl; py /= tl; pz /= tl; }
            else {
                if (Math.abs(nxv) < 0.9f) { px = 1f; py = 0f; pz = 0f; }
                else { px = 0f; py = 1f; pz = 0f; }
                d = px * nxv + py * nyv + pz * nzv;
                px -= nxv * d; py -= nyv * d; pz -= nzv * d;
                tl = (float) Math.sqrt(px * px + py * py + pz * pz);
                if (tl > 1e-8f) { px /= tl; py /= tl; pz /= tl; }
            }
            float bx = bitAcc[a], by = bitAcc[a + 1], bz = bitAcc[a + 2];
            float crossX = nyv * pz - nzv * py;
            float crossY = nzv * px - nxv * pz;
            float crossZ = nxv * py - nyv * px;
            float w = crossX * bx + crossY * by + crossZ * bz >= 0f ? 1f : -1f;
            tangents[q] = px; tangents[q + 1] = py; tangents[q + 2] = pz; tangents[q + 3] = w;
        }
        return this;
    }

    /** Append a mesh, optionally transformed (position, normal and tangent included). */
    public MeshBuilder merge(Mesh mesh, Transform transform) {
        if (mesh == null) return this;
        int count = mesh.vertexCount();
        int base = vertexCount;
        ensureVertices(count);
        float[] src = mesh.vertices();
        float[] m = transform == null ? null : transform.matrix().m;
        float[] invNormal = m == null ? null : invertUpper3(m);
        if (mesh.tangents() != null) ensureTangents();

        for (int i = 0; i < count; i++) {
            int so = i * Mesh.VERTEX_FLOATS;
            float px = src[so], py = src[so + 1], pz = src[so + 2];
            float nX = src[so + 3], nY = src[so + 4], nZ = src[so + 5];
            if (m != null) {
                float wx = px * m[0] + py * m[4] + pz * m[8] + m[12];
                float wy = px * m[1] + py * m[5] + pz * m[9] + m[13];
                float wz = px * m[2] + py * m[6] + pz * m[10] + m[14];
                px = wx; py = wy; pz = wz;
                if (invNormal != null) {
                    float vx = nX * invNormal[0] + nY * invNormal[3] + nZ * invNormal[6];
                    float vy = nX * invNormal[1] + nY * invNormal[4] + nZ * invNormal[7];
                    float vz = nX * invNormal[2] + nY * invNormal[5] + nZ * invNormal[8];
                    nX = vx; nY = vy; nZ = vz;
                } else {
                    float vx = nX * m[0] + nY * m[4] + nZ * m[8];
                    float vy = nX * m[1] + nY * m[5] + nZ * m[9];
                    float vz = nX * m[2] + nY * m[6] + nZ * m[10];
                    nX = vx; nY = vy; nZ = vz;
                }
                float nl = (float) Math.sqrt(nX * nX + nY * nY + nZ * nZ);
                if (nl > 1e-8f) { nX /= nl; nY /= nl; nZ /= nl; }
            }
            putVertex(px, py, pz, nX, nY, nZ, src[so + 6], src[so + 7]);
            if (tangents != null && mesh.tangents() != null) {
                float[] st = mesh.tangents();
                int sq = i * 4, dq = (base + i) * 4;
                float vx = st[sq], vy = st[sq + 1], vz = st[sq + 2];
                if (m != null) {
                    float wx = vx * m[0] + vy * m[4] + vz * m[8];
                    float wy = vx * m[1] + vy * m[5] + vz * m[9];
                    float wz = vx * m[2] + vy * m[6] + vz * m[10];
                    vx = wx; vy = wy; vz = wz;
                    float d = vx * nX + vy * nY + vz * nZ;
                    vx -= nX * d; vy -= nY * d; vz -= nZ * d;
                    float tl = (float) Math.sqrt(vx * vx + vy * vy + vz * vz);
                    if (tl > 1e-8f) { vx /= tl; vy /= tl; vz /= tl; }
                }
                tangents[dq] = vx; tangents[dq + 1] = vy; tangents[dq + 2] = vz; tangents[dq + 3] = st[sq + 3];
            }
        }

        int[] srcIdx = mesh.indices();
        int usedIdx = mesh.indexCount() > 0 ? mesh.indexCount() : mesh.vertexCount();
        ensureIndices(usedIdx);
        if (mesh.indexCount() > 0) {
            for (int i = 0; i < usedIdx; i++) pushIndex(srcIdx[i] + base);
        } else {
            for (int i = 0; i < usedIdx; i++) pushIndex(base + i);
        }
        for (Mesh.Face face : mesh.faces()) faces.add(face.transformed(transform));
        return this;
    }

    public MeshBuilder merge(Mesh mesh) {
        return merge(mesh, (Transform) null);
    }

    /** Swap the second and third vertex of every triangle. */
    public MeshBuilder flipWinding() {
        if (indexCount > 0) {
            for (int i = 0; i + 2 < indexCount; i += 3) {
                int tmp = indices[i + 1];
                indices[i + 1] = indices[i + 2];
                indices[i + 2] = tmp;
            }
        } else {
            for (int i = 0; i + 2 < vertexCount; i += 3) {
                int a = (i + 1) * Mesh.VERTEX_FLOATS, b = (i + 2) * Mesh.VERTEX_FLOATS;
                for (int f = 0; f < Mesh.VERTEX_FLOATS; f++) {
                    float tmp = vertices[a + f];
                    vertices[a + f] = vertices[b + f];
                    vertices[b + f] = tmp;
                }
                if (tangents != null) {
                    int qa = (i + 1) * 4, qb = (i + 2) * 4;
                    for (int f = 0; f < 4; f++) {
                        float tmp = tangents[qa + f];
                        tangents[qa + f] = tangents[qb + f];
                        tangents[qb + f] = tmp;
                    }
                }
            }
        }
        return this;
    }

    public Mesh build() {
        validate();
        float[] packed = Arrays.copyOf(vertices, vertexCount * Mesh.VERTEX_FLOATS);
        float[] tan = tangents == null ? null : Arrays.copyOf(tangents, vertexCount * 4);
        Aabb box = bounds == null ? null : new Aabb().set(bounds);
        return new Mesh(packed, vertexCount, Arrays.copyOf(indices, indexCount), indexCount,
                tan, box, false, faces);
    }

    public Mesh buildDynamic() {
        validate();
        int capacity = Math.max(vertexCount, 64);
        float[] packed = Arrays.copyOf(vertices, capacity * Mesh.VERTEX_FLOATS);
        float[] tan = tangents == null ? null : Arrays.copyOf(tangents, capacity * 4);
        Aabb box = bounds == null ? null : new Aabb().set(bounds);
        return new Mesh(packed, vertexCount, Arrays.copyOf(indices, indexCount), indexCount,
                tan, box, true, faces);
    }

    // ---------------------------------------------------------------- helpers

    private void validate() {
        for (int i = 0; i < indexCount; i++) {
            if (indices[i] >= vertexCount) {
                throw new IllegalArgumentException("index " + indices[i] + " is out of range");
            }
        }
    }

    private int triangleCount() {
        return (indexCount > 0 ? indexCount : vertexCount) / 3;
    }

    private int vertexAt(int triangle, int corner) {
        int i = triangle * 3 + corner;
        return indexCount > 0 ? indices[i] : i;
    }

    private static void add3(float[] array, int vertex, float x, float y, float z) {
        int o = vertex * 3;
        array[o] += x; array[o + 1] += y; array[o + 2] += z;
    }

    private void putVertex(float x, float y, float z, float inNx, float inNy, float inNz, float inU, float inV) {
        ensureVertices(1);
        int o = vertexCount * Mesh.VERTEX_FLOATS;
        vertices[o] = x; vertices[o + 1] = y; vertices[o + 2] = z;
        vertices[o + 3] = inNx; vertices[o + 4] = inNy; vertices[o + 5] = inNz;
        vertices[o + 6] = inU; vertices[o + 7] = inV;
        vertices[o + 8] = cr; vertices[o + 9] = cg; vertices[o + 10] = cb; vertices[o + 11] = ca;
        if (tangents != null) {
            int q = vertexCount * 4;
            tangents[q] = tx; tangents[q + 1] = ty; tangents[q + 2] = tz; tangents[q + 3] = tw;
        }
        vertexCount++;
    }

    private void putQuad(float ax, float ay, float az, float bx, float by, float bz,
                         float cx, float cy, float cz, float dx, float dy, float dz,
                         float fnx, float fny, float fnz) {
        float oldU = u, oldV = v;
        int base = vertexCount;
        putVertex(ax, ay, az, fnx, fny, fnz, 0f, 0f);
        putVertex(bx, by, bz, fnx, fny, fnz, 1f, 0f);
        putVertex(cx, cy, cz, fnx, fny, fnz, 1f, 1f);
        putVertex(dx, dy, dz, fnx, fny, fnz, 0f, 1f);
        u = oldU; v = oldV;
        pushIndex(base, base + 1, base + 2);
        pushIndex(base, base + 2, base + 3);
    }

    private void pushIndex(int index) {
        ensureIndices(1);
        indices[indexCount++] = index;
    }

    private void pushIndex(int a, int b, int c) {
        ensureIndices(3);
        indices[indexCount] = a;
        indices[indexCount + 1] = b;
        indices[indexCount + 2] = c;
        indexCount += 3;
    }

    private void ensureVertices(int extra) {
        int required = (vertexCount + extra) * Mesh.VERTEX_FLOATS;
        if (required <= vertices.length) return;
        int capacity = Math.max(required, vertices.length * 2);
        vertices = Arrays.copyOf(vertices, capacity);
        if (tangents != null) tangents = Arrays.copyOf(tangents, (capacity / Mesh.VERTEX_FLOATS) * 4);
    }

    private void ensureTangents() {
        if (tangents == null) tangents = new float[(vertices.length / Mesh.VERTEX_FLOATS) * 4];
    }

    private void ensureIndices(int extra) {
        int required = indexCount + extra;
        if (required <= indices.length) return;
        indices = Arrays.copyOf(indices, Math.max(required, indices.length * 2));
    }

    private static void requireSegments(int segments, int min) {
        if (segments < min) throw new IllegalArgumentException("segments must be >= " + min);
    }

    /** Inverse of the upper-left 3x3 of a row-vector-convention Mat4, or null if singular. */
    private static float[] invertUpper3(float[] m) {
        float a = m[0], b = m[1], c = m[2];
        float d = m[4], e = m[5], f = m[6];
        float g = m[8], h = m[9], i = m[10];
        float det = a * (e * i - f * h) - b * (d * i - f * g) + c * (d * h - e * g);
        if (Math.abs(det) < 1e-8f) return null;
        float inv = 1f / det;
        return new float[] {
                (e * i - f * h) * inv, (c * h - b * i) * inv, (b * f - c * e) * inv,
                (f * g - d * i) * inv, (a * i - c * g) * inv, (c * d - a * f) * inv,
                (d * h - e * g) * inv, (b * g - a * h) * inv, (a * e - b * d) * inv
        };
    }
}
