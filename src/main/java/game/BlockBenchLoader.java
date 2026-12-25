package game;

import core.Json;
import game.ecs.AABB;
import game.ecs.Model;
import game.ecs.ModelPart;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Parses BlockBench geometry JSON into engine Models. No external JSON dependency. */
public final class BlockBenchLoader {
    private static final float BLOCK_UNIT = 1.0f / 16.0f;

    private BlockBenchLoader() {}

    public static Model load(String resourcePath) {
        Map<String, Object> root = Json.parseObject(Json.readResource(resourcePath));
        Map<String, Object> textures = asMap(root.get("textures"));

        Map<String, Object> geometry = null;
        for (Map.Entry<String, Object> e : root.entrySet()) {
            if (e.getKey().startsWith("geometry.") && e.getValue() instanceof Map) {
                geometry = asMap(e.getValue());
                break;
            }
        }
        if (geometry == null) geometry = asMap(root.get("geometry"));
        if (geometry == null) throw new RuntimeException("BlockBench model has no geometry: " + resourcePath);

        float texW = num(geometry.getOrDefault("texturewidth", 16.0));
        float texH = num(geometry.getOrDefault("textureheight", 16.0));

        Model model = new Model(String.valueOf(geometry.getOrDefault("name", "model")));
        readTextureVariables(textures, model.textures);

        List<Object> elements = asList(geometry.get("elements"));
        if (elements == null) return model;

        DisplayTransform display = displayTransform(root);
        int maxVar = Math.max(0, model.textures.size() - 1);

        for (Object elemObj : elements) {
            Map<String, Object> elem = asMap(elemObj);
            ModelPart part = new ModelPart();
            part.name = String.valueOf(elem.getOrDefault("name", "element"));
            part.materialIndex = -1;

            float[] from = vec(elem.get("from"));
            float[] to = vec(elem.get("to"));
            if (from == null || to == null) continue;
            float fx = from[0] * BLOCK_UNIT, fy = from[1] * BLOCK_UNIT, fz = from[2] * BLOCK_UNIT;
            float tx = to[0] * BLOCK_UNIT,   ty = to[1] * BLOCK_UNIT,   tz = to[2] * BLOCK_UNIT;

            part.bounds = new AABB(fx, fy, fz, tx, ty, tz);

            List<Float> V = new ArrayList<>();
            List<Integer> I = new ArrayList<>();
            Map<String, Object> faces = asMap(elem.get("faces"));
            if (faces != null) {
                part.materialIndex = addFace(V, I, "east",  faces, texW, texH, display, maxVar,
                        new float[]{tx,fy,fz}, new float[]{tx,fy,tz}, new float[]{tx,ty,tz}, new float[]{tx,ty,fz},
                        new float[]{1,0,0}, new float[]{0,0,1});
                part.materialIndex = addFace(V, I, "west",  faces, texW, texH, display, maxVar,
                        new float[]{fx,fy,tz}, new float[]{fx,fy,fz}, new float[]{fx,ty,fz}, new float[]{fx,ty,tz},
                        new float[]{-1,0,0}, new float[]{0,0,-1});
                part.materialIndex = addFace(V, I, "up",    faces, texW, texH, display, maxVar,
                        new float[]{fx,ty,fz}, new float[]{tx,ty,fz}, new float[]{tx,ty,tz}, new float[]{fx,ty,tz},
                        new float[]{0,1,0}, new float[]{1,0,0});
                part.materialIndex = addFace(V, I, "down",  faces, texW, texH, display, maxVar,
                        new float[]{fx,fy,tz}, new float[]{tx,fy,tz}, new float[]{tx,fy,fz}, new float[]{fx,fy,fz},
                        new float[]{0,-1,0}, new float[]{1,0,0});
                part.materialIndex = addFace(V, I, "south", faces, texW, texH, display, maxVar,
                        new float[]{fx,fy,tz}, new float[]{tx,fy,tz}, new float[]{tx,ty,tz}, new float[]{fx,ty,tz},
                        new float[]{0,0,1}, new float[]{1,0,0});
                part.materialIndex = addFace(V, I, "north", faces, texW, texH, display, maxVar,
                        new float[]{tx,fy,fz}, new float[]{fx,fy,fz}, new float[]{fx,ty,fz}, new float[]{tx,ty,fz},
                        new float[]{0,0,-1}, new float[]{-1,0,0});
            }
            if (V.isEmpty()) continue;

            part.vertices = floats(V);
            part.indices = ints(I);
            if (part.materialIndex < 0) part.materialIndex = 0;
            model.parts.add(part);
        }

        if (display != null) {
            partTransformAll(model, display);
        }
        model.recomputeBounds();
        return model;
    }

    // ---------------------------------------------------------------- internals

    private static void readTextureVariables(Map<String, Object> textures, List<String> out) {
        if (textures == null) return;
        for (Map.Entry<String, Object> e : textures.entrySet()) {
            int index;
            String key = e.getKey().replace("#", "").trim();
            try {
                index = Integer.parseInt(key);
            } catch (NumberFormatException ex) {
                continue; // variable names must be numeric for atlas packing
            }
            while (out.size() <= index) out.add(null);
            out.set(index, String.valueOf(e.getValue()));
        }
        // Fill holes so every numeric variable resolves to a tile (or a missing marker).
        for (int i = 0; i < out.size(); i++) {
            if (out.get(i) == null) out.set(i, "");
        }
    }

