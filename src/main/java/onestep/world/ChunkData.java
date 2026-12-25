package onestep.world;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Immutable snapshot of one chunk, handed to {@link ChunkStreamer#save(ChunkData)} on a
 * worker thread. Contains no renderer or Vulkan types.
 */
public final class ChunkData {
    /** Detached block record; sizes are explicit so pasted rotations keep exact footprints. */
    public static final class Block {
        public final BlockState state;
        public final int vx, vy, vz;
        public final int sx, sy, sz;

        public Block(BlockState state, int vx, int vy, int vz, int sx, int sy, int sz) {
            this.state = state;
            this.vx = vx; this.vy = vy; this.vz = vz;
            this.sx = sx; this.sy = sy; this.sz = sz;
        }
    }

    private final int cx, cy, cz;
    private final List<Block> blocks;

    public ChunkData(int cx, int cy, int cz, List<Block> blocks) {
        this.cx = cx; this.cy = cy; this.cz = cz;
        this.blocks = Collections.unmodifiableList(new ArrayList<>(blocks));
    }

    /** Copies live {@link PlacedBlock}s into an immutable snapshot. */
    public static ChunkData of(int cx, int cy, int cz, Iterable<PlacedBlock> source) {
        ArrayList<Block> out = new ArrayList<>();
        for (PlacedBlock b : source) {
            if (b == null || b.type == null || b.type == BlockType.AIR) continue;
            out.add(new Block(b.state == null ? BlockState.of(b.type) : b.state.copy(),
                    b.vx, b.vy, b.vz, b.sx, b.sy, b.sz));
        }
        return new ChunkData(cx, cy, cz, out);
    }

    public static ChunkData of(int cx, int cy, int cz, List<PlacedBlock> source) {
        return of(cx, cy, cz, (Iterable<PlacedBlock>) source);
    }

    public int cx() { return cx; }
    public int cy() { return cy; }
    public int cz() { return cz; }
    public int size() { return blocks.size(); }
    public List<Block> blocks() { return blocks; }
}
