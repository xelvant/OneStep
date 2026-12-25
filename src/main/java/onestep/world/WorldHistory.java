package onestep.world;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Compact per-voxel undo/redo history. Only changed voxels are stored (before/after
 * {@link BlockState} plus explicit footprint), never whole world copies. Repeated writes
 * to the same voxel inside one transaction collapse to a single diff entry.
 *
 * <p>All methods are called on the game thread; no worker synchronization is needed.</p>
 */
public final class WorldHistory {
    /** Applies a state to a voxel. A {@code null} state means "remove". */
    public interface Applier {
        void apply(int vx, int vy, int vz, int sx, int sy, int sz, BlockState state);
    }

    static final class Entry {
        final int vx, vy, vz, sx, sy, sz;
        final BlockState before, after;
        final long bytes;

        Entry(int vx, int vy, int vz, int sx, int sy, int sz,
              BlockState before, BlockState after) {
            this.vx = vx; this.vy = vy; this.vz = vz;
            this.sx = sx; this.sy = sy; this.sz = sz;
            this.before = before; this.after = after;
            this.bytes = 64L + stateBytes(before) + stateBytes(after);
        }

        static long stateBytes(BlockState s) {
            if (s == null) return 0L;
            long n = 24L + 6L;
            for (Map.Entry<String, String> e : s.data().entrySet()) {
                n += 24L + 2L * e.getKey().length() + 2L * e.getValue().length();
            }
            if (s.hasFaceRemap()) n += 24L;
            return n;
        }

        void apply(boolean undo, Applier applier) {
            applier.apply(vx, vy, vz, sx, sy, sz, undo ? before : after);
        }
    }

    private static final class Step {
        final String description;
        final LinkedHashMap<Long, Entry> changes = new LinkedHashMap<>();
        long bytes;

        Step(String description) { this.description = description; }
    }

    private final ArrayList<Step> steps = new ArrayList<>();
    private final Map<String, Integer> checkpoints = new LinkedHashMap<>();
    private int index; // number of applied steps
    private Step active;
    private int maxSteps = 100;
    private long maxBytes = 64L << 20;
    private long bytes;

    void begin(String description) {
        if (active == null) active = new Step(description == null ? "edit" : description);
    }

    void record(long key, int vx, int vy, int vz, int sx, int sy, int sz,
                BlockState before, BlockState after) {
        if (active == null) return;
        Entry old = active.changes.get(key);
        if (old != null) {
            // Keep the original "before" of the transaction; only the result changes.
            Entry merged = new Entry(vx, vy, vz, sx, sy, sz, old.before, after);
            active.bytes += merged.bytes - old.bytes;
            active.changes.put(key, merged);
        } else {
            Entry e = new Entry(vx, vy, vz, sx, sy, sz, before, after);
            active.bytes += e.bytes;
            active.changes.put(key, e);
        }
    }

    void end() {
        if (active == null) return;
        Step step = active;
        active = null;
        if (step.changes.isEmpty()) return;
        // An edit after undo discards the redo tail.
        while (steps.size() > index) {
            bytes -= steps.remove(steps.size() - 1).bytes;
        }
        steps.add(index++, step);
        bytes += step.bytes;
        trim();
    }

    boolean undo(Applier applier) {
        if (index <= 0) return false;
        Step step = steps.get(--index);
        // Reverse order so overlapping edits restore deterministically.
        List<Entry> list = new ArrayList<>(step.changes.values());
        for (int i = list.size() - 1; i >= 0; i--) list.get(i).apply(true, applier);
        return true;
    }

    boolean redo(Applier applier) {
        if (index >= steps.size()) return false;
        Step step = steps.get(index++);
        for (Entry e : step.changes.values()) e.apply(false, applier);
        return true;
    }

    List<String> history(int limit) {
        ArrayList<String> out = new ArrayList<>();
        int n = limit <= 0 ? index : Math.min(limit, index);
        for (int i = index - 1; i >= index - n; i--) out.add(steps.get(i).description);
        return out;
    }

    void checkpoint(String name) {
        if (name != null) checkpoints.put(name, index);
    }

    boolean revert(String name, Applier applier) {
        Integer at = name == null ? null : checkpoints.remove(name);
        if (at == null) return false;
        int target = Math.max(0, Math.min(at, index));
        while (index > target) undo(applier);
        return true;
    }

    void setLimits(int stepLimit, long byteLimit) {
        maxSteps = Math.max(0, stepLimit);
        maxBytes = Math.max(0L, byteLimit);
        trim();
    }

    private void trim() {
        while (steps.size() > maxSteps || (bytes > maxBytes && steps.size() > 1)) {
            Step removed = steps.remove(0);
            bytes -= removed.bytes;
            index--;
            Map<String, Integer> adjusted = new LinkedHashMap<>();
            for (Map.Entry<String, Integer> e : checkpoints.entrySet()) {
                int v = e.getValue() - 1;
                if (v >= 0) adjusted.put(e.getKey(), v);
            }
            checkpoints.clear();
            checkpoints.putAll(adjusted);
        }
        if (steps.isEmpty()) index = 0;
    }

    void clear() {
        steps.clear();
        checkpoints.clear();
        bytes = 0;
        index = 0;
        active = null;
    }

    public long bytes() { return bytes; }
    public int stepCount() { return index; }
    public boolean isEmpty() { return index == 0; }
}
