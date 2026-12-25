package core;

/**
 * PBR material description. Texture fields are indices into a TextureAtlas
 * (or -1 if unused). Scalar factors multiply the sampled texture values.
 */
public class Material {
    /** Alpha handling. Opaque ignores texture alpha, cutout discards, blend alpha-composites. */
    public static final int ALPHA_OPAQUE = 0;
    public static final int ALPHA_CUTOUT = 1;
    public static final int ALPHA_BLEND = 2;

    public String name;

    // Texture indices (into atlas). -1 = none.
    public int albedo = -1;
    public int normal = -1;
    public int roughness = -1;
    public int metallic = -1;
    public int ao = -1;
    public int emissive = -1;

    /** Source image paths, kept so the atlas can be rebuilt after imports. */
    public String albedoPath;
    public String normalPath;
    public String roughnessPath;
    public String metallicPath;
    public String aoPath;
    public String emissivePath;

    // Scalar factors
    public float roughnessFactor = 1.0f;
    public float metallicFactor = 0.0f;
    public float aoFactor = 1.0f;
    public float[] albedoFactor = {1f, 1f, 1f, 1f};
    public float[] emissiveFactor = {0f, 0f, 0f};

    /** ALPHA_OPAQUE / ALPHA_CUTOUT / ALPHA_BLEND. */
    public int alphaMode = ALPHA_OPAQUE;
    /** Cutout threshold, used only when alphaMode == ALPHA_CUTOUT. */
    public float alphaCutoff = 0.5f;

    /** Additive emissive term for imported materials that opt in via emissive maps/factors. */
    public float emissiveStrength = 0f;

    // For future: reflection/IBL handle, path-tracing material id, etc.
    public int materialId = -1;
}