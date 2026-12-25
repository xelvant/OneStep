package onestep.io;

import onestep.assets.Font;
import onestep.core.GameException;
import onestep.internal.gpu.GlyphBaker;
import onestep.internal.gpu.SdfBaker;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.StringReader;
import java.io.Writer;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Font import/export helpers built on the existing stb_truetype {@link Font} and
 * {@link GlyphBaker}. All text files are decoded strictly, bounded by {@link IoLimits},
 * and every failure is reported as a {@link GameException} naming the offending file.
 */
public final class FontIO {
    /** One glyph rectangle, in the notation used by the BMFont text format. */
    public record Glyph(char id, int x, int y, int width, int height,
                        int xOffset, int yOffset, int xAdvance, int page) { }

    /** An immutable, parsed BMFont descriptor. Page names are always safe relative paths. */
    public record BmFont(String source, String face, int size, int lineHeight, int base,
                         int pageSizeW, int pageSizeH, String atlasPage,
                         List<Glyph> glyphs, Map<Integer, Integer> kernings) {
        public BmFont {
            glyphs = List.copyOf(glyphs);
            kernings = Map.copyOf(kernings);
        }

        public Glyph glyph(char c) {
            for (Glyph g : glyphs) if (g.id() == c) return g;
            return null;
        }

        public int kerning(char a, char b) {
            return kernings.getOrDefault(((int) a << 16) | b, 0);
        }
    }

    /** A CPU-side baked atlas. {@code rgba} is {@code width * height * 4} bytes, row-major. */
    public record BakedFont(String source, float size, int width, int height, byte[] rgba,
                            List<Glyph> glyphs, boolean sdf, float spread, String charset) {
        public BakedFont {
            if (width <= 0 || height <= 0 || rgba == null || rgba.length != (long) width * height * 4) {
                throw new GameException(source + ": invalid baked font atlas");
            }
            glyphs = List.copyOf(glyphs);
        }

        /** Convenience view for tools; does not copy the backing array. */
        public BufferedImage image() {
            BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
            for (int y = 0; y < height; y++) {
                int[] row = new int[width];
                int base = y * width * 4;
                for (int x = 0; x < width; x++) {
                    int i = base + x * 4;
                    int r = rgba[i] & 0xFF, g = rgba[i + 1] & 0xFF;
                    int b = rgba[i + 2] & 0xFF, a = rgba[i + 3] & 0xFF;
                    row[x] = (a << 24) | (r << 16) | (g << 8) | b;
                }
                img.setRGB(0, y, width, 1, row, 0, width);
            }
            return img;
        }
    }

    private FontIO() { }

    /** Loads a TTF/OTF through the existing stb_truetype-backed Font. */
    public static Font load(String path, float size) {
        validateFontSize(path, size);
        checkPathSyntax(path, path, true);
        Font f = new Font(path, size);
        if (!f.valid()) {
            f.close();
            throw fail(path, "not a valid TrueType/OpenType font (stb_truetype init failed)");
        }
        return f;
    }

    public static Font load(Path path, float size) {
        return load(path == null ? null : path.toString(), size);
    }

    /** An SDF font configured through the existing Font API (atlas is baked on demand). */
    public static Font loadSdf(String path, float size) {
        Font f = load(path, size);
        try {
            return f.sdf(true);
        } catch (RuntimeException e) {
            f.close();
            throw e;
        }
    }

    /** Bakes a signed-distance-field atlas. The result is CPU-side and headless-safe. */
    public static BakedFont bakeSdf(String path, float size, float spread) {
        return bake(path, size, defaultCharset(), true, spread);
    }

    public static BakedFont bakeSdf(String path, float size, float spread, Path outPng, Path outFnt) {
        BakedFont baked = bakeSdf(path, size, spread);
        writeBaked(baked, outPng, outFnt);
        return baked;
    }

    public static BakedFont bakeSdf(String path, float size, float spread, String outPng, String outFnt) {
        return bakeSdf(path, size, spread, toPath(outPng, "outPng"), toPath(outFnt, "outFnt"));
    }

