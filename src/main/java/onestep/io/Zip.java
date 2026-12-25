package onestep.io;

import onestep.core.GameException;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/** ZIP reader/writer with path-traversal and size guards on every entry. */
public final class Zip {
    private static final int BUFFER = 16 * 1024;

    private Zip() { }

    /** Simple value used by the IO registry for {@code .zip} load/save. */
    public record ZipData(Map<String, byte[]> entries) {
        public ZipData {
            entries = entries == null ? Map.of()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(entries));
        }
    }

    /** Reads a zip file into an insertion-ordered, unmodifiable map. */
    public static Map<String, byte[]> read(Path path) {
        Path target = checked(path);
        String label = target.toString().replace('\\', '/');
        try (InputStream in = new BufferedInputStream(java.nio.file.Files.newInputStream(target))) {
            return readFrom(in, label);
        } catch (IOException e) {
            throw new GameException(label + ": cannot read zip: " + e.getMessage(), e);
        }
    }

    /** Writes a zip file; entry names must be safe relative paths. */
    public static void write(Path path, Map<String, byte[]> entries) {
        Path target = checked(path);
        String label = target.toString().replace('\\', '/');
        Path parent = target.getParent();
        try {
            if (parent != null) java.nio.file.Files.createDirectories(parent);
            try (OutputStream out = new BufferedOutputStream(java.nio.file.Files.newOutputStream(target))) {
                writeTo(out, label, entries);
            }
        } catch (IOException e) {
            throw new GameException(label + ": cannot write zip: " + e.getMessage(), e);
        }
    }

    /**
     * Iterates entries without materializing the whole archive. The stream passed to
     * {@code consumer} is valid only for the duration of the callback and enforces the
     * per-entry size limit; remaining bytes are drained to verify the entry CRC.
     */
    public static void stream(Path path, BiConsumer<String, InputStream> consumer) {
        if (consumer == null) throw new GameException("Zip.stream: null consumer");
        Path target = checked(path);
        String label = target.toString().replace('\\', '/');
        long limit = entryLimit(label);
        try (ZipInputStream zip = new ZipInputStream(
                new BufferedInputStream(java.nio.file.Files.newInputStream(target)), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            int count = 0;
            while ((entry = zip.getNextEntry()) != null) {
                String name = entryName(entry.getName(), label);
                if (entry.isDirectory() || name.endsWith("/")) {
                    zip.closeEntry();
                    continue;
                }
                if (++count > IoLimits.maxArchiveEntries) {
                    throw new GameException(label + ": too many zip entries (limit "
                            + IoLimits.maxArchiveEntries + ")");
                }
                long declared = entry.getSize();
                if (declared > limit) {
                    throw new GameException(label + ": zip entry " + name + " size " + declared
                            + " exceeds limit " + limit);
                }
                EntryStream bounded = new EntryStream(zip, limit, label, name);
                try {
                    consumer.accept(name, bounded);
                } finally {
                    byte[] scratch = new byte[BUFFER];
                    try {
                        while (bounded.read(scratch, 0, scratch.length) != -1) { /* drain for CRC */ }
                        if (bounded.remaining() == 0L && zip.read(scratch, 0, 1) != -1) {
                            throw new GameException(label + ": zip entry " + name
                                    + " exceeds size limit " + limit);
                        }
                        zip.closeEntry();
                    } catch (IOException ignored) {
                        // The original callback outcome is preserved.
                    }
                }
            }
        } catch (IOException e) {
            throw new GameException(label + ": cannot stream zip: " + e.getMessage(), e);
        }
    }

    /** Called reflectively by IOBuiltins. */
    public static void registerIO() {
        IO.registerLoader("zip", (in, name) -> new ZipData(readFrom(in, name)));
        IO.registerExporter("zip", (value, out, name) -> writeTo(out, name, asMap(value, name)));
    }

    private static Map<String, byte[]> readFrom(InputStream in, String label) {
        ByteArrayOutputStream collected = new ByteArrayOutputStream(BUFFER);
        byte[] buffer = new byte[BUFFER];
        long cap = IoLimits.maxDecodedBytes;
        if (cap <= 0) throw new GameException(label + ": invalid archive size limit " + cap);
        try {
            int n;
            while ((n = in.read(buffer)) != -1) {
                if (n > 0) {
                    if ((long) collected.size() + n > cap) {
                        throw new GameException(label + ": zip exceeds size limit " + cap);
                    }
                    collected.write(buffer, 0, n);
                }
            }
        } catch (IOException e) {
            throw new GameException(label + ": cannot read zip: " + e.getMessage(), e);
        }
        return readBytes(collected.toByteArray(), label);
    }

    private static Map<String, byte[]> readBytes(byte[] bytes, String label) {
        long limit = entryLimit(label);
        Map<String, byte[]> entries = new LinkedHashMap<>();
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(bytes), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                String name = entryName(entry.getName(), label);
                if (entry.isDirectory() || name.endsWith("/")) {
                    zip.closeEntry();
                    continue;
                }
                if (entries.size() >= IoLimits.maxArchiveEntries) {
                    throw new GameException(label + ": too many zip entries (limit "
                            + IoLimits.maxArchiveEntries + ")");
                }
                long declared = entry.getSize();
                if (declared > limit) {
                    throw new GameException(label + ": zip entry " + name + " size " + declared
                            + " exceeds limit " + limit);
                }
                ByteArrayOutputStream out = new ByteArrayOutputStream(BUFFER);
                byte[] buffer = new byte[BUFFER];
                int n;
                while ((n = zip.read(buffer)) != -1) {
                    if (n > 0) {
                        if ((long) out.size() + n > limit) {
                            throw new GameException(label + ": zip entry " + name
                                    + " exceeds size limit " + limit);
                        }
                        out.write(buffer, 0, n);
                    }
                }
                byte[] data = out.toByteArray();
                if (entries.put(name, data) != null) {
                    throw new GameException(label + ": duplicate zip entry " + name);
                }
                zip.closeEntry();
            }
        } catch (IOException e) {
            throw new GameException(label + ": malformed or truncated zip: " + e.getMessage(), e);
        }
        return Collections.unmodifiableMap(entries);
    }

    private static void writeTo(OutputStream target, String label, Map<String, byte[]> entries) throws IOException {
        if (entries == null) throw new GameException(label + ": null zip entries");
        if (entries.size() > IoLimits.maxArchiveEntries) {
            throw new GameException(label + ": too many zip entries (limit "
                    + IoLimits.maxArchiveEntries + ")");
        }
        long limit = entryLimit(label);
        try (ZipOutputStream out = new ZipOutputStream(target, StandardCharsets.UTF_8)) {
            Map<String, Boolean> seen = new LinkedHashMap<>();
            for (Map.Entry<String, byte[]> item : entries.entrySet()) {
                String name = entryName(item.getKey(), label);
                byte[] data = item.getValue();
                if (data == null) throw new GameException(label + ": null data for zip entry " + name);
                if (data.length > limit) {
                    throw new GameException(label + ": zip entry " + name + " size " + data.length
                            + " exceeds limit " + limit);
                }
                if (seen.put(name, Boolean.TRUE) != null) {
                    throw new GameException(label + ": duplicate zip entry " + name);
                }
                ZipEntry entry = new ZipEntry(name);
                entry.setMethod(ZipEntry.DEFLATED);
                out.putNextEntry(entry);
                out.write(data);
                out.closeEntry();
            }
        }
    }

    private static Map<String, byte[]> asMap(Object value, String label) {
        if (value instanceof ZipData data) return data.entries();
        if (value instanceof Map<?, ?> raw) {
            Map<String, byte[]> out = new LinkedHashMap<>();
            for (Map.Entry<?, ?> item : raw.entrySet()) {
                if (!(item.getKey() instanceof String key)) {
                    throw new GameException(label + ": zip entry name must be a String");
                }
                if (!(item.getValue() instanceof byte[] bytes)) {
                    throw new GameException(label + ": zip entry " + key + " must be a byte[]");
                }
                out.put(key, bytes);
            }
            return out;
        }
        throw new GameException(label + ": expected ZipData or Map for .zip, got "
                + (value == null ? "null" : value.getClass().getName()));
    }

    private static String entryName(String raw, String label) {
        if (raw == null || raw.isBlank()) throw new GameException(label + ": empty zip entry name");
        String value = raw.replace('\\', '/');
        if (value.startsWith("/") || value.contains(":")) {
            throw new GameException(label + ": absolute zip entry path " + raw);
        }
        for (String part : value.split("/")) {
            if (part.equals("..")) throw new GameException(label + ": parent traversal in zip entry " + raw);
        }
        return IoPaths.safeRelative(raw, label);
    }

    private static long entryLimit(String label) {
        long limit = Math.min(IoLimits.maxInflateBytes, IoLimits.maxDecodedBytes);
        if (limit <= 0) throw new GameException(label + ": invalid zip entry size limit " + limit);
        return limit;
    }

    private static Path checked(Path path) {
        if (path == null) throw new GameException("Zip: null path");
        try {
            return path.toAbsolutePath().normalize();
        } catch (RuntimeException e) {
            throw new GameException("Zip: invalid path " + path + ": " + e.getMessage(), e);
        }
    }

    /** Restricts a consumer's view to one entry and never reads past its boundary. */
    private static final class EntryStream extends InputStream {
        private final InputStream in;
        private final long limit;
        private long remaining;
        private final String label;
        private final String name;

        EntryStream(InputStream in, long limit, String label, String name) {
            this.in = in;
            this.limit = limit;
            this.remaining = limit;
            this.label = label;
            this.name = name;
        }

        @Override
        public int read() throws IOException {
            if (remaining <= 0) return -1;
            int value = in.read();
            if (value >= 0) remaining--;
            return value;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (b == null || off < 0 || len < 0 || (long) off + len > b.length) {
                throw new GameException(label + ": invalid buffer range for zip entry " + name);
            }
            if (len == 0) return 0;
            if (remaining <= 0) return -1;
            int n = in.read(b, off, (int) Math.min(len, remaining));
            if (n > 0) remaining -= n;
            return n;
        }

        long remaining() { return remaining; }

        @Override
        public int available() { return (int) Math.min(remaining, Integer.MAX_VALUE); }

        @Override
        public void close() { /* the ZipInputStream owns the native entry */ }
    }
}
