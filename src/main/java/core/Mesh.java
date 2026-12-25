package core;

/**
 * CPU-side mesh data. Vertices are laid out as:
 * x,y,z, u,v, nx,ny,nz, tx,ty,tz, materialSlot  (12 floats per vertex).
 *
 * materialIndex addresses the material SSBO. MeshFactory fills it with 0;
 * BlockBenchLoader fills it with the texture-variable index of each element face,
 * which the renderer remaps to a real material slot when the model is uploaded.
 */
public class Mesh {
    public static final int FLOATS_PER_VERTEX = 12;

    public String name;
    public float[] vertices;
    public int[] indices;

    /** Optional per-face ranges (legacy block meshes). */
    public int[] faceIndexStart = new int[6];
    public int[] faceIndexCount = new int[6];

    public int vertexCount() { return vertices == null ? 0 : vertices.length / FLOATS_PER_VERTEX; }
    public int indexCount() { return indices == null ? 0 : indices.length; }
}
