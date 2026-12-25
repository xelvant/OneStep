package onestep.internal.gpu;

/** Pure per-frame byte budget. Kept separate from Vulkan so it can be unit-tested headless. */
public final class UploadBudget {
    private final long budget;
    private long used;
    private long peak;

    public UploadBudget(long budget) {
        if (budget <= 0) throw new IllegalArgumentException("budget must be positive");
        this.budget = budget;
    }

    public long budget() { return budget; }
    public long used() { return used; }
    public long remaining() { return budget - used; }
    public long peak() { return peak; }

    /** Uploads are rounded up to a 4-byte offset; RGBA8 rows are naturally aligned. */
    public static long aligned(long bytes) { return (bytes + 3L) & ~3L; }

    public boolean fits(long bytes) {
        return bytes >= 0 && aligned(bytes) <= remaining();
    }

    /** Reserves bytes and returns the staging-buffer offset. */
    public long reserve(long bytes) {
        if (!fits(bytes)) throw new IllegalStateException("upload budget exhausted: " + bytes);
        long offset = used;
        used += aligned(bytes);
        if (used > peak) peak = used;
        return offset;
    }

    public void reset() { used = 0; }
    public void resetPeak() { peak = 0; }

    @Override public String toString() {
        return "budget=" + budget + " used=" + used + " peak=" + peak;
    }
}
