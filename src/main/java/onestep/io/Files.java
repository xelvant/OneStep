package onestep.io;

import onestep.core.GameException;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileSystems;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.WatchEvent;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.stream.Stream;

import static java.nio.file.StandardWatchEventKinds.ENTRY_CREATE;
import static java.nio.file.StandardWatchEventKinds.ENTRY_DELETE;
import static java.nio.file.StandardWatchEventKinds.ENTRY_MODIFY;
import static java.nio.file.StandardWatchEventKinds.OVERFLOW;

/** Filesystem helpers: watching, safe writes and hashing. */
public final class Files {
    private Files() { }

    /**
     * Watches {@code path} (a directory, or a single file) and reports changed paths.
     * Events are debounced and de-duplicated, then delivered through
     * {@link IO#completeOnMain(Runnable)}. Close the returned handle to stop the watcher.
     */
    public static AutoCloseable watch(Path path, Consumer<Path> cb) {
        if (path == null) throw new GameException("Files.watch: null path");
        if (cb == null) throw new GameException("Files.watch: null callback for " + path);
        Path target = path.toAbsolutePath().normalize();
        Path dir = java.nio.file.Files.isDirectory(target) ? target : target.getParent();
        if (dir == null) throw new GameException(target + ": cannot watch root path");
        Path filter = dir.equals(target) ? null : target;

        WatchService service = null;
        try {
            service = target.getFileSystem().newWatchService();
            dir.register(service, ENTRY_CREATE, ENTRY_MODIFY, ENTRY_DELETE);
            Watch watch = new Watch(service, dir, filter, cb, target.toString());
            service = null; // ownership transferred
            watch.start();
            return watch;
        } catch (IOException | RuntimeException e) {
            if (service != null) {
                try { service.close(); } catch (IOException ignored) { }
            }
            throw new GameException(target + ": cannot start watch: " + e.getMessage(), e);
        }
    }

    /** Handle returned by {@link #watch(Path, Consumer)}; {@link #close()} is idempotent. */
    public static final class Watch implements AutoCloseable {
        private static final long DEBOUNCE_NANOS = 150_000_000L;

        private final WatchService service;
        private final Path root;
        private final Path filter;
        private final Consumer<Path> callback;
        private final String label;
        private final Map<String, Long> pending = new HashMap<>();
        private final Thread thread;
        private volatile boolean closed;

        private Watch(WatchService service, Path root, Path filter, Consumer<Path> callback, String label) {
            this.service = service;
            this.root = root;
            this.filter = filter;
            this.callback = callback;
            this.label = label;
            this.thread = new Thread(this::run, "onestep-file-watch");
            this.thread.setDaemon(true);
        }

        private void start() { thread.start(); }