    /** Bakes a plain bitmap atlas, writes the PNG and its BMFont descriptor. */
    public static BakedFont bakeBitmap(String path, float size, String charset, Path outPng, Path outFnt) {
        BakedFont baked = bake(path, size, charset, false, 0f);
        writeBaked(baked, outPng, outFnt);
        return baked;
    }

    public static BakedFont bakeBitmap(String path, float size, String charset, String outPng, String outFnt) {
        return bakeBitmap(path, size, charset, toPath(outPng, "outPng"), toPath(outFnt, "outFnt"));
    }

    /** Parses an Angelo CodeImaging / BMFont text descriptor. */
    public static BmFont importBmfont(String fntPath) {
        return parseBmFont(readText(fntPath), fntPath);
    }

    public static BmFont importBmfont(Path fntPath) {
        return importBmfont(fntPath == null ? null : fntPath.toString());
    }

    /** Reads a bounded BMFont stream from a loader callback. */
    public static BmFont importBmfont(InputStream in, String name) {
        return parseBmFont(readText(in, name), name);
    }

    /** Writes a BMFont text descriptor. */
    public static void exportBmfont(BmFont font, Path outFnt) {
        if (outFnt == null) throw fail("outFnt", "missing output path");
        if (font == null) throw fail(outFnt.toString(), "null font");
        String target = checkOutputPath(outFnt.toString(), "outFnt");
        Map<String, String> attrs = new LinkedHashMap<>();
        attrs.put("face", font.face());
        writeFnt(font, target, attrs, null);
    }

    public static void exportBmfont(BmFont font, String outFnt) {
        exportBmfont(font, toPath(outFnt, "outFnt"));
    }

    /** Writes both files for an in-memory bake; the PNG page name is derived from outPng. */
    public static void exportBmfont(BakedFont baked, Path outPng, Path outFnt) {
        if (outFnt == null || outPng == null) throw fail("outPng/outFnt", "missing output path");
        if (baked == null) throw fail(outFnt.toString(), "null baked font");
        writeBaked(baked, outPng, outFnt);
    }

    public static void exportBmfont(BakedFont baked, String outPng, String outFnt) {
        exportBmfont(baked, toPath(outPng, "outPng"), toPath(outFnt, "outFnt"));
    }

    /** Registers .fnt read/write with the central IO registry. */
    public static void registerIO() {
        IO.registerLoader("fnt", (in, name) -> importBmfont(in, name));
        IO.<BmFont>registerExporter("fnt", (font, out, name) -> {
            Map<String, String> attrs = new LinkedHashMap<>();
            attrs.put("face", font.face());
            writeFnt(font, name, attrs, new OutputStreamWriter(out, StandardCharsets.UTF_8));
        });
    }

    // ---------------------------------------------------------------- baking

