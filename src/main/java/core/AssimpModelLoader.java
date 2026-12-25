package core;

import game.ecs.AABB;
import org.lwjgl.PointerBuffer;
import org.lwjgl.assimp.AIColor4D;
import org.lwjgl.assimp.AIFace;
import org.lwjgl.assimp.AIMaterial;
import org.lwjgl.assimp.AIMesh;
import org.lwjgl.assimp.AIScene;
import org.lwjgl.assimp.AIString;
import org.lwjgl.assimp.AITexture;
import org.lwjgl.assimp.AITexel;
import org.lwjgl.assimp.AIVector3D;
import org.lwjgl.assimp.Assimp;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;

import static org.lwjgl.assimp.Assimp.*;

/**
 * Assimp-backed importer. This covers every format the bundled Assimp build supports:
 * glTF/GLB, OBJ, FBX, DAE, STL, PLY, 3DS, and more.
 */
public final class AssimpModelLoader {
    private static final int FLAGS =
            aiProcess_Triangulate |
            aiProcess_GenNormals |
            aiProcess_CalcTangentSpace |
            aiProcess_JoinIdenticalVertices |
            aiProcess_PreTransformVertices |
            aiProcess_EmbedTextures |
            aiProcess_FlipUVs;

    private AssimpModelLoader() {}

    public static ImportedModel load(Path modelFile, Path textureDir) {
        return load(modelFile, textureDir, null);
    }

    /** {@code namespace} must be unique per model; it namespaces extracted embedded textures. */
    public static ImportedModel load(Path modelFile, Path textureDir, String namespace) {
        AIScene scene = Assimp.aiImportFile(modelFile.toString(), FLAGS);
        if (scene == null) {
            throw new RuntimeException("Assimp could not load " + modelFile + ": " + Assimp.aiGetErrorString());
        }
        try {
            return readScene(scene, modelFile, modelFile.getParent(), textureDir, namespace);
        } finally {
            Assimp.aiReleaseImport(scene);
        }
    }

    /**
     * Imports a model already held in memory, for classpath and mounted assets that do
     * not have a stable filesystem path. {@code hint} should keep the original filename
     * so Assimp can pick the right importer and relative texture paths stay meaningful.
     */
    public static ImportedModel load(byte[] bytes, String hint, Path textureDir, String namespace) {
        if (bytes == null || bytes.length == 0) {
            throw new RuntimeException("Empty model bytes: " + hint);
        }
        String name = hint == null || hint.isBlank() ? "model" : hint;
        ByteBuffer buffer = MemoryUtil.memAlloc(bytes.length);
        AIScene scene;
        try {
            buffer.put(bytes).flip();
            scene = Assimp.aiImportFileFromMemory(buffer, FLAGS, name);
            if (scene == null) {
                throw new RuntimeException("Assimp could not load " + name + ": " + Assimp.aiGetErrorString());
            }
            try {
                return readScene(scene, Path.of(name), textureDir, textureDir, namespace);
            } finally {
                Assimp.aiReleaseImport(scene);
            }
        } finally {
            MemoryUtil.memFree(buffer);
        }
    }

    private static ImportedModel readScene(AIScene scene, Path source, Path modelDir,
                                           Path textureDir, String namespace) {
        ImportedModel out = new ImportedModel();
        out.format = AssetPaths.extension(source);
        out.sourcePath = source.toString();

        int matCount = Math.max(1, scene.mNumMaterials());
        PointerBuffer materials = scene.mMaterials();
        for (int i = 0; i < matCount; i++) {
            if (materials == null || i >= scene.mNumMaterials()) {
                out.materials.add(new Material());
            } else {
                out.materials.add(readMaterial(AIMaterial.create(materials.get(i)), scene,
                        modelDir, textureDir, namespace));
            }
        }

        // Count first, then fill direct buffers. The old List<Float>/List<Integer>
        // path boxed every value on the Java heap; the old float[]/int[] path still
        // pinned the whole mesh there. Direct buffers are copied straight to the
        // GPU and released immediately after upload, so large imports no longer
        // exhaust the Java heap.
        PointerBuffer meshes = scene.mMeshes();
        int meshCount = meshes == null ? 0 : scene.mNumMeshes();
        long vertexCount = 0;
        long indexCount = 0;
        for (int mi = 0; mi < meshCount; mi++) {
            AIMesh mesh = AIMesh.create(meshes.get(mi));
            vertexCount += mesh.mNumVertices();
            AIFace.Buffer faces = mesh.mFaces();
            if (faces != null) {
                for (int f = 0; f < mesh.mNumFaces(); f++) {
                    indexCount += faces.get(f).mNumIndices();
                }
            }
        }
        long vertexFloats = vertexCount * Mesh.FLOATS_PER_VERTEX;
        if (vertexFloats > Integer.MAX_VALUE) {
            throw new RuntimeException("Model has too many vertices (" + vertexCount
                    + "); this engine supports at most "
                    + (Integer.MAX_VALUE / Mesh.FLOATS_PER_VERTEX) + ".");
        }
        if (indexCount > Integer.MAX_VALUE) {
            throw new RuntimeException("Model has too many indices (" + indexCount + ").");
        }

        FloatBuffer V = MemoryUtil.memAllocFloat((int) vertexFloats);
        IntBuffer I = MemoryUtil.memAllocInt((int) indexCount);
        try {
            for (int mi = 0; mi < meshCount; mi++) {
                AIMesh mesh = AIMesh.create(meshes.get(mi));
                int slot = mesh.mMaterialIndex();
                if (slot < 0 || slot >= out.materials.size()) slot = 0;
                appendMesh(mesh, slot, V, I, out.localBounds);
            }
            V.flip();
            I.flip();
            out.vertices = V;
            out.indices = I;
        } catch (RuntimeException | Error e) {
            MemoryUtil.memFree(V);
            MemoryUtil.memFree(I);
            throw e;
        }
        return out;
    }

