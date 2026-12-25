package onestep.io;

import onestep.assets.Texture;
import onestep.assets.TextureRegion;
import onestep.core.GameException;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Importers for Aseprite JSON, TexturePacker JSON and libGDX {@code .atlas} sprite sheets,
 * plus a JSON/PNG sheet exporter. Purely descriptor based: image decoding is delegated to
 * the existing texture pipeline, and all parsed geometry is range checked.
 */
public final class SpriteIO {
    /** One sprite rectangle. {@code region} is null for descriptor-only imports. */
    public record Sprite(String name, int x, int y, int width, int height,
                         int offsetX, int offsetY, int sourceWidth, int sourceHeight,
                         boolean rotated, String image, TextureRegion region) {
        public Sprite {
            if (image == null) image = "";
        }

        /** Wraps a rect of an existing texture; no per-frame allocations are performed. */
        public static Sprite of(String name, TextureRegion r) {
            if (r == null || r.texture == null) throw fail(String.valueOf(name), "null texture region");
            int tw = r.texture.width(), th = r.texture.height();
            IoLimits.checkDimension(tw, th, String.valueOf(name));
            int x = Math.round(r.u0 * tw), y = Math.round(r.v0 * th);
            int w = Math.round((r.u1 - r.u0) * tw), h = Math.round((r.v1 - r.v0) * th);
            if (w <= 0 || h <= 0 || x < 0 || y < 0 || (long) x + w > tw || (long) y + h > th) {
                throw fail(String.valueOf(name), "texture region outside source image");
            }
            return new Sprite(name, x, y, w, h, 0, 0, tw, th, false, r.texture.path(), r);
        }

        public Sprite withRegion(TextureRegion r) {
            return new Sprite(name, x, y, width, height, offsetX, offsetY,
                    sourceWidth, sourceHeight, rotated, image, r);
        }
    }

    /** A named sequence of sprite indices and their durations. */
    public record Animation(String name, List<Frame> frames, boolean loop) {
        public record Frame(int spriteIndex, int durationMs) { }

        public Animation {
            if (frames == null || frames.isEmpty()) throw fail(String.valueOf(name), "empty animation");
            frames = List.copyOf(frames);
        }
    }

    /** Result of any sheet import. Image dimensions describe the referenced atlas page. */
    public record SpriteSet(String image, int imageWidth, int imageHeight,
                            List<Sprite> sprites, List<Animation> animations) {
        public SpriteSet {
            sprites = List.copyOf(sprites);
            animations = List.copyOf(animations);
        }

        public Sprite find(String name) {
            for (Sprite s : sprites) if (s.name().equals(name)) return s;
            return null;
        }
    }

    private SpriteIO() { }

    // ------------------------------------------------------------------ API

    /** Aseprite JSON export, or a clear NOT DONE error for the raw binary .ase format. */
    public static SpriteSet importAseprite(String path) {
        if (path == null || path.isBlank()) throw fail("path", "empty input path");
        String ext = IoPaths.extension(path);
        if (ext.equals("ase") || ext.equals("aseprite")) {
            throw new GameException(path + ": raw Aseprite .ase binary import NOT DONE; export Aseprite JSON first");
        }
        String text = FontIO.readText(path);
        return parseAtlasJson(text, path, true);
    }

    public static SpriteSet importAseprite(Path path) {
        return importAseprite(path == null ? null : path.toString());
    }

    /** TexturePacker JSON (array or hash frame layout). */
    public static SpriteSet importTexturePacker(String path) {
        return parseAtlasJson(FontIO.readText(path), path, false);
    }

    public static SpriteSet importTexturePacker(Path path) {
        return importTexturePacker(path == null ? null : path.toString());
    }

    /** libGDX text atlas ({@code .atlas}) with real frame rectangles and metadata. */
    public static SpriteSet importLibGdx(String path) {
        String text = FontIO.readText(path);
        return parseLibGdxText(text, FontIO.checkPathSyntax(path, path, true));
    }