    private static BakedFont bake(String path, float size, String charset, boolean sdf, float spread) {
        validateFontSize(path, size);
        String label = checkPathSyntax(path, path, true);
        if (sdf && (!Float.isFinite(spread) || spread <= 0f || spread > 128f)) {
            throw fail(label, "invalid SDF spread " + spread);
        }
        String chars = charset == null || charset.isEmpty() ? defaultCharset() : charset;
        if (chars.length() > IoLimits.maxElements) throw fail(label, "charset too large");

        Set<Character> unique = new LinkedHashSet<>();
        for (int i = 0; i < chars.length(); i++) {
            char c = chars.charAt(i);
            if (Character.isLowSurrogate(c) || Character.isHighSurrogate(c)) continue;
            unique.add(c);
        }
        if (unique.isEmpty()) throw fail(label, "empty charset");

        Font font = load(label, size);
        try {
            int pad = sdf ? Math.max(2, (int) Math.ceil(spread)) : 2;
            int cellW = 1, cellH = 1;
            List<GlyphBaker.Baked> bakedGlyphs = new ArrayList<>(unique.size());
            for (char c : unique) {
                GlyphBaker.Baked b = GlyphBaker.bake(font, c);
                if (b == null || b.width < 0 || b.height < 0
                        || (long) b.width * b.height * 4 > b.rgba.length) {
                    throw fail(label, "bad glyph bake for U+" + Integer.toHexString(c));
                }
                if (b.width > IoLimits.maxImageDimension || b.height > IoLimits.maxImageDimension) {
                    throw fail(label, "glyph " + b.width + "x" + b.height + " exceeds dimension limit");
                }
                bakedGlyphs.add(b);
                cellW = Math.max(cellW, b.width);
                cellH = Math.max(cellH, b.height);
            }
            cellW = addExact(label, cellW, 2 * pad);
            cellH = addExact(label, cellH, 2 * pad);
            int cols = Math.max(1, (int) Math.ceil(Math.sqrt(unique.size())));
            int rows = Math.max(1, (unique.size() + cols - 1) / cols);
            long atlasW = (long) cols * cellW, atlasH = (long) rows * cellH;
            if (atlasW > IoLimits.maxImageDimension || atlasH > IoLimits.maxImageDimension) {
                throw fail(label, "glyph atlas " + atlasW + "x" + atlasH + " exceeds dimension limit");
            }
            long bytes = atlasW * atlasH * 4L;
            if (bytes > IoLimits.maxDecodedBytes) throw fail(label, "glyph atlas too large: " + bytes + " bytes");

            int w = (int) atlasW, h = (int) atlasH;
            byte[] pixels = new byte[(int) bytes];
            List<Glyph> glyphs = new ArrayList<>(bakedGlyphs.size());
            int i = 0;
            for (char c : unique) {
                GlyphBaker.Baked b = bakedGlyphs.get(i);
                int gx = (i % cols) * cellW + pad;
                int gy = (i / cols) * cellH + pad;
                byte[] src = b.rgba;
                if (sdf && b.width > 0 && b.height > 0) {
                    byte[] mask = new byte[b.width * b.height];
                    for (int p = 0; p < mask.length; p++) mask[p] = src[p * 4 + 3];
                    src = SdfBaker.bake(mask, b.width, b.height, spread);
                }
                for (int row = 0; row < b.height; row++) {
                    System.arraycopy(src, row * b.width * 4, pixels, ((gy + row) * w + gx) * 4, b.width * 4);
                }
                glyphs.add(new Glyph(c, gx, gy, b.width, b.height,
                        Math.round(b.x0), Math.round(b.y0), Math.round(b.advance), 0));
                i++;
            }
            return new BakedFont(label, size, w, h, pixels, glyphs, sdf, sdf ? spread : 0f, chars);
        } finally {
            font.close();
        }
    }

    private static void writeBaked(BakedFont baked, Path outPng, Path outFnt) {
        if (outPng == null || outFnt == null) {
            throw fail(String.valueOf(outPng), "outPng and outFnt are required");
        }
        String page = checkOutputPath(outPng.toString(), "outPng");
        writePng(baked.rgba(), baked.width(), baked.height(), outPng);
        BmFont descriptor = new BmFont(page, safeFilename(page), Math.round(baked.size()),
                Math.round(baked.size() * 1.25f), Math.round(baked.size()),
                baked.width(), baked.height(), safeFilename(page), baked.glyphs(), Map.of());
        exportBmfont(descriptor, outFnt);
    }

    private static void writePng(byte[] rgba, int w, int h, Path out) {
        String label = checkOutputPath(out == null ? null : out.toString(), "outPng");
        IoLimits.checkDimension(w, h, label);
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        int[] row = new int[w];
        for (int y = 0; y < h; y++) {
            int base = y * w * 4;
            for (int x = 0; x < w; x++) {
                int i = base + x * 4;
                int a = rgba[i + 3] & 0xFF;
                row[x] = (a << 24) | ((rgba[i] & 0xFF) << 16)
                        | ((rgba[i + 1] & 0xFF) << 8) | (rgba[i + 2] & 0xFF);
            }
            img.setRGB(0, y, w, 1, row, 0, w);
        }
        try {
            if (!ImageIO.write(img, "png", out.toFile())) throw fail(label, "no PNG writer available");
        } catch (IOException e) {
            throw new GameException(label + ": cannot write PNG: " + e.getMessage(), e);
        }
    }

