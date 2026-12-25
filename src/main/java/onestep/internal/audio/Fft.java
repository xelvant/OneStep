package onestep.internal.audio;

/** Small radix-2 FFT with reusable buffers. No allocation in transform(). */
public final class Fft {
    private final int size;
    private final int[] reverse;
    private final float[] cos;
    private final float[] sin;

    public Fft(int bins) {
        if (bins <= 0 || (bins & (bins - 1)) != 0) throw new IllegalArgumentException("FFT bins must be a power of two");
        this.size = bins;
        reverse = new int[bins];
        cos = new float[bins / 2];
        sin = new float[bins / 2];
        int bits = Integer.numberOfTrailingZeros(bins);
        for (int i = 0; i < bins; i++) {
            int r = 0;
            for (int b = 0; b < bits; b++) if ((i & (1 << b)) != 0) r |= 1 << (bits - 1 - b);
            reverse[i] = r;
        }
        for (int i = 0; i < bins / 2; i++) {
            cos[i] = (float) Math.cos(-2.0 * Math.PI * i / bins);
            sin[i] = (float) Math.sin(-2.0 * Math.PI * i / bins);
        }
    }

    public int size() { return size; }

    public void transform(float[] re, float[] im) {
        if (re.length < size || im.length < size) throw new IllegalArgumentException("FFT buffers too small");
        for (int i = 0; i < size; i++) {
            int j = reverse[i];
            if (j > i) {
                float tr = re[i]; re[i] = re[j]; re[j] = tr;
                float ti = im[i]; im[i] = im[j]; im[j] = ti;
            }
        }
        for (int len = 2; len <= size; len <<= 1) {
            int half = len >> 1, step = size / len;
            for (int i = 0; i < size; i += len) {
                for (int j = 0, k = 0; j < half; j++, k += step) {
                    int a = i + j, b = a + half;
                    float wr = cos[k], wi = sin[k];
                    float vr = re[b] * wr - im[b] * wi;
                    float vi = re[b] * wi + im[b] * wr;
                    re[b] = re[a] - vr; im[b] = im[a] - vi;
                    re[a] += vr; im[a] += vi;
                }
            }
        }
    }

    /** Fills out[0..size/2] with Hann-windowed magnitudes from the first size samples. */
    public void magnitudes(float[] input, int offset, float[] re, float[] im, float[] out) {
        for (int i = 0; i < size; i++) {
            float window = 0.5f - 0.5f * (float) Math.cos(2.0 * Math.PI * i / (size - 1));
            re[i] = input[offset + i] * window;
            im[i] = 0f;
        }
        transform(re, im);
        for (int i = 0; i < out.length; i++) {
            out[i] = (float) Math.sqrt(re[i] * re[i] + im[i] * im[i]);
        }
    }
}
