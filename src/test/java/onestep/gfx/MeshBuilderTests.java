package onestep.gfx;

import onestep.math.Aabb;
import onestep.math.Color;
import onestep.math.Transform;
import onestep.math.Vec3;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Headless CPU checks for the M4 mesh subsystem. */
class MeshBuilderTests {
    private static final float EPS = 1e-5f;

    @Test
    void vertexLayoutMatchesTheSolidDrawQueueLayout() {
        assertEquals(12, Mesh.VERTEX_FLOATS); // Draw3DQueue.SOLID_VERTEX_FLOATS
        Mesh box = MeshBuilder.begin().addBox(new Vec3(), new Vec3(1f, 1f, 1f)).build();
        assertEquals(24, box.vertexCount());
        assertEquals(36, box.indexCount());
        assertEquals(12, box.triangleCount());
        assertEquals(1f, box.vertices()[11], EPS); // default colour alpha of first vertex
    }

    @Test
    void calculatedNormalsAreUnitLengthAndOutward() {
        Mesh box = MeshBuilder.begin().addBox(new Vec3(), new Vec3(2f, 2f, 2f))
                .calculateNormals().build();
        for (int i = 0; i < box.vertexCount(); i++) {
            int o = i * Mesh.VERTEX_FLOATS + 3;
            float[] n = {box.vertices()[o], box.vertices()[o + 1], box.vertices()[o + 2]};
            assertEquals(1f, Math.sqrt(n[0] * n[0] + n[1] * n[1] + n[2] * n[2]), EPS);
            if (i < 4) assertEquals(1f, n[0], EPS, "first box face must face +X");
            if (i >= 4 && i < 8) assertEquals(-1f, n[0], EPS, "second box face must face -X");
        }
        Mesh sphere = Mesh.primitive(Primitive.SPHERE);
        for (int i = 0; i < sphere.vertexCount(); i++) {
            int o = i * Mesh.VERTEX_FLOATS + 3;
            float[] n = {sphere.vertices()[o], sphere.vertices()[o + 1], sphere.vertices()[o + 2]};
            assertEquals(1f, Math.sqrt(n[0] * n[0] + n[1] * n[1] + n[2] * n[2]), EPS);
        }
    }

    @Test
    void calculatedTangentsAreUnitLengthAndOrthogonalToNormals() {
        Mesh quad = MeshBuilder.begin()
                .addQuad(new Vec3(-0.5f, 0f, 0.5f), new Vec3(0.5f, 0f, 0.5f),
                        new Vec3(0.5f, 0f, -0.5f), new Vec3(-0.5f, 0f, -0.5f))
                .calculateNormals().calculateTangents().build();
        assertNotNull(quad.tangents());
        assertEquals(quad.vertexCount() * 4, quad.tangents().length);

        Mesh sphere = MeshBuilder.begin().addSphere(new Vec3(), 1f, 12, 6)
                .calculateNormals().calculateTangents().build();
        for (Mesh mesh : new Mesh[]{quad, sphere}) {
            for (int i = 0; i < mesh.vertexCount(); i++) {
                int vo = i * Mesh.VERTEX_FLOATS, to = i * 4;
                float nx = mesh.vertices()[vo + 3], ny = mesh.vertices()[vo + 4], nz = mesh.vertices()[vo + 5];
                float tx = mesh.tangents()[to], ty = mesh.tangents()[to + 1], tz = mesh.tangents()[to + 2];
                assertEquals(0f, nx * tx + ny * ty + nz * tz, EPS, "tangent must be orthogonal to normal");
                assertEquals(1f, Math.sqrt(tx * tx + ty * ty + tz * tz), EPS);
            }
        }
    }

    @Test
    void mergeOffsetsIndicesAndAppliesTransform() {
        Mesh box = MeshBuilder.begin().addBox(new Vec3(), new Vec3(1f, 1f, 1f)).build();
        Mesh plane = MeshBuilder.begin().addPlane(new Vec3(), 1f, 1f).build();
        Transform shift = new Transform();
        shift.position = new Vec3(10f, 0f, 0f);

        Mesh merged = MeshBuilder.begin().merge(box, null).merge(plane, shift).build();
        assertEquals(28, merged.vertexCount());
        assertEquals(42, merged.indexCount());
        assertEquals(14, merged.triangleCount());
        assertEquals(24, merged.indices()[36], "plane indices must be offset by the box vertex count");
        assertEquals(10f + 0.5f, merged.bounds().maxX, EPS);
        assertEquals(9.5f, merged.vertices()[24 * Mesh.VERTEX_FLOATS], EPS);
    }

    @Test
    void primitiveTriangleCountsMatchTheGeneratorFormulas() {
        assertEquals(12, Mesh.primitive(Primitive.CUBE).triangleCount());
        assertEquals(2, Mesh.primitive(Primitive.QUAD).triangleCount());
        assertEquals(2, Mesh.primitive(Primitive.PLANE).triangleCount());
        assertEquals(4 * PrimitiveMeshes.DEFAULT_SEGMENTS,
                Mesh.primitive(Primitive.CYLINDER).triangleCount());
        assertEquals(2 * PrimitiveMeshes.DEFAULT_SEGMENTS,
                Mesh.primitive(Primitive.CONE).triangleCount());
        assertEquals(2 * PrimitiveMeshes.DEFAULT_SEGMENTS * (PrimitiveMeshes.DEFAULT_RINGS - 1),
                Mesh.primitive(Primitive.SPHERE).triangleCount());
        assertEquals(4 * PrimitiveMeshes.DEFAULT_CAPSULE_RINGS * PrimitiveMeshes.DEFAULT_SEGMENTS,
                Mesh.primitive(Primitive.CAPSULE).triangleCount());
        assertEquals(2 * PrimitiveMeshes.TORUS_SEGMENTS * PrimitiveMeshes.TORUS_TUBE_SEGMENTS,
                Mesh.primitive(Primitive.TORUS).triangleCount());
    }

