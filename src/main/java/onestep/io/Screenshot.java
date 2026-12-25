package onestep.io;

import onestep.core.GameException;
import onestep.gfx2d.RenderTexture;

import java.awt.GraphicsEnvironment;
import java.awt.Rectangle;
import java.awt.Robot;
import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;

/**
 * Screenshot helpers. Captures come from an explicit {@link RenderTexture} source when one is
 * installed (the normal in-game path); with no source, a desktop capture is attempted and may
 * fail on headless systems with a clear {@link GameException}.
 *
 * <p>Bookkeeping is allocation-free: the current source and last rectangle live in static
 * fields/arrays and are overwritten in place. Pixel buffers themselves are necessarily
 * allocated per capture.</p>
 */
public final class Screenshot {
    private static volatile RenderTexture source;
    private static final int[] LAST_RECT = new int[4]; // x, y, w, h - reused, never reallocated

    private Screenshot() { }

    /** Installs (or clears with null) the RenderTexture used by {@link #take()}. */
    public static void source(RenderTexture target) { source = target; }

    /** Current capture source, or null for desktop capture. */
    public static RenderTexture source() { return source; }

    /** Last rectangle passed to {@link #rect(int, int, int, int)}. */
    public static int[] lastRect() { return LAST_RECT.clone(); }

    /** Captures the whole configured source as top-down RGBA. */
    public static Image take() {
        RenderTexture rt = source;
        if (rt != null) return fromRenderTexture(rt, 0, 0, rt.width(), rt.height());
        return fromDesktop(null);
    }

    /** Captures a whole RenderTexture without changing the configured source. */
    public static Image take(RenderTexture target) {
        if (target == null) throw new GameException("screenshot.take: null source");
        return fromRenderTexture(target, 0, 0, target.width(), target.height());
    }

    /** Captures a sub-rectangle of the configured source. Coordinates are top-left based. */
    public static Image rect(int x, int y, int width, int height) {
        if (width <= 0 || height <= 0) {
            throw new GameException("screenshot.rect: invalid size " + width + "x" + height);
        }
        LAST_RECT[0] = x; LAST_RECT[1] = y; LAST_RECT[2] = width; LAST_RECT[3] = height;
        RenderTexture rt = source;
        if (rt != null) {
            checkRect(x, y, width, height, rt.width(), rt.height());
            return fromRenderTexture(rt, x, y, width, height);
        }
        Rectangle screen = screenBounds();
        checkRect(x, y, width, height, screen.width, screen.height);
        Rectangle area = new Rectangle(x, y, width, height);
        return fromDesktop(area);
    }

    /** Captures a sub-rectangle of an explicit RenderTexture without changing the configured source. */
    public static Image rect(RenderTexture target, int x, int y, int width, int height) {
        if (target == null) throw new GameException("screenshot.rect: null source");
        if (width <= 0 || height <= 0) {
            throw new GameException("screenshot.rect: invalid size " + width + "x" + height);
        }
        LAST_RECT[0] = x; LAST_RECT[1] = y; LAST_RECT[2] = width; LAST_RECT[3] = height;
        checkRect(x, y, width, height, target.width(), target.height());
        return fromRenderTexture(target, x, y, width, height);
    }

    /** Captures and writes a PNG (or the format implied by the path). */
    public static void save(Path path) {
        if (path == null) throw new GameException("screenshot.save: null path");
        RenderTexture rt = source;
        String ext = IO.extensionOf(path.toString());
        if (rt != null && (ext.equals("png") || ext.isEmpty())) {
            // RenderTexture.save already does the GPU readback and PNG write without an
            // intermediate Image allocation; use it when the full frame is being saved.
            if (!rt.save(path.toString())) {
                throw new GameException(path + ": RenderTexture.save failed");
            }
            return;
        }
        ImageIO2.save(take(), path);
    }

