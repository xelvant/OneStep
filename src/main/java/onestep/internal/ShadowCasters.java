package onestep.internal;

import game.ecs.Vec3f;
import org.joml.Matrix4f;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.util.ArrayList;
import java.util.List;

/**
 * Process-wide registry of additional shadow casters.
 *
 * <p>Registration normally happens during renderer setup and removal during shutdown.
 * Recording is an indexed loop so the per-frame path performs no heap allocation.</p>
 */
public final class ShadowCasters {
    private static final List<ShadowCaster> CASTERS = new ArrayList<>();
    /**
     * Descriptor set bound in the currently active shadow pass. The legacy Renderer sets
     * this immediately before notifying casters; casters must not cache it across frames.
     */
    private static long currentDescriptorSet;

    private ShadowCasters() { }

    public static void setCurrentDescriptorSet(long descriptorSet) {
        currentDescriptorSet = descriptorSet;
    }

    public static long currentDescriptorSet() { return currentDescriptorSet; }

    public static void register(ShadowCaster caster) {
        if (caster == null || CASTERS.contains(caster)) return;
        CASTERS.add(caster);
    }

    public static void unregister(ShadowCaster caster) {
        if (caster == null) return;
        CASTERS.remove(caster);
    }

    public static void recordSun(VkCommandBuffer cmd, Matrix4f lightViewProj) {
        for (int i = 0; i < CASTERS.size(); i++) CASTERS.get(i).recordSun(cmd, lightViewProj);
    }

    public static void recordSpot(VkCommandBuffer cmd, int layerIndex, Matrix4f lightViewProj) {
        for (int i = 0; i < CASTERS.size(); i++) {
            CASTERS.get(i).recordSpot(cmd, layerIndex, lightViewProj);
        }
    }

    public static void recordPoint(VkCommandBuffer cmd, int lightIndex, int faceIndex,
                                   Matrix4f lightViewProj, Vec3f lightPos, float lightRadius) {
        for (int i = 0; i < CASTERS.size(); i++) {
            CASTERS.get(i).recordPoint(cmd, lightIndex, faceIndex,
                    lightViewProj, lightPos, lightRadius);
        }
    }
}