        private void run() {
            while (!closed) {
                WatchKey key;
                try {
                    key = service.poll(100, TimeUnit.MILLISECONDS);
                } catch (java.nio.file.ClosedWatchServiceException e) {
                    break;
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
                if (key == null) {
                    dispatchDue();
                    continue;
                }
                for (WatchEvent<?> event : key.pollEvents()) {
                    WatchEvent.Kind<?> kind = event.kind();
                    if (kind == OVERFLOW) {
                        note(root);
                        continue;
                    }
                    Object context = event.context();
                    if (!(context instanceof Path name)) continue;
                    Path changed;
                    try {
                        changed = ((Path) key.watchable()).resolve(name).toAbsolutePath().normalize();
                    } catch (RuntimeException e) {
                        continue;
                    }
                    if (filter != null && !changed.equals(filter)) continue;
                    note(changed);
                }
                boolean valid = key.reset();
                dispatchDue();
                if (!valid) break;
            }
        }

        private void note(Path changed) {
            synchronized (pending) {
                pending.put(changed.toAbsolutePath().normalize().toString(), System.nanoTime());
            }
        }

        private void dispatchDue() {
            List<String> due = new ArrayList<>();
            long now = System.nanoTime();
            synchronized (pending) {
                Iterator<Map.Entry<String, Long>> it = pending.entrySet().iterator();
                while (it.hasNext()) {
                    Map.Entry<String, Long> e = it.next();
                    if (now - e.getValue() >= DEBOUNCE_NANOS) {
                        due.add(e.getKey());
                        it.remove();
                    }
                }
            }
            for (String raw : due) {
                Path changed;
                try { changed = Path.of(raw); } catch (InvalidPathException e) { continue; }
                Path value = changed;
                IO.completeOnMain(() -> {
                    try { callback.accept(value); } catch (Throwable ignored) { /* user callback */ }
                });
            }
        }

        @Override
        public void close() {
            if (closed) return;
            closed = true;
            try { service.close(); } catch (IOException ignored) { }
            thread.interrupt();
            if (Thread.currentThread() != thread) {
                try { thread.join(250); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }
        }

        @Override
        public String toString() { return "Files.watch(" + label + ")"; }
    }

    /** Platform application-data directory for {@code app}, created on demand. */
    public static Path userDataDir(String app) {
        String name = IoPaths.safeRelative(app, "Files.userDataDir");
        if (name.contains("/")) throw new GameException("Files.userDataDir: invalid app name " + app);
        String homeText = System.getProperty("user.home");
        Path home;
        try {
            home = Path.of(homeText == null || homeText.isBlank() ? "." : homeText).toAbsolutePath().normalize();
        } catch (InvalidPathException e) {
            throw new GameException("Files.userDataDir: invalid home directory " + homeText, e);
        }
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        Path base;
        if (os.contains("win")) {
            String appData = System.getenv("APPDATA");
            base = appData == null || appData.isBlank()
                    ? home.resolve("AppData").resolve("Roaming")
                    : Path.of(appData);
        } else if (os.contains("mac") || os.contains("darwin")) {
            base = home.resolve("Library").resolve("Application Support");
        } else {
            String xdg = System.getenv("XDG_DATA_HOME");
            base = xdg == null || xdg.isBlank() ? home.resolve(".local").resolve("share") : Path.of(xdg);
        }
        Path dir = base.resolve(name).toAbsolutePath().normalize();
        try {
            java.nio.file.Files.createDirectories(dir);
        } catch (IOException | RuntimeException e) {
            throw new GameException(dir + ": cannot create user data directory: " + e.getMessage(), e);
        }
        return dir;
    }

    /** Absolute, normalized system temporary directory. */
    public static Path tempDir() {
        String value = System.getProperty("java.io.tmpdir");
        try {
            return Path.of(value == null || value.isBlank() ? "." : value).toAbsolutePath().normalize();
        } catch (InvalidPathException e) {
            throw new GameException("Files.tempDir: invalid temporary directory " + value, e);
        }
    }

    /** Recursively lists files under {@code dir} whose relative path or file name matches the glob. */
    public static List<Path> listRecursive(Path dir, String glob) {
        if (dir == null) throw new GameException("Files.listRecursive: null directory");
        if (glob == null || glob.isBlank()) throw new GameException(dir + ": empty glob");
        PathMatcher matcher;
        try {
            matcher = FileSystems.getDefault().getPathMatcher("glob:" + glob);
        } catch (IllegalArgumentException e) {
            throw new GameException(dir + ": invalid glob " + glob + ": " + e.getMessage(), e);
        }
        Path root = dir.toAbsolutePath().normalize();
        if (!java.nio.file.Files.isDirectory(root)) throw new GameException(root + ": not a directory");
        try (Stream<Path> stream = java.nio.file.Files.walk(root)) {
            List<Path> out = new ArrayList<>();
            stream.filter(java.nio.file.Files::isRegularFile).forEach(p -> {
                String relative = root.relativize(p).toString().replace('\\', '/');
                String fileName = p.getFileName() == null ? "" : p.getFileName().toString();
                if (matcher.matches(Path.of(relative)) || matcher.matches(Path.of(fileName))) out.add(p);
            });
            out.sort(null);
            return List.copyOf(out);
        } catch (IOException | UncheckedIOException e) {
            throw new GameException(root + ": cannot list files: " + e.getMessage(), e);
        }
    }

    /** Lowercase SHA-256 hex digest of a file's bytes. */
    public static String hash(Path path) {
        Path target = checked(path, "Files.hash");
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new GameException(target + ": SHA-256 unavailable", e);
        }
        byte[] buffer = new byte[16 * 1024];
        try (InputStream in = java.nio.file.Files.newInputStream(target)) {
            int n;
            while ((n = in.read(buffer)) != -1) {
                if (n > 0) digest.update(buffer, 0, n);
            }
        } catch (IOException e) {
            throw new GameException(target + ": cannot hash file: " + e.getMessage(), e);
        }
        byte[] hash = digest.digest();
        char[] hex = new char[hash.length * 2];
        final char[] digits = "0123456789abcdef".toCharArray();
        for (int i = 0; i < hash.length; i++) {
            int v = hash[i] & 0xFF;
            hex[i * 2] = digits[v >>> 4];
            hex[i * 2 + 1] = digits[v & 15];
        }
        return new String(hex);
    }

