package onestep.shader;

import onestep.core.GameException;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** Chainable declaration of a shader graph's output sockets. */
public final class ShaderOutput {
    public static final String ALBEDO = "albedo";
    public static final String ALPHA = "alpha";
    public static final String NORMAL = "normal";
    public static final String ROUGHNESS = "roughness";
    public static final String METALLIC = "metallic";
    public static final String AO = "ao";
    public static final String EMISSIVE = "emissive";
    public static final String ALPHA_CLIP = "alphaClip";
    public static final String VERTEX_OFFSET = "vertexOffset";
    public static final String WORLD_POSITION_OFFSET = "worldPositionOffset";
    public static final String SUBSURFACE = "subsurface";
    public static final String SPECULAR_TINT = "specularTint";
    public static final String CLEARCOAT = "clearcoat";
    public static final String CLEARCOAT_ROUGHNESS = "clearcoatRoughness";
    public static final String SHEEN = "sheen";
    public static final String ANISOTROPY = "anisotropy";
    public static final String ANISOTROPY_DIR = "anisotropyDir";
    public static final String OPACITY_MASK = "opacityMask";
    public static final String COLOR = "color";

    private final ShaderBuilder builder;
    private final Map<String, Node> values = new LinkedHashMap<>();

    ShaderOutput(ShaderBuilder builder) { this.builder = builder; }

    private ShaderOutput put(String key, Node node) {
        if (node == null) throw new GameException("Shader output '" + key + "' cannot be null");
        if (node.type().isSampler() || node.type().isMatrix()) {
            throw new GameException("Shader output '" + key + "' cannot be " + node.type()
                    + " (created at " + node.javaLocation() + ")");
        }
        values.put(key, node);
        return this;
    }

    public ShaderOutput albedo(Node n) { return put(ALBEDO, n); }
    public ShaderOutput alpha(Node n) { return put(ALPHA, n); }
    public ShaderOutput normal(Node n) { return put(NORMAL, n); }
    public ShaderOutput roughness(Node n) { return put(ROUGHNESS, n); }
    public ShaderOutput metallic(Node n) { return put(METALLIC, n); }
    public ShaderOutput ao(Node n) { return put(AO, n); }

    public ShaderOutput emissive(Node n) { return put(EMISSIVE, n); }
    public ShaderOutput emissive(Node n, float intensity) {
        return put(EMISSIVE, intensity == 1f ? n : n.mul(intensity));
    }

    public ShaderOutput alphaClip(Node mask, float cutoff) {
        builder.setAlphaClipCutoff(cutoff);
        return put(ALPHA_CLIP, mask);
    }

    public ShaderOutput vertexOffset(Node n) { return put(VERTEX_OFFSET, n); }
    public ShaderOutput worldPositionOffset(Node n) { return put(WORLD_POSITION_OFFSET, n); }
    public ShaderOutput subsurface(Node n) { return put(SUBSURFACE, n); }
    public ShaderOutput specularTint(Node n) { return put(SPECULAR_TINT, n); }

    public ShaderOutput clearcoat(Node n) { return put(CLEARCOAT, n); }
    public ShaderOutput clearcoat(Node n, float roughness) {
        put(CLEARCOAT_ROUGHNESS, builder.f(roughness));
        return put(CLEARCOAT, n);
    }

    public ShaderOutput sheen(Node n) { return put(SHEEN, n); }
    public ShaderOutput anisotropy(Node strength, Node direction) {
        put(ANISOTROPY_DIR, direction);
        return put(ANISOTROPY, strength);
    }
    public ShaderOutput opacityMask(Node n) { return put(OPACITY_MASK, n); }
    public ShaderOutput color(Node n) { return put(COLOR, n); }

    /** Used by the vertex-only kind as its dedicated displacement output. */
    public ShaderOutput vertex(Node n) { return put("vertexOutput", n); }

    public Map<String, Node> values() { return Collections.unmodifiableMap(values); }
    public Node get(String key) { return values.get(key); }
    public boolean has(String key) { return values.containsKey(key); }
}
