package onestep.internal;

import game.ecs.Vec3f;
import org.joml.Matrix4f;
import org.lwjgl.vulkan.VkCommandBuffer;

/**
 * Internal hook for geometry that must be rendered into a legacy shadow map.
 *
 * <p>The legacy Renderer owns the depth render passes, pipelines and descriptor sets.
 * A caster only records draw commands into the already-bound pass. All arguments are
 * supplied by the caller; implementations must not allocate or perform IO while
 * recording.</p>
 */
public interface ShadowCaster {
    /** Records geometry into the sun shadow map with the given light view-projection. */
    void recordSun(VkCommandBuffer cmd, Matrix4f lightViewProj);

    /** Records geometry into spot shadow-map array layer {@code layerIndex}. */
    void recordSpot(VkCommandBuffer cmd, int layerIndex, Matrix4f lightViewProj);

    /** Records geometry into one face of a point-light cube-array shadow map. */
    void recordPoint(VkCommandBuffer cmd, int lightIndex, int faceIndex,
                     Matrix4f lightViewProj, Vec3f lightPos, float lightRadius);
}
