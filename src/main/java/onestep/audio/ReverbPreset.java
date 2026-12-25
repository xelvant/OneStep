package onestep.audio;

/**
 * Acoustic parameter sets only. These are room-shape descriptions, not game content:
 * the game decides when and where a zone applies.
 */
public enum ReverbPreset {
    GENERIC(1f, 1f, 0.7f, 0.89f, 1.2f, 0.83f, 0.05f, 0.02f, 0.12f, 0.02f, 0.95f, 1f),
    ROOM(1f, 1f, 0.6f, 0.76f, 0.55f, 0.68f, 0.08f, 0.012f, 0.10f, 0.008f, 0.96f, 1f),
    CAVE(0.95f, 0.85f, 0.72f, 0.55f, 4.6f, 0.62f, 0.10f, 0.03f, 0.22f, 0.02f, 0.90f, 1.1f),
    HALL(1f, 1f, 0.68f, 0.82f, 2.9f, 0.78f, 0.07f, 0.02f, 0.18f, 0.015f, 0.94f, 1f),
    FOREST(0.7f, 0.9f, 0.55f, 0.5f, 1.8f, 0.45f, 0.03f, 0.01f, 0.06f, 0.005f, 0.9f, 0.8f),
    DAMP(0.6f, 0.5f, 0.55f, 0.25f, 2.2f, 0.35f, 0.02f, 0.005f, 0.08f, 0.004f, 0.75f, 0.6f),
    ARENA(1f, 1f, 0.7f, 0.85f, 5.5f, 0.88f, 0.06f, 0.04f, 0.25f, 0.03f, 0.92f, 1f),
    OUTDOORS(0.4f, 1f, 0.4f, 0.35f, 0.25f, 0.4f, 0.01f, 0.005f, 0.02f, 0.002f, 0.9f, 0.5f),
    TUNNEL(0.95f, 0.8f, 0.7f, 0.6f, 3.4f, 0.7f, 0.12f, 0.025f, 0.2f, 0.018f, 0.9f, 1.1f);

    public final float density, diffusion, gain, gainHf, decay, decayHfRatio;
    public final float reflectionsGain, reflectionsDelay, lateGain, lateDelay, airAbsorption, rolloff;

    ReverbPreset(float density, float diffusion, float gain, float gainHf, float decay,
                 float decayHfRatio, float reflectionsGain, float reflectionsDelay,
                 float lateGain, float lateDelay, float airAbsorption, float rolloff) {
        this.density = density; this.diffusion = diffusion; this.gain = gain; this.gainHf = gainHf;
        this.decay = decay; this.decayHfRatio = decayHfRatio;
        this.reflectionsGain = reflectionsGain; this.reflectionsDelay = reflectionsDelay;
        this.lateGain = lateGain; this.lateDelay = lateDelay;
        this.airAbsorption = airAbsorption; this.rolloff = rolloff;
    }

    public float[] params() {
        return new float[]{density, diffusion, gain, gainHf, decay, decayHfRatio,
                reflectionsGain, reflectionsDelay, lateGain, lateDelay, airAbsorption, rolloff};
    }
}
