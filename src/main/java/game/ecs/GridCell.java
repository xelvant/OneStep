package game.ecs;

/** Immutable chunk/voxel coordinate key. */
public final class GridCell {
    public final int x, y, z;
    public GridCell(int x, int y, int z) { this.x=x; this.y=y; this.z=z; }
    public static GridCell of(int x, int y, int z) { return new GridCell(x,y,z); }
    public GridCell add(GridCell o) { return new GridCell(x+o.x,y+o.y,z+o.z); }
    public GridCell sub(GridCell o) { return new GridCell(x-o.x,y-o.y,z-o.z); }

    @Override public boolean equals(Object o) {
        if (this == o) return true;
        if (o instanceof GridCell) {
            GridCell v = (GridCell) o;
            return x == v.x && y == v.y && z == v.z;
        }
        if (o instanceof Key) {
            Key k = (Key) o;
            return x == k.x && y == k.y && z == k.z;
        }
        return false;
    }

    @Override public int hashCode() { return hash(x, y, z); }

    static int hash(int x, int y, int z) {
        // Same mix as Objects.hash(x, y, z) without allocating the varargs int[].
        int result = 1;
        result = 31 * result + x;
        result = 31 * result + y;
        result = 31 * result + z;
        return result;
    }

    @Override public String toString() { return "("+x+","+y+","+z+")"; }

    /**
     * Mutable lookup key for HashMap.get. Map keys stay immutable GridCells; the
     * lookup object is never inserted, so per-frame queries allocate nothing.
     * Package-private because exposing a mutable key would be unsafe.
     */
    static final class Key {
        int x, y, z;

        Key set(int x, int y, int z) {
            this.x = x;
            this.y = y;
            this.z = z;
            return this;
        }

        @Override public int hashCode() { return hash(x, y, z); }

        @Override public boolean equals(Object o) {
            if (this == o) return true;
            if (o instanceof GridCell) {
                GridCell v = (GridCell) o;
                return x == v.x && y == v.y && z == v.z;
            }
            if (o instanceof Key) {
                Key k = (Key) o;
                return x == k.x && y == k.y && z == k.z;
            }
            return false;
        }
    }
}
