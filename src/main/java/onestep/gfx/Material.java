package onestep.gfx;

import core.Json;
import onestep.assets.Assets;
import onestep.assets.Texture;
import onestep.assets.TextureRegion;
import onestep.core.GameException;
import onestep.math.Color;
import onestep.shader.Shader;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * PBR material description. Materials are CPU-side values plus stable texture handles;
 * no Vulkan object is created here. The shared HDR batch uses the colour factors and
 * scalar parameters; texture slots are retained for asset wiring and future shader stages.
 */
public final class Material {
    public enum AlphaMode { OPAQUE, CUTOUT, BLEND, ADDITIVE }
    public enum Preset { MATTE, GLOSSY, METAL, GLASS, WATER, FOLIAGE, SKIN, EMISSIVE, HOLOGRAM }

    private String name;
    private Texture albedoTexture, normalTexture, roughnessTexture, metallicTexture, aoTexture, emissiveTexture;
    /** Lazily built full-texture region used to atlas-map whole imported meshes. */
    private TextureRegion albedoRegion;
    private final Color albedo = new Color(1f, 1f, 1f, 1f);
    private final Color emissive = new Color(0f, 0f, 0f, 1f);
    private float roughness = 0.7f, metallic = 0f, ao = 1f, emissiveIntensity = 0f;
    private float alpha = 1f, cutoff = 0.5f;
    private AlphaMode alphaMode = AlphaMode.OPAQUE;
    private boolean doubleSided;
    /** Real screen-space frosted glass: refracts the already-rendered scene and takes scene lighting. */
    private boolean frostedGlass;
    private float refraction = 0.018f, frost = 0.4f;
    private final onestep.math.Vec2 uvScale = new onestep.math.Vec2(1f, 1f);
    private final onestep.math.Vec2 uvOffset = new onestep.math.Vec2();
    private final Map<String, Object> params = new LinkedHashMap<>();
    /** M5 compiled surface shader; nullable so legacy materials keep the shared pipeline. */
    private Shader shader;

    private Material(String name) { this.name = name == null || name.isBlank() ? "material" : name; }

    public static Material create() { return new Material("material"); }
    public static Material create(String name) { return new Material(name); }

    public String name() { return name; }
    public Material name(String value) { name = value; return this; }

    public Material albedo(Color color) {
        if (color != null) albedo.set(color.r, color.g, color.b, color.a);
        return this;
    }
    public Material albedo(Texture texture) {
        albedoTexture = texture;
        albedoRegion = texture == null ? null : new TextureRegion(texture);
        return this;
    }
    public Material normal(Texture texture) { normalTexture = texture; return this; }
    public Material roughness(float value) { roughness = Math.max(0.02f, Math.min(1f, value)); return this; }
    public Material roughness(Texture texture) { roughnessTexture = texture; return this; }
    public Material metallic(float value) { metallic = Math.max(0f, Math.min(1f, value)); return this; }
    public Material metallic(Texture texture) { metallicTexture = texture; return this; }
    public Material ao(Texture texture) { aoTexture = texture; return this; }
    public Material emissive(Color color, float intensity) {
        if (color != null) emissive.set(color.r, color.g, color.b, color.a);
        emissiveIntensity = Math.max(0f, intensity);
        return this;
    }
    public Material emissive(Texture texture, float intensity) {
        emissiveTexture = texture;
        emissiveIntensity = Math.max(0f, intensity);
        return this;
    }

    public Material alpha(float value) { alpha = Math.max(0f, Math.min(1f, value)); return this; }
    public Material alphaMode(AlphaMode mode) { alphaMode = mode == null ? AlphaMode.OPAQUE : mode; return this; }
    public Material cutoff(float value) { cutoff = Math.max(0f, Math.min(1f, value)); return this; }
    public Material doubleSided(boolean value) { doubleSided = value; return this; }

    /**
     * Enables the real frosted-glass surface model. The mesh is drawn after the opaque
     * scene, samples it through a frosted normal/refraction pattern, and is lit by the
     * same point/spot/sun lights as every other PBR surface.
     */
    public Material frostedGlass(boolean value) { frostedGlass = value; return this; }
    /** Maximum screen-space refraction offset, in UV units. */
    public Material refraction(float value) { refraction = Math.max(0f, Math.min(0.1f, value)); return this; }
    /** Frost blur radius, in UV units. */
    public Material frost(float value) { frost = Math.max(0f, Math.min(0.05f, value)); return this; }
    public Material uvScale(float x, float y) { uvScale.set(x, y); return this; }
    public Material uvOffset(float x, float y) { uvOffset.set(x, y); return this; }

