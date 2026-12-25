package onestep.shader;

/** The pipeline stage a generated shader is intended for. */
public enum ShaderKind {
    SURFACE,
    UNLIT,
    SPRITE,
    POST,
    PARTICLE,
    VERTEX,
    COMPUTE,
    FROM_GLSL
}