    static SpriteSet parseLibGdxText(String text, String label) {
        List<String> lines = splitLines(text, label);
        List<Sprite> sprites = new ArrayList<>();
        List<Animation> animations = List.of();
        String page = null;
        int pageW = 0, pageH = 0;
        String name = null;
        boolean rotated = false;
        int x = -1, y = -1, w = -1, h = -1, origW = -1, origH = -1, offX = 0, offY = 0;

        for (int lineNo = 0; lineNo < lines.size(); lineNo++) {
            String raw = lines.get(lineNo);
            String trimmed = raw.trim();
            if (trimmed.isEmpty()) continue;
            boolean indented = !raw.isEmpty() && (raw.charAt(0) == ' ' || raw.charAt(0) == '\t');
            if (indented) {
                if (name == null) throw fail(label + ":" + (lineNo + 1), "property without sprite");
                int colon = trimmed.indexOf(':');
                if (colon <= 0) throw fail(label + ":" + (lineNo + 1), "malformed atlas property");
                String key = trimmed.substring(0, colon).trim().toLowerCase(Locale.ROOT);
                String value = trimmed.substring(colon + 1).trim();
                switch (key) {
                    case "rotate" -> rotated = parseBool(value, label, lineNo + 1);
                    case "xy" -> {
                        int[] pair = pair(value, label, lineNo + 1);
                        x = pair[0];
                        y = pair[1];
                    }
                    case "size" -> {
                        int[] pair = pair(value, label, lineNo + 1);
                        w = pair[0];
                        h = pair[1];
                    }
                    case "orig" -> {
                        int[] pair = pair(value, label, lineNo + 1);
                        origW = pair[0];
                        origH = pair[1];
                    }
                    case "offset" -> {
                        int[] pair = pair(value, label, lineNo + 1);
                        offX = pair[0];
                        offY = pair[1];
                    }
                    case "index", "split", "pad" -> { /* metadata not needed for rectangles */ }
                    default -> { /* forward-compatible: ignore unknown properties */ }
                }
                continue;
            }
            if (trimmed.indexOf(':') >= 0 && isPageProperty(trimmed)) {
                int colon = trimmed.indexOf(':');
                String key = trimmed.substring(0, colon).trim().toLowerCase(Locale.ROOT);
                if (key.equals("size")) {
                    int[] pair = pair(trimmed.substring(colon + 1), label, lineNo + 1);
                    pageW = pair[0];
                    pageH = pair[1];
                    IoLimits.checkDimension(pageW, pageH, label);
                }
                continue;
            }
            // A finished entry precedes either a new sprite name or a new page header.
            if (name != null) {
                sprites.add(finishLibGdxSprite(label, page, name, x, y, w, h, origW, origH,
                        offX, offY, rotated, pageW, pageH));
                name = null;
                rotated = false;
                x = y = w = h = origW = origH = -1;
                offX = 0;
                offY = 0;
            }
            if (page == null) {
                page = embeddedPath(trimmed, label);
            } else if (looksLikeImage(trimmed) && nextNonBlankIsSize(lines, lineNo + 1)) {
                page = embeddedPath(trimmed, label);
            } else {
                if (trimmed.indexOf(':') >= 0) {
                    throw fail(label + ":" + (lineNo + 1), "unexpected atlas line '" + trimmed + "'");
                }
                name = trimmed;
            }
        }
        if (name != null) {
            sprites.add(finishLibGdxSprite(label, page, name, x, y, w, h, origW, origH,
                    offX, offY, rotated, pageW, pageH));
        }
        if (sprites.isEmpty()) throw fail(label, "no sprite frames in libGDX atlas");
        if (page == null || pageW <= 0 || pageH <= 0) throw fail(label, "missing atlas page/size");
        return new SpriteSet(page, pageW, pageH, sprites, animations);
    }

    public static SpriteSet importLibGdx(Path path) {
        return importLibGdx(path == null ? null : path.toString());
    }

