package onestep.io;

import onestep.core.GameException;
import onestep.math.Color;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * CPU-side, decoder-independent image.
 *
 * <p><b>Pixel contract:</b> {@link #pixels()} returns a fresh {@code byte[]} in RGBA order,
 * four bytes per pixel, rows top-to-bottom (row 0 is the top row), channels in the range
 * 0..255 and <b>straight</b> (un-premultiplied) alpha. The same layout is accepted by
 * {@link #fromRgba(int, int, byte[])}. {@link #get(int, int)} / {@link #set(int, int, int)}
 * use packed {@code 0xAARRGGBB} ints; {@link #getColor(int, int)} /
 * {@link #set(int, int, Color)} use {@link Color}.</p>
 *
 * <p>All image operations are pure: they return a new image and never modify the source.
 * Dimensions and byte counts are checked against {@link IoLimits}.</p>
 */
public final class Image {
    /** Java cannot allocate an array of exactly Integer.MAX_VALUE bytes in practice. */
    private static final int MAX_ARRAY = Integer.MAX_VALUE - 8;

    private final int width;
    private final int height;
    private final byte[] data;

    private Image(int width, int height, byte[] data) {
        this.width = width;
        this.height = height;
        this.data = data;
    }

    // ------------------------------------------------------------------ construction

    /** Creates a transparent black image. */
    public static Image create(int width, int height) {
        return create(width, height, "image");
    }

    static Image create(int width, int height, String source) {
        checkSize(width, height, source);
        return new Image(width, height, new byte[byteCount(width, height, source)]);
    }

    /** Wraps a defensive copy of straight-alpha, top-down RGBA bytes. */
    public static Image fromRgba(int width, int height, byte[] rgba) {
        return fromRgba(width, height, rgba, false, "image");
    }

    /** Wraps a defensive copy of RGBA bytes; {@code flipY} converts bottom-up rows to top-down. */
    public static Image fromRgba(int width, int height, byte[] rgba, boolean flipY) {
        return fromRgba(width, height, rgba, flipY, "image");
    }

    /** As {@link #fromRgba(int, int, byte[], boolean)}, with a source name for error messages. */
    public static Image fromRgba(int width, int height, byte[] rgba, boolean flipY, String source) {
        Image result = create(width, height, source);
        if (rgba == null) throw new GameException(source + ": null RGBA pixels");
        int expected = byteCount(width, height, source);
        if (rgba.length < expected) {
            throw new GameException(source + ": truncated RGBA pixels " + rgba.length + "/" + expected);
        }
        if (!flipY) {
            System.arraycopy(rgba, 0, result.data, 0, expected);
        } else {
            int stride = width * 4;
            for (int y = 0; y < height; y++) {
                System.arraycopy(rgba, (height - 1 - y) * stride, result.data, y * stride, stride);
            }
        }
        return result;
    }

    /** Wraps a defensive copy of packed {@code 0xAARRGGBB} pixels (top-down). */
    public static Image fromArgb(int width, int height, int[] argb) {
        Image result = create(width, height);
        if (argb == null || argb.length < width * height) {
            throw new GameException("image: truncated ARGB pixels");
        }
        for (int i = 0; i < width * height; i++) {
            int c = argb[i];
            int p = i * 4;
            result.data[p] = (byte) (c >>> 16);
            result.data[p + 1] = (byte) (c >>> 8);
            result.data[p + 2] = (byte) c;
            result.data[p + 3] = (byte) (c >>> 24);
        }
        return result;
    }

    /** Solid-colour image. A null colour is transparent black. */
    public static Image fromColor(int width, int height, Color color) {
        Image result = create(width, height);
        Color c = color == null ? new Color(0, 0, 0, 0) : color;
        int r = clamp255(c.r), g = clamp255(c.g), b = clamp255(c.b), a = clamp255(c.a);
        for (int i = 0; i < result.data.length; i += 4) {
            result.data[i] = (byte) r;
            result.data[i + 1] = (byte) g;
            result.data[i + 2] = (byte) b;
            result.data[i + 3] = (byte) a;
        }
        return result;
    }

    // ------------------------------------------------------------------ accessors

    public int width() { return width; }
    public int height() { return height; }

    /** Fresh copy of the straight-alpha RGBA pixels (top-down). */
    public byte[] pixels() { return data.clone(); }

    /** Fresh copy of the straight-alpha RGBA pixels (top-down); alias of {@link #pixels()}. */
    public byte[] toRgba() { return pixels(); }

    /** Fresh copy of the pixels as packed {@code 0xAARRGGBB} ints. */
    public int[] toArgb() {
        int[] out = new int[width * height];
        for (int i = 0, p = 0; i < out.length; i++, p += 4) {
            out[i] = ((data[p + 3] & 255) << 24) | ((data[p] & 255) << 16)
                    | ((data[p + 1] & 255) << 8) | (data[p + 2] & 255);
        }
        return out;
    }

    /** Packed {@code 0xAARRGGBB} pixel. */
    public int get(int x, int y) {
        checkXY(x, y);
        int p = (y * width + x) * 4;
        return ((data[p + 3] & 255) << 24) | ((data[p] & 255) << 16)
                | ((data[p + 1] & 255) << 8) | (data[p + 2] & 255);
    }

    /** Sets a packed {@code 0xAARRGGBB} pixel. */
    public void set(int x, int y, int argb) {
        checkXY(x, y);
        int p = (y * width + x) * 4;
        data[p] = (byte) (argb >>> 16);
        data[p + 1] = (byte) (argb >>> 8);
        data[p + 2] = (byte) argb;
        data[p + 3] = (byte) (argb >>> 24);
    }

    /** Returns the pixel as a new {@link Color} with components in 0..1. */
    public Color getColor(int x, int y) {
        int argb = get(x, y);
        return new Color(((argb >>> 16) & 255) / 255f, ((argb >>> 8) & 255) / 255f,
                (argb & 255) / 255f, ((argb >>> 24) & 255) / 255f);
    }

    /** Sets a pixel from {@link Color}, clamping components into 0..1. */
    public void set(int x, int y, Color color) {
        if (color == null) throw new GameException("image: null colour at " + x + "," + y);
        int argb = (clamp255(color.a) << 24) | (clamp255(color.r) << 16)
                | (clamp255(color.g) << 8) | clamp255(color.b);
        set(x, y, argb);
    }

    /** Package-private direct view for same-package codecs; callers must not mutate it. */
    byte[] dataUnsafe() { return data; }

    // ------------------------------------------------------------------ operations

    /** Bilinear resample to the requested size (clamped edges). */
    public Image resize(int newWidth, int newHeight) {
        checkSize(newWidth, newHeight, "image.resize");
        Image out = create(newWidth, newHeight);
        for (int y = 0; y < newHeight; y++) {
            float sy = newHeight == 1 ? 0f : (y + 0.5f) * height / newHeight - 0.5f;
            int y0 = floorClamp(sy, height), y1 = Math.min(y0 + 1, height - 1);
            float fy = clamp01(sy - y0);
            for (int x = 0; x < newWidth; x++) {
                float sx = newWidth == 1 ? 0f : (x + 0.5f) * width / newWidth - 0.5f;
                int x0 = floorClamp(sx, width), x1 = Math.min(x0 + 1, width - 1);
                float fx = clamp01(sx - x0);
                int p00 = (y0 * width + x0) * 4, p10 = (y0 * width + x1) * 4;
                int p01 = (y1 * width + x0) * 4, p11 = (y1 * width + x1) * 4;
                int p = (y * newWidth + x) * 4;
                for (int c = 0; c < 4; c++) {
                    float top = lerp(data[p00 + c] & 255, data[p10 + c] & 255, fx);
                    float bottom = lerp(data[p01 + c] & 255, data[p11 + c] & 255, fx);
                    out.data[p + c] = (byte) Math.round(lerp(top, bottom, fy));
                }
            }
        }
        return out;
    }

    /** Crops to an in-bounds rectangle; the source is unchanged. */
    public Image crop(int x, int y, int cropWidth, int cropHeight) {
        if (cropWidth <= 0 || cropHeight <= 0) {
            throw new GameException("image.crop: invalid rectangle " + cropWidth + "x" + cropHeight);
        }
        checkRect(x, y, cropWidth, cropHeight, "image.crop");
        checkSize(cropWidth, cropHeight, "image.crop");
        Image out = create(cropWidth, cropHeight);
        for (int row = 0; row < cropHeight; row++) {
            System.arraycopy(data, ((y + row) * width + x) * 4,
                    out.data, row * cropWidth * 4, cropWidth * 4);
        }
        return out;
    }

    /** Flips vertically (top row becomes bottom row). */
    public Image flip() { return flip(false); }

    /**
     * @param horizontal {@code true} mirrors left/right, {@code false} flips top/bottom.
     */
    public Image flip(boolean horizontal) {
        Image out = create(width, height);
        if (!horizontal) {
            int stride = width * 4;
            for (int y = 0; y < height; y++) {
                System.arraycopy(data, (height - 1 - y) * stride, out.data, y * stride, stride);
            }
        } else {
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    int src = (y * width + x) * 4, dst = (y * width + (width - 1 - x)) * 4;
                    System.arraycopy(data, src, out.data, dst, 4);
                }
            }
        }
        return out;
    }

    /** Mirrors left/right. */
    public Image flipX() { return flip(true); }

    /** Flips top/bottom. */
    public Image flipY() { return flip(false); }

    /**
     * Rotates clockwise. Exact multiples of 90 preserve the pixel grid; other angles use
     * nearest-neighbour sampling on an expanded, transparent canvas.
     */
    public Image rotate(float degrees) {
        if (Float.isNaN(degrees) || Float.isInfinite(degrees)) {
            throw new GameException("image.rotate: invalid angle " + degrees);
        }
        float angle = ((degrees % 360f) + 360f) % 360f;
        int turns = Math.round(angle / 90f) % 4;
        if (Math.abs(angle - turns * 90f) < 0.0001f) {
            if (turns == 0) return copy();
            if (turns == 2) {
                Image out = create(width, height);
                for (int y = 0; y < height; y++) {
                    for (int x = 0; x < width; x++) {
                        System.arraycopy(data, ((height - 1 - y) * width + (width - 1 - x)) * 4,
                                out.data, (y * width + x) * 4, 4);
                    }
                }
                return out;
            }
            boolean cw = turns == 1;
            Image out = create(height, width);
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    int dx = cw ? height - 1 - y : y;
                    int dy = cw ? x : width - 1 - x;
                    System.arraycopy(data, (y * width + x) * 4,
                            out.data, (dy * out.width + dx) * 4, 4);
                }
            }
            return out;
        }
        double rad = Math.toRadians(angle);
        double cos = Math.cos(rad), sin = Math.sin(rad);
        int outW = (int) Math.ceil(Math.abs(width * cos) + Math.abs(height * sin));
        int outH = (int) Math.ceil(Math.abs(width * sin) + Math.abs(height * cos));
        checkSize(outW, outH, "image.rotate");
        Image out = create(outW, outH);
        double cx = (width - 1) * 0.5, cy = (height - 1) * 0.5;
        double dcx = (outW - 1) * 0.5, dcy = (outH - 1) * 0.5;
        for (int y = 0; y < outH; y++) {
            for (int x = 0; x < outW; x++) {
                double rx = x - dcx, ry = y - dcy;
                // Inverse rotation: source = R(-angle) * destination.
                int sx = (int) Math.floor(cx + rx * cos + ry * sin + 0.5);
                int sy = (int) Math.floor(cy - rx * sin + ry * cos + 0.5);
                if (sx < 0 || sy < 0 || sx >= width || sy >= height) continue;
                System.arraycopy(data, (sy * width + sx) * 4, out.data, (y * outW + x) * 4, 4);
            }
        }
        return out;
    }

    /** Multiplies RGBA channels by the given colour's channels. */
    public Image tint(Color color) {
        if (color == null) throw new GameException("image.tint: null colour");
        float cr = clamp01(color.r), cg = clamp01(color.g), cb = clamp01(color.b), ca = clamp01(color.a);
        Image out = copy();
        for (int i = 0; i < out.data.length; i += 4) {
            out.data[i] = (byte) Math.round((out.data[i] & 255) * cr);
            out.data[i + 1] = (byte) Math.round((out.data[i + 1] & 255) * cg);
            out.data[i + 2] = (byte) Math.round((out.data[i + 2] & 255) * cb);
            out.data[i + 3] = (byte) Math.round((out.data[i + 3] & 255) * ca);
        }
        return out;
    }

    /** Premultiplies RGB by straight alpha. Alpha itself is unchanged. */
    public Image premultiply() {
        Image out = copy();
        for (int i = 0; i < out.data.length; i += 4) {
            int a = out.data[i + 3] & 255;
            out.data[i] = (byte) Math.round((out.data[i] & 255) * a / 255f);
            out.data[i + 1] = (byte) Math.round((out.data[i + 1] & 255) * a / 255f);
            out.data[i + 2] = (byte) Math.round((out.data[i + 2] & 255) * a / 255f);
        }
        return out;
    }

    /** Converts linear RGB channels to sRGB using the standard transfer curve. */
    public Image toSrgb() { return transfer(true); }

    /** Converts sRGB RGB channels to linear using the standard transfer curve. */
    public Image toLinear() { return transfer(false); }

    private Image transfer(boolean toSrgb) {
        Image out = copy();
        for (int i = 0; i < out.data.length; i += 4) {
            for (int c = 0; c < 3; c++) {
                float v = (out.data[i + c] & 255) / 255f;
                float converted;
                if (toSrgb) {
                    converted = v <= 0.0031308f ? v * 12.92f
                            : 1.055f * (float) Math.pow(v, 1.0 / 2.4) - 0.055f;
                } else {
                    converted = v <= 0.04045f ? v / 12.92f
                            : (float) Math.pow((v + 0.055f) / 1.055f, 2.4);
                }
                out.data[i + c] = (byte) Math.round(clamp01(converted) * 255f);
            }
        }
        return out;
    }

    /** Separable box blur; radius is in pixels and the source is unchanged. */
    public Image blur(int radius) {
        if (radius < 0) throw new GameException("image.blur: negative radius " + radius);
        if (radius == 0) return copy();
        // A radius larger than the image is equivalent to a whole-image box; clamping also
        // prevents overflow in radius * 2 + 1 and unbounded loops on absurd input.
        radius = Math.min(radius, Math.max(width, height));
        byte[] horizontal = new byte[data.length];
        int window = radius * 2 + 1;
        for (int y = 0; y < height; y++) {
            int row = y * width * 4;
            int[] sums = new int[4];
            for (int x = -radius; x <= radius; x++) {
                int p = row + Math.min(width - 1, Math.max(0, x)) * 4;
                for (int c = 0; c < 4; c++) sums[c] += data[p + c] & 255;
            }
            for (int x = 0; x < width; x++) {
                int p = row + x * 4;
                for (int c = 0; c < 4; c++) {
                    horizontal[p + c] = (byte) (sums[c] / window);
                    int leave = row + Math.min(width - 1, Math.max(0, x - radius)) * 4;
                    int enter = row + Math.min(width - 1, Math.max(0, x + radius + 1)) * 4;
                    sums[c] += (data[enter + c] & 255) - (data[leave + c] & 255);
                }
            }
        }
        Image out = create(width, height);
        for (int x = 0; x < width; x++) {
            int[] sums = new int[4];
            for (int y = -radius; y <= radius; y++) {
                int p = (Math.min(height - 1, Math.max(0, y)) * width + x) * 4;
                for (int c = 0; c < 4; c++) sums[c] += horizontal[p + c] & 255;
            }
            for (int y = 0; y < height; y++) {
                int p = (y * width + x) * 4;
                for (int c = 0; c < 4; c++) {
                    out.data[p + c] = (byte) (sums[c] / window);
                    int leave = (Math.min(height - 1, Math.max(0, y - radius)) * width + x) * 4;
                    int enter = (Math.min(height - 1, Math.max(0, y + radius + 1)) * width + x) * 4;
                    sums[c] += (horizontal[enter + c] & 255) - (horizontal[leave + c] & 255);
                }
            }
        }
        return out;
    }

    /** Pads equally on every side with transparent black. */
    public Image pad(int amount) { return pad(amount, amount, amount, amount); }

    /** Pads horizontally and vertically with transparent black. */
    public Image pad(int horizontal, int vertical) {
        return pad(horizontal, vertical, horizontal, vertical);
    }

    /** Pads each side independently with transparent black. */
    public Image pad(int left, int top, int right, int bottom) {
        return pad(left, top, right, bottom, null);
    }

    /** Pads each side independently, filling new pixels with {@code fill} (null = transparent). */
    public Image pad(int left, int top, int right, int bottom, Color fill) {
        if (left < 0 || top < 0 || right < 0 || bottom < 0) {
            throw new GameException("image.pad: negative padding " + left + "," + top + "," + right + "," + bottom);
        }
        long paddedW = (long) width + left + right, paddedH = (long) height + top + bottom;
        if (paddedW > Integer.MAX_VALUE || paddedH > Integer.MAX_VALUE) {
            throw new GameException("image.pad: padded size " + paddedW + "x" + paddedH + " is too large");
        }
        int newW = (int) paddedW, newH = (int) paddedH;
        Image out = fromColor(newW, newH, fill);
        for (int y = 0; y < height; y++) {
            System.arraycopy(data, y * width * 4,
                    out.data, ((y + top) * newW + left) * 4, width * 4);
        }
        return out;
    }

    /** Returns level 0 (a copy) followed by halved mip levels down to 1x1. */
    public List<Image> mipChain() {
        List<Image> chain = new ArrayList<>();
        Image current = copy();
        chain.add(current);
        while (current.width > 1 || current.height > 1) {
            int nw = Math.max(1, current.width / 2), nh = Math.max(1, current.height / 2);
            Image next = create(nw, nh);
            for (int y = 0; y < nh; y++) {
                int y0 = Math.min(current.height - 1, y * 2);
                int y1 = Math.min(current.height - 1, y0 + (current.height - y0 > 1 ? 1 : 0));
                for (int x = 0; x < nw; x++) {
                    int x0 = Math.min(current.width - 1, x * 2);
                    int x1 = Math.min(current.width - 1, x0 + (current.width - x0 > 1 ? 1 : 0));
                    int p = (y * nw + x) * 4;
                    int a = (y0 * current.width + x0) * 4;
                    int b = (y0 * current.width + x1) * 4;
                    int c = (y1 * current.width + x0) * 4;
                    int d = (y1 * current.width + x1) * 4;
                    for (int ch = 0; ch < 4; ch++) {
                        next.data[p + ch] = (byte) (((current.data[a + ch] & 255)
                                + (current.data[b + ch] & 255)
                                + (current.data[c + ch] & 255)
                                + (current.data[d + ch] & 255)) / 4);
                    }
                }
            }
            current = next;
            chain.add(current);
        }
        return chain;
    }

    /** Deep copy. */
    public Image copy() {
        return new Image(width, height, data.clone());
    }

    // ------------------------------------------------------------------ atlases

    /** Packs images into an atlas using the default shelf packer (no padding). */
    public static Atlas pack(List<Image> images) {
        return Atlas.pack(images);
    }

    /** Packs images into an atlas with a fixed gutter between rectangles. */
    public static Atlas pack(List<Image> images, int padding) {
        return Atlas.pack(images, padding);
    }

    // ------------------------------------------------------------------ validation / helpers

    static void checkSize(int width, int height, String source) {
        IoLimits.checkDimension(width, height, source);
        checkBytes((long) width * height * 4L, source);
    }

    static int byteCount(int width, int height, String source) {
        long bytes = (long) width * height * 4L;
        checkBytes(bytes, source);
        if (bytes > MAX_ARRAY) {
            throw new GameException(source + ": image of " + width + "x" + height
                    + " is too large for a Java array");
        }
        return (int) bytes;
    }

    private static void checkBytes(long bytes, String source) {
        if (bytes < 0 || bytes > IoLimits.maxDecodedBytes) {
            throw new GameException(source + ": decoded size " + bytes
                    + " exceeds limit " + IoLimits.maxDecodedBytes);
        }
    }

    private void checkXY(int x, int y) {
        if (x < 0 || y < 0 || x >= width || y >= height) {
            throw new GameException("image: pixel " + x + "," + y + " outside " + width + "x" + height);
        }
    }

    private void checkRect(int x, int y, int w, int h, String source) {
        if (x < 0 || y < 0 || (long) x + w > width || (long) y + h > height) {
            throw new GameException(source + ": rectangle " + x + "," + y + " " + w + "x" + h
                    + " outside " + width + "x" + height);
        }
    }

    private static int clamp255(float v) {
        if (Float.isNaN(v)) return 0;
        return Math.max(0, Math.min(255, Math.round(v * 255f)));
    }

    private static float clamp01(float v) {
        return Float.isNaN(v) ? 0f : Math.max(0f, Math.min(1f, v));
    }

    private static float lerp(float a, float b, float t) { return a + (b - a) * t; }

    private static int floorClamp(float v, int max) {
        int i = (int) Math.floor(v);
        return Math.max(0, Math.min(max - 1, i));
    }

    @Override public boolean equals(Object o) {
        return o instanceof Image other && width == other.width && height == other.height
                && Arrays.equals(data, other.data);
    }

    @Override public int hashCode() { return Objects.hash(width, height, Arrays.hashCode(data)); }

    @Override public String toString() { return "Image{" + width + "x" + height + ", RGBA8}"; }
}