    /** Writes via a same-directory temp file + fsync + atomic move; no backup by default. */
    public static void atomicWrite(Path path, byte[] bytes) { atomicWrite(path, bytes, false); }

    /**
     * Writes via a same-directory temp file, fsyncs it, then atomically moves it into place.
     * When {@code keepBackup} is true an existing target is copied to {@code <name>.bak} first.
     */
    public static void atomicWrite(Path path, byte[] bytes, boolean keepBackup) {
        Path target = checked(path, "Files.atomicWrite");
        if (bytes == null) throw new GameException(target + ": null bytes");
        IoLimits.checkBytes(bytes.length, target.toString());
        Path parent = target.getParent();
        if (parent == null) throw new GameException(target + ": no parent directory");
        Path temp = null;
        try {
            java.nio.file.Files.createDirectories(parent);
            if (keepBackup && java.nio.file.Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                Path backup = target.resolveSibling(target.getFileName().toString() + ".bak");
                java.nio.file.Files.copy(target, backup, StandardCopyOption.REPLACE_EXISTING);
            }
            temp = java.nio.file.Files.createTempFile(parent, "." + target.getFileName() + ".", ".tmp");
            try (FileChannel channel = FileChannel.open(temp, StandardOpenOption.WRITE,
                    StandardOpenOption.TRUNCATE_EXISTING)) {
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) channel.write(buffer);
                channel.force(true);
            }
            try {
                java.nio.file.Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                java.nio.file.Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
            temp = null;
        } catch (IOException | RuntimeException e) {
            throw new GameException(target + ": cannot write file atomically: " + e.getMessage(), e);
        } finally {
            if (temp != null) {
                try { java.nio.file.Files.deleteIfExists(temp); } catch (IOException ignored) { }
            }
        }
    }

    /** Reads a file with the shared decoded-size guard. */
    public static byte[] readBytes(Path path) {
        Path target = checked(path, "Files.readBytes");
        try {
            long size = java.nio.file.Files.size(target);
            IoLimits.checkBytes(size, target.toString());
            return java.nio.file.Files.readAllBytes(target);
        } catch (IOException e) {
            throw new GameException(target + ": cannot read file: " + e.getMessage(), e);
        }
    }

    /** Writes bytes directly to a file (no atomicity guarantees). */
    public static void writeBytes(Path path, byte[] bytes) {
        Path target = checked(path, "Files.writeBytes");
        if (bytes == null) throw new GameException(target + ": null bytes");
        IoLimits.checkBytes(bytes.length, target.toString());
        try {
            Path parent = target.getParent();
            if (parent != null) java.nio.file.Files.createDirectories(parent);
            java.nio.file.Files.write(target, bytes);
        } catch (IOException e) {
            throw new GameException(target + ": cannot write file: " + e.getMessage(), e);
        }
    }

    private static Path checked(Path path, String operation) {
        if (path == null) throw new GameException(operation + ": null path");
        try {
            return path.toAbsolutePath().normalize();
        } catch (RuntimeException e) {
            throw new GameException(operation + ": invalid path " + path + ": " + e.getMessage(), e);
        }
    }
}
