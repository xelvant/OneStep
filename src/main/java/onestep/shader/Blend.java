package onestep.shader;

/** Render-state blend mode recorded by {@link ShaderBuilder} and consumed by the renderer. */
public enum Blend {
    OPAQUE,
    ALPHA,
    ADD,
    MULTIPLY,
    PREMULT
}
