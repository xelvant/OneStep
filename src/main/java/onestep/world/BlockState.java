package onestep.world;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * Per-placement state: rotation, variant, arbitrary string data and an optional per-face
 * texture remap. The face map is stored as six indices ({@code 0=+X,1=-X,2=+Y,3=-Y,4=+Z,5=-Z});
 * a {@code null} array means the identity mapping, so ordinary blocks pay no extra allocation.
 */
public final class BlockState {
    private BlockType type;
    private int rotation, variant;
    private final Map<String, String> data = new HashMap<>();
    /** Null means the identity remap. Length is always 6 when allocated. */
    private int[] faceMap;

    private BlockState(BlockType type) {
        if (type == null) throw new IllegalArgumentException("type");
        this.type = type;
    }

    public static BlockState of(BlockType type) { return new BlockState(type); }

    public BlockState rotation(int r) { rotation = r; return this; }
    public BlockState variant(int v) { variant = Math.max(0, v); return this; }
    public BlockState data(String key, String value) {
        if (value == null) data.remove(key); else data.put(key, value);
        return this;
    }

    /** Maps the rendered {@code faceIndex} to a different block face (used by paste/mirror). */
    public BlockState face(int faceIndex, int mappedFace) {
        if (faceMap == null) faceMap = new int[]{0, 1, 2, 3, 4, 5};
        faceMap[Math.floorMod(faceIndex, 6)] = Math.floorMod(mappedFace, 6);
        return this;
    }

    /** Returns the mapped face for a rendered face; identity by default. */
    public int face(int faceIndex) {
        int i = Math.floorMod(faceIndex, 6);
        return faceMap == null ? i : faceMap[i];
    }

    /** True when at least one face differs from the identity mapping. */
    public boolean hasFaceRemap() {
        if (faceMap == null) return false;
        for (int i = 0; i < 6; i++) if (faceMap[i] != i) return true;
        return false;
    }

    public BlockState clearFaces() { faceMap = null; return this; }

    public BlockType type() { return type; }
    public int rotation() { return rotation; }
    public int variant() { return variant; }
    public String data(String key) { return data.get(key); }
    public Map<String, String> data() { return Collections.unmodifiableMap(data); }

    public BlockState copy() {
        BlockState s = of(type).rotation(rotation).variant(variant);
        s.data.putAll(data);
        if (faceMap != null) s.faceMap = faceMap.clone();
        return s;
    }

    /** Copies into an existing state without allocating a new BlockState. */
    public void copyInto(BlockState target) {
        target.type = type;
        target.rotation = rotation;
        target.variant = variant;
        target.data.clear();
        target.data.putAll(data);
        target.faceMap = faceMap == null ? null : faceMap.clone();
    }
}
