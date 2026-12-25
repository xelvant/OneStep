package onestep.io;

import onestep.core.GameException;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.ImageOutputStream;
import java.awt.image.BufferedImage;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;

/**
 * Image import/export front end. No STB or Vulkan type appears in this public API;
 * PNG/JPG/BMP use {@link ImageIO} and TGA/Radiance HDR use small in-house codecs.
 *
 * <p>Every decoder checks {@link IoLimits} before allocating and reports malformed or
 * truncated input as {@link GameException} naming the source.</p>
 */
public final class ImageIO2 {
    private static long maxInputBytes() {
        return Math.min(IoLimits.maxDecodedBytes, Integer.MAX_VALUE - 8L);
    }
    private static final int TGA_MAX_DIMENSION = 65535;

    static {
        // ImageIO's on-disk cache is unnecessary here and can leave temp files behind.
        ImageIO.setUseCache(false);
    }

    private ImageIO2() { }

    // ------------------------------------------------------------------ public load/save

    public static Image load(Path path) {
        if (path == null) throw new GameException("image: null path");
        try (InputStream in = Files.newInputStream(path)) {
            return load(in, path.toString());
        } catch (GameException e) {
            throw e;
        } catch (IOException e) {
            throw new GameException(path + ": cannot read image", e);
        }
    }

    public static Image load(String path) {
        if (path == null) throw new GameException("image: null path");
        return load(Path.of(path));
    }

    /** Loads from a stream, sniffing the format from the leading bytes. */
    public static Image load(InputStream in) { return load(in, "stream"); }

    /** Loads from a stream; {@code name} is used for the extension hint and error messages. */
    public static Image load(InputStream in, String name) {
        String source = name == null || name.isBlank() ? "stream" : name;
        if (in == null) throw new GameException(source + ": null image stream");
        BufferedInputStream buffered = in instanceof BufferedInputStream b ? b
                : new BufferedInputStream(in, 8192);
        byte[] magic = new byte[16];
        int magicLength = peek(buffered, magic, source);
        String format = formatOf(IO.extensionOf(source));
        if (format == null) format = sniff(magic, magicLength, source);
        try {
            switch (format) {
                case "png": case "jpg": case "bmp":
                    return decodeImageIo(buffered, format, source);
                case "tga":
                    return Tga.decode(readAllBounded(buffered, source), source);
                case "hdr":
                    return Hdr.decode(readAllBounded(buffered, source), source);
                default:
                    throw new GameException(source + ": unsupported image format " + format);
            }
        } catch (GameException e) {
            throw e;
        } catch (Exception e) {
            throw new GameException(source + ": cannot decode " + format + " image", e);
        }
    }

    public static void save(Image image, Path path) {
        if (path == null) throw new GameException("image: null path");
        String format = formatOf(IO.extensionOf(path.toString()));
        if (format == null) throw new GameException(path + ": unsupported image extension");
        try {
            Path parent = path.toAbsolutePath().getParent();
            if (parent != null) Files.createDirectories(parent);
            try (OutputStream out = Files.newOutputStream(path)) {
                save(image, out, format);
            }
        } catch (GameException e) {
            throw e;
        } catch (IOException e) {
            throw new GameException(path + ": cannot write image", e);
        }
    }

    public static void save(Image image, String path) {
        if (path == null) throw new GameException("image: null path");
        save(image, Path.of(path));
    }

    /** Writes PNG to a caller-owned stream. */
    public static void save(Image image, OutputStream out) { save(image, out, "png"); }

    /** Writes the requested format to a caller-owned stream. */
    public static void save(Image image, OutputStream out, String format) {
        String normalized = formatOf(format);
        if (normalized == null) throw new GameException("image: unsupported format " + format);
        if ("jpg".equals(normalized)) { saveJpg(image, out, 0.9f); return; }
        if (out == null) throw new GameException("image: null output stream");
        if (image == null) throw new GameException("image: null image");
        Image.checkSize(image.width(), image.height(), "image.save");
        try {
            switch (normalized) {
                case "png": case "bmp": encodeImageIo(image, out, normalized, 0f); break;
                case "tga": Tga.encode(image, out); break;
                case "hdr": Hdr.encode(image, out); break;
                default: throw new GameException("image.save: unsupported format " + format);
            }
            out.flush();
        } catch (GameException e) {
            throw e;
        } catch (IOException e) {
            throw new GameException("image.save: cannot write " + normalized, e);
        }
    }

