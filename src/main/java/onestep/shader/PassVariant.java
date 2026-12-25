package onestep.shader;

/** Named pass variants that a generated shader may be compiled for. */
public enum PassVariant {
    HDR, SHADOW_SUN, SHADOW_SPOT, SHADOW_POINT, SPRITE, PARTICLE,
    POST_HDR, POST_LDR, CANVAS
}