    // --------------------------------------------------------------- BMFont

    private static BmFont parseBmFont(String text, String file) {
        String label = checkPathSyntax(file, file, true);
        if (text == null || text.isEmpty()) throw fail(label, "empty BMFont file");

        String face = "";
        int size = 0, lineHeight = 0, base = 0, scaleW = 0, scaleH = 0, pages = 0;
        boolean seenInfo = false, seenCommon = false, seenChars = false;
        int expectedChars = -1, expectedPages = -1, expectedKernings = -1;
        Map<Integer, String> pageFiles = new HashMap<>();
        List<Glyph> glyphs = new ArrayList<>();
        Map<Integer, Integer> kernings = new HashMap<>();
        Set<Character> ids = new LinkedHashSet<>();
        int lineNo = 0;

        try (BufferedReader reader = new BufferedReader(new StringReader(text))) {
            String line;
            while ((line = reader.readLine()) != null) {
                lineNo++;
                if (lineNo > IoLimits.maxElements) throw fail(label, "too many BMFont lines");
                if (line.isBlank()) continue;
                List<String> tokens = tokenize(line, label, lineNo);
                if (tokens.isEmpty()) continue;
                String kind = tokens.get(0).toLowerCase(Locale.ROOT);
                Map<String, String> attrs = attributes(tokens, label, lineNo);
                switch (kind) {
                    case "info" -> {
                        if (seenInfo) throw fail(label + ":" + lineNo, "duplicate info record");
                        seenInfo = true;
                        face = attrs.getOrDefault("face", "");
                        size = intAttr(attrs, "size", 0, IoLimits.maxImageDimension, label, lineNo);
                    }
                    case "common" -> {
                        if (seenCommon) throw fail(label + ":" + lineNo, "duplicate common record");
                        seenCommon = true;
                        lineHeight = intAttr(attrs, "lineHeight", 0, IoLimits.maxImageDimension * 8, label, lineNo);
                        base = intAttr(attrs, "base", 0, IoLimits.maxImageDimension * 8, label, lineNo);
                        scaleW = intAttr(attrs, "scaleW", 1, IoLimits.maxImageDimension, label, lineNo);
                        scaleH = intAttr(attrs, "scaleH", 1, IoLimits.maxImageDimension, label, lineNo);
                        pages = intAttr(attrs, "pages", 1, IoLimits.maxElements, label, lineNo);
                        expectedPages = pages;
                    }
                    case "page" -> {
                        requireCommon(label, lineNo, seenCommon);
                        int id = intAttr(attrs, "id", 0, pages - 1, label, lineNo);
                        String raw = attrs.get("file");
                        if (raw == null || raw.isBlank()) throw fail(label + ":" + lineNo, "page without file");
                        String safe = embeddedPath(raw, label, lineNo);
                        if (pageFiles.putIfAbsent(id, safe) != null) {
                            throw fail(label + ":" + lineNo, "duplicate page id " + id);
                        }
                    }
                    case "chars" -> {
                        if (seenChars) throw fail(label + ":" + lineNo, "duplicate chars record");
                        seenChars = true;
                        expectedChars = intAttr(attrs, "count", 0, IoLimits.maxElements, label, lineNo);
                    }
                    case "char" -> {
                        requireCommon(label, lineNo, seenCommon);
                        int id = intAttr(attrs, "id", 0, 0xFFFF, label, lineNo);
                        int x = intAttr(attrs, "x", 0, scaleW, label, lineNo);
                        int y = intAttr(attrs, "y", 0, scaleH, label, lineNo);
                        int width = intAttr(attrs, "width", 0, scaleW, label, lineNo);
                        int height = intAttr(attrs, "height", 0, scaleH, label, lineNo);
                        if ((long) x + width > scaleW || (long) y + height > scaleH) {
                            throw fail(label + ":" + lineNo, "glyph rect outside atlas page");
                        }
                        int xoff = signedAttr(attrs, "xoffset", label, lineNo);
                        int yoff = signedAttr(attrs, "yoffset", label, lineNo);
                        int adv = intAttr(attrs, "xadvance", 0, IoLimits.maxImageDimension * 8, label, lineNo);
                        int page = intAttr(attrs, "page", 0, Math.max(0, pages - 1), label, lineNo);
                        intAttr(attrs, "chnl", 0, 15, label, lineNo);
                        char c = (char) id;
                        if (!ids.add(c)) throw fail(label + ":" + lineNo, "duplicate glyph id " + id);
                        if (glyphs.size() >= IoLimits.maxElements) throw fail(label, "too many glyphs");
                        glyphs.add(new Glyph(c, x, y, width, height, xoff, yoff, adv, page));
                    }
                    case "kernings" -> expectedKernings = intAttr(attrs, "count", 0,
                            IoLimits.maxElements, label, lineNo);
                    case "kerning" -> {
                        int first = intAttr(attrs, "first", 0, 0xFFFF, label, lineNo);
                        int second = intAttr(attrs, "second", 0, 0xFFFF, label, lineNo);
                        int amount = signedAttr(attrs, "amount", label, lineNo);
                        kernings.put(((int) first << 16) | second, amount);
                    }
                    default -> throw fail(label + ":" + lineNo, "unknown BMFont record '" + kind + "'");
                }
            }
        } catch (IOException e) {
            throw new GameException(label + ": cannot read BMFont: " + e.getMessage(), e);
        }

        if (!seenInfo || !seenCommon || !seenChars) {
            throw fail(label, "incomplete BMFont (info/common/chars required)");
        }
        if (expectedChars < 0 || glyphs.size() != expectedChars) {
            throw fail(label, "glyph count " + glyphs.size() + " does not match declared " + expectedChars);
        }
        if (pageFiles.size() != expectedPages && expectedPages > 0) {
            throw fail(label, "page count " + pageFiles.size() + " does not match declared " + expectedPages);
        }
        if (expectedKernings >= 0 && kernings.size() != expectedKernings) {
            throw fail(label, "kerning count " + kernings.size() + " does not match declared " + expectedKernings);
        }
        String atlas = pageFiles.get(0);
        if (atlas == null) throw fail(label, "missing page 0");
        return new BmFont(label, face, size, lineHeight, base, scaleW, scaleH,
                atlas, glyphs, kernings);
    }

