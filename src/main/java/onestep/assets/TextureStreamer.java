package onestep.assets;

import core.Loader;
import onestep.core.Log;
import onestep.io.IoLimits;

import java.nio.ByteBuffer;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Progressive texture loading ported from CryoTheatre's {@code Texture}.
 *
 * <p>The initial decode is capped at {@link #INITIAL_UPLOAD_MAX} and runs on one daemon
 * worker. Near geometry can then request the {@link #STREAM_UPLOAD_MAX}-capped level.
 * Every filesystem read and image decode happens on the worker; the render thread only
 * receives finished heap pixels through {@link Texture#applyStreamed(int, int, ByteBuffer, int, int)}
 * and uploads them through the normal dirty-texture path.</p>
 *
 * <p>A single decoder thread is intentional: texture streaming must not starve the
 * general worker pool, and decoding two 8K images at once would double peak memory.</p>
 */
public final class TextureStreamer {
    public static final int STATE_NONE = 0;
    public static final int STATE_LOADING = 1;
    public static final int STATE_READY = 2;
    public static final int STATE_UPGRADING = 3;
    public static final int STATE_COMPLETE = 4;
    public static final int STATE_FAILED = 5;

    /** First upload is small enough to appear quickly and keep atlas/dedicated memory low. */
    public static final int INITIAL_UPLOAD_MAX = 1024;
    /** Largest level that is decoded and uploaded after an upgrade request. */
    public static final int STREAM_UPLOAD_MAX = 2048;
    /** Upgrade only when the texture is this close, matching the CryoTheatre behaviour. */
    public static final float DEFAULT_UPGRADE_DISTANCE = 10f;

    private static volatile ExecutorService decoder;

    private TextureStreamer() { }

    /** Starts the capped initial decode on the streaming worker. */
    public static void begin(Texture texture, String path, int initialMax, int targetMax) {
        if (texture == null) return;
        CompletableFuture<Texture> ready = new CompletableFuture<>();
        texture.beginStream(path, initialMax, targetMax, ready);
        int expectedRevision = texture.revision();
        decoder().execute(() -> {
            try {
                Decoded decoded = decode(path, texture.streamInitialMax());
                if (texture.revision() != expectedRevision) {
                    // Game code replaced the pixels while the worker was busy.
                    texture.finishStream(STATE_COMPLETE, "pixels replaced before decode");
                    ready.complete(texture);
                    return;
                }
                texture.applyStreamed(decoded.width, decoded.height, decoded.pixels,
                        decoded.sourceWidth, decoded.sourceHeight);
                int target = texture.streamTargetMax();
                int uploaded = Math.max(decoded.width, decoded.height);
                texture.finishStream(uploaded >= target ? STATE_COMPLETE : STATE_READY, null);
                ready.complete(texture);
            } catch (Throwable t) {
                Log.warn("stream failed %s: %s", path, t.getMessage());
                Assets.installPlaceholderPixels(texture);
                texture.finishStream(STATE_FAILED, t.getMessage());
                // Keep the future normal: the handle is usable as the built-in placeholder.
                ready.complete(texture);
            }
        });
    }

    /** True when a larger level exists and the caller-supplied distance is close enough. */
    public static boolean shouldUpgrade(Texture texture, float distance) {
        return texture != null
                && texture.streamState() == STATE_READY
                && distance < texture.streamDistance()
                && texture.streamTargetMax() > Math.max(texture.width(), texture.height());
    }

    /**
     * Decodes the target level on the worker. Returns immediately; the future completes
     * after the larger pixels have been queued for upload (or after a no-op/failure).
     */
    public static CompletableFuture<Texture> upgrade(Texture texture) {
        if (texture == null) return CompletableFuture.completedFuture(null);
        if (!texture.compareAndSetStreamState(STATE_READY, STATE_UPGRADING)) {
            return CompletableFuture.completedFuture(texture);
        }
        int target = texture.streamTargetMax();
        if (target <= Math.max(texture.width(), texture.height())) {
            texture.finishStream(STATE_COMPLETE, null);
            return CompletableFuture.completedFuture(texture);
        }

        CompletableFuture<Texture> future = new CompletableFuture<>();
        int expectedRevision = texture.revision();
        String path = texture.streamSourcePath();
        decoder().execute(() -> {
            try {
                Decoded decoded = decode(path, target);
                if (texture.revision() != expectedRevision) {
                    texture.finishStream(STATE_COMPLETE, "pixels replaced during upgrade");
                    future.complete(texture);
                    return;
                }
                boolean improved = decoded.width > texture.width()
                        || decoded.height > texture.height();
                if (improved) {
                    texture.applyStreamed(decoded.width, decoded.height, decoded.pixels,
                            decoded.sourceWidth, decoded.sourceHeight);
                }
                texture.finishStream(STATE_COMPLETE,
                        improved ? null : "stream produced no larger upload");
                future.complete(texture);
            } catch (Throwable t) {
                Log.warn("stream upgrade failed %s: %s", path, t.getMessage());
                texture.finishStream(STATE_FAILED, t.getMessage());
                future.complete(texture);
            }
        });
        return future;
    }

    private static ExecutorService decoder() {
        ExecutorService pool = decoder;
        if (pool == null) {
            synchronized (TextureStreamer.class) {
                pool = decoder;
                if (pool == null) {
                    pool = Executors.newSingleThreadExecutor(r -> {
                        Thread thread = new Thread(r, "texture-streamer");
                        thread.setDaemon(true);
                        return thread;
                    });
                    decoder = pool;
                }
            }
        }
        return pool;
    }

    private record Decoded(int width, int height, int sourceWidth, int sourceHeight,
                           ByteBuffer pixels) { }

    private static Decoded decode(String path, int maxDimension) {
        byte[] bytes = Assets.bytes(path);
        if (bytes == null || bytes.length == 0) {
            throw new IllegalStateException("image not found: " + path);
        }
        Loader.ImageData image = Loader.loadImage(bytes);
        try {
            int sourceWidth = image.width;
            int sourceHeight = image.height;
            IoLimits.checkDimension(sourceWidth, sourceHeight, path);

            int width = sourceWidth;
            int height = sourceHeight;
            int sourceMax = Math.max(sourceWidth, sourceHeight);
            int cap = Math.max(1, maxDimension);
            if (sourceMax > cap) {
                float scale = cap / (float) sourceMax;
                width = Math.max(1, Math.round(sourceWidth * scale));
                height = Math.max(1, Math.round(sourceHeight * scale));
            }

            long needed = (long) width * height * 4L;
            IoLimits.checkBytes(needed, path);
            long sourceBytes = (long) sourceWidth * sourceHeight * 4L;
            if (image.pixels == null || image.pixels.capacity() < sourceBytes) {
                throw new IllegalStateException("short image decode: " + path);
            }

            ByteBuffer pixels;
            if (width == sourceWidth && height == sourceHeight) {
                pixels = ByteBuffer.allocate((int) needed);
                ByteBuffer src = image.pixels.duplicate();
                src.position(0).limit((int) sourceBytes);
                pixels.put(src);
                pixels.flip();
            } else {
                pixels = downscale(image.pixels, sourceWidth, sourceHeight, width, height);
            }
            return new Decoded(width, height, sourceWidth, sourceHeight, pixels);
        } finally {
            Loader.freeImage(image);
        }
    }

    /**
     * Box-filter downscale used by the streaming worker. Averaging the whole source block
     * avoids the shimmering that a nearest-neighbour pick produces on 8K Sponza textures.
     */
    static ByteBuffer downscale(ByteBuffer src, int srcWidth, int srcHeight,
                                int dstWidth, int dstHeight) {
        ByteBuffer source = src.duplicate();
        source.position(0);
        source.limit(Math.min(source.capacity(), srcWidth * srcHeight * 4));
        ByteBuffer dst = ByteBuffer.allocate(dstWidth * dstHeight * 4);
        for (int y = 0; y < dstHeight; y++) {
            int y0 = y * srcHeight / dstHeight;
            int y1 = Math.max(y0 + 1, (y + 1) * srcHeight / dstHeight);
            y1 = Math.min(y1, srcHeight);
            for (int x = 0; x < dstWidth; x++) {
                int x0 = x * srcWidth / dstWidth;
                int x1 = Math.max(x0 + 1, (x + 1) * srcWidth / dstWidth);
                x1 = Math.min(x1, srcWidth);
                int r = 0, g = 0, b = 0, a = 0, count = 0;
                for (int sy = y0; sy < y1; sy++) {
                    int row = sy * srcWidth;
                    for (int sx = x0; sx < x1; sx++) {
                        int index = (row + sx) * 4;
                        r += source.get(index) & 255;
                        g += source.get(index + 1) & 255;
                        b += source.get(index + 2) & 255;
                        a += source.get(index + 3) & 255;
                        count++;
                    }
                }
                dst.put((byte) (r / count)).put((byte) (g / count))
                        .put((byte) (b / count)).put((byte) (a / count));
            }
        }
        dst.flip();
        return dst;
    }
}