    /**
     * M5 custom surface shader. The typed overload is the preferred entry point; the raw
     * {@code Object} overload remains source-compatible but rejects unrelated values.
     * Passing {@code null} clears the hook and restores the shared HDR pipeline.
     */
    public Material shader(Shader shader) { return shader((Object) shader); }

    public Material shader(Object shader) {
        if (shader != null && !(shader instanceof Shader)) {
            throw new GameException("Material.shader expects onestep.shader.Shader but got "
                    + shader.getClass().getSimpleName());
        }
        this.shader = (Shader) shader;
        params.put("shader", shader);
        return this;
    }

    /** The compiled M5 shader attached to this material, or {@code null} for the default pipeline. */
    public Shader shader() { return shader; }

    public Material set(String key, Object value) { params.put(Objects.requireNonNull(key), value); return this; }
    public Object get(String key) { return params.get(key); }

    public Material preset(Preset preset) {
        if (preset == null) return this;
        params.clear();
        albedo.set(1f, 1f, 1f, 1f);
        emissive.set(0f, 0f, 0f, 1f);
        roughness = 0.7f; metallic = 0f; ao = 1f; emissiveIntensity = 0f;
        alpha = 1f; cutoff = 0.5f; alphaMode = AlphaMode.OPAQUE; doubleSided = false;
        frostedGlass = false; refraction = 0.018f; frost = 0.4f;
        switch (preset) {
            case MATTE -> { roughness = 0.95f; }
            case GLOSSY -> { roughness = 0.18f; }
            case METAL -> { roughness = 0.25f; metallic = 1f; }
            case GLASS -> { roughness = 0.08f; alpha = 0.35f; alphaMode = AlphaMode.BLEND; doubleSided = true; frostedGlass = true; }
            case WATER -> { roughness = 0.12f; metallic = 0.15f; alpha = 0.72f; alphaMode = AlphaMode.BLEND; }
            case FOLIAGE -> { roughness = 0.85f; doubleSided = true; alphaMode = AlphaMode.CUTOUT; }
            case SKIN -> { roughness = 0.55f; albedo.set(0.86f, 0.66f, 0.54f, 1f); }
            case EMISSIVE -> { emissive.set(1f, 0.8f, 0.45f, 1f); emissiveIntensity = 2f; }
            case HOLOGRAM -> { albedo.set(0.2f, 0.8f, 1f, 0.5f); alphaMode = AlphaMode.ADDITIVE; alpha = 0.5f; doubleSided = true; }
        }
        return this;
    }

    public Color albedoColor() { return albedo; }
    public Color emissiveColor() { return emissive; }
    public Texture albedoTexture() { return albedoTexture; }
    /** Full-texture atlas region for this material's albedo, or {@code null} if untextured. */
    public TextureRegion albedoRegion() { return albedoRegion; }
    public Texture normalTexture() { return normalTexture; }
    public Texture roughnessTexture() { return roughnessTexture; }
    public Texture metallicTexture() { return metallicTexture; }
    public Texture aoTexture() { return aoTexture; }
    public Texture emissiveTexture() { return emissiveTexture; }
    public float roughness() { return roughness; }
    public float metallic() { return metallic; }
    public float ao() { return ao; }
    public float emissiveIntensity() { return emissiveIntensity; }
    public float alpha() { return alpha; }
    public float cutoff() { return cutoff; }
    public AlphaMode alphaMode() { return alphaMode; }
    public boolean doubleSided() { return doubleSided; }
    public boolean frostedGlass() { return frostedGlass; }
    public float refraction() { return refraction; }
    public float frost() { return frost; }
    public onestep.math.Vec2 uvScale() { return uvScale; }
    public onestep.math.Vec2 uvOffset() { return uvOffset; }

    /** Copies all values and texture references; params with mutable values are shared by reference. */
    public Material clone() {
        Material m = new Material(name + "_copy");
        m.albedoTexture = albedoTexture; m.normalTexture = normalTexture;
        m.albedoRegion = albedoTexture == null ? null : new TextureRegion(albedoTexture);
        m.roughnessTexture = roughnessTexture; m.metallicTexture = metallicTexture;
        m.aoTexture = aoTexture; m.emissiveTexture = emissiveTexture;
        m.albedo.set(albedo); m.emissive.set(emissive);
        m.roughness = roughness; m.metallic = metallic; m.ao = ao;
        m.emissiveIntensity = emissiveIntensity; m.alpha = alpha; m.cutoff = cutoff;
        m.alphaMode = alphaMode; m.doubleSided = doubleSided;
        m.frostedGlass = frostedGlass; m.refraction = refraction; m.frost = frost;
        m.uvScale.set(uvScale); m.uvOffset.set(uvOffset);
        m.params.putAll(params);
        m.shader = shader;
        return m;
    }

