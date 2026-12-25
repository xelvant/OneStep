package onestep.shader;

/** Draw ordering bucket for generated shader pipelines. */
public enum Queue {
    OPAQUE,
    CUTOUT,
    TRANSPARENT,
    OVERLAY
}
