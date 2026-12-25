package onestep.internal.audio;

/** Pure audio math. Every method is allocation-free and deterministic. */
public final class AudioMath {
    private AudioMath() { }

    public enum DistanceModel { INVERSE, LINEAR, EXPONENT, INVERSE_CLAMPED, LINEAR_CLAMPED, EXPONENT_CLAMPED }

    public static float attenuation(DistanceModel model, float distance, float ref, float max, float rolloff) {
        ref = Math.max(0.0001f, ref);
        max = Math.max(ref + 0.0001f, max);
        float d = Math.max(0f, distance);
        float gain;
        switch (model) {
            case LINEAR, LINEAR_CLAMPED -> gain = 1f - rolloff * (d - ref) / (max - ref);
            case EXPONENT, EXPONENT_CLAMPED -> gain = (float) Math.pow(Math.max(0.0001f, d / ref), -rolloff);
            case INVERSE, INVERSE_CLAMPED -> gain = ref / (ref + rolloff * Math.max(0f, d - ref));
            default -> gain = 1f;
        }
        if (model == DistanceModel.LINEAR_CLAMPED || model == DistanceModel.EXPONENT_CLAMPED
                || model == DistanceModel.INVERSE_CLAMPED) {
            return clamp(gain, 0f, 1f);
        }
        return Math.max(0f, gain);
    }

    /** Equal-power pan. Returns a value in [0, 2] where index 0 is left and 1 is right. */
    public static void pan(float pan, float[] out) {
        float p = clamp(pan, -1f, 1f);
        float angle = (p + 1f) * (float) Math.PI * 0.25f;
        out[0] = (float) Math.cos(angle);
        out[1] = (float) Math.sin(angle);
    }

    /** OpenAL cone gain, using the angle between the source forward vector and listener direction. */
    public static float cone(float angleRad, float innerRad, float outerRad, float outerGain) {
        if (angleRad <= innerRad) return 1f;
        if (angleRad >= outerRad) return clamp(outerGain, 0f, 1f);
        float t = (angleRad - innerRad) / Math.max(0.0001f, outerRad - innerRad);
        return 1f + (clamp(outerGain, 0f, 1f) - 1f) * t;
    }

    /** Doppler pitch ratio. Positive radial speed means the source moves toward the listener. */
    public static float doppler(float radialSpeed, float speedOfSound, float sourceFactor, float listenerFactor) {
        float c = Math.max(1f, speedOfSound);
        float denominator = c - radialSpeed * sourceFactor;
        return clamp(c / Math.max(1f, denominator) + listenerFactor * radialSpeed / c, 0.25f, 4f);
    }

    /** Approximate EFX band gains. Returns {gain, gainlf, gainhf}. */
    public static void filter(float lowpassHz, float highpassHz, float sampleRate, float[] out) {
        float nyquist = Math.max(1f, sampleRate * 0.5f);
        float lpf = clamp(lowpassHz <= 0f ? 1f : lowpassHz / nyquist, 0f, 1f);
        float hpf = highpassHz <= 0f ? 0f : clamp(1f - highpassHz / nyquist, 0f, 1f);
        out[0] = 1f;
        out[1] = hpf;
        out[2] = lpf;
    }

    public static float smooth(float current, float target, float dt, float timeConstant) {
        if (timeConstant <= 0f) return target;
        float a = 1f - (float) Math.exp(-dt / timeConstant);
        return current + (target - current) * a;
    }

    public static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}