    /** Packs the supplied sprites into a PNG sheet and a TexturePacker-style JSON descriptor. */
    public static void exportSheet(Collection<? extends Sprite> sprites, Path png, Path json) {
        String pngLabel = FontIO.checkOutputPath(png == null ? null : png.toString(), "png");
        String jsonLabel = FontIO.checkOutputPath(json == null ? null : json.toString(), "json");
        if (sprites == null || sprites.isEmpty()) throw fail(pngLabel, "no sprites to export");
        if (sprites.size() > IoLimits.maxElements) throw fail(pngLabel, "too many sprites");

        List<Sprite> list = new ArrayList<>(sprites);
        Set<String> names = new HashSet<>();
        int cellW = 1, cellH = 1;
        for (Sprite s : list) {
            if (s == null || s.name() == null || s.name().isBlank()) throw fail(pngLabel, "unnamed sprite");
            if (!names.add(s.name())) throw fail(pngLabel, "duplicate sprite name '" + s.name() + "'");
            IoLimits.checkDimension(s.width(), s.height(), pngLabel);
            if (s.region() == null || s.region().texture == null) {
                throw fail(pngLabel, "sprite '" + s.name() + "' has no texture region");
            }
            Texture tex = s.region().texture;
            int tw = tex.width(), th = tex.height();
            IoLimits.checkDimension(tw, th, pngLabel);
            if (s.x() < 0 || s.y() < 0 || (long) s.x() + s.width() > tw
                    || (long) s.y() + s.height() > th) {
                throw fail(pngLabel, "sprite '" + s.name() + "' outside source texture");
            }
            cellW = Math.max(cellW, s.width());
            cellH = Math.max(cellH, s.height());
        }
        int cols = Math.max(1, (int) Math.ceil(Math.sqrt(list.size())));
        int rows = Math.max(1, (list.size() + cols - 1) / cols);
        long sheetW = (long) cols * cellW, sheetH = (long) rows * cellH;
        if (sheetW > IoLimits.maxImageDimension || sheetH > IoLimits.maxImageDimension) {
            throw fail(pngLabel, "sheet " + sheetW + "x" + sheetH + " exceeds dimension limit");
        }
        long bytes = sheetW * sheetH * 4L;
        if (bytes > IoLimits.maxDecodedBytes) throw fail(pngLabel, "sheet too large: " + bytes + " bytes");
        int sw = (int) sheetW, sh = (int) sheetH;
        byte[] pixels = new byte[(int) bytes];
        int[] placedX = new int[list.size()], placedY = new int[list.size()];

        for (int i = 0; i < list.size(); i++) {
            Sprite s = list.get(i);
            Texture tex = s.region().texture;
            ByteBuffer src = tex.pixels();
            if (src == null || (long) src.remaining() < (long) tex.width() * tex.height() * 4L) {
                throw fail(pngLabel, "missing pixels for sprite '" + s.name() + "'");
            }
            ByteBuffer cursor = src.duplicate();
            int dx = (i % cols) * cellW, dy = (i / cols) * cellH;
            placedX[i] = dx;
            placedY[i] = dy;
            int rowBytes = s.width() * 4;
            for (int row = 0; row < s.height(); row++) {
                int from = ((s.y() + row) * tex.width() + s.x()) * 4;
                int to = ((dy + row) * sw + dx) * 4;
                cursor.limit(from + rowBytes).position(from);
                cursor.get(pixels, to, rowBytes);
            }
        }
        writePng(pixels, sw, sh, png);
        String descriptor = sheetJson(list, placedX, placedY, sw, sh,
                png.getFileName() == null ? "sheet.png" : png.getFileName().toString());
        writeText(descriptor, json, jsonLabel);
    }

    public static void exportSheet(Collection<? extends Sprite> sprites, String png, String json) {
        exportSheet(sprites, FontIO.toPath(png, "png"), FontIO.toPath(json, "json"));
    }

    public static void exportSheet(SpriteSet set, Path png, Path json) {
        if (set == null) throw fail(String.valueOf(png), "null sprite set");
        exportSheet(set.sprites(), png, json);
    }

    public static void exportSheet(SpriteSet set, String png, String json) {
        exportSheet(set, FontIO.toPath(png, "png"), FontIO.toPath(json, "json"));
    }

    /** GIF encoding is intentionally not implemented; no third-party encoder is bundled. */
    public static void exportGif(Animation animation, Path path) {
        String label = path == null ? "path" : path.toString();
        if (animation == null) throw fail(label, "null animation");
        throw new GameException(label + ": GIF export NOT DONE (no GIF encoder available)");
    }

    public static void exportGif(Animation animation, String path) {
        exportGif(animation, FontIO.toPath(path, "path"));
    }

    /** Registers the descriptor-based sheet formats with the central IO registry. */
    public static void registerIO() {
        IO.registerLoader("ase", (in, name) -> {
            throw new GameException(name + ": raw Aseprite .ase binary import NOT DONE; export Aseprite JSON first");
        });
        IO.registerLoader("aseprite", (in, name) -> {
            throw new GameException(name + ": raw Aseprite .ase binary import NOT DONE; export Aseprite JSON first");
        });
        IO.registerLoader("tps", (in, name) -> parseAtlasJson(FontIO.readText(in, name), name, false));
        IO.registerLoader("atlas", (in, name) -> parseLibGdxText(FontIO.readText(in, name), name));
        IO.<SpriteSet>registerExporter("sheetjson", (set, out, name) -> {
            Layout layout = layout(set.sprites(), String.valueOf(name));
            String json = sheetJson(set.sprites(), layout.x(), layout.y(),
                    layout.width(), layout.height(), "sheet.png");
            try {
                out.write(json.getBytes(StandardCharsets.UTF_8));
                out.flush();
            } catch (IOException e) {
                throw new GameException(name + ": cannot write sprite JSON: " + e.getMessage(), e);
            }
        });
    }

