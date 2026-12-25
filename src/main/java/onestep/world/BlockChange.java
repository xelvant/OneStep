package onestep.world;

/**
 * Immutable snapshot of one voxel edit. {@code before}/{@code after} are detached
 * {@link PlacedBlock} copies, so listeners may keep them after the world changes again.
 * A {@code null} side means the voxel was empty. Undo/redo emits these events but never
 * invokes gameplay {@code onPlace}/{@code onBreak} callbacks.
 */
public final class BlockChange {
    public final int vx, vy, vz;
    public final PlacedBlock before;
    public final PlacedBlock after;

    public BlockChange(int vx, int vy, int vz, PlacedBlock before, PlacedBlock after) {
        this.vx = vx; this.vy = vy; this.vz = vz;
        this.before = copy(before);
        this.after = copy(after);
    }

    private static PlacedBlock copy(PlacedBlock b) {
        if (b == null) return null;
        PlacedBlock out = new PlacedBlock();
        out.copyFrom(b);
        return out;
    }

    public int vx() { return vx; }
    public int vy() { return vy; }
    public int vz() { return vz; }
    public PlacedBlock before() { return before; }
    public PlacedBlock after() { return after; }
    public boolean wasPlacement() { return before == null && after != null; }
    public boolean wasRemoval() { return before != null && after == null; }

    @Override public String toString() {
        return "BlockChange(" + vx + "," + vy + "," + vz + " "
                + (before == null ? "empty" : before.type.name) + " -> "
                + (after == null ? "empty" : after.type.name) + ")";
    }
}
