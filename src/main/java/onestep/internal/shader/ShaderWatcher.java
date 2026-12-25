package onestep.internal.shader;

import onestep.core.Log;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/** Headless polling watcher for GLSL sources and include files. */
public final class ShaderWatcher {

    private static final long POLL_MILLIS = 500L;
    private static final ShaderWatcher INSTANCE = new ShaderWatcher();

    private final Map<Path, Watch> watches = new LinkedHashMap<>();
    private final AtomicBoolean running = new AtomicBoolean();
    private Thread thread;

    private ShaderWatcher() {}

    public static ShaderWatcher instance() { return INSTANCE; }

    /** Registers (or replaces) a callback. Nothing is started until this is called. */
    public synchronized void watch(Path path, Runnable onChange) {
        Path key = normalize(path);
        if (key == null || onChange == null) return;
        watches.put(key, new Watch(key, onChange, fingerprint(key)));
        start();
    }

    public synchronized void unwatch(Path path) {
        Path key = normalize(path);
        if (key != null) watches.remove(key);
    }

    /** Stops the daemon thread and drops all registrations. */
    public synchronized void shutdownAll() {
        running.set(false);
        watches.clear();
        thread = null;
    }

    /** Number of paths whose change callback has not fired yet. */
    public synchronized int pending() {
        int count = 0;
        for (Watch watch : watches.values()) if (watch.pending) count++;
        return count;
    }

    private void start() {
        if (running.get()) return;
        running.set(true);
        thread = new Thread(this::poll, "onestep-shader-watcher");
        thread.setDaemon(true);
        thread.start();
    }

    private void poll() {
        while (running.get()) {
            try {
                Thread.sleep(POLL_MILLIS);
                Map<Path, Watch> snapshot;
                synchronized (this) { snapshot = new LinkedHashMap<>(watches); }
                for (Watch watch : snapshot.values()) {
                    if (!running.get()) return;
                    String now = fingerprint(watch.path);
                    synchronized (this) {
                        if (!watches.containsKey(watch.path)) continue;
                        Watch current = watches.get(watch.path);
                        if (!now.equals(current.fingerprint)) {
                            current.fingerprint = now;
                            current.pending = true;
                            try { current.callback.run(); }
                            catch (Throwable t) {
                                Log.warn("[ShaderWatcher] callback failed for %s: %s",
                                        watch.path, String.valueOf(t.getMessage()));
                            }
                            current.pending = false;
                        }
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (Throwable t) {
                Log.warn("[ShaderWatcher] poll failed: %s", String.valueOf(t.getMessage()));
            }
        }
    }

    private static Path normalize(Path path) {
        if (path == null) return null;
        try { return path.toAbsolutePath().normalize(); }
        catch (Throwable e) { return null; }
    }

    private static String fingerprint(Path path) {
        try {
            if (!Files.exists(path)) return "missing";
            long mtime = Files.getLastModifiedTime(path).toMillis();
            long size = Files.isRegularFile(path) ? Files.size(path) : -1L;
            return mtime + ":" + size;
        } catch (Throwable e) {
            return "error:" + e.getClass().getSimpleName();
        }
    }

    private static final class Watch {
        final Path path;
        final Runnable callback;
        String fingerprint;
        boolean pending;

        Watch(Path path, Runnable callback, String fingerprint) {
            this.path = path;
            this.callback = callback;
            this.fingerprint = fingerprint;
        }
    }
}
