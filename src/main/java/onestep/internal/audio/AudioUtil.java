package onestep.internal.audio;

/** Allocation-free PCM helpers used by Sound, Synth and Audio tools. */
public final class AudioUtil {
    private AudioUtil() { }

    public static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    public static float dbToGain(float db) {
        return db <= -60f ? 0f : (float) Math.pow(10.0, db / 20.0);
    }

    public static float gainToDb(float gain) {
        return gain <= 0f ? -60f : (float) (20.0 * Math.log10(gain));
    }

    /** Downmixes any channel count to mono or stereo. Mono output is a plain average. */
    public static float[] downmix(float[] src, int srcChannels, int targetChannels) {
        if (srcChannels == targetChannels) return src;
        int frames = src.length / srcChannels;
        float[] out = new float[frames * targetChannels];
        for (int i = 0; i < frames; i++) {
            int s = i * srcChannels, d = i * targetChannels;
            if (targetChannels == 1) {
                float sum = 0f;
                for (int c = 0; c < srcChannels; c++) sum += src[s + c];
                out[d] = sum / srcChannels;
            } else {
                float l = src[s];
                float r = srcChannels > 1 ? src[s + 1] : src[s];
                if (srcChannels >= 3) {
                    float centre = src[s + 2];
                    l += centre * 0.70710678f;
                    r += centre * 0.70710678f;
                }
                if (srcChannels >= 6) {
                    l += src[s + 4] * 0.5f;
                    r += src[s + 5] * 0.5f;
                }
                float scale = 1f / Math.max(1f, srcChannels * 0.5f);
                out[d] = l * scale;
                out[d + 1] = r * scale;
            }
        }
        return out;
    }

    /** Linear resample. Returns a new array; used by tools, never per frame. */
    public static float[] resample(float[] src, int channels, int srcRate, int dstRate) {
        if (srcRate == dstRate) return src.clone();
        int frames = src.length / channels;
        int outFrames = Math.max(1, (int) Math.round(frames * ((double) dstRate / srcRate)));
        float[] out = new float[outFrames * channels];
        double step = (double) frames / outFrames;
        for (int i = 0; i < outFrames; i++) {
            double pos = i * step;
            int a = (int) pos, b = Math.min(frames - 1, a + 1);
            float t = (float) (pos - a);
            for (int c = 0; c < channels; c++) {
                float v0 = src[a * channels + c], v1 = src[b * channels + c];
                out[i * channels + c] = v0 + (v1 - v0) * t;
            }
        }
        return out;
    }

    public static void normalize(float[] pcm) {
        float peak = 0f;
        for (float v : pcm) peak = Math.max(peak, Math.abs(v));
        if (peak < 1e-9f || peak <= 1f) return;
        float scale = 1f / peak;
        for (int i = 0; i < pcm.length; i++) pcm[i] *= scale;
    }

    public static float[] copyTrim(float[] src, int channels, int fromFrame, int toFrame) {
        int frames = src.length / channels;
        fromFrame = Math.max(0, Math.min(frames, fromFrame));
        toFrame = Math.max(fromFrame, Math.min(frames, toFrame));
        float[] out = new float[(toFrame - fromFrame) * channels];
        System.arraycopy(src, fromFrame * channels, out, 0, out.length);
        return out;
    }

    public static float[] mix(float[] a, float[] b, float aGain, float bGain) {
        int n = Math.max(a.length, b.length);
        float[] out = new float[n];
        for (int i = 0; i < n; i++) {
            float av = i < a.length ? a[i] : 0f;
            float bv = i < b.length ? b[i] : 0f;
            out[i] = clamp(av * aGain + bv * bGain, -1f, 1f);
        }
        return out;
    }

    /** Deterministic 32-bit xorshift used by synth/variant/Sfx RNG paths. */
    public static final class Rng {
        private int state;
        public Rng(long seed) { state = (int) (seed == 0 ? 0x9E3779B9L : seed); }
        public float nextFloat() {
            int x = state;
            x ^= x << 13; x ^= x >>> 17; x ^= x << 5;
            state = x;
            return ((x >>> 8) & 0xFFFFFF) / (float) 0x1000000;
        }
        public float range(float lo, float hi) { return lo + (hi - lo) * nextFloat(); }
    }
}