    private record Layout(int width, int height, int[] x, int[] y) { }

    private static Layout layout(List<Sprite> sprites, String label) {
        if (sprites.isEmpty() || sprites.size() > IoLimits.maxElements) {
            throw fail(label, "invalid sprite count " + sprites.size());
        }
        int cellW = 1, cellH = 1;
        for (Sprite s : sprites) {
            if (s == null) throw fail(label, "null sprite");
            IoLimits.checkDimension(s.width(), s.height(), label);
            cellW = Math.max(cellW, s.width());
            cellH = Math.max(cellH, s.height());
        }
        int cols = Math.max(1, (int) Math.ceil(Math.sqrt(sprites.size())));
        int rows = Math.max(1, (sprites.size() + cols - 1) / cols);
        long w = (long) cols * cellW, h = (long) rows * cellH;
        if (w > IoLimits.maxImageDimension || h > IoLimits.maxImageDimension) {
            throw fail(label, "sheet exceeds dimension limit");
        }
        int[] x = new int[sprites.size()], y = new int[sprites.size()];
        for (int i = 0; i < x.length; i++) {
            x[i] = (i % cols) * cellW;
            y[i] = (i / cols) * cellH;
        }
        return new Layout((int) w, (int) h, x, y);
    }

    // ------------------------------------------------------------ atlas JSON

    private record ParsedFrame(Sprite sprite, int durationMs) { }

    private static SpriteSet parseAtlasJson(String text, String file, boolean animations) {
        String label = FontIO.checkPathSyntax(file, file, true);
        Object root = Json.parse(text, label);
        Map<String, Object> obj = obj(root, label, "root");
        Object framesNode = obj.get("frames");
        List<ParsedFrame> parsed = new ArrayList<>();
        if (framesNode instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> e : map.entrySet()) {
                if (!(e.getKey() instanceof String key)) throw fail(label, "non-string frame key");
                parsed.add(parseFrame(key, e.getValue(), label));
            }
        } else if (framesNode instanceof List<?> list) {
            for (Object value : list) {
                Map<String, Object> frame = obj(value, label, "frame");
                String name = frame.containsKey("filename")
                        ? str(frame.get("filename"), label, "frame.filename") : "frame_" + parsed.size();
                parsed.add(parseFrame(name, frame, label));
            }
        } else {
            throw fail(label, "missing frames object/array");
        }
        if (parsed.isEmpty()) throw fail(label, "no frames");
        if (parsed.size() > IoLimits.maxElements) throw fail(label, "too many frames");

        Map<String, Object> meta = obj.containsKey("meta")
                ? obj(obj.get("meta"), label, "meta") : Map.of();
        String image = embeddedPath(str(meta.get("image"), label, "meta.image"), label);
        Map<String, Object> size = obj(meta.get("size"), label, "meta.size");
        int imageW = intVal(size.get("w"), label, "meta.size.w");
        int imageH = intVal(size.get("h"), label, "meta.size.h");
        IoLimits.checkDimension(imageW, imageH, label);