    /** Loads a small material JSON file. Texture paths are resolved through {@link Assets}. */
    public static Material load(String jsonPath) {
        try {
            Map<String, Object> root = Json.parseObject(Files.readString(Path.of(jsonPath)));
            Material m = create(text(root.get("name"), "material"));
            Object albedo = root.get("albedo");
            if (albedo instanceof String s) m.albedo(Assets.texture(s));
            else if (albedo instanceof Map<?, ?> c) m.albedo(color(c));
            if (root.get("normal") instanceof String s) m.normal(Assets.texture(s));
            if (root.get("roughness") instanceof Number n) m.roughness(n.floatValue());
            else if (root.get("roughness") instanceof String s) m.roughness(Assets.texture(s));
            if (root.get("metallic") instanceof Number n) m.metallic(n.floatValue());
            else if (root.get("metallic") instanceof String s) m.metallic(Assets.texture(s));
            if (root.get("ao") instanceof String s) m.ao(Assets.texture(s));
            if (root.get("emissive") instanceof String s) m.emissive(Assets.texture(s), number(root.get("emissiveIntensity"), 1f));
            else if (root.get("emissive") instanceof Map<?, ?> c) m.emissive(color(c), number(root.get("emissiveIntensity"), 1f));
            m.alpha(number(root.get("alpha"), 1f));
            m.cutoff(number(root.get("cutoff"), 0.5f));
            m.doubleSided(bool(root.get("doubleSided"), false));
            m.frostedGlass(bool(root.get("frostedGlass"), false));
            m.refraction(number(root.get("refraction"), 0.018f));
            m.frost(number(root.get("frost"), 0.4f));
            String mode = text(root.get("alphaMode"), "OPAQUE");
            try { m.alphaMode(AlphaMode.valueOf(mode.toUpperCase())); } catch (IllegalArgumentException ignored) { }
            if (root.get("uvScale") instanceof java.util.List<?> l && l.size() == 2)
                m.uvScale(number(l.get(0), 1f), number(l.get(1), 1f));
            if (root.get("uvOffset") instanceof java.util.List<?> l && l.size() == 2)
                m.uvOffset(number(l.get(0), 0f), number(l.get(1), 0f));
            String preset = text(root.get("preset"), null);
            if (preset != null) {
                try { m.preset(Preset.valueOf(preset.toUpperCase())); } catch (IllegalArgumentException ignored) { }
            }
            return m;
        } catch (IOException e) {
            throw new IllegalStateException("Failed to load material " + jsonPath, e);
        }
    }

    public Material save(String jsonPath) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("name", name);
        root.put("albedo", rgb(albedo));
        if (albedoTexture != null) root.put("albedoTexture", albedoTexture.path());
        if (normalTexture != null) root.put("normal", normalTexture.path());
        root.put("roughness", roughness);
        if (roughnessTexture != null) root.put("roughnessTexture", roughnessTexture.path());
        root.put("metallic", metallic);
        if (metallicTexture != null) root.put("metallicTexture", metallicTexture.path());
        if (aoTexture != null) root.put("ao", aoTexture.path());
        root.put("emissive", rgb(emissive));
        root.put("emissiveIntensity", emissiveIntensity);
        root.put("alpha", alpha);
        root.put("alphaMode", alphaMode.name());
        root.put("cutoff", cutoff);
        root.put("doubleSided", doubleSided);
        root.put("frostedGlass", frostedGlass);
        root.put("refraction", refraction);
        root.put("frost", frost);
        root.put("uvScale", new double[]{uvScale.x, uvScale.y});
        root.put("uvOffset", new double[]{uvOffset.x, uvOffset.y});
        try {
            Files.writeString(Path.of(jsonPath), Json.stringify(root));
        } catch (IOException e) {
            throw new IllegalStateException("Failed to save material " + jsonPath, e);
        }
        return this;
    }

    private static double[] rgb(Color c) { return new double[]{c.r, c.g, c.b, c.a}; }
    private static Color color(Object value) {
        if (!(value instanceof Map<?, ?> m)) return Color.WHITE;
        return Color.rgba(number(m.get("r"), 1f), number(m.get("g"), 1f), number(m.get("b"), 1f),
                number(m.get("a"), 1f));
    }
    private static float number(Object v, float fallback) { return v instanceof Number n ? n.floatValue() : fallback; }
    private static boolean bool(Object v, boolean fallback) { return v instanceof Boolean b ? b : fallback; }
    private static String text(Object v, String fallback) { return v instanceof String s ? s : fallback; }

    @Override public String toString() { return "Material(" + name + ")"; }
}
