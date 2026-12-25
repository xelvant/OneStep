package onestep.gfx;

import onestep.math.Vec3;

/** Default unit-sized geometry behind {@link Mesh#primitive(Primitive)}. */
public final class PrimitiveMeshes {
    public static final int DEFAULT_SEGMENTS = 16;
    public static final int DEFAULT_RINGS = 8;
    public static final int DEFAULT_CAPSULE_RINGS = 4;
    public static final int TORUS_SEGMENTS = 16;
    public static final int TORUS_TUBE_SEGMENTS = 8;

    private PrimitiveMeshes() { }

    public static Mesh create(Primitive primitive) {
        if (primitive == null) throw new IllegalArgumentException("primitive must not be null");
        MeshBuilder b = MeshBuilder.begin();
        switch (primitive) {
            case CUBE:
                b.addBox(new Vec3(0f, 0f, 0f), new Vec3(1f, 1f, 1f));
                break;
            case SPHERE:
                b.addSphere(new Vec3(), 0.5f, DEFAULT_SEGMENTS, DEFAULT_RINGS);
                break;
            case PLANE:
                b.addPlane(new Vec3(), 1f, 1f);
                break;
            case CYLINDER:
                b.addCylinder(new Vec3(), 0.5f, 1f, DEFAULT_SEGMENTS);
                break;
            case CAPSULE:
                b.addCapsule(new Vec3(), 0.5f, 2f, DEFAULT_SEGMENTS, DEFAULT_CAPSULE_RINGS);
                break;
            case CONE:
                b.addCone(new Vec3(), 0.5f, 1f, DEFAULT_SEGMENTS);
                break;
            case TORUS:
                return torus();
            case QUAD:
                b.addQuad(new Vec3(-0.5f, 0f, 0.5f), new Vec3(0.5f, 0f, 0.5f),
                        new Vec3(0.5f, 0f, -0.5f), new Vec3(-0.5f, 0f, -0.5f));
                b.normal(0f, 1f, 0f);
                break;
            default:
                throw new IllegalArgumentException("unsupported primitive: " + primitive);
        }
        return b.build();
    }

    /** Major radius 0.35, minor radius 0.15, lying in the XZ plane. */
    private static Mesh torus() {
        int seg = TORUS_SEGMENTS, tube = TORUS_TUBE_SEGMENTS;
        float major = 0.35f, minor = 0.15f;
        float[] packed = new float[(seg + 1) * (tube + 1) * Mesh.VERTEX_FLOATS];
        int[] indices = new int[seg * tube * 6];
        int v = 0;
        for (int i = 0; i <= seg; i++) {
            float u = 2f * (float) Math.PI * i / seg;
            float cu = (float) Math.cos(u), su = (float) Math.sin(u);
            for (int j = 0; j <= tube; j++) {
                float t = 2f * (float) Math.PI * j / tube;
                float ct = (float) Math.cos(t), st = (float) Math.sin(t);
                float nx = ct * cu, ny = st, nz = ct * su;
                int o = v++ * Mesh.VERTEX_FLOATS;
                packed[o] = (major + minor * ct) * cu;
                packed[o + 1] = minor * st;
                packed[o + 2] = (major + minor * ct) * su;
                packed[o + 3] = nx; packed[o + 4] = ny; packed[o + 5] = nz;
                packed[o + 6] = (float) i / seg; packed[o + 7] = (float) j / tube;
                packed[o + 8] = 1f; packed[o + 9] = 1f; packed[o + 10] = 1f; packed[o + 11] = 1f;
            }
        }
        int k = 0;
        for (int i = 0; i < seg; i++) {
            for (int j = 0; j < tube; j++) {
                int a = i * (tube + 1) + j;
                int b = a + 1;
                int c = (i + 1) * (tube + 1) + j;
                int d = c + 1;
                indices[k++] = a; indices[k++] = b; indices[k++] = d;
                indices[k++] = a; indices[k++] = d; indices[k++] = c;
            }
        }
        return MeshBuilder.begin().vertices(packed).indices(indices).build();
    }
}