    /** Writes JPEG with the default quality 0.9. */
    public static void saveJpg(Image image, Path path) { saveJpg(image, path, 0.9f); }

    /** Writes JPEG with an explicit quality in 0..1. */
    public static void saveJpg(Image image, Path path, float quality) {
        if (path == null) throw new GameException("image: null path");
        try {
            Path parent = path.toAbsolutePath().getParent();
            if (parent != null) Files.createDirectories(parent);
            try (OutputStream out = Files.newOutputStream(path)) { saveJpg(image, out, quality); }
        } catch (GameException e) {
            throw e;
        } catch (IOException e) {
            throw new GameException(path + ": cannot write JPEG", e);
        }
    }

    /** Writes JPEG with the default quality 0.9 to a caller-owned stream. */
    public static void saveJpg(Image image, OutputStream out) { saveJpg(image, out, 0.9f); }

    /** Writes JPEG with an explicit quality in 0..1 to a caller-owned stream. */
    public static void saveJpg(Image image, OutputStream out, float quality) {
        if (out == null) throw new GameException("image: null output stream");
        if (image == null) throw new GameException("image: null image");
        if (Float.isNaN(quality) || quality < 0f || quality > 1f) {
            throw new GameException("image.saveJpg: invalid quality " + quality);
        }
        Image.checkSize(image.width(), image.height(), "image.saveJpg");
        try {
            encodeImageIo(image, out, "jpg", quality);
            out.flush();
        } catch (GameException e) {
            throw e;
        } catch (IOException e) {
            throw new GameException("image.saveJpg: cannot write JPEG", e);
        }
    }

    /** Read/write capability report used by tools and the IO registry. */
    public static List<IO.Format> supported() {
        return List.of(
                new IO.Format("png", Image.class, true, true, "java ImageIO"),
                new IO.Format("jpg", Image.class, true, true, "java ImageIO"),
                new IO.Format("bmp", Image.class, true, true, "java ImageIO"),
                new IO.Format("tga", Image.class, true, true, "in-house uncompressed + RLE TGA"),
                new IO.Format("hdr", Image.class, true, true, "in-house Radiance RGBE"));
    }

    /** Called reflectively by IOBuiltins. */
    public static void registerIO() {
        for (String ext : new String[]{"png", "jpg", "jpeg", "bmp", "tga", "hdr"}) {
            IO.registerLoader(ext, (in, name) -> load(in, name));
            IO.registerExporter(ext, (image, out, name) -> {
                if (!(image instanceof Image img)) throw new GameException(name + ": not an Image");
                String normalized = formatOf(IO.extensionOf(name));
                if (normalized == null) throw new GameException(name + ": unsupported image extension");
                save(img, out, normalized);
            });
        }
    }

    // ------------------------------------------------------------------ ImageIO bridge

    private static Image decodeImageIo(InputStream in, String format, String source) throws IOException {
        Iterator<ImageReader> readers = ImageIO.getImageReadersByFormatName(format);
        if (!readers.hasNext()) throw new GameException(source + ": no ImageIO reader for " + format);
        ImageReader reader = readers.next();
        try (ImageInputStream stream = ImageIO.createImageInputStream(in)) {
            if (stream == null) throw new GameException(source + ": cannot open ImageIO stream");
            reader.setInput(stream, true, true);
            int width, height;
            try {
                width = reader.getWidth(0);
                height = reader.getHeight(0);
            } catch (IOException e) {
                throw new GameException(source + ": invalid " + format + " header", e);
            }
            Image.checkSize(width, height, source);
            Image.byteCount(width, height, source);
            ImageReadParam param = reader.getDefaultReadParam();
            BufferedImage decoded;
            try {
                decoded = reader.read(0, param);
            } catch (RuntimeException | IOException e) {
                throw new GameException(source + ": corrupt " + format + " pixel data", e);
            }
            if (decoded == null || decoded.getWidth() != width || decoded.getHeight() != height) {
                throw new GameException(source + ": " + format + " decoded to unexpected dimensions");
            }
            return fromBuffered(decoded, source);
        } finally {
            reader.dispose();
        }
    }

