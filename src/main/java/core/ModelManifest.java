package core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Persistent list of imported scene models and their saved transforms. */
public final class ModelManifest {
    public static final Path FILE = AssetPaths.MODELS.resolve("manifest.json");

    public static final class Entry {
        public String id;
        public String source;
        public String format;
        public String hash;
        public final List<String> textures = new ArrayList<>();
        public float[] position = new float[3];
        public float[] rotation = new float[3];
        public float[] scale = new float[]{1f, 1f, 1f};
        public boolean billboard;

        public Entry copy() {
            Entry copy = new Entry();
            copy.id = id;
            copy.source = source;
            copy.format = format;
            copy.hash = hash;
            copy.textures.addAll(textures);
            copy.position = position == null ? null : position.clone();
            copy.rotation = rotation == null ? null : rotation.clone();
            copy.scale = scale == null ? null : scale.clone();
            copy.billboard = billboard;
            return copy;
        }

        public Map<String, Object> toJson() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", id);
            m.put("source", source);
            m.put("format", format);
            m.put("hash", hash);
            m.put("textures", textures);
            m.put("position", floats(position));
            m.put("rotation", floats(rotation));
            m.put("scale", floats(scale));
            m.put("billboard", billboard);
            return m;
        }

        public static Entry fromJson(Map<String, Object> m) {
            Entry e = new Entry();
            e.id = str(m.get("id"));
            e.source = str(m.get("source"));
            e.format = str(m.get("format"));
            e.hash = str(m.get("hash"));
            e.textures.addAll(strings(m.get("textures")));
            e.position = vec(m.get("position"), new float[3]);
            e.rotation = vec(m.get("rotation"), new float[3]);
            e.scale = vec(m.get("scale"), new float[]{1f, 1f, 1f});
            e.billboard = Boolean.TRUE.equals(m.get("billboard"));
            return e;
        }
    }

    public final List<Entry> entries = new ArrayList<>();

    public static ModelManifest load() {
        ModelManifest manifest = new ModelManifest();
        String text;
        try {
            if (Files.isRegularFile(FILE)) {
                text = Files.readString(FILE, StandardCharsets.UTF_8);
            } else {
                text = Json.readResource("models/manifest.json");
            }
        } catch (Exception e) {
            return manifest;
        }
        if (text == null || text.isBlank()) return manifest;
        try {
            Map<String, Object> root = Json.parseObject(text);
            Object list = root.get("models");
            if (list instanceof List) {
                for (Object o : (List<?>) list) {
                    if (o instanceof Map) manifest.entries.add(Entry.fromJson((Map<String, Object>) o));
                }
            }
        } catch (Exception e) {
            System.err.println("Failed to parse model manifest: " + e);
        }
        return manifest;
    }

    public void save() {
        try {
            Files.createDirectories(FILE.getParent());
            Map<String, Object> root = new LinkedHashMap<>();
            root.put("version", 1);
            root.put("models", entries.stream().map(Entry::toJson).toList());
            Files.writeString(FILE, Json.stringify(root), StandardCharsets.UTF_8);
        } catch (IOException e) {
            System.err.println("Failed to save model manifest: " + e);
        }
    }

    public Entry findById(String id) {
        for (Entry e : entries) if (id.equals(e.id)) return e;
        return null;
    }

    public Entry findByHash(String hash) {
        for (Entry e : entries) if (hash.equals(e.hash)) return e;
        return null;
    }

    private static String str(Object o) { return o == null ? "" : String.valueOf(o); }

    @SuppressWarnings("unchecked")
    private static List<String> strings(Object o) {
        List<String> result = new ArrayList<>();
        if (o instanceof List) {
            for (Object v : (List<?>) o) result.add(String.valueOf(v));
        }
        return result;
    }

    private static float[] vec(Object o, float[] fallback) {
        if (!(o instanceof List)) return fallback;
        List<?> l = (List<?>) o;
        float[] v = new float[Math.min(3, l.size())];
        for (int i = 0; i < v.length; i++) v[i] = ((Number) l.get(i)).floatValue();
        if (v.length < 3) {
            float[] full = fallback.clone();
            System.arraycopy(v, 0, full, 0, v.length);
            return full;
        }
        return v;
    }

    private static List<Float> floats(float[] v) {
        List<Float> out = new ArrayList<>(v.length);
        for (float f : v) out.add(f);
        return out;
    }
}