    // ---------------------------------------------------------------- geometry

    private static void appendMesh(AIMesh mesh, int materialSlot, FloatBuffer V, IntBuffer I, AABB bounds) {
        int vertexCount = mesh.mNumVertices();
        if (vertexCount <= 0) return;

        int base = V.position() / Mesh.FLOATS_PER_VERTEX;
        AIVector3D.Buffer positions = mesh.mVertices();
        AIVector3D.Buffer normals = mesh.mNormals();
        AIVector3D.Buffer tangents = mesh.mTangents();
        AIVector3D.Buffer uvs = mesh.mTextureCoords(0);
        boolean hasUV = uvs != null && mesh.mNumUVComponents(0) > 0;

        // Update bounds in place. Allocating one AABB per vertex created millions
        // of short-lived objects on big imports.
        boolean empty = bounds.isEmpty();
        float minX = empty ? Float.POSITIVE_INFINITY : bounds.minX;
        float minY = empty ? Float.POSITIVE_INFINITY : bounds.minY;
        float minZ = empty ? Float.POSITIVE_INFINITY : bounds.minZ;
        float maxX = empty ? Float.NEGATIVE_INFINITY : bounds.maxX;
        float maxY = empty ? Float.NEGATIVE_INFINITY : bounds.maxY;
        float maxZ = empty ? Float.NEGATIVE_INFINITY : bounds.maxZ;

        for (int i = 0; i < vertexCount; i++) {
            AIVector3D p = positions.get(i);
            float x = p.x(), y = p.y(), z = p.z();
            minX = Math.min(minX, x); minY = Math.min(minY, y); minZ = Math.min(minZ, z);
            maxX = Math.max(maxX, x); maxY = Math.max(maxY, y); maxZ = Math.max(maxZ, z);

            float nx = 0f, ny = 1f, nz = 0f;
            if (normals != null && normals.capacity() > i) {
                AIVector3D n = normals.get(i);
                nx = n.x(); ny = n.y(); nz = n.z();
            }
            float tx = 1f, ty = 0f, tz = 0f;
            if (tangents != null && tangents.capacity() > i) {
                AIVector3D t = tangents.get(i);
                tx = t.x(); ty = t.y(); tz = t.z();
            }
            float u = 0f, vv = 0f;
            if (hasUV && uvs.capacity() > i) {
                AIVector3D uv = uvs.get(i);
                u = uv.x(); vv = uv.y();
            }

            V.put(x).put(y).put(z);
            V.put(u).put(vv);
            V.put(nx).put(ny).put(nz);
            V.put(tx).put(ty).put(tz);
            V.put((float) materialSlot);
        }
        bounds.minX = minX; bounds.minY = minY; bounds.minZ = minZ;
        bounds.maxX = maxX; bounds.maxY = maxY; bounds.maxZ = maxZ;

        AIFace.Buffer faces = mesh.mFaces();
        if (faces == null) return;
        for (int f = 0; f < mesh.mNumFaces(); f++) {
            AIFace face = faces.get(f);
            java.nio.IntBuffer faceIndices = face.mIndices();
            for (int j = 0; j < face.mNumIndices(); j++) {
                I.put(base + faceIndices.get(j));
            }
        }
    }

    // ---------------------------------------------------------------- materials

