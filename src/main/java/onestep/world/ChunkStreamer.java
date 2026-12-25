package onestep.world;

import java.util.function.Consumer;

/**
 * Worker-friendly chunk source/sink used by {@link World#setStreamer(ChunkStreamer)}.
 * Implementations are called from background threads only; they must not touch the
 * render thread world directly. Emit detached {@link PlacedBlock}s into the sink.
 */
public interface ChunkStreamer {
    /** Supplies the blocks of a chunk. An empty result lets the generator run. */
    void load(int cx, int cy, int cz, Consumer<PlacedBlock> sink);

    /** Called before a modified chunk is unloaded; the snapshot is immutable. */
    default void save(ChunkData data) { }

    /** Optional fast path so callers can skip generation for missing chunks. */
    default boolean exists(int cx, int cy, int cz) { return true; }
}
