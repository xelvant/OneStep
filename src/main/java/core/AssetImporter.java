package core;

import game.BlockBenchLoader;
import game.ecs.AABB;
import game.ecs.Model;
import game.ecs.ModelPart;
import org.lwjgl.system.MemoryUtil;

import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Handles dropped model files/ZIPs and copies everything into src/main/resources/models. */
public final class AssetImporter {
    public static final Set<String> SUPPORTED_EXTENSIONS = new HashSet<>(Arrays.asList(
            "gltf", "glb", "obj", "fbx", "dae", "collada", "stl", "ply", "3ds",
            "blend", "ase", "usd", "usda", "usdc", "usdz", "json"
    ));
    private static final Set<String> IMAGE_EXTENSIONS = new HashSet<>(Arrays.asList(
            "png", "jpg", "jpeg", "bmp", "tga", "gif", "webp", "dds", "ktx", "hdr"
    ));

    private AssetImporter() {}

    public static final class ImportedAsset {
        public final ImportedModel model;
        public final ModelManifest.Entry entry;
        public ImportedAsset(ImportedModel model, ModelManifest.Entry entry) {
            this.model = model;
            this.entry = entry;
        }
    }

    public static List<ImportedAsset> importPath(String pathString) throws IOException {
        Path path = Path.of(pathString).toAbsolutePath().normalize();
        if ("zip".equals(AssetPaths.extension(path))) return importZip(path);
        return List.of(importFile(path, findTextureDir(path.getParent())));
    }

    // ------------------------------------------------------------------ ZIP

    private static List<ImportedAsset> importZip(Path zip) throws IOException {
        Path temp = Files.createTempDirectory("onestep-import-");
        List<ImportedAsset> result = new ArrayList<>();
        try {
            unzip(zip, temp);
            Path textureDir = findFolder(temp, "textures");
            Path sourceDir = findFolder(temp, "source");
            List<Path> sources = new ArrayList<>();
            if (sourceDir != null) {
                try (Stream<Path> files = Files.list(sourceDir)) {
                    files.filter(Files::isRegularFile)
                            .filter(p -> SUPPORTED_EXTENSIONS.contains(AssetPaths.extension(p)))
                            .forEach(sources::add);
                }
            } else {
                try (Stream<Path> files = Files.walk(temp)) {
                    files.filter(Files::isRegularFile)
                            .filter(p -> SUPPORTED_EXTENSIONS.contains(AssetPaths.extension(p)))
                            .forEach(sources::add);
                }
            }
            for (Path source : sources) result.add(importFile(source, textureDir));
            if (result.isEmpty()) throw new IOException("ZIP contained no supported model files: " + zip);
            return result;
        } finally {
            deleteRecursively(temp);
        }
    }

    private static void unzip(Path zip, Path target) throws IOException {
        try (ZipInputStream in = new ZipInputStream(Files.newInputStream(zip))) {
            ZipEntry entry;
            while ((entry = in.getNextEntry()) != null) {
                String name = entry.getName().replace('\\', '/');
                Path resolved = target.resolve(name).normalize();
                if (!resolved.startsWith(target)) continue; // zip-slip guard
                if (entry.isDirectory()) {
                    Files.createDirectories(resolved);
                } else {
                    Files.createDirectories(resolved.getParent());
                    Files.copy(in, resolved, StandardCopyOption.REPLACE_EXISTING);
                }
                in.closeEntry();
            }
        }
    }

    // ------------------------------------------------------------------ single file