        List<Sprite> sprites = new ArrayList<>(parsed.size());
        for (ParsedFrame f : parsed) {
            Sprite s = f.sprite();
            if (s.x() < 0 || s.y() < 0 || s.width() <= 0 || s.height() <= 0
                    || (long) s.x() + s.width() > imageW || (long) s.y() + s.height() > imageH) {
                throw fail(label, "frame '" + s.name() + "' outside atlas page");
            }
            sprites.add(new Sprite(s.name(), s.x(), s.y(), s.width(), s.height(),
                    s.offsetX(), s.offsetY(), s.sourceWidth(), s.sourceHeight(),
                    s.rotated(), image, null));
        }
        List<Animation> anims = animations ? frameTags(meta.get("frameTags"), parsed, label) : List.of();
        return new SpriteSet(image, imageW, imageH, sprites, anims);
    }

    private static ParsedFrame parseFrame(String name, Object value, String file) {
        Map<String, Object> frame = obj(value, file, "frame '" + name + "'");
        Object rectNode = frame.containsKey("frame") ? frame.get("frame") : frame;
        Map<String, Object> rect = obj(rectNode, file, "frame.rect");
        int x = intVal(rect.get("x"), file, "frame.x");
        int y = intVal(rect.get("y"), file, "frame.y");
        int w = intVal(rect.get("w"), file, "frame.w");
        int h = intVal(rect.get("h"), file, "frame.h");
        boolean rotated = frame.containsKey("rotated") && boolVal(frame.get("rotated"), file, "frame.rotated");
        int offX = 0, offY = 0, srcW = w, srcH = h;
        if (frame.get("spriteSourceSize") instanceof Map<?, ?> ss) {
            Map<String, Object> sso = castMap(ss, file, "spriteSourceSize");
            offX = intVal(sso.get("x"), file, "spriteSourceSize.x");
            offY = intVal(sso.get("y"), file, "spriteSourceSize.y");
            srcW = intVal(sso.get("w"), file, "spriteSourceSize.w");
            srcH = intVal(sso.get("h"), file, "spriteSourceSize.h");
        }
        if (frame.get("sourceSize") instanceof Map<?, ?> so) {
            Map<String, Object> sso = castMap(so, file, "sourceSize");
            srcW = intVal(sso.get("w"), file, "sourceSize.w");
            srcH = intVal(sso.get("h"), file, "sourceSize.h");
        }
        int duration = frame.containsKey("duration") ? intVal(frame.get("duration"), file, "frame.duration") : 100;
        if (duration < 0) throw fail(file, "negative frame duration");
        Sprite sprite = new Sprite(name, x, y, w, h, offX, offY, srcW, srcH, rotated, "", null);
        return new ParsedFrame(sprite, duration);
    }

    private static List<Animation> frameTags(Object node, List<ParsedFrame> frames, String file) {
        if (node == null) return List.of();
        List<?> tags = arr(node, file, "meta.frameTags");
        List<Animation> out = new ArrayList<>();
        for (Object value : tags) {
            Map<String, Object> tag = obj(value, file, "frameTag");
            String name = str(tag.get("name"), file, "frameTag.name");
            int from = intVal(tag.get("from"), file, "frameTag.from");
            int to = intVal(tag.get("to"), file, "frameTag.to");
            if (from < 0 || to < from || to >= frames.size()) {
                throw fail(file, "frameTag '" + name + "' out of range");
            }
            String direction = tag.containsKey("direction")
                    ? str(tag.get("direction"), file, "frameTag.direction") : "forward";
            List<Animation.Frame> sequence = new ArrayList<>();
            switch (direction.toLowerCase(Locale.ROOT)) {
                case "forward" -> {
                    for (int i = from; i <= to; i++) sequence.add(frameAt(frames, i, file));
                }
                case "reverse" -> {
                    for (int i = to; i >= from; i--) sequence.add(frameAt(frames, i, file));
                }
                case "pingpong" -> {
                    for (int i = from; i <= to; i++) sequence.add(frameAt(frames, i, file));
                    for (int i = to - 1; i >= from; i--) sequence.add(frameAt(frames, i, file));
                }
                default -> throw fail(file, "unknown frameTag direction '" + direction + "'");
            }
            out.add(new Animation(name, sequence, true));
        }
        return out;
    }

    private static Animation.Frame frameAt(List<ParsedFrame> frames, int i, String file) {
        if (i < 0 || i >= frames.size()) throw fail(file, "frame index " + i + " out of range");
        return new Animation.Frame(i, frames.get(i).durationMs());
    }

    // ------------------------------------------------------------- libGDX

    private static Sprite finishLibGdxSprite(String file, String page, String name,
                                             int x, int y, int w, int h,
                                             int origW, int origH, int offX, int offY,
                                             boolean rotated, int pageW, int pageH) {
        if (x < 0 || y < 0 || w <= 0 || h <= 0) throw fail(file, "incomplete sprite '" + name + "'");
        if ((long) x + w > pageW || (long) y + h > pageH) {
            throw fail(file, "sprite '" + name + "' outside atlas page");
        }
        if (origW < 0 || origH < 0) { origW = w; origH = h; }
        return new Sprite(name, x, y, w, h, offX, offY, origW, origH, rotated,
                page == null ? "" : page, null);
    }

    private static boolean isPageProperty(String line) {
        String key = line.substring(0, line.indexOf(':')).trim().toLowerCase(Locale.ROOT);
        return key.equals("size") || key.equals("format") || key.equals("filter")
                || key.equals("repeat") || key.equals("pma") || key.equals("scale");
    }

    private static boolean looksLikeImage(String value) {
        String v = value.toLowerCase(Locale.ROOT);
        return v.endsWith(".png") || v.endsWith(".jpg") || v.endsWith(".jpeg")
                || v.endsWith(".webp") || v.contains("/");
    }

    private static boolean nextNonBlankIsSize(List<String> lines, int from) {
        for (int i = from; i < lines.size(); i++) {
            String t = lines.get(i).trim();
            if (t.isEmpty()) continue;
            return t.toLowerCase(Locale.ROOT).startsWith("size:");
        }
        return false;
    }

    private static List<String> splitLines(String text, String file) {
        List<String> lines = new ArrayList<>();
        int start = 0;
        for (int i = 0; i <= text.length(); i++) {
            if (i == text.length() || text.charAt(i) == '\n') {
                String line = text.substring(start, i);
                if (line.endsWith("\r")) line = line.substring(0, line.length() - 1);
                if (line.length() > IoLimits.maxStringBytes) throw fail(file, "atlas line too long");
                lines.add(line);
                if (lines.size() > IoLimits.maxElements) throw fail(file, "too many atlas lines");
                start = i + 1;
            }
        }
        return lines;
    }

    private static boolean parseBool(String value, String file, int line) {
        String v = value.trim().toLowerCase(Locale.ROOT);
        if (v.equals("true") || v.equals("1")) return true;
        if (v.equals("false") || v.equals("0")) return false;
        throw fail(file + ":" + line, "invalid boolean '" + value + "'");
    }

    private static int[] pair(String value, String file, int line) {
        int comma = value.indexOf(',');
        if (comma <= 0 || comma == value.length() - 1 || value.indexOf(',', comma + 1) >= 0) {
            throw fail(file + ":" + line, "invalid coordinate pair '" + value + "'");
        }
        int a = parseInt(value.substring(0, comma).trim(), file, line);
        int b = parseInt(value.substring(comma + 1).trim(), file, line);
        return new int[]{a, b};
    }

    private static int parseInt(String value, String file, int line) {
        try {
            long v = Long.parseLong(value);
            if (v < -IoLimits.maxImageDimension * 8L || v > IoLimits.maxImageDimension * 8L) {
                throw fail(file + ":" + line, "coordinate out of range: " + value);
            }
            return (int) v;
        } catch (NumberFormatException e) {
            throw fail(file + ":" + line, "invalid integer '" + value + "'");
        }
    }

    // --------------------------------------------------------------- export

    private static String sheetJson(List<Sprite> sprites, int[] x, int[] y,
                                    int sheetW, int sheetH, String page) {
        StringBuilder sb = new StringBuilder(512 + sprites.size() * 160);
        sb.append("{\"frames\":{");
        for (int i = 0; i < sprites.size(); i++) {
            Sprite s = sprites.get(i);
            if (i > 0) sb.append(',');
            sb.append(Json.quote(s.name())).append(":{")
                    .append("\"frame\":{\"x\":").append(x[i]).append(",\"y\":").append(y[i])
                    .append(",\"w\":").append(s.width()).append(",\"h\":").append(s.height()).append("},")
                    .append("\"rotated\":").append(s.rotated())
                    .append(",\"trimmed\":true,")
                    .append("\"spriteSourceSize\":{\"x\":").append(s.offsetX())
                    .append(",\"y\":").append(s.offsetY())
                    .append(",\"w\":").append(s.sourceWidth())
                    .append(",\"h\":").append(s.sourceHeight()).append("},")
                    .append("\"sourceSize\":{\"w\":").append(s.sourceWidth())
                    .append(",\"h\":").append(s.sourceHeight()).append("}}");
        }
        sb.append("},\"meta\":{\"image\":").append(Json.quote(page))
                .append(",\"format\":\"RGBA8888\",\"size\":{\"w\":").append(sheetW)
                .append(",\"h\":").append(sheetH).append("},\"scale\":\"1\"}}");
        return sb.toString();
    }

    private static void writePng(byte[] rgba, int w, int h, Path out) {
        String label = FontIO.checkOutputPath(out == null ? null : out.toString(), "png");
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

    private static void writeText(String text, Path out, String label) {
        try (Writer w = new OutputStreamWriter(Files.newOutputStream(out), StandardCharsets.UTF_8)) {
            w.write(text);
            w.flush();
        } catch (IOException e) {
            throw new GameException(label + ": cannot write JSON: " + e.getMessage(), e);
        }
    }

    // --------------------------------------------------------------- helpers

    private static String embeddedPath(String raw, String file) {
        if (raw == null || raw.isBlank()) throw fail(file, "empty image path");
        return FontIO.checkPathSyntax(raw, file, false);
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> obj(Object value, String file, String where) {
        if (!(value instanceof Map<?, ?> map)) throw fail(file, where + " must be a JSON object");
        return (Map<String, Object>) map;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> castMap(Map<?, ?> map, String file, String where) {
        for (Object key : map.keySet()) {
            if (!(key instanceof String)) throw fail(file, where + " has non-string key");
        }
        return (Map<String, Object>) map;
    }

    static List<?> arr(Object value, String file, String where) {
        if (!(value instanceof List<?> list)) throw fail(file, where + " must be a JSON array");
        return list;
    }

    static String str(Object value, String file, String where) {
        if (!(value instanceof String s)) throw fail(file, where + " must be a string");
        if (s.length() > IoLimits.maxStringBytes) throw fail(file, where + " too long");
        return s;
    }

    static int intVal(Object value, String file, String where) {
        long v;
        if (value instanceof Long l) v = l;
        else if (value instanceof Double d) {
            if (!Double.isFinite(d) || d != Math.rint(d)) throw fail(file, where + " must be an integer");
            v = (long) (double) d;
        } else if (value instanceof Integer i) v = i;
        else throw fail(file, where + " must be a number");
        if (v < -IoLimits.maxImageDimension * 8L || v > IoLimits.maxImageDimension * 8L) {
            throw fail(file, where + " out of range: " + v);
        }
        return (int) v;
    }

    static boolean boolVal(Object value, String file, String where) {
        if (!(value instanceof Boolean b)) throw fail(file, where + " must be a boolean");
        return b;
    }

    static GameException fail(String file, String problem) {
        return new GameException((file == null || file.isBlank() ? "sprite" : file) + ": " + problem);
    }

    /** Small strict JSON reader (no reflection, no third-party library). */
    static final class Json {
        private static final int MAX_DEPTH = Math.min(IoLimits.maxNestingDepth, 128);
        private final String s;
        private final String file;
        private int pos;
        private long elements;

        private Json(String s, String file) { this.s = s; this.file = file; }

        static Object parse(String text, String file) {
            String label = file == null || file.isBlank() ? "json" : file;
            if (text == null || text.isEmpty()) throw fail(label, "empty JSON");
            if (text.length() > IoLimits.maxStringBytes) throw fail(label, "JSON exceeds size limit");
            Json p = new Json(text.startsWith("\uFEFF") ? text.substring(1) : text, label);
            Object value = p.value(0);
            p.ws();
            if (p.pos != p.s.length()) throw fail(label, "trailing JSON content at offset " + p.pos);
            return value;
        }

        private void count() {
            if (++elements > IoLimits.maxElements) throw fail(file, "too many JSON elements");
        }

        private void ws() {
            while (pos < s.length()) {
                char c = s.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r') pos++;
                else break;
            }
        }

        private char peek() {
            if (pos >= s.length()) throw fail(file, "unexpected end of JSON");
            return s.charAt(pos);
        }

        private Object value(int depth) {
            if (depth > MAX_DEPTH) throw fail(file, "JSON nesting exceeds " + MAX_DEPTH);
            count();
            ws();
            char c = peek();
            return switch (c) {
                case '{' -> object(depth + 1);
                case '[' -> array(depth + 1);
                case '"' -> string();
                case 't' -> literal("true", Boolean.TRUE);
                case 'f' -> literal("false", Boolean.FALSE);
                case 'n' -> literal("null", null);
                default -> {
                    if (c == '-' || (c >= '0' && c <= '9')) yield number();
                    throw fail(file, "unexpected JSON character '" + c + "' at offset " + pos);
                }
            };
        }

        private Object literal(String token, Object value) {
            if (!s.regionMatches(pos, token, 0, token.length())) {
                throw fail(file, "invalid JSON literal at offset " + pos);
            }
            pos += token.length();
            return value;
        }

        private Map<String, Object> object(int depth) {
            pos++;
            Map<String, Object> out = new LinkedHashMap<>();
            ws();
            if (peek() == '}') { pos++; return out; }
            while (true) {
                ws();
                if (peek() != '"') throw fail(file, "expected JSON object key at offset " + pos);
                String key = string();
                ws();
                if (peek() != ':') throw fail(file, "expected ':' at offset " + pos);
                pos++;
                Object value = value(depth);
                if (out.containsKey(key)) throw fail(file, "duplicate JSON key '" + key + "'");
                out.put(key, value);
                ws();
                char c = peek();
                if (c == ',') { pos++; continue; }
                if (c == '}') { pos++; return out; }
                throw fail(file, "expected ',' or '}' at offset " + pos);
            }
        }

        private List<Object> array(int depth) {
            pos++;
            List<Object> out = new ArrayList<>();
            ws();
            if (peek() == ']') { pos++; return out; }
            while (true) {
                out.add(value(depth));
                ws();
                char c = peek();
                if (c == ',') { pos++; continue; }
                if (c == ']') { pos++; return out; }
                throw fail(file, "expected ',' or ']' at offset " + pos);
            }
        }

        private String string() {
            pos++;
            StringBuilder out = new StringBuilder();
            while (pos < s.length()) {
                char c = s.charAt(pos++);
                if (c == '"') return out.toString();
                if (c < 0x20) throw fail(file, "control character in JSON string");
                if (c != '\\') { out.append(c); continue; }
                if (pos >= s.length()) throw fail(file, "dangling JSON escape");
                char e = s.charAt(pos++);
                switch (e) {
                    case '"', '\\', '/' -> out.append(e);
                    case 'b' -> out.append('\b');
                    case 'f' -> out.append('\f');
                    case 'n' -> out.append('\n');
                    case 'r' -> out.append('\r');
                    case 't' -> out.append('\t');
                    case 'u' -> {
                        int cp = hex4();
                        if (Character.isHighSurrogate((char) cp)) {
                            if (pos + 1 >= s.length() || s.charAt(pos) != '\\' || s.charAt(pos + 1) != 'u') {
                                throw fail(file, "unpaired JSON surrogate");
                            }
                            pos += 2;
                            int low = hex4();
                            if (!Character.isLowSurrogate((char) low)) throw fail(file, "invalid JSON surrogate pair");
                            out.appendCodePoint(Character.toCodePoint((char) cp, (char) low));
                        } else if (Character.isLowSurrogate((char) cp)) {
                            throw fail(file, "unpaired JSON surrogate");
                        } else {
                            out.append((char) cp);
                        }
                    }
                    default -> throw fail(file, "invalid JSON escape '\\" + e + "'");
                }
            }
            throw fail(file, "unterminated JSON string");
        }

        private int hex4() {
            if (pos + 4 > s.length()) throw fail(file, "truncated JSON unicode escape");
            int v = 0;
            for (int i = 0; i < 4; i++) {
                int d = Character.digit(s.charAt(pos++), 16);
                if (d < 0) throw fail(file, "invalid JSON unicode escape");
                v = (v << 4) | d;
            }
            return v;
        }

        private Object number() {
            int start = pos;
            if (peek() == '-') pos++;
            if (pos >= s.length()) throw fail(file, "truncated JSON number");
            char c = s.charAt(pos);
            if (c == '0') {
                pos++;
                if (pos < s.length() && digit(s.charAt(pos))) throw fail(file, "leading zero in JSON number");
            } else if (c >= '1' && c <= '9') {
                while (pos < s.length() && digit(s.charAt(pos))) pos++;
            } else {
                throw fail(file, "invalid JSON number at offset " + pos);
            }
            boolean floating = false;
            if (pos < s.length() && s.charAt(pos) == '.') {
                floating = true;
                pos++;
                if (pos >= s.length() || !digit(s.charAt(pos))) throw fail(file, "invalid JSON fraction");
                while (pos < s.length() && digit(s.charAt(pos))) pos++;
            }
            if (pos < s.length() && (s.charAt(pos) == 'e' || s.charAt(pos) == 'E')) {
                floating = true;
                pos++;
                if (pos < s.length() && (s.charAt(pos) == '+' || s.charAt(pos) == '-')) pos++;
                if (pos >= s.length() || !digit(s.charAt(pos))) throw fail(file, "invalid JSON exponent");
                while (pos < s.length() && digit(s.charAt(pos))) pos++;
            }
            String token = s.substring(start, pos);
            try {
                if (!floating) return Long.parseLong(token);
                double d = Double.parseDouble(token);
                if (!Double.isFinite(d)) throw fail(file, "non-finite JSON number");
                return d;
            } catch (NumberFormatException e) {
                throw fail(file, "invalid JSON number '" + token + "'");
            }
        }

        private static boolean digit(char c) { return c >= '0' && c <= '9'; }

        static String quote(String value) {
            if (value == null) return "null";
            StringBuilder out = new StringBuilder(value.length() + 2).append('"');
            for (int i = 0; i < value.length(); i++) {
                char c = value.charAt(i);
                switch (c) {
                    case '"' -> out.append("\\\"");
                    case '\\' -> out.append("\\\\");
                    case '\b' -> out.append("\\b");
                    case '\f' -> out.append("\\f");
                    case '\n' -> out.append("\\n");
                    case '\r' -> out.append("\\r");
                    case '\t' -> out.append("\\t");
                    default -> {
                        if (c < 0x20) {
                            out.append("\\u");
                            String hex = Integer.toHexString(c);
                            for (int k = hex.length(); k < 4; k++) out.append('0');
                            out.append(hex);
                        } else out.append(c);
                    }
                }
            }
            return out.append('"').toString();
        }
    }
}