    /** Returns the texture variable used by this face, or -1 if the face has no texture. */
    private static int addFace(List<Float> V, List<Integer> I, String name,
                               Map<String, Object> faces, float texW, float texH,
                               DisplayTransform display, int maxVar,
                               float[] p0, float[] p1, float[] p2, float[] p3,
                               float[] n, float[] t) {
        Object faceObj = faces.get(name);
        if (faceObj == null) return -1;
        Map<String, Object> face = asMap(faceObj);
        if (face == null) return -1;

        int material = textureVariable(face.get("texture"));
        if (material > maxVar) material = maxVar;

        float[] uvArr = vec(face.get("uv"));
        float u0 = 0f, v0 = 0f, u1 = 1f, v1 = 1f;
        if (uvArr != null && uvArr.length >= 4) {
            u0 = clamp01(uvArr[0] / texW); v0 = clamp01(uvArr[1] / texH);
            u1 = clamp01(uvArr[2] / texW); v1 = clamp01(uvArr[3] / texH);
        }
        float[][] uvs = {{u0,v0}, {u1,v0}, {u1,v1}, {u0,v1}};
        int rotation = face.containsKey("rotation") ? (int) num(face.get("rotation")) % 360 : 0;
        if (rotation == 90) uvs = new float[][]{{u0,v1}, {u0,v0}, {u1,v0}, {u1,v1}};
        else if (rotation == 180) uvs = new float[][]{{u1,v1}, {u0,v1}, {u0,v0}, {u1,v0}};
        else if (rotation == 270) uvs = new float[][]{{u1,v0}, {u1,v1}, {u0,v1}, {u0,v0}};

        float[][] ps = {p0,p1,p2,p3};
        int base = V.size() / 12;
        for (int i = 0; i < 4; i++) {
            float[] p = display == null ? ps[i] : display.apply(ps[i]);
            V.add(p[0]); V.add(p[1]); V.add(p[2]);
            V.add(uvs[i][0]); V.add(uvs[i][1]);
            V.add(n[0]); V.add(n[1]); V.add(n[2]);
            V.add(t[0]); V.add(t[1]); V.add(t[2]);
            V.add((float) material);
        }
        I.add(base); I.add(base+1); I.add(base+2);
        I.add(base); I.add(base+2); I.add(base+3);
        return material;
    }

    private static int textureVariable(Object value) {
        if (value == null) return -1;
        String s = String.valueOf(value).replace("#", "").trim();
        try {
            return Math.max(0, Integer.parseInt(s));
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    private static float clamp01(float v) {
        return v < 0f ? 0f : (v > 1f ? 1f : v);
    }

    private static DisplayTransform displayTransform(Map<String, Object> root) {
        Map<String, Object> all = asMap(root.get("display"));
        if (all == null) return null;
        Map<String, Object> d = asMap(all.get("block"));
        if (d == null) d = asMap(all.get("ground"));
        if (d == null) return null;
        return new DisplayTransform(d);
    }

    private static void partTransformAll(Model model, DisplayTransform display) {
        model.recomputeBounds();
        // Bounds were computed from the original element coordinates; recompute from
        // the transformed vertices so occupancy matches the rendered geometry.
        model.localBounds.setEmpty();
        for (ModelPart p : model.parts) {
            AABB b = new AABB();
            b.setEmpty();
            for (int i = 0; i < p.vertices.length; i += 12) {
                b.union(new AABB(p.vertices[i], p.vertices[i+1], p.vertices[i+2],
                                 p.vertices[i], p.vertices[i+1], p.vertices[i+2]));
            }
            p.bounds = b;
            model.localBounds.union(b);
        }
    }

    private static final class DisplayTransform {
        private final float sx, sy, sz;
        private final float tx, ty, tz;

        DisplayTransform(Map<String, Object> d) {
            float[] scale = vec(d.get("scale"));
            float[] translation = vec(d.get("translation"));
            sx = scale != null && scale.length > 0 ? scale[0] : 1f;
            sy = scale != null && scale.length > 1 ? scale[1] : 1f;
            sz = scale != null && scale.length > 2 ? scale[2] : 1f;
            tx = translation != null && translation.length > 0 ? translation[0] * BLOCK_UNIT : 0f;
            ty = translation != null && translation.length > 1 ? translation[1] * BLOCK_UNIT : 0f;
            tz = translation != null && translation.length > 2 ? translation[2] * BLOCK_UNIT : 0f;
        }

        float[] apply(float[] p) {
            return new float[]{p[0] * sx + tx, p[1] * sy + ty, p[2] * sz + tz};
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String,Object> asMap(Object o) {
        return o instanceof Map ? (Map<String,Object>) o : null;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> asList(Object o) {
        return o instanceof List ? (List<Object>) o : null;
    }

    private static float num(Object o) {
        if (o instanceof Number) return ((Number) o).floatValue();
        return Float.parseFloat(String.valueOf(o));
    }

    private static float[] vec(Object o) {
        List<Object> l = asList(o);
        if (l == null) return null;
        float[] r = new float[l.size()];
        for (int i = 0; i < l.size(); i++) r[i] = num(l.get(i));
        return r;
    }

    private static float[] floats(List<Float> l) {
        float[] r = new float[l.size()];
        for (int i = 0; i < r.length; i++) r[i] = l.get(i);
        return r;
    }

    private static int[] ints(List<Integer> l) {
        int[] r = new int[l.size()];
        for (int i = 0; i < r.length; i++) r[i] = l.get(i);
        return r;
    }
}