    private static Image fromBuffered(BufferedImage image, String source) {
        Image out = Image.create(image.getWidth(), image.getHeight(), source);
        byte[] target = out.dataUnsafe();
        try {
            for (int y = 0; y < image.getHeight(); y++) {
                int row = y * image.getWidth() * 4;
                for (int x = 0; x < image.getWidth(); x++) {
                    int argb = image.getRGB(x, y);
                    int p = row + x * 4;
                    target[p] = (byte) (argb >>> 16);
                    target[p + 1] = (byte) (argb >>> 8);
                    target[p + 2] = (byte) argb;
                    target[p + 3] = (byte) (argb >>> 24);
                }
            }
        } catch (RuntimeException e) {
            throw new GameException(source + ": corrupt image pixel data", e);
        }
        return out;
    }

    private static void encodeImageIo(Image image, OutputStream out, String format, float quality)
            throws IOException {
        boolean jpeg = "jpg".equals(format);
        boolean opaqueOnly = jpeg || "bmp".equals(format);
        BufferedImage buffered = new BufferedImage(image.width(), image.height(),
                opaqueOnly ? BufferedImage.TYPE_INT_RGB : BufferedImage.TYPE_INT_ARGB);
        byte[] pixels = image.dataUnsafe();
        for (int y = 0; y < image.height(); y++) {
            for (int x = 0; x < image.width(); x++) {
                int p = (y * image.width() + x) * 4;
                int r = pixels[p] & 255, g = pixels[p + 1] & 255;
                int b = pixels[p + 2] & 255, a = pixels[p + 3] & 255;
                if (opaqueOnly && a != 255) {
                    // JPEG/BMP have no usable alpha: composite over white.
                    r = (r * a + 255 * (255 - a)) / 255;
                    g = (g * a + 255 * (255 - a)) / 255;
                    b = (b * a + 255 * (255 - a)) / 255;
                }
                buffered.setRGB(x, y, (opaqueOnly ? 0xFF000000 : (a << 24)) | (r << 16) | (g << 8) | b);
            }
        }
        Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName(format);
        if (!writers.hasNext()) throw new GameException("image.save: no ImageIO writer for " + format);
        ImageWriter writer = writers.next();
        try (ImageOutputStream stream = ImageIO.createImageOutputStream(out)) {
            if (stream == null) throw new GameException("image.save: cannot open ImageIO output");
            ImageWriteParam param = writer.getDefaultWriteParam();
            if (jpeg) {
                param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                param.setCompressionQuality(quality);
            }
            writer.setOutput(stream);
            writer.write(null, new IIOImage(buffered, null, null), param);
            stream.flush();
        } finally {
            writer.dispose();
        }
    }

    // ------------------------------------------------------------------ shared helpers

    private static String formatOf(String extension) {
        if (extension == null) return null;
        String ext = extension.toLowerCase(Locale.ROOT);
        while (ext.startsWith(".")) ext = ext.substring(1);
        switch (ext) {
            case "png": return "png";
            case "jpg": case "jpeg": return "jpg";
            case "bmp": return "bmp";
            case "tga": return "tga";
            case "hdr": case "rgbe": return "hdr";
            default: return null;
        }
    }

    private static String sniff(byte[] magic, int length, String source) {
        if (length >= 8 && (magic[0] & 255) == 0x89 && magic[1] == 'P' && magic[2] == 'N' && magic[3] == 'G') {
            return "png";
        }
        if (length >= 3 && (magic[0] & 255) == 0xFF && (magic[1] & 255) == 0xD8 && (magic[2] & 255) == 0xFF) {
            return "jpg";
        }
        if (length >= 2 && magic[0] == 'B' && magic[1] == 'M') return "bmp";
        if (length >= 10 && magic[0] == '#' && magic[1] == '?' && magic[2] == 'R'
                && magic[3] == 'A' && magic[4] == 'D') return "hdr";
        if (length >= 18 && looksLikeTga(magic)) return "tga";
        throw new GameException(source + ": unrecognised image format");
    }

    private static boolean looksLikeTga(byte[] h) {
        int colorMap = h[1] & 255;
        int type = h[2] & 255;
        int width = u16(h, 12), height = u16(h, 14);
        int depth = h[16] & 255;
        return colorMap <= 1 && (type == 2 || type == 3 || type == 10 || type == 11)
                && width > 0 && height > 0 && (depth == 8 || depth == 16 || depth == 24 || depth == 32);
    }