    /** Captures and writes a PNG (or the format implied by the path). */
    public static void save(String path) {
        if (path == null) throw new GameException("screenshot.save: null path");
        save(Path.of(path));
    }

    /** Captures now, then writes the image on an IO worker so the caller does not wait for disk. */
    public static CompletableFuture<Void> saveAsync(Path path) {
        if (path == null) throw new GameException("screenshot.saveAsync: null path");
        Image image = take();
        return CompletableFuture.runAsync(() -> ImageIO2.save(image, path), IO.workerPool());
    }

    /** Captures now, then writes the image on an IO worker so the caller does not wait for disk. */
    public static CompletableFuture<Void> saveAsync(String path) {
        if (path == null) throw new GameException("screenshot.saveAsync: null path");
        return saveAsync(Path.of(path));
    }

    /**
     * System clipboard image. {@link Clipboard#image()} is currently NOT DONE in this build,
     * so this method surfaces its clear GameException rather than returning garbage.
     */
    public static Image clipboard() {
        Object value = Clipboard.image();
        if (value == null) throw new GameException("screenshot.clipboard: clipboard has no image");
        if (value instanceof Image image) return image;
        if (value instanceof BufferedImage image) return fromBuffered(image);
        throw new GameException("screenshot.clipboard: unsupported clipboard image type "
                + value.getClass().getName());
    }

    // ------------------------------------------------------------------ helpers

    private static Image fromRenderTexture(RenderTexture rt, int x, int y, int width, int height) {
        Image.checkSize(rt.width(), rt.height(), "screenshot");
        Image.checkSize(width, height, "screenshot");
        long needed = (long) rt.width() * rt.height() * 4L;
        IoLimits.checkBytes(needed, "screenshot");
        ByteBuffer pixels = rt.screenshot();
        if (pixels == null) throw new GameException("screenshot: RenderTexture readback unavailable");
        if (pixels.remaining() < needed) {
            throw new GameException("screenshot: short readback " + pixels.remaining() + "/" + needed);
        }
        byte[] out = new byte[Image.byteCount(width, height, "screenshot")];
        int stride = rt.width() * 4;
        ByteBuffer src = pixels.duplicate();
        for (int row = 0; row < height; row++) {
            // GPU readback is bottom-up; Image rows are top-down.
            int sourceRow = rt.height() - 1 - (y + row);
            src.position(sourceRow * stride + x * 4);
            src.get(out, row * width * 4, width * 4);
        }
        return Image.fromRgba(width, height, out, false, "screenshot");
    }

    private static Image fromDesktop(Rectangle area) {
        if (GraphicsEnvironment.isHeadless()) {
            throw new GameException("screenshot: NOT DONE on headless systems (set a RenderTexture source)");
        }
        Rectangle bounds = area == null ? screenBounds() : area;
        try {
            Robot robot = new Robot();
            BufferedImage captured = robot.createScreenCapture(bounds);
            return fromBuffered(captured);
        } catch (Exception e) {
            throw new GameException("screenshot: desktop capture failed", e);
        }
    }

    private static Rectangle screenBounds() {
        return GraphicsEnvironment.getLocalGraphicsEnvironment()
                .getDefaultScreenDevice().getDefaultConfiguration().getBounds();
    }

    private static Image fromBuffered(BufferedImage captured) {
        int w = captured.getWidth(), h = captured.getHeight();
        Image.checkSize(w, h, "screenshot");
        int[] argb = new int[w * h];
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) argb[y * w + x] = captured.getRGB(x, y);
        return Image.fromArgb(w, h, argb);
    }

    private static void checkRect(int x, int y, int w, int h, int boundsW, int boundsH) {
        if (x < 0 || y < 0 || (long) x + w > boundsW || (long) y + h > boundsH) {
            throw new GameException("screenshot.rect: " + x + "," + y + " " + w + "x" + h
                    + " outside " + boundsW + "x" + boundsH);
        }
    }
}
