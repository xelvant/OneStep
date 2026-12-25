package onestep.internal.gpu;

/** Headless atlas padding / mip-bleed math shared by TexturePage and its tests. */
public final class AtlasMath {
    /** Default atlas page is 2048x2048 RGBA8. */
    public static final int PAGE_SIZE = 2048;
    /** Each slot is surrounded by this many texels of copied border. */
    public static final int PADDING = 32;
    /**
     * Atlas pages use 4 mip levels (0..3). At mip 3 one bilinear tap spans 16 texels,
     * half of the 32-texel padding, so a tap can never reach a neighbouring slot.
     * Dedicated images may use more levels.
     */
    public static final int ATLAS_MIP_LEVELS = 4;
    /** Textures at or below this size share an atlas page. */
    public static final int ATLAS_THRESHOLD = 256;

    private AtlasMath() { }

    public record Rect(int x, int y, int width, int height) {
        public int right() { return x + width; }
        public int bottom() { return y + height; }
    }

    public static Rect padded(int x, int y, int width, int height) {
        return new Rect(x - PADDING, y - PADDING,
                width + 2 * PADDING, height + 2 * PADDING);
    }

    public static boolean fitsPage(int x, int y, int width, int height, int pageWidth, int pageHeight) {
        Rect r = padded(x, y, width, height);
        return r.x() >= 0 && r.y() >= 0 && r.right() <= pageWidth && r.bottom() <= pageHeight;
    }

    /** Number of texels one bilinear tap can span at a mip level (2x2 taps). */
    public static int bilinearFootprint(int mipLevel) {
        return 2 * (1 << mipLevel);
    }

    /** True when even the widest bilinear tap stays strictly inside the border. */
    public static boolean bleedFree(int padding, int mipLevels) {
        if (mipLevels <= 0) return true;
        return bilinearFootprint(mipLevels - 1) < padding;
    }

    /**
     * UVs actually handed to the renderer: inset by half a texel at mip 0, scaled with
     * the mip level. The atlas stores padding, but the sampled rect stays inside the
     * original texture, so no level can leak a neighbour's texels.
     */
    public static float[] safeUv(int x, int y, int width, int height,
                                 int pageWidth, int pageHeight, int mipLevel) {
        float inset = 0.5f * (1 << mipLevel);
        return new float[]{
                (x + inset) / pageWidth,
                (y + inset) / pageHeight,
                (x + width - inset) / pageWidth,
                (y + height - inset) / pageHeight
        };
    }
}