    private static int peek(InputStream in, byte[] out, String source) {
        try {
            in.mark(out.length);
            int total = 0;
            while (total < out.length) {
                int n = in.read(out, total, out.length - total);
                if (n < 0) break;
                total += n;
            }
            in.reset();
            return total;
        } catch (IOException e) {
            throw new GameException(source + ": cannot read image header", e);
        }
    }

    /** Reads a stream into memory with the shared decoded-byte limit applied. */
    public static byte[] readAllBounded(InputStream in, String source) {
        if (in == null) throw new GameException(source + ": null image stream");
        long limit = maxInputBytes();
        ByteArrayOutputStream out = new ByteArrayOutputStream(8192);
        byte[] buffer = new byte[8192];
        long total = 0;
        try {
            int n;
            while ((n = in.read(buffer)) >= 0) {
                total += n;
                if (total > limit) {
                    throw new GameException(source + ": image file exceeds limit " + limit);
                }
                out.write(buffer, 0, n);
            }
        } catch (IOException e) {
            throw new GameException(source + ": cannot read image data", e);
        }
        return out.toByteArray();
    }

    private static int u16(byte[] data, int offset) {
        return (data[offset] & 255) | ((data[offset + 1] & 255) << 8);
    }

    private static float clamp01(float v) {
        return Float.isNaN(v) ? 0f : Math.max(0f, Math.min(1f, v));
    }

    // ------------------------------------------------------------------ TGA codec

    /** Minimal TGA reader/writer: uncompressed and run-length encoded true-colour/greyscale. */
    private static final class Tga {
        private static final int TOP_LEFT = 0x20;

        static Image decode(byte[] bytes, String source) {
            if (bytes.length < 18) throw new GameException(source + ": truncated TGA header");
            int idLength = bytes[0] & 255;
            int colorMapType = bytes[1] & 255;
            int type = bytes[2] & 255;
            int width = u16(bytes, 12), height = u16(bytes, 14);
            int depth = bytes[16] & 255;
            int descriptor = bytes[17] & 255;
            if (colorMapType != 0) {
                throw new GameException(source + ": TGA colour maps are NOT DONE");
            }
            if (width <= 0 || height <= 0) throw new GameException(source + ": invalid TGA dimensions " + width + "x" + height);
            if (width > TGA_MAX_DIMENSION || height > TGA_MAX_DIMENSION) {
                throw new GameException(source + ": TGA dimension exceeds 65535");
            }
            Image.checkSize(width, height, source);
            boolean rle = type == 10 || type == 11;
            if (!(type == 2 || type == 3 || type == 10 || type == 11)) {
                throw new GameException(source + ": unsupported TGA image type " + type);
            }
            if (depth != 8 && depth != 16 && depth != 24 && depth != 32) {
                throw new GameException(source + ": unsupported TGA pixel depth " + depth);
            }
            if ((type == 3 || type == 11) && depth != 8) {
                throw new GameException(source + ": greyscale TGA must use 8-bit pixels");
            }
            int bytesPerPixel = depth / 8;
            int offset = 18;
            if (idLength > bytes.length - offset) throw new GameException(source + ": truncated TGA image ID");
            offset += idLength;

            PixelBuffer pixels = new PixelBuffer(width * height, source);
            int x = 0, y = 0;
            boolean topLeft = (descriptor & TOP_LEFT) != 0;
            long maxConsumed = (long) width * height * bytesPerPixel * 2L + 4L;
            long start = offset;
            while (pixels.count < pixels.values.length) {
                if (offset >= bytes.length) throw new GameException(source + ": truncated TGA pixel data");
                if (offset - start > maxConsumed) throw new GameException(source + ": corrupt TGA RLE stream");
                int packet = bytes[offset++] & 255;
                int count;
                boolean repeat;
                if (rle) {
                    repeat = (packet & 0x80) != 0;
                    count = (packet & 0x7F) + 1;
                } else {
                    repeat = false;
                    count = 1;
                    offset--;
                }
                if ((long) pixels.count + count > pixels.values.length) {
                    throw new GameException(source + ": TGA packet overruns pixel buffer");
                }
                if (repeat) {
                    if (offset + bytesPerPixel > bytes.length) throw new GameException(source + ": truncated TGA RLE pixel");
                    int argb = readTgaPixel(bytes, offset, depth, type, descriptor, source);
                    offset += bytesPerPixel;
                    for (int i = 0; i < count; i++) {
                        int px = x, py = y;
                        int destX = topLeft ? px : px;
                        int destY = topLeft ? py : height - 1 - py;
                        pixels.values[destY * width + destX] = argb;
                        pixels.count++;
                        x++;
                        if (x == width) { x = 0; y++; }
                    }
                } else {
                    for (int i = 0; i < count; i++) {
                        if (offset + bytesPerPixel > bytes.length) throw new GameException(source + ": truncated TGA pixel data");
                        int argb = readTgaPixel(bytes, offset, depth, type, descriptor, source);
                        offset += bytesPerPixel;
                        int destY = topLeft ? y : height - 1 - y;
                        pixels.values[destY * width + x] = argb;
                        pixels.count++;
                        x++;
                        if (x == width) { x = 0; y++; }
                    }
                }
            }
            Image out = Image.create(width, height, source);
            byte[] target = out.dataUnsafe();
            for (int i = 0; i < pixels.values.length; i++) {
                int argb = (int) pixels.values[i];
                target[i * 4] = (byte) (argb >>> 16);
                target[i * 4 + 1] = (byte) (argb >>> 8);
                target[i * 4 + 2] = (byte) argb;
                target[i * 4 + 3] = (byte) (argb >>> 24);
            }
            return out;
        }

