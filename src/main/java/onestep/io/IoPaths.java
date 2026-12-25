package onestep.io;

import onestep.core.GameException;

import java.nio.file.Path;
import java.util.Locale;

/** Shared archive/asset path normalization and traversal guard. */
public final class IoPaths {
    private IoPaths() { }

    /** Returns a safe relative path using {@code /} separators, or throws for traversal/absolute paths. */
    public static String safeRelative(String raw, String archive) {
        if (raw == null || raw.isBlank()) throw fail(archive, "empty archive path");
        String value = raw.replace('\\', '/');
        if (value.indexOf('\0') >= 0) throw fail(archive, "NUL in path " + raw);
        if (value.startsWith("/") || value.startsWith("//") || isWindowsAbsolute(value)) {
            throw fail(archive, "absolute path " + raw);
        }
        String normalized = normalize(value);
        if (normalized.isEmpty() || normalized.equals(".")) throw fail(archive, "path escapes root: " + raw);
        for (String part : normalized.split("/")) {
            if (part.equals("..") || part.equals(".") || part.contains(":")) {
                throw fail(archive, "unsafe path " + raw);
            }
        }
        return normalized;
    }

    public static Path resolveUnder(Path root, String relative, String archive) {
        String safe = safeRelative(relative, archive);
        Path resolved = root.resolve(safe.replace('/', java.io.File.separatorChar)).normalize();
        Path rootNorm = root.toAbsolutePath().normalize();
        if (!resolved.toAbsolutePath().normalize().startsWith(rootNorm)) {
            throw fail(archive, "path escapes root: " + relative);
        }
        return resolved;
    }

    public static String extension(String name) { return IO.extensionOf(name); }

    private static String normalize(String value) {
        java.util.ArrayDeque<String> parts = new java.util.ArrayDeque<>();
        for (String part : value.split("/")) {
            if (part.isEmpty() || part.equals(".")) continue;
            if (part.equals("..")) {
                if (parts.isEmpty()) return "";
                parts.removeLast();
            } else {
                parts.addLast(part);
            }
        }
        return String.join("/", parts);
    }

    private static boolean isWindowsAbsolute(String value) {
        return value.length() >= 3 && Character.isLetter(value.charAt(0))
                && value.charAt(1) == ':' && (value.charAt(2) == '/' || value.charAt(2) == '\\');
    }

    private static GameException fail(String archive, String problem) {
        return new GameException((archive == null ? "path" : archive) + ": " + problem);
    }
}
