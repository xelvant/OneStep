package game;

import core.Json;

import java.util.List;
import java.util.Map;

public class BlockDefinition {
    public String name;
    public float[] hitboxMin = {-0.5f,-0.5f,-0.5f};
    public float[] hitboxMax = {0.5f,0.5f,0.5f};
    /** Texture index for each of the 6 faces. */
    public int[] faceTextures = {0,0,0,0,0,0};
    public String meshType = "block"; // block, slab, slope, sphere

    // Material texture paths (resolved to atlas indices at load time)
    public String matAlbedoPath;
    public String matNormalPath;
    public String matRoughnessPath;
    public String matMetallicPath;
    public String matAoPath;
    public String matEmissivePath;

    public static BlockDefinition fromJson(String json) {
        Map<String,Object> obj = Json.parseObject(json);
        BlockDefinition bd = new BlockDefinition();
        if (obj.containsKey("name")) bd.name = (String) obj.get("name");
        if (obj.containsKey("meshType")) bd.meshType = (String) obj.get("meshType");
        if (obj.containsKey("hitbox")) {
            Map<String,Object> hb = (Map<String,Object>) obj.get("hitbox");
            bd.hitboxMin = toFloatArray((List<Object>) hb.get("min"));
            bd.hitboxMax = toFloatArray((List<Object>) hb.get("max"));
        }
        if (obj.containsKey("faces")) {
            List<Object> f = (List<Object>) obj.get("faces");
            for (int i = 0; i < 6 && i < f.size(); i++) {
                Object v = f.get(i);
                if (v instanceof Number) bd.faceTextures[i] = ((Number) v).intValue();
            }
        }
        if (obj.containsKey("material")) {
            Map<String,Object> m = (Map<String,Object>) obj.get("material");
            bd.matAlbedoPath = asString(m.get("albedo"));
            bd.matNormalPath = asString(m.get("normal"));
            bd.matRoughnessPath = asString(m.get("roughness"));
            bd.matMetallicPath = asString(m.get("metallic"));
            bd.matAoPath = asString(m.get("ao"));
            bd.matEmissivePath = asString(m.get("emissive"));
        }
        return bd;
    }

    public static BlockDefinition load(String path) {
        return fromJson(Json.readResource(path));
    }

    private static String asString(Object o) {
        if (o == null) return null;
        if (o instanceof String) return (String) o;
        return null; // numbers are no longer used; paths only
    }

    private static float[] toFloatArray(List<Object> list) {
        float[] a = new float[list.size()];
        for (int i = 0; i < list.size(); i++) a[i] = ((Number) list.get(i)).floatValue();
        return a;
    }
}