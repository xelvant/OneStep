package onestep.audio;

/** Distance attenuation laws. CLAMPED variants never exceed unity gain. */
public enum DistanceModel {
    INVERSE, LINEAR, EXPONENT, INVERSE_CLAMPED, LINEAR_CLAMPED, EXPONENT_CLAMPED
}
