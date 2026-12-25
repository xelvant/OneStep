package onestep.io;

/** Shared safety limits for every M7 parser. Game code can tighten these globally. */
public final class IoLimits {
    public static int maxImageDimension = 16384;
    public static long maxDecodedBytes = 1L << 30;
    public static long maxInflateBytes = 1L << 30;
    public static int maxNestingDepth = 128;
    public static int maxElements = 1_000_000;
    public static int maxStringBytes = 16 * 1024 * 1024;
    public static int maxArchiveEntries = 100_000;

    private IoLimits() { }

    public static void checkDimension(int w, int h, String file) {
        if (w <= 0 || h <= 0) {
            throw new onestep.core.GameException(file + ": invalid image dimensions " + w + "x" + h);
        }
        if (w > maxImageDimension || h > maxImageDimension) {
            throw new onestep.core.GameException(file + ": image dimension " + w + "x" + h
                    + " exceeds limit " + maxImageDimension);
        }
    }

    public static void checkBytes(long bytes, String file) {
        if (bytes < 0 || bytes > maxDecodedBytes) {
            throw new onestep.core.GameException(file + ": decoded size " + bytes
                    + " exceeds limit " + maxDecodedBytes);
        }
    }
}