        private static int readTgaPixel(byte[] b, int p, int depth, int type, int descriptor, String source) {
            if (p < 0 || (long) p + depth / 8 > b.length) throw new GameException(source + ": truncated TGA pixel");
            int r, g, bl, a;
            if (type == 3 || type == 11 || depth == 8) {
                r = g = bl = b[p] & 255;
                a = 255;
            } else if (depth == 16) {
                int v = (b[p] & 255) | ((b[p + 1] & 255) << 8);
                r = ((v >> 10) & 31) * 255 / 31;
                g = ((v >> 5) & 31) * 255 / 31;
                bl = (v & 31) * 255 / 31;
                a = (descriptor & 0x0F) > 0 && ((v >>> 15) & 1) == 0 ? 0 : 255;
            } else {
                bl = b[p] & 255;
                g = b[p + 1] & 255;
                r = b[p + 2] & 255;
                a = depth == 32 ? b[p + 3] & 255 : 255;
            }
            return (a << 24) | (r << 16) | (g << 8) | bl;
        }

        static void encode(Image image, OutputStream out) throws IOException {
            int width = image.width(), height = image.height();
            if (width > TGA_MAX_DIMENSION || height > TGA_MAX_DIMENSION) {
                throw new GameException("image.saveTga: dimensions exceed TGA 16-bit header limit");
            }
            byte[] header = new byte[18];
            header[0] = 0;
            header[1] = 0;
            header[2] = 2;                 // uncompressed true colour
            header[12] = (byte) width;
            header[13] = (byte) (width >> 8);
            header[14] = (byte) height;
            header[15] = (byte) (height >> 8);
            header[16] = 32;
            header[17] = (byte) (TOP_LEFT | 8);
            out.write(header);
            byte[] pixels = image.dataUnsafe();
            byte[] row = new byte[width * 4];
            for (int y = 0; y < height; y++) {
                int base = y * width * 4;
                for (int x = 0; x < width; x++) {
                    int p = base + x * 4;
                    row[x * 4] = pixels[p + 2];      // TGA stores B,G,R,A.
                    row[x * 4 + 1] = pixels[p + 1];
                    row[x * 4 + 2] = pixels[p];
                    row[x * 4 + 3] = pixels[p + 3];
                }
                out.write(row);
            }
        }

        /** Fixed pixel holder that validates its size before allocation. */
        private static final class PixelBuffer {
            final int[] values;
            int count;

            PixelBuffer(int size, String source) {
                if (size < 0 || (long) size * 4L > maxInputBytes()) {
                    throw new GameException(source + ": TGA pixel count exceeds limit");
                }
                values = new int[size];
            }
        }
    }

