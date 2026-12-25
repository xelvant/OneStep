package onestep.gfx;

import core.AssimpModelLoader;
import core.ImportedModel;
import onestep.assets.Assets;
import onestep.assets.TextureOptions;
import onestep.math.Aabb;
import onestep.math.Color;
import onestep.math.Vec3;

import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Loaded mesh asset sharing immutable CPU geometry with its instances. */
public final class Model {
    /** Lightweight named node handle; the legacy importer exposes mesh parts as nodes. */
    public static final class Node {
        private final String name;
        private final int index;
        Node(String name, int index) { this.name = name; this.index = index; }
        public String name() { return name; }
        public int index() { return index; }
        @Override public String toString() { return name; }
    }

    private final String name;
    private final List<Mesh> meshes = new ArrayList<>();
    private final List<String> nodeNames = new ArrayList<>();
    private final List<Material> materials = new ArrayList<>();
    private final List<String> animations = new ArrayList<>();
    private final Map<String, Node> nodes = new LinkedHashMap<>();
    private final Aabb bounds = new Aabb();

    /**
     * Imported model maps stay smooth (the 2D pixelArt default does not apply to 3D
     * surfaces). Colour maps are sRGB; data maps (normal/roughness/metal/AO) are linear.
     */
    private static final TextureOptions COLOR_MAP = new TextureOptions().dedicated(true)
            .pixelArt(false).filter(TextureOptions.Filter.LINEAR).mipmaps(true);
    private static final TextureOptions DATA_MAP = new TextureOptions().srgb(false).dedicated(true)
            .pixelArt(false).filter(TextureOptions.Filter.LINEAR).mipmaps(true);

    private Model(String name) { this.name = name == null ? "model" : name; }

    public static Model create(String name) { return new Model(name); }

    /** Imports Assimp-supported formats (glTF/GLB, OBJ, FBX, DAE, STL, PLY, 3DS). */

    public static Model load(String path) {
        String resolved = Assets.resolve(path);
        Path source = Path.of(resolved);
        String texPath = source.getParent() == null ? Path.of(".").toString() : source.getParent().toString();
        return load(path, texPath);
    }
    public static Model load(String path, String texPath) {
        try {
            String resolved = Assets.resolve(path);
            Path source = Path.of(resolved);
            resolved = Assets.resolve(texPath);
            Path textures = Path.of(resolved);
            ImportedModel imported;
            String namespace = source.getFileName() == null ? "model" : source.getFileName().toString();
            if (java.nio.file.Files.isRegularFile(source)) {
                imported = AssimpModelLoader.load(source, textures, namespace);
            } else {
                byte[] bytes = Assets.bytes(path);
                if (bytes.length == 0) {
                    throw new RuntimeException("model asset not found: " + path);
                }
                imported = AssimpModelLoader.load(bytes, path, textures, namespace);
            }
            Model model = create(imported.id == null ? source.getFileName().toString() : imported.id);
            appendMaterialMeshes(model, imported);
            for (core.Material m : imported.materials) {
                Material material = Material.create(m.name == null ? "imported" : m.name);
                if (m.albedoFactor != null && m.albedoFactor.length >= 3) {
                    float a = m.albedoFactor.length >= 4 ? m.albedoFactor[3] : 1f;
                    material.albedo(Color.rgba(m.albedoFactor[0], m.albedoFactor[1],
                            m.albedoFactor[2], a)).alpha(a);
                }
                material.roughness(m.roughnessFactor).metallic(m.metallicFactor).cutoff(m.alphaCutoff);
                switch (m.alphaMode) {
                    case core.Material.ALPHA_CUTOUT -> material.alphaMode(Material.AlphaMode.CUTOUT);
                    case core.Material.ALPHA_BLEND -> material.alphaMode(Material.AlphaMode.BLEND);
                    default -> material.alphaMode(Material.AlphaMode.OPAQUE);
                }
                // Stream imported maps on the decoder worker. The initial 1K level appears
                // through the normal dirty-texture path; close-up 2K upgrades stay optional.
                if (notBlank(m.albedoPath))
                    material.albedo(Assets.streamTexture(m.albedoPath, COLOR_MAP));
                if (notBlank(m.normalPath))
                    material.normal(Assets.streamTexture(m.normalPath, DATA_MAP));
                if (notBlank(m.roughnessPath))
                    material.roughness(Assets.streamTexture(m.roughnessPath, DATA_MAP));
                if (notBlank(m.metallicPath))
                    material.metallic(Assets.streamTexture(m.metallicPath, DATA_MAP));
                if (notBlank(m.aoPath))
                    material.ao(Assets.streamTexture(m.aoPath, DATA_MAP));
                if (notBlank(m.emissivePath))
                    material.emissive(Assets.streamTexture(m.emissivePath, COLOR_MAP), 1f);
                if (m.emissiveFactor != null && m.emissiveFactor.length >= 3
                        && (m.emissiveFactor[0] > 0f || m.emissiveFactor[1] > 0f
                            || m.emissiveFactor[2] > 0f)) {
                    material.emissive(Color.rgba(m.emissiveFactor[0], m.emissiveFactor[1],
                            m.emissiveFactor[2], 1f), 1f);
                }
                model.materials.add(material);
            }
            if (model.materials.isEmpty()) model.materials.add(Material.create("imported"));
            model.recomputeBounds();
            return model;
        } catch (Exception e) {
            throw new IllegalStateException("Failed to load model " + path, e);
        }
    }