    @Test
    void closedPrimitivesHaveNoBoundaryEdgesAfterWelding() {
        for (Primitive primitive : new Primitive[]{Primitive.CUBE, Primitive.SPHERE,
                Primitive.CYLINDER, Primitive.CONE, Primitive.CAPSULE}) {
            Mesh mesh = Mesh.primitive(primitive);
            Map<String, Integer> edges = weldedEdgeCounts(mesh);
            for (Map.Entry<String, Integer> e : edges.entrySet()) {
                assertEquals(2, e.getValue().intValue(), primitive + " has an open edge at " + e.getKey());
            }
        }
    }

    @Test
    void flipWindingReversesIndexOrderAndNormalDirection() {
        MeshBuilder builder = MeshBuilder.begin()
                .addTriangle(new Vec3(0f, 0f, 0f), new Vec3(1f, 0f, 0f), new Vec3(0f, 1f, 0f))
                .calculateNormals();
        Mesh before = builder.build();
        assertEquals(0, before.indices()[0]);
        assertEquals(1, before.indices()[1]);
        assertEquals(2, before.indices()[2]);
        assertEquals(1f, before.vertices()[5], EPS);

        Mesh after = builder.flipWinding().build();
        assertEquals(0, after.indices()[0]);
        assertEquals(2, after.indices()[1]);
        assertEquals(1, after.indices()[2]);
        Mesh flippedNormals = builder.calculateNormals().build();
        assertEquals(-1f, flippedNormals.vertices()[5], EPS);
    }

    @Test
    void dynamicMeshesCanBeRewrittenWithinCapacity() {
        Mesh dynamic = MeshBuilder.begin()
                .addQuad(new Vec3(), new Vec3(1f, 0f, 0f), new Vec3(1f, 0f, 1f), new Vec3(0f, 0f, 1f))
                .buildDynamic();
        assertTrue(dynamic.isDynamic());
        assertEquals(2, dynamic.triangleCount());

        float[] replacement = packedTriangle();
        dynamic.update(replacement);
        assertEquals(3, dynamic.vertexCount());
        assertEquals(2f, dynamic.vertices()[Mesh.VERTEX_FLOATS], EPS);

        Mesh fresh = Mesh.dynamic(2);
        fresh.update(new float[Mesh.VERTEX_FLOATS * 2]);
        assertEquals(2, fresh.vertexCount());
        assertThrows(IllegalArgumentException.class,
                () -> fresh.update(new float[Mesh.VERTEX_FLOATS * 3]));
    }

    @Test
    void boundsCanBeGivenExplicitlyOrComputedFromVertices() {
        float[] packed = packedTriangle();
        Mesh explicit = Mesh.create().vertices(packed).indices(0, 1, 2)
                .bounds(new Aabb(-1f, -2f, -3f, 4f, 5f, 6f)).build();
        Aabb box = explicit.bounds();
        assertEquals(-1f, box.minX, EPS);
        assertEquals(-2f, box.minY, EPS);
        assertEquals(-3f, box.minZ, EPS);
        assertEquals(4f, box.maxX, EPS);
        assertEquals(5f, box.maxY, EPS);
        assertEquals(6f, box.maxZ, EPS);
        assertEquals(1, explicit.triangleCount());

        Mesh computed = Mesh.create().vertices(packed).indices(0, 1, 2).build();
        assertEquals(0f, computed.bounds().minX, EPS);
        assertEquals(3f, computed.bounds().maxY, EPS);
        assertEquals(0f, computed.bounds().maxZ, EPS);
    }

    private static float[] packedTriangle() {
        float[] packed = new float[Mesh.VERTEX_FLOATS * 3];
        float[][] positions = {{0f, 0f, 0f}, {2f, 0f, 0f}, {0f, 3f, 0f}};
        for (int i = 0; i < 3; i++) {
            int o = i * Mesh.VERTEX_FLOATS;
            packed[o] = positions[i][0];
            packed[o + 1] = positions[i][1];
            packed[o + 2] = positions[i][2];
            packed[o + 3] = 0f; packed[o + 4] = 0f; packed[o + 5] = 1f;
            packed[o + 6] = 0f; packed[o + 7] = 0f;
            packed[o + 8] = Color.WHITE.r; packed[o + 9] = Color.WHITE.g;
            packed[o + 10] = Color.WHITE.b; packed[o + 11] = Color.WHITE.a;
        }
        return packed;
    }

    private static Map<String, Integer> weldedEdgeCounts(Mesh mesh) {
        Map<String, Integer> counts = new HashMap<>();
        int[] idx = mesh.indices();
        for (int t = 0; t < mesh.triangleCount(); t++) {
            String[] keys = {
                    positionKey(mesh, idx[t * 3]),
                    positionKey(mesh, idx[t * 3 + 1]),
                    positionKey(mesh, idx[t * 3 + 2])
            };
            for (int e = 0; e < 3; e++) {
                String a = keys[e], b = keys[(e + 1) % 3];
                String edge = a.compareTo(b) <= 0 ? a + "|" + b : b + "|" + a;
                counts.put(edge, counts.getOrDefault(edge, 0) + 1);
            }
        }
        return counts;
    }

    private static String positionKey(Mesh mesh, int vertex) {
        int o = vertex * Mesh.VERTEX_FLOATS;
        return Math.round(mesh.vertices()[o] * 1000f) + ","
                + Math.round(mesh.vertices()[o + 1] * 1000f) + ","
                + Math.round(mesh.vertices()[o + 2] * 1000f);
    }
}