    // ------------------------------------------------------------------ Radiance RGBE codec

    /** Minimal Radiance RGBE reader/writer (flat and new-style RLE scanlines). */
    private static final class Hdr {
        static Image decode(byte[] bytes, String source) {
            int pos = 0;
            StringBuilder first = new StringBuilder();
            while (pos < bytes.length && bytes[pos] != '\n') {
                if (first.length() > 4096) throw new GameException(source + ": HDR header line too long");
                first.append((char) (bytes[pos++] & 255));
            }
            if (pos >= bytes.length) throw new GameException(source + ": truncated HDR header");
            pos++;
            String signature = first.toString().trim();
            if (!signature.startsWith("#?RADIANCE") && !signature.startsWith("#?RGBE")) {
                throw new GameException(source + ": not a Radiance HDR file");
            }
            boolean formatFound = false;
            boolean blankSeen = false;
            String resolution = null;
            for (int line = 0; line < 64; line++) {
                StringBuilder sb = new StringBuilder();
                while (pos < bytes.length && bytes[pos] != '\n') {
                    if (sb.length() > 4096) throw new GameException(source + ": HDR header line too long");
                    char c = (char) (bytes[pos++] & 255);
                    if (c != '\r') sb.append(c);
                }
                if (pos >= bytes.length) throw new GameException(source + ": truncated HDR header");
                pos++;
                String text = sb.toString().trim();
                if (text.isEmpty()) { blankSeen = true; continue; }
                if (text.equalsIgnoreCase("FORMAT=32-bit_rle_rgbe")) formatFound = true;
                if (text.startsWith("-Y ") || text.startsWith("+Y ")
                        || text.startsWith("-X ") || text.startsWith("+X ")) resolution = text;
                // Radiance puts the resolution line after the blank separator.
                if (blankSeen && resolution != null) break;
            }
            if (!formatFound) throw new GameException(source + ": missing 32-bit_rle_rgbe format");
            if (resolution == null) throw new GameException(source + ": missing HDR resolution");
            String[] parts = resolution.trim().split("\\s+");
            if (parts.length != 4 || !parts[0].equals("-Y") || !parts[2].equals("+X")) {
                throw new GameException(source + ": unsupported HDR orientation '" + resolution
                        + "' (expected -Y height +X width)");
            }
            int height = parseHeaderInt(parts[1], source, "height");
            int width = parseHeaderInt(parts[3], source, "width");
            Image.checkSize(width, height, source);

            byte[][] channels = new byte[4][width];
            Image out = Image.create(width, height, source);
            byte[] target = out.dataUnsafe();
            for (int y = 0; y < height; y++) {
                if (width >= 8 && width < 32768) {
                    if (pos + 4 > bytes.length) throw new GameException(source + ": truncated HDR scanline " + y);
                    int a = bytes[pos] & 255, b = bytes[pos + 1] & 255;
                    int scanWidth = ((bytes[pos + 2] & 255) << 8) | (bytes[pos + 3] & 255);
                    if (a == 2 && b == 2 && scanWidth == width) {
                        pos += 4;
                        for (int c = 0; c < 4; c++) {
                            int x = 0;
                            while (x < width) {
                                if (pos >= bytes.length) throw new GameException(source + ": truncated HDR RLE data");
                                int code = bytes[pos++] & 255;
                                if (code > 128) {
                                    int count = code - 128;
                                    if (pos >= bytes.length || x + count > width) {
                                        throw new GameException(source + ": corrupt HDR RLE run");
                                    }
                                    int value = bytes[pos++] & 255;
                                    Arrays.fill(channels[c], x, x + count, (byte) value);
                                    x += count;
                                } else if (code >= 1) {
                                    int count = code;
                                    if (pos + count > bytes.length || x + count > width) {
                                        throw new GameException(source + ": corrupt HDR RLE literal");
                                    }
                                    System.arraycopy(bytes, pos, channels[c], x, count);
                                    pos += count;
                                    x += count;
                                } else {
                                    throw new GameException(source + ": invalid HDR RLE code " + code);
                                }
                            }
                        }
                    } else {
                        // Old-style flat scanline: the first four bytes were part of the pixels.
                        if (pos + (long) width * 4 > bytes.length) {
                            throw new GameException(source + ": truncated HDR scanline " + y);
                        }
                        for (int x = 0; x < width; x++) {
                            for (int c = 0; c < 4; c++) channels[c][x] = bytes[pos++];
                        }
                    }
                } else {
                    if (pos + (long) width * 4 > bytes.length) {
                        throw new GameException(source + ": truncated HDR scanline " + y);
                    }
                    for (int x = 0; x < width; x++) {
                        for (int c = 0; c < 4; c++) channels[c][x] = bytes[pos++];
                    }
                }
                for (int x = 0; x < width; x++) {
                    int r = channels[0][x] & 255, g = channels[1][x] & 255;
                    int b = channels[2][x] & 255, e = channels[3][x] & 255;
                    int p = (y * width + x) * 4;
                    if (e == 0) {
                        target[p] = target[p + 1] = target[p + 2] = 0;
                    } else {
                        double scale = Math.pow(2.0, e - 136.0);
                        target[p] = toByte(r * scale);
                        target[p + 1] = toByte(g * scale);
                        target[p + 2] = toByte(b * scale);
                    }
                    target[p + 3] = (byte) 255;
                }
            }
            return out;
        }