    public String name() { return name; }
    public List<Mesh> meshes() { return meshes; }
    public List<String> nodeNames() { return nodeNames; }
    public List<Material> materials() { return materials; }
    public Aabb bounds() { return bounds; }
    public List<String> animations() { return animations; }

    public Model addMesh(String nodeName, Mesh mesh) {
        Objects.requireNonNull(mesh, "mesh");
        int i = meshes.size();
        String name = nodeName == null || nodeName.isBlank() ? "node_" + i : nodeName;
        meshes.add(mesh);
        nodeNames.add(name);
        nodes.put(name, new Node(name, i));
        return this;
    }
    public Model addMaterial(Material material) {
        materials.add(material == null ? Material.create("material") : material);
        return this;
    }
    public Model addAnimation(String name) { if (name != null) animations.add(name); return this; }

    public Node node(String name) { return nodes.get(name); }
    public Mesh mesh(int index) { return index >= 0 && index < meshes.size() ? meshes.get(index) : null; }
    public Material material(int index) {
        return index >= 0 && index < materials.size() ? materials.get(index) : null;
    }
    public Material material(int index, Material value) {
        while (materials.size() <= index) materials.add(Material.create("material"));
        materials.set(index, value);
        return value;
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }

    /**
     * Splits the importer's merged vertex stream into one mesh per material slot.
     *
     * <p>Draw calls pair mesh {@code i} with material {@code i}, so a merged mesh
     * would paint the whole model with material 0. Keeping an (possibly empty) mesh
     * for every slot preserves that pairing and lets each imported PBR map bind to
     * the geometry that actually uses it. Vertices are compacted per slot so the
     * split does not duplicate the full model.</p>
     */
    private static void appendMaterialMeshes(Model model, ImportedModel imported) {
        FloatBuffer vb = imported.vertices;
        IntBuffer ib = imported.indices;
        if (vb == null || ib == null) return;
        int vertexCount = imported.vertexCount();
        int indexCount = imported.indexCount();
        if (vertexCount <= 0 || indexCount <= 0) return;
        int slotCount = Math.max(1, imported.materials.size());
        int triangleCount = indexCount / 3;
        if (triangleCount <= 0) return;

        int[] indices = new int[indexCount];
        ib.duplicate().get(indices);

        // Group triangles by the material slot recorded on their first vertex.
        int[] triangleSlot = new int[triangleCount];
        int[] slotTriangleCount = new int[slotCount];
        for (int t = 0; t < triangleCount; t++) {
            int vertex = indices[t * 3];
            int slot = vertexToSlot(vb, vertex, slotCount);
            triangleSlot[t] = slot;
            slotTriangleCount[slot]++;
        }
        int[] slotTriangleStart = new int[slotCount + 1];
        for (int s = 0; s < slotCount; s++) {
            slotTriangleStart[s + 1] = slotTriangleStart[s] + slotTriangleCount[s];
        }
        int[] slotTriangles = new int[triangleCount];
        int[] cursor = Arrays.copyOf(slotTriangleStart, slotCount);
        for (int t = 0; t < triangleCount; t++) {
            slotTriangles[cursor[triangleSlot[t]]++] = t;
        }

        int[] remap = new int[vertexCount];
        Arrays.fill(remap, -1);
        int[] used = new int[vertexCount];
        String baseName = imported.id == null ? "mesh" : imported.id;
        for (int slot = 0; slot < slotCount; slot++) {
            int first = slotTriangleStart[slot];
            int end = first + slotTriangleCount[slot];
            int localVertexCount = 0;
            for (int k = first; k < end; k++) {
                int t = slotTriangles[k];
                for (int c = 0; c < 3; c++) {
                    int vertex = indices[t * 3 + c];
                    if (remap[vertex] < 0) {
                        remap[vertex] = localVertexCount;
                        used[localVertexCount++] = vertex;
                    }
                }
            }
            if (localVertexCount == 0) {
                // Empty slot keeps mesh index aligned with its material index.
                model.addMesh(baseName + "#" + slot, MeshBuilder.begin()
                        .bounds(new Aabb(imported.localBounds.minX, imported.localBounds.minY,
                                imported.localBounds.minZ, imported.localBounds.maxX,
                                imported.localBounds.maxY, imported.localBounds.maxZ))
                        .build());
                continue;
            }
            float[] packed = new float[localVertexCount * Mesh.VERTEX_FLOATS];
            for (int v = 0; v < localVertexCount; v++) {
                int source = used[v] * 12, dest = v * Mesh.VERTEX_FLOATS;
                // importer: pos3 uv2 normal3 tangent3 material; engine: pos3 normal3 uv2 color4
                packed[dest] = vb.get(source);
                packed[dest + 1] = vb.get(source + 1);
                packed[dest + 2] = vb.get(source + 2);
                packed[dest + 3] = vb.get(source + 5);
                packed[dest + 4] = vb.get(source + 6);
                packed[dest + 5] = vb.get(source + 7);
                packed[dest + 6] = vb.get(source + 3);
                packed[dest + 7] = vb.get(source + 4);
                packed[dest + 8] = 1f; packed[dest + 9] = 1f;
                packed[dest + 10] = 1f; packed[dest + 11] = 1f;
            }
            int[] meshIndices = new int[(end - first) * 3];
            int out = 0;
            for (int k = first; k < end; k++) {
                int t = slotTriangles[k];
                for (int c = 0; c < 3; c++) {
                    meshIndices[out++] = remap[indices[t * 3 + c]];
                }
            }
            model.addMesh(baseName + "#" + slot, MeshBuilder.begin()
                    .vertices(packed).indices(meshIndices).build());
            for (int v = 0; v < localVertexCount; v++) remap[used[v]] = -1;
        }
    }

    private static int vertexToSlot(FloatBuffer vertices, int vertex, int slotCount) {
        if (vertex < 0) return 0;
        int slot = (int) vertices.get(vertex * 12 + 11);
        return slot < 0 || slot >= slotCount ? 0 : slot;
    }

    public void recomputeBounds() {
        bounds.set(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY,
                Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY);
        for (Mesh mesh : meshes) {
            Aabb b = mesh.bounds();
            if (b == null) continue;
            bounds.minX = Math.min(bounds.minX, b.minX);
            bounds.minY = Math.min(bounds.minY, b.minY);
            bounds.minZ = Math.min(bounds.minZ, b.minZ);
            bounds.maxX = Math.max(bounds.maxX, b.maxX);
            bounds.maxY = Math.max(bounds.maxY, b.maxY);
            bounds.maxZ = Math.max(bounds.maxZ, b.maxZ);
        }
        if (meshes.isEmpty()) bounds.set(0f, 0f, 0f, 0f, 0f, 0f);
    }

    /** Creates an instance that shares this model's geometry and materials. */
    public ModelInstance instance() { return new ModelInstance(this); }

    @Override public String toString() { return "Model(" + name + ")"; }
}
