package onestep.internal.gpu;

/**
 * Signed-distance-field baker for monochrome glyph masks. Uses a two-pass 8-neighbour
 * chamfer transform: small glyph masks need only an approximate Euclidean distance, and
 * the simple loops avoid the exact-EDT JIT path that is unstable on the shipped JDK.
 */
public final class SdfBaker {
    private static final float LARGE = 1e9f;
    private static final float DIAGONAL = 1.41421356f;

    private SdfBaker() { }

    /** Converts an 8-bit alpha mask into an RGBA image with the SDF in all channels. */
    public static byte[] bake(byte[] alpha, int width, int height, float spreadPixels) {
        int count = width * height;
        float[] toOutside = new float[count];
        float[] toInside = new float[count];
        for (int i = 0; i < count; i++) {
            boolean solid = i < alpha.length && (alpha[i] & 0xFF) > 127;
            toOutside[i] = solid ? LARGE : 0f;
            toInside[i] = solid ? 0f : LARGE;
        }
        chamfer(toOutside, width, height);
        chamfer(toInside, width, height);

        byte[] rgba = new byte[count * 4];
        float scale = 1f / Math.max(1f, 2f * spreadPixels);
        for (int i = 0; i < count; i++) {
            // Positive inside the glyph; 0.5 is the edge in the fragment shader.
            float signed = toOutside[i] - toInside[i];
            int v = Math.max(0, Math.min(255, Math.round((0.5f + signed * scale) * 255f)));
            rgba[i * 4] = (byte) v;
            rgba[i * 4 + 1] = (byte) v;
            rgba[i * 4 + 2] = (byte) v;
            rgba[i * 4 + 3] = (byte) v;
        }
        return rgba;
    }

    private static void chamfer(float[] d, int width, int height) {
        for (int y = 0; y < height; y++) {
            int row = y * width;
            for (int x = 0; x < width; x++) {
                int i = row + x;
                if (x > 0) d[i] = Math.min(d[i], d[i - 1] + 1f);
                if (y > 0) {
                    d[i] = Math.min(d[i], d[i - width] + 1f);
                    if (x > 0) d[i] = Math.min(d[i], d[i - width - 1] + DIAGONAL);
                    if (x + 1 < width) d[i] = Math.min(d[i], d[i - width + 1] + DIAGONAL);
                }
            }
        }
        for (int y = height - 1; y >= 0; y--) {
            int row = y * width;
            for (int x = width - 1; x >= 0; x--) {
                int i = row + x;
                if (x + 1 < width) d[i] = Math.min(d[i], d[i + 1] + 1f);
                if (y + 1 < height) {
                    d[i] = Math.min(d[i], d[i + width] + 1f);
                    if (x > 0) d[i] = Math.min(d[i], d[i + width - 1] + DIAGONAL);
                    if (x + 1 < width) d[i] = Math.min(d[i], d[i + width + 1] + DIAGONAL);
                }
            }
        }
    }
}