        static void encode(Image image, OutputStream out) throws IOException {
            StringBuilder header = new StringBuilder();
            header.append("#?RADIANCE\nFORMAT=32-bit_rle_rgbe\n\n");
            header.append("-Y ").append(image.height()).append(" +X ").append(image.width()).append('\n');
            out.write(header.toString().getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            byte[][] channels = new byte[4][image.width()];
            byte[] pixels = image.dataUnsafe();
            for (int y = 0; y < image.height(); y++) {
                for (int x = 0; x < image.width(); x++) {
                    int p = (y * image.width() + x) * 4;
                    double r = srgbToLinear((pixels[p] & 255) / 255.0);
                    double g = srgbToLinear((pixels[p + 1] & 255) / 255.0);
                    double b = srgbToLinear((pixels[p + 2] & 255) / 255.0);
                    double max = Math.max(r, Math.max(g, b));
                    if (max < 1e-32) {
                        channels[0][x] = channels[1][x] = channels[2][x] = channels[3][x] = 0;
                    } else {
                        int exponent = Math.getExponent(max) + 129;
                        double scale = 256.0 / Math.pow(2.0, exponent - 128);
                        channels[0][x] = (byte) clampRgbe(r * scale);
                        channels[1][x] = (byte) clampRgbe(g * scale);
                        channels[2][x] = (byte) clampRgbe(b * scale);
                        channels[3][x] = (byte) Math.min(255, exponent);
                    }
                }
                if (image.width() >= 8 && image.width() < 32768) {
                    out.write(new byte[]{2, 2, (byte) (image.width() >> 8), (byte) image.width()});
                    for (int c = 0; c < 4; c++) {
                        byte[] channel = channels[c];
                        for (int start = 0; start < channel.length; start += 128) {
                            int count = Math.min(128, channel.length - start);
                            out.write(count);
                            out.write(channel, start, count);
                        }
                    }
                } else {
                    for (int x = 0; x < image.width(); x++) {
                        out.write(channels[0][x] & 255);
                        out.write(channels[1][x] & 255);
                        out.write(channels[2][x] & 255);
                        out.write(channels[3][x] & 255);
                    }
                }
            }
        }

        private static int parseHeaderInt(String text, String source, String field) {
            try {
                int value = Integer.parseInt(text);
                if (value <= 0) throw new NumberFormatException();
                return value;
            } catch (NumberFormatException e) {
                throw new GameException(source + ": invalid HDR " + field + " '" + text + "'");
            }
        }

        private static double srgbToLinear(double v) {
            return v <= 0.04045 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4);
        }

        private static int clampRgbe(double value) {
            if (Double.isNaN(value)) return 0;
            return (int) Math.max(0, Math.min(255, Math.round(value)));
        }

        private static byte toByte(double linear) {
            double mapped = linear / (1.0 + linear); // simple Reinhard tonemap
            double srgb = mapped <= 0.0031308 ? mapped * 12.92
                    : 1.055 * Math.pow(mapped, 1.0 / 2.4) - 0.055;
            return (byte) Math.round(clamp01((float) srgb) * 255f);
        }
    }
}
