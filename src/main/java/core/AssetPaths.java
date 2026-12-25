package core;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;

/** Small filesystem helpers shared by the drag-and-drop importers. */
public final class AssetPaths {
    private AssetPaths() {}

    public static final Path RESOURCES = Paths.get("src", "main", "resources");
    public static final Path MODELS = RESOURCES.resolve("models");

    public static String extension(Path path) {
        String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
        int dot = name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(dot + 1);
    }

    public static String safeName(String raw) {
        String s = raw.replace('\\', '/');
        s = s.substring(s.lastIndexOf('/') + 1);
        int dot = s.lastIndexOf('.');
        if (dot > 0) s = s.substring(0, dot);
        s = s.replaceAll("[^A-Za-z0-9_.-]+", "_").replaceAll("_+", "_");
        if (s.isEmpty()) s = "model";
        return s;
    }

    public static String sha256(Path path) throws IOException {
        try (InputStream in = Files.newInputStream(path)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) digest.update(buf, 0, n);
            return hex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) sb.append(String.format("%02x", b & 0xff));
        return sb.toString();
    }

    /** Finds a texture path referenced by a model, searching source and texture folders. */
    public static Path resolveTexture(String raw, Path modelDir, Path textureDir) {
        if (raw == null || raw.trim().isEmpty()) return null;
        String cleaned = raw.trim().replace('\\', '/');
        while (cleaned.startsWith("./")) cleaned = cleaned.substring(2);
        String file = cleaned.substring(cleaned.lastIndexOf('/') + 1);

        Path[] candidates = {
            modelDir.resolve(cleaned),
            textureDir == null ? null : textureDir.resolve(cleaned),
            textureDir == null ? null : textureDir.resolve(file),
            modelDir.resolve(file),
            modelDir.getParent() == null ? null : modelDir.getParent().resolve("textures").resolve(file)
        };
        for (Path p : candidates) {
            if (p != null && Files.isRegularFile(p)) return p.toAbsolutePath().normalize();
        }
        return null;
    }

    /** Converts a filesystem path under src/main/resources into a classpath-style path. */
    public static String resourcePath(Path path) {
        Path abs = path.toAbsolutePath().normalize();
        Path root = RESOURCES.toAbsolutePath().normalize();
        if (abs.startsWith(root)) return root.relativize(abs).toString().replace('\\', '/');
        return abs.toString().replace('\\', '/');
    }
}
