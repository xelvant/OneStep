package core;

import game.ecs.AABB;

import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.List;

/** Format-neutral mesh + materials produced by the import pipeline. */
public final class ImportedModel {
    public String id;
    public String sourcePath;
    public String format;
    public String hash;
    /** Direct buffers keep large imported geometry off the Java heap. */
    public FloatBuffer vertices; // pos3, uv2, normal3, tangent3, material slot
    public IntBuffer indices;
    public AABB localBounds = new AABB();
    /** Materials indexed by the per-vertex material slot. */
    public final List<Material> materials = new ArrayList<>();
    /** Texture files that should be copied into resources/models alongside this model. */
    public final List<String> textureFiles = new ArrayList<>();

    public int vertexCount() {
        return vertices == null ? 0 : vertices.remaining() / Mesh.FLOATS_PER_VERTEX;
    }

    public int indexCount() {
        return indices == null ? 0 : indices.remaining();
    }
}
