package game.ecs;

/**
 * One mesh section of a model. Geometry is kept in plain arrays so the Vulkan uploader can
 * convert it to the engine's vertex format without this package depending on Vulkan classes.
 */
public final class ModelPart {
    public String name;
    /** Texture-variable index from the source asset; remapped to a material slot on upload. */
    public int materialIndex;
    /** Interleaved pos(3), uv(2), normal(3), tangent(3), material(1) = 12 floats per vertex. */
    public float[] vertices;
    public int[] indices;
    public AABB bounds;
}