    private static void requireCommon(String file, int line, boolean seen) {
        if (!seen) throw fail(file + ":" + line, "record before common");
    }

    private static List<String> tokenize(String line, String file, int lineNo) {
        List<String> out = new ArrayList<>(16);
        int i = 0, n = line.length();
        while (i < n) {
            while (i < n && isSpace(line.charAt(i))) i++;
            if (i >= n) break;
            if (out.size() >= 64) throw fail(file + ":" + lineNo, "too many BMFont attributes");
            StringBuilder token = new StringBuilder(Math.min(128, n - i));
            if (line.charAt(i) == '"') {
                i++;
                boolean closed = false;
                while (i < n) {
                    char c = line.charAt(i++);
                    if (c == '"') { closed = true; break; }
                    if (c == '\\') {
                        if (i >= n) throw fail(file + ":" + lineNo, "dangling escape in quoted value");
                        char e = line.charAt(i++);
                        token.append(switch (e) {
                            case '"' -> '"';
                            case '\\' -> '\\';
                            case 'n' -> '\n';
                            case 't' -> '\t';
                            default -> throw fail(file + ":" + lineNo, "invalid escape \\" + e);
                        });
                    } else {
                        if (c < 0x20 || c == 0x7F) throw fail(file + ":" + lineNo, "control character in quoted value");
                        token.append(c);
                    }
                }
                if (!closed) throw fail(file + ":" + lineNo, "unterminated quoted value");
            } else {
                // BMFont writes key="value" as one token: quotes may occur mid-token.
                while (i < n && !isSpace(line.charAt(i))) {
                    char c = line.charAt(i++);
                    if (c < 0x20 || c == 0x7F) {
                        throw fail(file + ":" + lineNo, "invalid character in BMFont token");
                    }
                    if (c != '"') {
                        token.append(c);
                        continue;
                    }
                    token.append(c);
                    boolean closed = false;
                    while (i < n) {
                        char q = line.charAt(i++);
                        if (q == '\\') {
                            if (i >= n) throw fail(file + ":" + lineNo, "dangling escape in BMFont value");
                            char e = line.charAt(i++);
                            if (e != '"' && e != '\\' && e != 'n' && e != 't') {
                                throw fail(file + ":" + lineNo, "invalid escape in BMFont value");
                            }
                            token.append('\\').append(e);
                        } else {
                            if (q < 0x20 || q == 0x7F) {
                                throw fail(file + ":" + lineNo, "control character in BMFont value");
                            }
                            token.append(q);
                            if (q == '"') { closed = true; break; }
                        }
                    }
                    if (!closed) throw fail(file + ":" + lineNo, "unterminated quoted value");
                }
            }
            out.add(token.toString());
        }
        return out;
    }

