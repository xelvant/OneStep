package onestep.io;

import onestep.core.GameException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Recording controls. GIF/MP4 encoders are NOT DONE in this build; the frame-sequence exporter
 * is functional and writes numbered PNGs through {@link Screenshot}.
 *
 * <p>{@code startGif}, {@code startMp4}, {@code frameSequence} and {@code stop} never wait for
 * encoding or GPU readback: state changes are atomic and an optional worker owns the loop.</p>
 */
public final class Recorder {
    private static final AtomicReference<Sequence> ACTIVE = new AtomicReference<>();

    private Recorder() { }

    /** GIF encoding is NOT DONE; the arguments are still validated for future compatibility. */
    public static void startGif(Path path, int fps, int maxSeconds) {
        validatePath(path, "startGif");
        validateFps(fps, "startGif");
        if (maxSeconds <= 0) throw new GameException("recorder.startGif: invalid maxSeconds " + maxSeconds);
        throw new GameException(path + ": startGif NOT DONE (no GIF encoder in this build; use frameSequence)");
    }

    /** GIF encoding is NOT DONE; the arguments are still validated for future compatibility. */
    public static void startGif(String path, int fps, int maxSeconds) {
        if (path == null) throw new GameException("recorder.startGif: null path");
        startGif(Path.of(path), fps, maxSeconds);
    }

    /** MP4 encoding is NOT DONE in this build. */
    public static void startMp4(Path path, int fps) {
        validatePath(path, "startMp4");
        validateFps(fps, "startMp4");
        throw new GameException(path + ": startMp4 NOT DONE (no MP4/video encoder in this build; use frameSequence)");
    }

    /** MP4 encoding is NOT DONE in this build. */
    public static void startMp4(String path, int fps) {
        if (path == null) throw new GameException("recorder.startMp4: null path");
        startMp4(Path.of(path), fps);
    }

    /** Stops any active recording/sequence without blocking or joining the worker. */
    public static void stop() {
        Sequence current = ACTIVE.get();
        if (current == null) return;
        current.running.set(false);
        Thread worker = current.worker;
        if (worker != null && worker.isAlive() && worker != Thread.currentThread()) worker.interrupt();
    }

    /** True while a frame sequence is active. */
    public static boolean recording() {
        Sequence current = ACTIVE.get();
        return current != null && current.running.get();
    }

    /**
     * Starts writing numbered PNG frames into {@code dir} at the requested rate until
     * {@link #stop()} is called. Returns immediately; the future completes when the worker exits.
     */
    public static CompletableFuture<Void> frameSequence(Path dir, int fps) {
        validatePath(dir, "frameSequence");
        validateFps(fps, "frameSequence");
        if (ACTIVE.get() != null) throw new GameException("recorder.frameSequence: a recording is already active");
        try {
            Files.createDirectories(dir);
        } catch (Exception e) {
            throw new GameException(dir + ": cannot create frame directory", e);
        }
        Sequence sequence = new Sequence(dir, fps);
        if (!ACTIVE.compareAndSet(null, sequence)) {
            throw new GameException("recorder.frameSequence: a recording is already active");
        }
        Thread worker = new Thread(sequence, "onestep-frame-sequence");
        worker.setDaemon(true);
        sequence.worker = worker;
        worker.start();
        return sequence.future;
    }

    /** Starts writing numbered PNG frames into {@code dir} until {@link #stop()} is called. */
    public static CompletableFuture<Void> frameSequence(String dir, int fps) {
        if (dir == null) throw new GameException("recorder.frameSequence: null directory");
        return frameSequence(Path.of(dir), fps);
    }

    /**
     * Captures exactly {@code frameCount} frames into {@code dir} and returns their paths.
     * This overload is synchronous and is intended for tools/tests; use the two-argument
     * overload for non-blocking, continuous recording.
     */
    public static List<Path> frameSequence(Path dir, int fps, int frameCount) {
        validatePath(dir, "frameSequence");
        validateFps(fps, "frameSequence");
        if (frameCount <= 0) throw new GameException("recorder.frameSequence: invalid frameCount " + frameCount);
        try {
            Files.createDirectories(dir);
        } catch (Exception e) {
            throw new GameException(dir + ": cannot create frame directory", e);
        }
        long periodNanos = 1_000_000_000L / fps;
        ArrayList<Path> written = new ArrayList<>(frameCount);
        long next = System.nanoTime();
        for (int i = 0; i < frameCount; i++) {
            Path file = dir.resolve(String.format(Locale.ROOT, "frame_%06d.png", i));
            ImageIO2.save(Screenshot.take(), file);
            written.add(file);
            next += periodNanos;
            long delay = next - System.nanoTime();
            if (delay > 0 && i + 1 < frameCount) {
                try {
                    Thread.sleep(delay / 1_000_000L, (int) (delay % 1_000_000L));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        return written;
    }

    /** Captures exactly {@code frameCount} frames into {@code dir}. */
    public static List<Path> frameSequence(String dir, int fps, int frameCount) {
        if (dir == null) throw new GameException("recorder.frameSequence: null directory");
        return frameSequence(Path.of(dir), fps, frameCount);
    }

    private static void validatePath(Path path, String operation) {
        if (path == null) throw new GameException("recorder." + operation + ": null path");
    }

    private static void validateFps(int fps, String operation) {
        if (fps <= 0 || fps > 1000) {
            throw new GameException("recorder." + operation + ": invalid fps " + fps);
        }
    }

    /** One background capture loop; all per-frame state is primitive or atomic (no bookkeeping allocation). */
    private static final class Sequence implements Runnable {
        final Path dir;
        final long periodNanos;
        final AtomicBoolean running = new AtomicBoolean(true);
        final AtomicInteger frames = new AtomicInteger();
        final CompletableFuture<Void> future = new CompletableFuture<>();
        volatile Thread worker;

        Sequence(Path dir, int fps) {
            this.dir = dir;
            this.periodNanos = 1_000_000_000L / fps;
        }

        @Override public void run() {
            long next = System.nanoTime();
            try {
                while (running.get()) {
                    int index = frames.getAndIncrement();
                    Path file = dir.resolve(String.format(Locale.ROOT, "frame_%06d.png", index));
                    ImageIO2.save(Screenshot.take(), file);
                    next += periodNanos;
                    long delay = next - System.nanoTime();
                    if (delay > 0) {
                        Thread.sleep(delay / 1_000_000L, (int) (delay % 1_000_000L));
                    } else {
                        next = System.nanoTime(); // slow capture: restart the cadence
                    }
                }
                future.complete(null);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                future.complete(null);
            } catch (Throwable t) {
                future.completeExceptionally(t);
            } finally {
                ACTIVE.compareAndSet(this, null);
            }
        }
    }
}
