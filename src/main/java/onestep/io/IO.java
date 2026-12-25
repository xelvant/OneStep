package onestep.io;

import onestep.core.GameException;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** Central loader/exporter registry used by Assets and all built-in M7 formats. */
public final class IO {
    public record Format(String extension, Class<?> type, boolean canRead, boolean canWrite, String notes) { }
    public interface Loader<T> { T load(InputStream in, String name) throws Exception; }
    public interface Exporter<T> { void save(T value, OutputStream out, String name) throws Exception; }

    private static final Map<String, Loader<?>> loaders = new ConcurrentHashMap<>();
    private static final Map<String, Exporter<?>> exporters = new ConcurrentHashMap<>();
    private static final ExecutorService workers = Executors.newFixedThreadPool(
            Math.max(2, Math.min(8, Runtime.getRuntime().availableProcessors())), r -> {
                Thread t = new Thread(r, "onestep-io-worker");
                t.setDaemon(true);
                return t;
            });

    private IO() { }

    static {
        IOBuiltins.register();
    }

    public static <T> void registerLoader(String extension, Loader<T> loader) {
        String ext = normalizeExt(extension);
        if (loader == null) throw new GameException("IO: null loader for " + ext);
        loaders.put(ext, loader);
    }

    public static <T> void registerExporter(String extension, Exporter<T> exporter) {
        String ext = normalizeExt(extension);
        if (exporter == null) throw new GameException("IO: null exporter for " + ext);
        exporters.put(ext, exporter);
    }

    public static List<Format> supported() {
        List<Format> out = new ArrayList<>();
        for (String ext : loaders.keySet()) out.add(new Format(ext, Object.class, true, exporters.containsKey(ext), "loader"));
        for (String ext : exporters.keySet()) {
            if (!loaders.containsKey(ext)) out.add(new Format(ext, Object.class, false, true, "exporter"));
        }
        out.sort(Comparator.comparing(Format::extension));
        return Collections.unmodifiableList(out);
    }

    public static boolean canRead(String extension) { return loaders.containsKey(normalizeExt(extension)); }
    public static boolean canWrite(String extension) { return exporters.containsKey(normalizeExt(extension)); }

    public static <T> T load(Path path, Class<T> type) {
        String name = path.toString().replace('\\', '/');
        try (InputStream in = Files.newInputStream(path)) {
            return load(in, name, type);
        } catch (IOException e) {
            throw new GameException(name + ": cannot read file", e);
        }
    }

    public static <T> T load(String path, Class<T> type) { return load(Path.of(path), type); }

    @SuppressWarnings("unchecked")
    public static <T> T load(InputStream in, String name, Class<T> type) {
        String ext = extensionOf(name);
        Loader<?> loader = loaders.get(ext);
        if (loader == null) throw new GameException(name + ": no registered loader for ." + ext);
        try {
            Object value = loader.load(in, name);
            if (value != null && !type.isInstance(value)) {
                throw new GameException(name + ": loader returned " + value.getClass().getName()
                        + ", expected " + type.getName());
            }
            return (T) value;
        } catch (GameException e) {
            throw e;
        } catch (Exception e) {
            throw new GameException(name + ": " + e.getMessage(), e);
        }
    }

    public static <T> T load(byte[] bytes, String name, Class<T> type) {
        try (InputStream in = new ByteArrayInputStream(bytes)) {
            return load(in, name, type);
        } catch (IOException e) {
            throw new GameException(name + ": cannot read bytes", e);
        }
    }

    public static <T> void save(T value, Path path) {
        String name = path.toString().replace('\\', '/');
        String ext = extensionOf(name);
        Exporter<?> exporter = exporters.get(ext);
        if (exporter == null) throw new GameException(name + ": no registered exporter for ." + ext);
        try (OutputStream out = Files.newOutputStream(path)) {
            save(value, out, name);
        } catch (IOException e) {
            throw new GameException(name + ": cannot write file", e);
        }
    }

    @SuppressWarnings("unchecked")
    public static <T> void save(T value, OutputStream out, String name) {
        String ext = extensionOf(name);
        Exporter<?> exporter = exporters.get(ext);
        if (exporter == null) throw new GameException(name + ": no registered exporter for ." + ext);
        try {
            ((Exporter<T>) exporter).save(value, out, name);
        } catch (GameException e) {
            throw e;
        } catch (Exception e) {
            throw new GameException(name + ": " + e.getMessage(), e);
        }
    }

    public static <T> CompletableFuture<T> loadAsync(Path path, Class<T> type) {
        return CompletableFuture.supplyAsync(() -> load(path, type), workers);
    }

    public static <T> CompletableFuture<T> loadAsync(byte[] bytes, String name, Class<T> type) {
        return CompletableFuture.supplyAsync(() -> load(bytes, name, type), workers);
    }

    public static CompletableFuture<Void> saveAsync(Object value, Path path) {
        return CompletableFuture.runAsync(() -> save(value, path), workers);
    }

    /** Registers a main-thread completion listener without forcing callers to know the loop implementation. */
    public static <T> CompletableFuture<T> onMain(CompletableFuture<T> future, Consumer<T> onSuccess, Consumer<Throwable> onError) {
        return future.whenComplete((value, error) -> completeOnMain(() -> {
            if (error != null) {
                Throwable cause = error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
                if (onError != null) onError.accept(cause);
            } else if (onSuccess != null) {
                onSuccess.accept(value);
            }
        }));
    }

    /** Runs a callback on the game loop thread when available, otherwise inline for tools/tests. */
    public static void completeOnMain(Runnable callback) {
        try {
            onestep.core.Game game = onestep.core.Game.current();
            if (game != null) {
                game.runOnRenderThread(callback);
                return;
            }
        } catch (Throwable ignored) {
            // Headless/tooling use has no game loop.
        }
        callback.run();
    }

    public static ExecutorService workerPool() { return workers; }

    static String extensionOf(String name) {
        if (name == null) return "";
        String clean = name.replace('\\', '/');
        int slash = clean.lastIndexOf('/');
        if (slash >= 0) clean = clean.substring(slash + 1);
        int dot = clean.lastIndexOf('.');
        return dot < 0 || dot == clean.length() - 1 ? "" : clean.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private static String normalizeExt(String extension) {
        if (extension == null || extension.isBlank()) throw new GameException("IO: empty extension");
        String ext = extension.trim().toLowerCase(Locale.ROOT);
        while (ext.startsWith(".")) ext = ext.substring(1);
        if (ext.isBlank() || ext.contains("/") || ext.contains("\\")) {
            throw new GameException("IO: invalid extension " + extension);
        }
        return ext;
    }
}
