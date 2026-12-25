package onestep.io;

import onestep.core.GameException;

import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Generic image atlas: one packed {@link Image} plus named/source-order rectangles.
 *
 * <p>The JSON sidecar is deliberately content-agnostic: no sprite, font or tileset
 * conventions are baked in. Rects are serialized as plain maps through
 * {@code onestep.io.Json} when that class is present, otherwise through
 * {@link core.Json#stringify(Object)}.</p>
 */
public final class Atlas {
    /**
     * Rectangle inside the atlas image. Coordinates use the same top-left RGBA space as Image.
     * Both public fields and record-style accessors are provided for caller convenience.
     */
    public static final class Rect {
        public final String name;
        public final int x, y, w, h;

        public Rect(String name, int x, int y, int w, int h) {
            this.name = name;
            this.x = x;
            this.y = y;
            this.w = w;
            this.h = h;
        }

        public Rect(int x, int y, int w, int h) { this(null, x, y, w, h); }

        public String name() { return name; }
        public int x() { return x; }
        public int y() { return y; }
        public int w() { return w; }
        public int h() { return h; }
        public int width() { return w; }
        public int height() { return h; }

        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("name", name == null ? "" : name);
            map.put("x", x);
            map.put("y", y);
            map.put("w", w);
            map.put("h", h);
            return map;
        }

        @Override public boolean equals(Object o) {
            return o instanceof Rect r && x == r.x && y == r.y && w == r.w && h == r.h
                    && java.util.Objects.equals(name, r.name);
        }

        @Override public int hashCode() { return java.util.Objects.hash(name, x, y, w, h); }

        @Override public String toString() {
            return "Rect[name=" + name + ", x=" + x + ", y=" + y + ", w=" + w + ", h=" + h + "]";
        }
    }

    public final Image image;
    public final List<Rect> rects;
    private final String imagePath;

    public Atlas(Image image, List<Rect> rects) { this(image, rects, null); }

    public Atlas(Image image, List<Rect> rects, String imagePath) {
        if (image == null) throw new GameException("atlas: null image");
        if (rects == null) throw new GameException("atlas: null rect list");
        if (rects.size() > IoLimits.maxElements) {
            throw new GameException("atlas: " + rects.size() + " rects exceeds limit " + IoLimits.maxElements);
        }
        ArrayList<Rect> copy = new ArrayList<>(rects.size());
        for (Rect r : rects) {
            if (r == null) throw new GameException("atlas: null rect");
            if (r.w() <= 0 || r.h() <= 0 || r.x() < 0 || r.y() < 0
                    || (long) r.x() + r.w() > image.width() || (long) r.y() + r.h() > image.height()) {
                throw new GameException("atlas: rect " + r + " outside " + image.width() + "x" + image.height());
            }
            copy.add(r);
        }
        this.image = image;
        this.rects = Collections.unmodifiableList(copy);
        this.imagePath = imagePath;
    }

    public Image image() { return image; }
    public List<Rect> rects() { return rects; }
    /** File name recorded by the last save/load, or null for generated atlases. */
    public String imagePath() { return imagePath; }

    public Rect rect(int index) {
        if (index < 0 || index >= rects.size()) {
            throw new GameException("atlas: rect index " + index + " outside 0.." + (rects.size() - 1));
        }
        return rects.get(index);
    }

    public Rect rect(String name) {
        if (name == null) return null;
        for (Rect r : rects) if (name.equals(r.name())) return r;
        return null;
    }

    // ------------------------------------------------------------------ packing

    /** Shelf-packs images with no gutter; rect order matches the input order. */
    public static Atlas pack(List<Image> images) { return pack(images, 0); }

    /** Shelf-packs images with a gutter (in pixels) between rects. */
    public static Atlas pack(List<Image> images, int padding) {
        if (images == null || images.isEmpty()) throw new GameException("atlas.pack: no images");
        if (padding < 0) throw new GameException("atlas.pack: negative padding " + padding);
        if (padding > IoLimits.maxImageDimension) {
            throw new GameException("atlas.pack: padding " + padding + " exceeds limit " + IoLimits.maxImageDimension);
        }
        if (images.size() > IoLimits.maxElements) {
            throw new GameException("atlas.pack: too many images " + images.size());
        }
        List<Integer> order = new ArrayList<>(images.size());
        long area = 0;
        int maxW = 1;
        for (int i = 0; i < images.size(); i++) {
            Image image = images.get(i);
            if (image == null) throw new GameException("atlas.pack: null image at index " + i);
            Image.checkSize(image.width(), image.height(), "atlas.pack[" + i + "]");
            order.add(i);
            long tileArea = (long) (image.width() + padding) * (image.height() + padding);
            area = area > Long.MAX_VALUE / 2 - tileArea ? Long.MAX_VALUE / 2 : area + tileArea;
            maxW = Math.max(maxW, image.width() + padding);
        }
        order.sort(Comparator.<Integer>comparingInt(i -> -images.get(i).height())
                .thenComparingInt(i -> -images.get(i).width()).thenComparingInt(i -> i));

        int estimate = 1;
        while (estimate < Math.sqrt(Math.max(1, area)) && estimate < IoLimits.maxImageDimension
                && estimate <= (Integer.MAX_VALUE >> 1)) estimate <<= 1;
        int shelfWidth = Math.max(maxW, Math.min(estimate, IoLimits.maxImageDimension));
        Rect[] placed = new Rect[images.size()];
        int x = 0, y = 0, shelfHeight = 0, usedWidth = 0;
        for (int index : order) {
            Image image = images.get(index);
            int w = image.width(), h = image.height();
            if (x > 0 && x + w > shelfWidth) {
                y += shelfHeight + padding;
                x = 0;
                shelfHeight = 0;
            }
            if (w > shelfWidth) {
                throw new GameException("atlas.pack: image " + index + " is wider than the atlas page");
            }
            placed[index] = new Rect(indexName(images, index), x, y, w, h);
            x += w + padding;
            usedWidth = Math.max(usedWidth, x - (x > 0 ? padding : 0));
            shelfHeight = Math.max(shelfHeight, h);
        }
        int outW = Math.max(1, usedWidth);
        int outH = Math.max(1, y + shelfHeight);
        Image.checkSize(outW, outH, "atlas.pack");
        Image atlas = Image.create(outW, outH, "atlas.pack");
        byte[] target = atlas.dataUnsafe();
        for (int i = 0; i < placed.length; i++) {
            Rect rect = placed[i];
            byte[] source = images.get(i).dataUnsafe();
            for (int row = 0; row < rect.h(); row++) {
                System.arraycopy(source, row * rect.w() * 4, target,
                        ((rect.y() + row) * outW + rect.x()) * 4, rect.w() * 4);
            }
        }
        ArrayList<Rect> rects = new ArrayList<>(placed.length);
        Collections.addAll(rects, placed);
        return new Atlas(atlas, rects);
    }

    private static String indexName(List<Image> images, int index) {
        // Images do not carry names; a stable source-order name keeps the JSON useful.
        return "image_" + index;
    }

    // ------------------------------------------------------------------ serialization

    /** Writes the packed PNG and its JSON sidecar. String paths are treated as file paths. */
    public void save(String pngPath, String jsonPath) { save(Path.of(pngPath), Path.of(jsonPath)); }

    /** Writes the packed PNG and its JSON sidecar. */
    public void save(String pngPath, Path jsonPath) { save(Path.of(pngPath), jsonPath); }

    /** Writes the packed PNG and its JSON sidecar. */
    public void save(Path pngPath, String jsonPath) { save(pngPath, Path.of(jsonPath)); }

    /** Writes the packed PNG and its JSON sidecar. */
    public void save(Path pngPath, Path jsonPath) {
        if (pngPath == null || jsonPath == null) throw new GameException("atlas.save: null path");
        String pngName = pngPath.getFileName() == null ? "atlas.png" : pngPath.getFileName().toString();
        try {
            ImageIO2.save(image, pngPath);
            Map<String, Object> root = new LinkedHashMap<>();
            root.put("version", 1);
            root.put("image", pngName);
            root.put("width", image.width());
            root.put("height", image.height());
            List<Map<String, Object>> entries = new ArrayList<>(rects.size());
            for (Rect r : rects) entries.add(r.toMap());
            root.put("rects", entries);
            Files.createDirectories(jsonPath.toAbsolutePath().getParent());
            Files.writeString(jsonPath, jsonStringify(root), StandardCharsets.UTF_8);
        } catch (GameException e) {
            throw e;
        } catch (Exception e) {
            throw new GameException(jsonPath + ": cannot write atlas JSON", e);
        }
    }

    /** Writes PNG next to the JSON file, using the JSON file's base name. */
    public void save(Path jsonPath) {
        if (jsonPath == null) throw new GameException("atlas.save: null path");
        if (jsonPath.getFileName() == null) throw new GameException("atlas.save: path has no file name");
        String name = jsonPath.getFileName().toString();
        String base = name.toLowerCase().endsWith(".json") ? name.substring(0, name.length() - 5) : name;
        Path parent = jsonPath.toAbsolutePath().getParent();
        save(parent.resolve(base + ".png"), jsonPath);
    }

    /** Reads an atlas JSON file and the PNG it references (resolved relative to the JSON). */
    public static Atlas load(String jsonPath) { return load(Path.of(jsonPath)); }

    /** Reads an atlas JSON file and the PNG it references (resolved relative to the JSON). */
    public static Atlas load(Path jsonPath) {
        if (jsonPath == null) throw new GameException("atlas.load: null path");
        try {
            byte[] bytes = Files.readAllBytes(jsonPath);
            if (bytes.length > IoLimits.maxStringBytes) {
                throw new GameException(jsonPath + ": atlas JSON exceeds limit " + IoLimits.maxStringBytes);
            }
            return parse(new String(bytes, StandardCharsets.UTF_8), jsonPath.toString(),
                    jsonPath.toAbsolutePath().getParent(), jsonPath.toString());
        } catch (GameException e) {
            throw e;
        } catch (Exception e) {
            throw new GameException(jsonPath + ": cannot read atlas JSON", e);
        }
    }

    /** Reads atlas JSON from a stream; the PNG path inside must be a safe relative path. */
    public static Atlas load(InputStream json, String name, Path baseDir) {
        if (json == null) throw new GameException(name + ": null atlas JSON stream");
        try (InputStream in = json) {
            byte[] bytes = in.readAllBytes();
            if (bytes.length > IoLimits.maxStringBytes) {
                throw new GameException(name + ": atlas JSON exceeds limit " + IoLimits.maxStringBytes);
            }
            return parse(new String(bytes, StandardCharsets.UTF_8), name, baseDir, name);
        } catch (GameException e) {
            throw e;
        } catch (Exception e) {
            throw new GameException(name + ": cannot read atlas JSON", e);
        }
    }

    private static Atlas parse(String json, String source, Path baseDir, String imageSource) {
        Object parsed;
        try {
            parsed = jsonParse(json);
        } catch (Exception e) {
            throw new GameException(source + ": malformed atlas JSON", e);
        }
        if (!(parsed instanceof Map<?, ?> map)) {
            throw new GameException(source + ": atlas JSON is not an object");
        }
        String imageName = string(map.get("image"), source, "image");
        String safeImage = IoPaths.safeRelative(imageName, source);
        int width = integer(map.get("width"), source, "width");
        int height = integer(map.get("height"), source, "height");
        Image.checkSize(width, height, source);
        Object rawRects = map.get("rects");
        if (!(rawRects instanceof List<?> list)) throw new GameException(source + ": missing rects array");
        if (list.size() > IoLimits.maxElements) {
            throw new GameException(source + ": too many rects " + list.size());
        }
        ArrayList<Rect> rects = new ArrayList<>(list.size());
        for (int i = 0; i < list.size(); i++) {
            Object entry = list.get(i);
            if (!(entry instanceof Map<?, ?> rm)) {
                throw new GameException(source + ": rect " + i + " is not an object");
            }
            String rectName = rm.get("name") == null ? "" : string(rm.get("name"), source, "rect name");
            rects.add(new Rect(rectName,
                    integer(rm.get("x"), source, "rect " + i + " x"),
                    integer(rm.get("y"), source, "rect " + i + " y"),
                    integer(rm.get("w"), source, "rect " + i + " w"),
                    integer(rm.get("h"), source, "rect " + i + " h")));
        }
        Path imagePath = baseDir == null ? Path.of(safeImage) : IoPaths.resolveUnder(baseDir, safeImage, source);
        Image image;
        try {
            image = ImageIO2.load(imagePath);
        } catch (GameException e) {
            throw e;
        } catch (Exception e) {
            throw new GameException(imageSource + ": cannot load atlas image " + safeImage, e);
        }
        if (image.width() != width || image.height() != height) {
            throw new GameException(source + ": atlas image is " + image.width() + "x" + image.height()
                    + ", JSON declares " + width + "x" + height);
        }
        return new Atlas(image, rects, imageName);
    }

    private static String string(Object value, String source, String field) {
        if (!(value instanceof String s)) throw new GameException(source + ": missing/invalid " + field);
        if (s.length() > IoLimits.maxStringBytes) throw new GameException(source + ": " + field + " too long");
        return s;
    }

    private static int integer(Object value, String source, String field) {
        if (!(value instanceof Number n)) throw new GameException(source + ": missing/invalid " + field);
        long v = n.longValue();
        if (v < Integer.MIN_VALUE || v > Integer.MAX_VALUE) {
            throw new GameException(source + ": " + field + " out of range " + v);
        }
        return (int) v;
    }

    /** Uses onestep.io.Json when the build includes it, otherwise core.Json. */
    private static String jsonStringify(Object value) {
        try {
            Class<?> type = Class.forName("onestep.io.Json", false, Atlas.class.getClassLoader());
            Method method = type.getMethod("stringify", Object.class);
            Object result = method.invoke(null, value);
            if (result instanceof String s) return s;
        } catch (ReflectiveOperationException ignored) {
            // Fall through to the always-present core.Json.
        }
        return core.Json.stringify(value);
    }

    private static Object jsonParse(String json) {
        try {
            Class<?> type = Class.forName("onestep.io.Json", false, Atlas.class.getClassLoader());
            Method method = type.getMethod("parse", String.class);
            Object result = method.invoke(null, json);
            if (result != null) return result;
        } catch (ReflectiveOperationException ignored) {
            // Fall through to the always-present core.Json.
        }
        return core.Json.parse(json);
    }

    /** Registers the generic atlas format with the IO registry; IOBuiltins may call this. */
    public static void registerIO() {
        IO.registerLoader("atlas", (in, name) -> load(in, name,
                Path.of(name).toAbsolutePath().getParent()));
        IO.registerExporter("atlas", (atlas, out, name) -> {
            if (!(atlas instanceof Atlas a)) throw new GameException(name + ": not an Atlas");
            String image = a.imagePath == null ? name.replaceFirst("\\.atlas$", ".png") : a.imagePath;
            List<Map<String, Object>> entries = new ArrayList<>(a.rects.size());
            for (Rect r : a.rects) entries.add(r.toMap());
            Map<String, Object> root = new LinkedHashMap<>();
            root.put("version", 1);
            root.put("image", Path.of(image).getFileName().toString());
            root.put("width", a.image.width());
            root.put("height", a.image.height());
            root.put("rects", entries);
            byte[] json = jsonStringify(root).getBytes(StandardCharsets.UTF_8);
            out.write(json);
        });
    }
}