    private static Map<String, String> attributes(List<String> tokens, String file, int lineNo) {
        Map<String, String> attrs = new LinkedHashMap<>();
        for (int i = 1; i < tokens.size(); i++) {
            String token = tokens.get(i);
            int eq = token.indexOf('=');
            if (eq <= 0) throw fail(file + ":" + lineNo, "malformed attribute '" + token + "'");
            String key = token.substring(0, eq);
            String value = unquote(token.substring(eq + 1), file, lineNo);
            if (attrs.putIfAbsent(key, value) != null) {
                throw fail(file + ":" + lineNo, "duplicate attribute '" + key + "'");
            }
        }
        return attrs;
    }

    private static String unquote(String raw, String file, int lineNo) {
        if (raw.length() >= 2 && raw.charAt(0) == '"' && raw.charAt(raw.length() - 1) == '"') {
            StringBuilder value = new StringBuilder(raw.length() - 2);
            for (int i = 1; i < raw.length() - 1; i++) {
                char c = raw.charAt(i);
                if (c == '\\') {
                    if (++i >= raw.length() - 1) throw fail(file + ":" + lineNo, "dangling escape in value");
                    char e = raw.charAt(i);
                    value.append(switch (e) {
                        case '"' -> '"';
                        case '\\' -> '\\';
                        case 'n' -> '\n';
                        case 't' -> '\t';
                        default -> throw fail(file + ":" + lineNo, "invalid escape in value");
                    });
                } else {
                    if (c < 0x20 || c == 0x7F) throw fail(file + ":" + lineNo, "control character in value");
                    value.append(c);
                }
            }
            return value.toString();
        }
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '"' || c < 0x20 || c == 0x7F) {
                throw fail(file + ":" + lineNo, "invalid unquoted value '" + raw + "'");
            }
        }
        return raw;
    }

    private static int intAttr(Map<String, String> attrs, String key, int min, int max,
                               String file, int lineNo) {
        String raw = attrs.get(key);
        if (raw == null) throw fail(file + ":" + lineNo, "missing attribute '" + key + "'");
        long value;
        try {
            value = Long.parseLong(raw.trim());
        } catch (NumberFormatException e) {
            throw fail(file + ":" + lineNo, "invalid integer for '" + key + "': " + raw);
        }
        if (value < min || value > max) {
            throw fail(file + ":" + lineNo, "attribute '" + key + "' out of range: " + raw);
        }
        return (int) value;
    }

    private static int signedAttr(Map<String, String> attrs, String key, String file, int lineNo) {
        String raw = attrs.get(key);
        if (raw == null) throw fail(file + ":" + lineNo, "missing attribute '" + key + "'");
        long value;
        try {
            value = Long.parseLong(raw.trim());
        } catch (NumberFormatException e) {
            throw fail(file + ":" + lineNo, "invalid integer for '" + key + "': " + raw);
        }
        if (value < -IoLimits.maxImageDimension * 8L || value > IoLimits.maxImageDimension * 8L) {
            throw fail(file + ":" + lineNo, "attribute '" + key + "' out of range: " + raw);
        }
        return (int) value;
    }

    private static void writeFnt(BmFont font, String target, Map<String, String> options, Writer supplied) {
        String label = checkOutputPath(target, "outFnt");
        Writer w = supplied;
        boolean close = false;
        try {
            if (w == null) {
                w = new OutputStreamWriter(Files.newOutputStream(Path.of(label)), StandardCharsets.UTF_8);
                close = true;
            }
            String face = quote(escape(font.face() == null ? "" : font.face()), label);
            String page = quote(escape(font.atlasPage() == null ? "" : font.atlasPage()), label);
            w.write("info face=" + face + " size=" + Math.max(1, font.size())
                    + " bold=0 italic=0 charset=\"\" unicode=1 stretchH=100 smooth=1 aa=1 padding=0,0,0,0 spacing=1,1\n");
            w.write("common lineHeight=" + font.lineHeight() + " base=" + font.base()
                    + " scaleW=" + font.pageSizeW() + " scaleH=" + font.pageSizeH()
                    + " pages=1 packed=0\n");
            w.write("page id=0 file=" + page + "\n");
            w.write("chars count=" + font.glyphs().size() + "\n");
            for (Glyph g : font.glyphs()) {
                w.write("char id=" + (int) g.id() + " x=" + g.x() + " y=" + g.y()
                        + " width=" + g.width() + " height=" + g.height()
                        + " xoffset=" + g.xOffset() + " yoffset=" + g.yOffset()
                        + " xadvance=" + g.xAdvance() + " page=" + g.page() + " chnl=0\n");
            }
            w.write("kernings count=" + font.kernings().size() + "\n");
            for (Map.Entry<Integer, Integer> e : font.kernings().entrySet()) {
                w.write("kerning first=" + (e.getKey() >>> 16) + " second=" + (e.getKey() & 0xFFFF)
                        + " amount=" + e.getValue() + "\n");
            }
            w.flush();
        } catch (IOException e) {
            throw new GameException(label + ": cannot write BMFont: " + e.getMessage(), e);
        } finally {
            if (close) try { w.close(); } catch (IOException ignored) { }
        }
    }

    // ----------------------------------------------------------------- utils

    private static String defaultCharset() {
        StringBuilder sb = new StringBuilder(224);
        for (int c = 32; c <= 126; c++) sb.append((char) c);
        for (int c = 160; c <= 255; c++) sb.append((char) c);
        return sb.toString();
    }

    private static void validateFontSize(String file, float size) {
        if (!Float.isFinite(size) || size <= 0f || size > IoLimits.maxImageDimension) {
            throw fail(String.valueOf(file), "invalid font size " + size);
        }
    }

    private static int addExact(String file, int a, int b) {
        long sum = (long) a + b;
        if (sum > IoLimits.maxImageDimension) throw fail(file, "dimension " + sum + " exceeds limit");
        return (int) sum;
    }

    private static String embeddedPath(String raw, String file, int line) {
        String safe = checkPathSyntax(raw, file + ":" + line, false);
        // IoPaths rejects traversal, absolute paths, drive letters and URL-like names.
        return IoPaths.safeRelative(safe, file + ":" + line);
    }

    /** Allows local files (including absolute temp paths) but rejects URLs and traversal segments. */
    static String checkPathSyntax(String raw, String label, boolean allowAbsolute) {
        if (raw == null || raw.isBlank()) throw fail(label, "empty path");
        if (raw.length() > IoLimits.maxStringBytes) throw fail(label, "path too long");
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == 0 || c < 0x20 || c == 0x7F) throw fail(label, "control character in path: " + raw);
        }
        String value = raw.replace('\\', '/');
        String lower = value.toLowerCase(Locale.ROOT);
        if (lower.startsWith("http:") || lower.startsWith("https:") || lower.startsWith("file:")
                || lower.startsWith("jar:") || lower.startsWith("data:") || lower.contains("://")) {
            throw fail(label, "URL path rejected: " + raw);
        }
        if (!allowAbsolute) {
            if (value.startsWith("/")) throw fail(label, "absolute path rejected: " + raw);
            if (value.length() >= 3 && Character.isLetter(value.charAt(0)) && value.charAt(1) == ':') {
                throw fail(label, "absolute path rejected: " + raw);
            }
            return IoPaths.safeRelative(value, label);
        }
        for (String part : value.split("/")) {
            if (part.equals("..")) throw fail(label, "path traversal rejected: " + raw);
        }
        return value;
    }

    static String checkOutputPath(String raw, String what) {
        if (raw == null || raw.isBlank()) throw fail(what, "missing output path");
        return checkPathSyntax(raw, what, true);
    }

    static Path toPath(String raw, String what) {
        if (raw == null || raw.isBlank()) throw fail(what, "missing path");
        checkOutputPath(raw, what);
        try {
            return Path.of(raw);
        } catch (RuntimeException e) {
            throw new GameException(what + ": invalid path '" + raw + "'", e);
        }
    }

    static String readText(String path) {
        if (path == null || path.isBlank()) throw fail("path", "empty input path");
        checkPathSyntax(path, path, true);
        Path file = Path.of(path);
        if (Files.isRegularFile(file)) {
            try {
                long size = Files.size(file);
                if (size > IoLimits.maxStringBytes) throw fail(path, "text file too large: " + size);
                return decodeUtf8(Files.readAllBytes(file), path);
            } catch (IOException e) {
                throw new GameException(path + ": cannot read file: " + e.getMessage(), e);
            }
        }
        try (InputStream in = FontIO.class.getClassLoader().getResourceAsStream(path.replace('\\', '/'))) {
            if (in == null) throw fail(path, "file not found");
            return decodeUtf8(readBounded(in, path), path);
        } catch (IOException e) {
            throw new GameException(path + ": cannot read resource: " + e.getMessage(), e);
        }
    }

    static String readText(InputStream in, String name) {
        if (in == null) throw fail(String.valueOf(name), "null input stream");
        try {
            return decodeUtf8(readBounded(in, String.valueOf(name)), String.valueOf(name));
        } catch (IOException e) {
            throw new GameException(name + ": cannot read stream: " + e.getMessage(), e);
        }
    }

    private static byte[] readBounded(InputStream in, String label) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(8192);
        byte[] buf = new byte[8192];
        int total = 0;
        int n;
        while ((n = in.read(buf)) > 0) {
            total += n;
            if (total > IoLimits.maxStringBytes) throw fail(label, "text exceeds limit " + IoLimits.maxStringBytes);
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    static String decodeUtf8(byte[] bytes, String label) {
        if (bytes.length > IoLimits.maxStringBytes) throw fail(label, "text exceeds limit " + IoLimits.maxStringBytes);
        CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        try {
            CharBuffer chars = decoder.decode(ByteBuffer.wrap(bytes));
            String text = chars.toString();
            return text.startsWith("\uFEFF") ? text.substring(1) : text;
        } catch (CharacterCodingException e) {
            throw new GameException(label + ": invalid UTF-8 text", e);
        }
    }

    static String escape(String value) {
        StringBuilder sb = new StringBuilder(value.length() + 8);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '\\' || c == '"') sb.append('\\').append(c);
            else if (c < 0x20 || c == 0x7F) sb.append(' ');
            else sb.append(c);
        }
        return sb.toString();
    }

    private static String quote(String value, String label) {
        if (value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0) {
            throw fail(label, "newline in BMFont attribute");
        }
        return "\"" + value + "\"";
    }

    private static String safeFilename(String path) {
        String clean = path.replace('\\', '/');
        int slash = clean.lastIndexOf('/');
        return slash >= 0 ? clean.substring(slash + 1) : clean;
    }

    private static boolean isSpace(char c) {
        return c == ' ' || c == '\t' || c == '\r' || c == '\n';
    }

    static GameException fail(String file, String problem) {
        return new GameException((file == null || file.isBlank() ? "font" : file) + ": " + problem);
    }
}
