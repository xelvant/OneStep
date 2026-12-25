package onestep.world;

import onestep.math.Aabb;

/** A block placed at a voxel-grid minimum corner. Instances are reused by out-parameter queries. */
public final class PlacedBlock {
    public BlockType type = BlockType.AIR;
    public BlockState state;
    public int vx, vy, vz;
    public int sx = Grid.VOXELS_PER_UNIT, sy = Grid.VOXELS_PER_UNIT, sz = Grid.VOXELS_PER_UNIT;
    public long revision;

    public PlacedBlock() { state = BlockState.of(BlockType.AIR); }

    public PlacedBlock(BlockType type, int vx, int vy, int vz, int rotation, int variant, long revision) {
        set(type, vx, vy, vz, rotation, variant, revision);
    }

    public PlacedBlock set(BlockType type, int vx, int vy, int vz, int rotation, int variant, long revision) {
        this.type = type;
        this.state = BlockState.of(type).rotation(rotation).variant(variant);
        this.vx = vx; this.vy = vy; this.vz = vz;
        this.sx = type.sizeX(); this.sy = type.sizeY(); this.sz = type.sizeZ();
        this.revision = revision;
        return this;
    }

    public PlacedBlock copyFrom(PlacedBlock o) {
        type = o.type;
        if (state == null) state = BlockState.of(type);
        if (o.state != null) o.state.copyInto(state); else state = BlockState.of(type);
        vx = o.vx; vy = o.vy; vz = o.vz;
        sx = o.sx; sy = o.sy; sz = o.sz;
        revision = o.revision;
        return this;
    }

    public int maxVx() { return vx + sx; }
    public int maxVy() { return vy + sy; }
    public int maxVz() { return vz + sz; }

    public void boundsInto(Aabb out) {
        out.minX = Grid.toUnit(vx); out.minY = Grid.toUnit(vy); out.minZ = Grid.toUnit(vz);
        out.maxX = Grid.toUnit(maxVx()); out.maxY = Grid.toUnit(maxVy()); out.maxZ = Grid.toUnit(maxVz());
    }

    public Aabb bounds() {
        Aabb b = new Aabb();
        boundsInto(b);
        return b;
    }

    public int rotation() { return state == null ? 0 : state.rotation(); }
    public int variant() { return state == null ? 0 : state.variant(); }

    @Override public String toString() {
        return "PlacedBlock(" + type.name + " @ " + vx + "," + vy + "," + vz + ")";
    }
}
