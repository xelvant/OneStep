package onestep.world;

import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;

/**
 * Derived per-cell lighting storage. One byte per 1-unit cell: low nibble sky,
 * high nibble block. Storage is per 16x16x16-cell chunk and allocated lazily.
 * Fully open chunks and fully dark chunks share constant arrays.
 *
 * <p>Nothing in this field is written by the save format. It is recomputed from
 * block data and manual emitters whenever the world changes.</p>
 */
final class LightingField {
    static final int CHUNK_CELLS = Grid.CHUNK_UNITS;
    static final int CELLS_PER_CHUNK = CHUNK_CELLS * CHUNK_CELLS * CHUNK_CELLS;
    private static final byte OPEN_SKY_BYTE = 0x0F;
    private static final byte[] OPEN_SKY = filled(OPEN_SKY_BYTE);
    private static final byte[] EMPTY = new byte[CELLS_PER_CHUNK];

    @FunctionalInterface interface ManualLightConsumer {
        void accept(int cellX, int cellY, int cellZ, int level);
    }

    final Map<Long, byte[]> chunks = new HashMap<>();
    final Map<Long, Byte> manualBlock = new HashMap<>();
    int cellsX = 1, cellsY = 1, cellsZ = 1;

    private static byte[] filled(byte value) {
        byte[] a = new byte[CELLS_PER_CHUNK];
        java.util.Arrays.fill(a, value);
        return a;
    }

    void configure(int voxelsX, int voxelsY, int voxelsZ) {
        cellsX = Math.max(1, Math.ceilDiv(voxelsX, Grid.VOXELS_PER_UNIT));
        cellsY = Math.max(1, Math.ceilDiv(voxelsY, Grid.VOXELS_PER_UNIT));
        cellsZ = Math.max(1, Math.ceilDiv(voxelsZ, Grid.VOXELS_PER_UNIT));
    }

    /** Drops computed results. Manual emitters survive so a rebuild is a pure function. */
    void clearResults() { chunks.clear(); }

    void clearAll() { chunks.clear(); manualBlock.clear(); }

    static int index(int cx, int cy, int cz) {
        return (cy & 15) * CHUNK_CELLS * CHUNK_CELLS + (cz & 15) * CHUNK_CELLS + (cx & 15);
    }

    static int chunkOfCell(int cell) { return Math.floorDiv(cell, CHUNK_CELLS); }

    static long key(int cx, int cy, int cz) {
        return (((long) cx & 0x1FFFFFL) << 42) | (((long) cy & 0x1FFFFFL) << 21) | ((long) cz & 0x1FFFFFL);
    }

    byte[] array(int ccx, int ccy, int ccz, boolean create) {
        long k = key(ccx, ccy, ccz);
        byte[] a = chunks.get(k);
        if (a == null && create) {
            a = new byte[CELLS_PER_CHUNK];
            chunks.put(k, a);
        }
        return a;
    }

    int packed(int cellX, int cellY, int cellZ) {
        if (cellX < 0 || cellY < 0 || cellZ < 0
                || cellX >= cellsX || cellY >= cellsY || cellZ >= cellsZ) return 0;
        byte[] a = chunks.get(key(chunkOfCell(cellX), chunkOfCell(cellY), chunkOfCell(cellZ)));
        return a == null ? 0 : a[index(cellX, cellY, cellZ)] & 0xFF;
    }

    int sky(int cellX, int cellY, int cellZ) { return packed(cellX, cellY, cellZ) & 0x0F; }
    int block(int cellX, int cellY, int cellZ) { return (packed(cellX, cellY, cellZ) >> 4) & 0x0F; }
    int combined(int cellX, int cellY, int cellZ) {
        int p = packed(cellX, cellY, cellZ);
        return Math.max(p & 0x0F, (p >> 4) & 0x0F);
    }

    void set(int cellX, int cellY, int cellZ, int sky, int block) {
        if (cellX < 0 || cellY < 0 || cellZ < 0
                || cellX >= cellsX || cellY >= cellsY || cellZ >= cellsZ) return;
        byte[] a = array(chunkOfCell(cellX), chunkOfCell(cellY), chunkOfCell(cellZ), true);
        a[index(cellX, cellY, cellZ)] = (byte) (((block & 0x0F) << 4) | (sky & 0x0F));
    }

    void setManual(int cellX, int cellY, int cellZ, int level) {
        if (cellX < 0 || cellY < 0 || cellZ < 0
                || cellX >= cellsX || cellY >= cellsY || cellZ >= cellsZ) return;
        long k = key(cellX, cellY, cellZ);
        if (level <= 0) manualBlock.remove(k);
        else manualBlock.put(k, (byte) Math.min(15, level));
    }

    int manual(int cellX, int cellY, int cellZ) {
        Byte v = manualBlock.get(key(cellX, cellY, cellZ));
        return v == null ? 0 : v & 0xFF;
    }

    void forEachManualLight(ManualLightConsumer cb) {
        for (Map.Entry<Long, Byte> e : manualBlock.entrySet()) {
            long k = e.getKey();
            cb.accept((int) (k & 0x1FFFFFL), (int) ((k >> 21) & 0x1FFFFFL),
                    (int) ((k >> 42) & 0x1FFFFFL), e.getValue() & 0xFF);
        }
    }

    /** Collapses chunks that match the shared open-sky/empty pattern. */
    void compactShared() {
        chunks.values().removeIf(a -> {
            boolean open = true, empty = true;
            for (int i = 0; i < a.length; i++) {
                int v = a[i] & 0xFF;
                if (v != 0x0F) open = false;
                if (v != 0) empty = false;
                if (!open && !empty) return false;
            }
            return open || empty;
        });
    }

    int chunkMemoryBytes() {
        IdentityHashMap<byte[], Boolean> seen = new IdentityHashMap<>();
        int distinct = 0;
        for (byte[] a : chunks.values()) if (seen.put(a, Boolean.TRUE) == null) distinct++;
        return distinct * CELLS_PER_CHUNK;
    }

    /** Installs worker results without discarding manual emitters or the current grid size. */
    void copyResultsFrom(LightingField other) {
        chunks.clear();
        chunks.putAll(other.chunks);
    }

    /** Deep snapshot for a lighting worker; the caller may keep editing the live field. */
    LightingField snapshot() {
        LightingField copy = new LightingField();
        copy.cellsX = cellsX; copy.cellsY = cellsY; copy.cellsZ = cellsZ;
        IdentityHashMap<byte[], byte[]> cloned = new IdentityHashMap<>();
        for (Map.Entry<Long, byte[]> e : chunks.entrySet()) {
            byte[] a = e.getValue();
            byte[] c = cloned.get(a);
            if (c == null) { c = a.clone(); cloned.put(a, c); }
            copy.chunks.put(e.getKey(), c);
        }
        copy.manualBlock.putAll(manualBlock);
        return copy;
    }
}