    private static ImportedAsset importFile(Path source, Path textureDir) throws IOException {
        String ext = AssetPaths.extension(source);
        if (!SUPPORTED_EXTENSIONS.contains(ext)) {
            throw new IOException("Unsupported model extension: ." + ext);
        }

        String hash = AssetPaths.sha256(source);
        String shortHash = hash.substring(0, Math.min(10, hash.length()));
        String id = AssetPaths.safeName(source.getFileName().toString()) + "_" + shortHash;
        Path resourceDir = AssetPaths.MODELS.resolve(AssetPaths.safeName(source.getFileName().toString())
                + "_" + shortHash);
        Path copiedSourceDir = resourceDir.resolve("source");
        Path copiedTextureDir = resourceDir.resolve("textures");
        Files.createDirectories(copiedSourceDir);
        Files.createDirectories(copiedTextureDir);

        // Keep sidecar files such as .mtl and .bin next to the model.
        if (source.getParent() != null) {
            try (Stream<Path> files = Files.list(source.getParent())) {
                for (Path p : files.filter(Files::isRegularFile).toList()) {
                    Files.copy(p, copiedSourceDir.resolve(p.getFileName()), StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
        if (textureDir != null && Files.isDirectory(textureDir)) {
            copyTree(textureDir, copiedTextureDir);
        }
        // glTF image URIs can point into nested folders. We do not rewrite the
        // JSON (that would require parsing huge embedded base64 buffers on the
        // heap), so also place every image at the texture root where
        // AssetPaths.resolveTexture()'s filename lookup will find it.
        if (isGltfSource(source, ext)) flattenTextureFiles(textureDir, copiedTextureDir);

        Path copiedSource = copiedSourceDir.resolve(source.getFileName());
        rewriteTextureReferences(source, textureDir, copiedSource, copiedTextureDir, ext);

        ImportedModel model = loadModelFile(copiedSource, copiedTextureDir, ext, id);
        model.id = id;
        model.hash = hash;
        model.format = ext;
        model.sourcePath = AssetPaths.resourcePath(copiedSource);

        ModelManifest.Entry entry = new ModelManifest.Entry();
        entry.id = id;
        entry.hash = hash;
        entry.format = ext;
        entry.source = model.sourcePath;
        try (Stream<Path> textures = Files.walk(copiedTextureDir)) {
            textures.filter(Files::isRegularFile).forEach(p -> entry.textures.add(AssetPaths.resourcePath(p)));
        }
        return new ImportedAsset(model, entry);
    }

    /** Loads a persisted entry from resources/models. */
    public static ImportedModel loadEntry(ModelManifest.Entry entry) {
        Path source = resolveResourcePath(entry.source);
        if (source == null || !Files.isRegularFile(source)) {
            throw new RuntimeException("Persisted model source missing: " + entry.source);
        }
        String ext = AssetPaths.extension(source);
        Path textureDir = source.getParent().resolveSibling("textures");
        if (!Files.isDirectory(textureDir) && !entry.textures.isEmpty()) {
            Path first = resolveResourcePath(entry.textures.get(0));
            if (first != null) textureDir = first.getParent();
        }
        ImportedModel model;
        try {
            model = loadModelFile(source, textureDir, ext, entry.id);
        } catch (IOException e) {
            throw new RuntimeException("Failed to load persisted model " + entry.id, e);
        }
        model.id = entry.id;
        model.hash = entry.hash;
        model.format = entry.format;
        model.sourcePath = entry.source;
        return model;
    }

    private static ImportedModel loadModelFile(Path source, Path textureDir, String ext,
                                               String namespace) throws IOException {
        // Only sniff the header. Reading a whole glTF into a String just to detect
        // its format was another easy way to exhaust the Java heap.
        if ("json".equals(ext) && looksLikeGltf(source)) {
            return AssimpModelLoader.load(source, textureDir, namespace);
        }
        if ("json".equals(ext)) return loadBlockBench(source, textureDir);
        return AssimpModelLoader.load(source, textureDir, namespace);
    }

    private static boolean isGltfSource(Path path, String ext) throws IOException {
        return "gltf".equals(ext) || ("json".equals(ext) && looksLikeGltf(path));
    }

    /** Reads a bounded prefix; glTF always declares "asset" near the start. */
    private static boolean looksLikeGltf(Path path) throws IOException {
        final int limit = 64 * 1024;
        StringBuilder head = new StringBuilder(limit);
        try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            char[] buf = new char[8192];
            int n;
            while (head.length() < limit
                    && (n = reader.read(buf, 0, Math.min(buf.length, limit - head.length()))) != -1) {
                head.append(buf, 0, n);
            }
        }
        String text = head.toString();
        return text.contains("\"asset\"")
                && (text.contains("\"scenes\"") || text.contains("\"scene\""));
    }

    private static ImportedModel loadBlockBench(Path source, Path textureDir) {
        Model model = BlockBenchLoader.load(source.toString());
        ImportedModel out = new ImportedModel();
        out.format = "json";
        out.sourcePath = source.toString();
        out.localBounds.set(model.localBounds);

        List<Material> mats = new ArrayList<>();
        for (String path : model.textures) {
            Material m = new Material();
            Path resolved = AssetPaths.resolveTexture(path, source.getParent(), textureDir);
            m.albedoPath = resolved == null ? path : resolved.toString();
            m.albedoFactor = new float[]{1f, 1f, 1f, 1f};
            m.roughnessFactor = 1f;
            mats.add(m);
        }
        if (mats.isEmpty()) mats.add(new Material());
        out.materials.addAll(mats);

        long totalFloats = 0;
        long totalIndices = 0;
        for (ModelPart part : model.parts) {
            if (part.vertices == null || part.indices == null) continue;
            totalFloats += part.vertices.length;
            totalIndices += part.indices.length;
        }
        if (totalFloats > Integer.MAX_VALUE || totalIndices > Integer.MAX_VALUE) {
            throw new RuntimeException("BlockBench model is too large to import.");
        }

        FloatBuffer V = MemoryUtil.memAllocFloat((int) totalFloats);
        IntBuffer I = MemoryUtil.memAllocInt((int) totalIndices);
        try {
            for (ModelPart part : model.parts) {
                if (part.vertices == null || part.indices == null) continue;
                int base = V.position() / core.Mesh.FLOATS_PER_VERTEX;
                int mat = Math.max(0, Math.min(mats.size() - 1, part.materialIndex));
                for (int i = 0; i < part.vertices.length; i++) {
                    V.put((i % core.Mesh.FLOATS_PER_VERTEX == core.Mesh.FLOATS_PER_VERTEX - 1)
                            ? (float) mat : part.vertices[i]);
                }
                for (int idx : part.indices) I.put(base + idx);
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

    // ------------------------------------------------------------------ texture rewriting

    private static void rewriteTextureReferences(Path original, Path originalTextureDir,
                                                 Path copied, Path copiedTextureDir, String ext) throws IOException {
        // glTF is deliberately not parsed. Large files often embed base64 buffers;
        // reading them into a String and building a Json object graph was a major
        // Java-heap spike. importFile() flattens images into copiedTextureDir, and
        // AssetPaths.resolveTexture() finds them by filename, so rewriting URIs is
        // unnecessary.
        if (!"json".equals(ext) || isGltfSource(original, ext)) return;

        String text = readString(original);
        Map<String, Object> root = Json.parseObject(text);
        Object texturesObj = root.get("textures");
        if (texturesObj instanceof Map) {
            for (Map.Entry<String, Object> e : ((Map<String, Object>) texturesObj).entrySet()) {
                String value = String.valueOf(e.getValue());
                if (!isImage(value)) continue;
                Path resolved = AssetPaths.resolveTexture(value, original.getParent(), originalTextureDir);
                if (resolved != null) {
                    String name = resolved.getFileName().toString();
                    Files.copy(resolved, copiedTextureDir.resolve(name), StandardCopyOption.REPLACE_EXISTING);
                    e.setValue("../textures/" + name);
                }
            }
        }
        Files.writeString(copied, Json.stringify(root), StandardCharsets.UTF_8);
    }

    private static boolean isImage(String value) {
        String ext = AssetPaths.extension(Path.of(value.replace('\\', '/')));
        return IMAGE_EXTENSIONS.contains(ext);
    }

    // ------------------------------------------------------------------ helpers

    private static Path findFolder(Path root, String name) {
        try (Stream<Path> paths = Files.walk(root)) {
            return paths.filter(Files::isDirectory)
                    .filter(p -> p.getFileName().toString().equalsIgnoreCase(name))
                    .findFirst().orElse(null);
        } catch (IOException e) {
            return null;
        }
    }

    private static Path findTextureDir(Path dir) {
        if (dir == null) return null;
        Path child = findFolder(dir, "textures");
        if (child != null) return child;
        Path sibling = dir.resolveSibling("textures");
        return Files.isDirectory(sibling) ? sibling : null;
    }

    private static Path resolveResourcePath(String path) {
        if (path == null || path.isEmpty()) return null;
        Path p = Path.of(path);
        if (Files.exists(p)) return p.toAbsolutePath().normalize();
        return AssetPaths.RESOURCES.resolve(path).toAbsolutePath().normalize();
    }

    private static String readString(Path path) throws IOException {
        return Files.readString(path, StandardCharsets.UTF_8);
    }

    /** Places images at the texture root so glTF filename lookups work after import. */
    private static void flattenTextureFiles(Path source, Path target) throws IOException {
        if (source == null || !Files.isDirectory(source)) return;
        Files.createDirectories(target);
        try (Stream<Path> paths = Files.walk(source)) {
            for (Path p : paths.filter(Files::isRegularFile).toList()) {
                if (!IMAGE_EXTENSIONS.contains(AssetPaths.extension(p))) continue;
                Files.copy(p, target.resolve(p.getFileName().toString()), StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    private static void copyTree(Path source, Path target) throws IOException {
        try (Stream<Path> paths = Files.walk(source)) {
            for (Path p : paths.toList()) {
                Path rel = source.relativize(p);
                Path dest = target.resolve(rel.toString());
                if (Files.isDirectory(p)) Files.createDirectories(dest);
                else {
                    Files.createDirectories(dest.getParent());
                    Files.copy(p, dest, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }

    private static void deleteRecursively(Path root) throws IOException {
        if (root == null || !Files.exists(root)) return;
        try (Stream<Path> paths = Files.walk(root)) {
            for (Path p : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
        }
    }
}