    private static Material readMaterial(AIMaterial mat, AIScene scene, Path modelDir, Path textureDir,
                                         String namespace) {
        Material m = new Material();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            AIString name = AIString.calloc(stack);
            if (aiGetMaterialString(mat, AI_MATKEY_NAME, 0, 0, name) == aiReturn_SUCCESS) {
                m.name = name.dataString();
            }

            AIColor4D color = AIColor4D.calloc(stack);
            int colorResult = aiGetMaterialColor(mat, AI_MATKEY_BASE_COLOR, 0, 0, color);
            if (colorResult != aiReturn_SUCCESS) {
                colorResult = aiGetMaterialColor(mat, AI_MATKEY_COLOR_DIFFUSE, 0, 0, color);
            }
            if (colorResult == aiReturn_SUCCESS) {
                m.albedoFactor = new float[]{color.r(), color.g(), color.b(),
                        color.a() <= 0f ? 1f : color.a()};
            }

            // glTF records alpha intent explicitly; other formats expose opacity
            // and/or a separate opacity texture. Anything else with alpha pixels
            // is detected when its albedo image is loaded by the renderer.
            AIString alphaMode = AIString.calloc(stack);
            if (aiGetMaterialString(mat, AI_MATKEY_GLTF_ALPHAMODE, 0, 0, alphaMode) == aiReturn_SUCCESS) {
                String mode = alphaMode.dataString();
                if ("BLEND".equalsIgnoreCase(mode)) m.alphaMode = Material.ALPHA_BLEND;
                else if ("MASK".equalsIgnoreCase(mode)) m.alphaMode = Material.ALPHA_CUTOUT;
            }
            if (m.alphaMode == Material.ALPHA_OPAQUE
                    && floatProperty(mat, AI_MATKEY_OPACITY, 1f) < 0.999f) {
                m.alphaMode = Material.ALPHA_BLEND;
            }
            if (m.alphaMode == Material.ALPHA_OPAQUE
                    && aiGetMaterialTextureCount(mat, aiTextureType_OPACITY) > 0) {
                m.alphaMode = Material.ALPHA_BLEND;
            }
            m.alphaCutoff = floatProperty(mat, AI_MATKEY_GLTF_ALPHACUTOFF, 0.5f);

            // glTF defaults: roughness=1, metallic=1. Metallic-roughness textures
            // (when present) carry the real per-pixel values scaled by these factors.
            m.roughnessFactor = floatProperty(mat, AI_MATKEY_ROUGHNESS_FACTOR, 1f);
            m.metallicFactor = floatProperty(mat, AI_MATKEY_METALLIC_FACTOR, 1f);
            m.aoFactor = 1f;

            m.albedoPath = resolveTexture(texturePath(mat, scene, aiTextureType_BASE_COLOR, aiTextureType_DIFFUSE,
                    namespace), modelDir, textureDir, scene);
            m.normalPath = resolveTexture(texturePath(mat, scene, aiTextureType_NORMAL_CAMERA, aiTextureType_NORMALS,
                    namespace), modelDir, textureDir, scene);
            m.roughnessPath = resolveTexture(texturePath(mat, scene, aiTextureType_DIFFUSE_ROUGHNESS,
                    aiTextureType_UNKNOWN, namespace), modelDir, textureDir, scene);
            m.metallicPath = resolveTexture(texturePath(mat, scene, aiTextureType_METALNESS,
                    aiTextureType_UNKNOWN, namespace), modelDir, textureDir, scene);
            m.aoPath = resolveTexture(texturePath(mat, scene, aiTextureType_AMBIENT_OCCLUSION,
                    aiTextureType_LIGHTMAP, namespace), modelDir, textureDir, scene);
            m.emissivePath = resolveTexture(texturePath(mat, scene, aiTextureType_EMISSIVE,
                    aiTextureType_NONE, namespace), modelDir, textureDir, scene);
            int emissiveColor = aiGetMaterialColor(mat, AI_MATKEY_COLOR_EMISSIVE, 0, 0, color);
            if (emissiveColor == aiReturn_SUCCESS) {
                m.emissiveFactor = new float[]{color.r(), color.g(), color.b()};
            }
        }
        return m;
    }

    private static float floatProperty(AIMaterial mat, String key, float fallback) {
        float[] value = new float[]{fallback};
        int[] size = new int[1];
        int result = aiGetMaterialFloatArray(mat, key, 0, 0, value, size);
        return result == aiReturn_SUCCESS ? value[0] : fallback;
    }

    private static String texturePath(AIMaterial mat, AIScene scene, int primary, int fallback,
                                      String namespace) {
        String raw = texturePathOfType(mat, primary);
        if (raw == null && fallback != aiTextureType_NONE && fallback != aiTextureType_UNKNOWN) {
            raw = texturePathOfType(mat, fallback);
        }
        if (raw == null) return null;
        if (raw.startsWith("*")) return embeddedTexturePath(raw, scene, namespace);
        return raw;
    }

    private static String texturePathOfType(AIMaterial mat, int type) {
        if (aiGetMaterialTextureCount(mat, type) == 0) return null;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            AIString path = AIString.calloc(stack);
            int result = aiGetMaterialTexture(mat, type, 0, path,
                    new int[1], new int[1], new float[1], new int[1], new int[1], new int[1]);
            if (result != aiReturn_SUCCESS) return null;
            String s = path.dataString();
            return s == null || s.isEmpty() ? null : s;
        }
    }

    /** Writes an embedded texture to disk so the normal image loader can read it. */
    private static String embeddedTexturePath(String raw, AIScene scene, String namespace) {
        AITexture tex = aiGetEmbeddedTexture(scene, raw);
        if (tex == null) return null;

        boolean compressed = tex.mHeight() == 0;
        if (compressed ? tex.pcDataCompressed() == null : tex.pcData() == null) return null;

        String hint = tex.achFormatHintString();
        String ext;
        if (compressed) {
            ByteBuffer peek = tex.pcDataCompressed().duplicate();
            byte[] magic = new byte[Math.min(8, peek.remaining())];
            peek.get(magic);
            ext = (hint == null || hint.isEmpty()) ? magicExtension(magic) : cleanExtension(hint);
        } else {
            int w = tex.mWidth(), h = tex.mHeight();
            if (w <= 0 || h <= 0) return null;
            ext = "tga";
        }
        if (ext == null) return null;

        // GLB/glTF embedded textures are referenced as *0, *1, ... which are only
        // unique inside one model. Without the per-model namespace every import
        // overwrote the same files and all models ended up using the last one's textures.
        String owner = namespace == null || namespace.isEmpty()
                ? "unknown"
                : namespace.replaceAll("[^A-Za-z0-9_.-]", "_");
        String index = raw.substring(1).replaceAll("[^A-Za-z0-9_.-]", "_");
        String name = "embedded_" + owner + "_" + index + "." + ext;
        Path out = assetTextureDir().resolve(name);
        try {
            Files.createDirectories(out.getParent());
            // Stream instead of building an entire w*h*4 byte[]: large embedded
            // textures were a second major source of heap exhaustion.
            try (OutputStream os = new BufferedOutputStream(Files.newOutputStream(out,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING))) {
                if (compressed) {
                    ByteBuffer src = tex.pcDataCompressed().duplicate();
                    byte[] chunk = new byte[64 * 1024];
                    while (src.hasRemaining()) {
                        int n = Math.min(chunk.length, src.remaining());
                        src.get(chunk, 0, n);
                        os.write(chunk, 0, n);
                    }
                } else {
                    int w = tex.mWidth(), h = tex.mHeight();
                    byte[] header = new byte[18];
                    header[2] = 2;                       // uncompressed truecolor
                    header[12] = (byte) (w & 0xff);
                    header[13] = (byte) ((w >> 8) & 0xff);
                    header[14] = (byte) (h & 0xff);
                    header[15] = (byte) ((h >> 8) & 0xff);
                    header[16] = 32;                     // 32 bits per pixel
                    header[17] = 0x28;                   // top-left origin + alpha
                    os.write(header);

                    AITexel.Buffer texels = tex.pcData();
                    byte[] row = new byte[w * 4];
                    int src = 0;
                    for (int y = 0; y < h; y++) {
                        int r = 0;
                        for (int x = 0; x < w; x++) {
                            AITexel t = texels.get(src++);
                            row[r++] = t.b();
                            row[r++] = t.g();
                            row[r++] = t.r();
                            row[r++] = t.a();
                        }
                        os.write(row);
                    }
                }
            }
            return out.toString();
        } catch (IOException e) {
            System.err.println("Failed to save embedded texture " + raw + ": " + e);
            return null;
        }
    }

    private static String cleanExtension(String hint) {
        String ext = hint.replace(".", "").trim().toLowerCase();
        return ext.isEmpty() ? null : ext;
    }

    private static String magicExtension(byte[] bytes) {
        if (bytes.length > 3 && (bytes[0] & 0xff) == 0xff && (bytes[1] & 0xff) == 0xd8) return "jpg";
        if (bytes.length > 8 && (bytes[0] & 0xff) == 0x89 && bytes[1] == 'P'
                && bytes[2] == 'N' && bytes[3] == 'G') return "png";
        return null;
    }

    private static Path assetTextureDir() {
        try {
            Path dir = AssetPaths.MODELS.resolve("_embedded");
            Files.createDirectories(dir);
            return dir;
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    private static String resolveTexture(String raw, Path modelDir, Path textureDir, AIScene ignored) {
        Path resolved = AssetPaths.resolveTexture(raw, modelDir, textureDir);
        return resolved == null ? raw : resolved.toString();
    }
}
