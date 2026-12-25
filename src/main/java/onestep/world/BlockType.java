package onestep.world;

import onestep.assets.Texture;
import onestep.core.GameException;
import onestep.math.Aabb;
import onestep.math.Color;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;

/** Immutable registered block definition. Ids are compact shorts and frozen with the first World. */
public final class BlockType {
    public enum UvMode { WORLD, FACE, TILE }

    private static final Map<String, BlockType> BY_NAME = new LinkedHashMap<>();
    private static final List<BlockType> ALL = new ArrayList<>();
    private static boolean frozen;
    private static short nextId;

    public static final BlockType AIR;

    static {
        AIR = new BlockType("air");
        AIR.solid = false; AIR.transparent = true; AIR.opaque = false;
        AIR.shape = BlockShape.CUBE;
        BY_NAME.put(AIR.name, AIR);
        ALL.add(AIR);
    }

    public final short id;
    public final String name;
    private int sx = Grid.VOXELS_PER_UNIT, sy = Grid.VOXELS_PER_UNIT, sz = Grid.VOXELS_PER_UNIT;
    private BlockShape shape = BlockShape.CUBE;
    private VoxelBox[] customBoxes;
    private final Texture[] faces = new Texture[6];
    private Color tint = Color.WHITE;
    private boolean solid = true, transparent = false, opaque = true;
    private boolean climbable, liquid, castsShadow = true, randomVariant;
    private float friction = 0.8f, bounce = 0f, hardness = 1f;
    private Color emissive = Color.BLACK;
    private float emissiveIntensity;
    private int lightLevel, variants = 1;
    private RotationMode rotationMode = RotationMode.NONE;
    private UvMode uvMode = UvMode.FACE;
    private float textureScale = 1f;
    private boolean randomRotateUv;
    private Aabb collisionBox;
    private Object material;
    private String tag = "";
    private Object drops, sound, particles;
    private Object breakSound, stepSound;
    private Object sheet;
    private float animationFps;
    private Consumer<PlacedBlock> onPlace, onBreak, onInteract, onNeighborChange, onTick;
    private Function<PlacedBlock, Integer> variantFn;

    private BlockType(String name) {
        if (name == null || name.isBlank()) throw new GameException("BlockType name must not be blank");
        this.name = name;
        this.id = nextId++;
    }

    public static BlockType create(String name) { return new BlockType(name); }

    public BlockType size(float w, float h, float d) {
        return sizeVoxels(Grid.toVoxel(w), Grid.toVoxel(h), Grid.toVoxel(d));
    }

    public BlockType sizeVoxels(int vx, int vy, int vz) {
        int cap = Grid.CHUNK_VOXELS;
        if (vx < 1 || vy < 1 || vz < 1 || vx > cap || vy > cap || vz > cap) {
            throw new GameException("Block size out of range for " + name + ": " + vx + "," + vy + "," + vz);
        }
        sx = vx; sy = vy; sz = vz;
        return this;
    }

    public BlockType texture(Texture tex) {
        for (int i = 0; i < 6; i++) faces[i] = tex;
        return this;
    }

    /** top, bottom, sides. */
    public BlockType faces(Texture top, Texture bottom, Texture sides) {
        faces[2] = top; faces[3] = bottom;
        faces[0] = faces[1] = faces[4] = faces[5] = sides;
        return this;
    }

    /** px, nx, py, ny, pz, nz. */
    public BlockType faces(Texture px, Texture nx, Texture py, Texture ny, Texture pz, Texture nz) {
        faces[0] = px; faces[1] = nx; faces[2] = py; faces[3] = ny; faces[4] = pz; faces[5] = nz;
        return this;
    }

    public BlockType material(Object m) { material = m; return this; }
    public BlockType tint(Color c) { tint = c == null ? Color.WHITE : c; return this; }
    public BlockType solid(boolean b) { solid = b; return this; }
    public BlockType transparent(boolean b) { transparent = b; return this; }
    public BlockType opaque(boolean b) { opaque = b; return this; }
    public BlockType climbable(boolean b) { climbable = b; return this; }
    public BlockType liquid(boolean b) { liquid = b; return this; }
    public BlockType friction(float f) { friction = f; return this; }
    public BlockType bounce(float f) { bounce = f; return this; }
    public BlockType hardness(float f) { hardness = f; return this; }
    public BlockType emissive(Color c, float intensity) { emissive = c; emissiveIntensity = intensity; return this; }
    public BlockType lightLevel(int n) { lightLevel = n; return this; }
    public BlockType castsShadow(boolean b) { castsShadow = b; return this; }
    public BlockType collisionBox(Aabb box) { collisionBox = box; return this; }
    public BlockType shape(BlockShape s) { shape = s == null ? BlockShape.CUBE : s; return this; }
    public BlockType custom(VoxelBox... boxes) {
        shape = BlockShape.CUSTOM;
        customBoxes = boxes == null ? new VoxelBox[0] : boxes.clone();
        return this;
    }
    public BlockType rotatable(RotationMode mode) { rotationMode = mode == null ? RotationMode.NONE : mode; return this; }
    public BlockType variants(int n) { variants = Math.max(1, n); return this; }
    public BlockType randomVariant(boolean b) { randomVariant = b; return this; }
    public BlockType animated(Object sheet, float fps) { this.sheet = sheet; animationFps = fps; return this; }
    public BlockType onPlace(Consumer<PlacedBlock> cb) { onPlace = cb; return this; }
    public BlockType onBreak(Consumer<PlacedBlock> cb) { onBreak = cb; return this; }
    public BlockType onInteract(Consumer<PlacedBlock> cb) { onInteract = cb; return this; }
    public BlockType onNeighborChange(Consumer<PlacedBlock> cb) { onNeighborChange = cb; return this; }
    public BlockType onTick(float rateHz, Consumer<PlacedBlock> cb) { animationFps = rateHz; onTick = cb; return this; }
    public BlockType tag(String t) { tag = t == null ? "" : t; return this; }
    public BlockType drops(Object item, float chance) { drops = item; return this; }
    /** Opaque sound handles: place, break and step. The audio layer decides their type. */
    public BlockType sound(Object place, Object breakSound, Object step) {
        sound = place;
        this.breakSound = breakSound;
        this.stepSound = step;
        return this;
    }
    public BlockType particlesOnBreak(Object preset) { particles = preset; return this; }
    public BlockType uvMode(UvMode m) { uvMode = m == null ? UvMode.FACE : m; return this; }
    public BlockType textureScale(float f) { textureScale = f; return this; }
    public BlockType randomRotateUv(boolean b) { randomRotateUv = b; return this; }
    public BlockType variantFn(Function<PlacedBlock, Integer> fn) { variantFn = fn; return this; }

    /** Freezes the registry. Later registrations throw a clear GameException. */
    public BlockType register() {
        if (frozen) throw new GameException("BlockType registry is frozen: no registration after World.create()");
        if (BY_NAME.containsKey(name)) throw new GameException("Duplicate BlockType: " + name);
        BY_NAME.put(name, this);
        ALL.add(this);
        return this;
    }

    public static void freezeRegistry() { frozen = true; }
    public static boolean registryFrozen() { return frozen; }
    public static BlockType byName(String name) { return BY_NAME.get(name); }
    public static List<BlockType> all() { return Collections.unmodifiableList(ALL); }

    public int sizeX() { return sx; }
    public int sizeY() { return sy; }
    public int sizeZ() { return sz; }
    public BlockShape shape() { return shape; }
    public Texture face(int index) { return faces[Math.floorMod(index, 6)]; }
    public Color tint() { return tint; }
    public boolean solid() { return solid; }
    public boolean transparent() { return transparent; }
    public boolean opaque() { return opaque; }
    public boolean climbable() { return climbable; }
    public boolean liquid() { return liquid; }
    public float friction() { return friction; }
    public float bounce() { return bounce; }
    public float hardness() { return hardness; }
    public Color emissive() { return emissive; }
    public float emissiveIntensity() { return emissiveIntensity; }
    public int lightLevel() { return lightLevel; }
    public boolean castsShadow() { return castsShadow; }
    public Aabb collisionBox() { return collisionBox; }
    public RotationMode rotationMode() { return rotationMode; }
    public int variants() { return variants; }
    public boolean randomVariant() { return randomVariant; }
    public UvMode uvMode() { return uvMode; }
    public float textureScale() { return textureScale; }
    public boolean randomRotateUv() { return randomRotateUv; }
    public String tag() { return tag; }
    public Object material() { return material; }
    public Object drops() { return drops; }
    public Object sound() { return sound; }
    public Object placeSound() { return sound; }
    public Object breakSound() { return breakSound; }
    public Object stepSound() { return stepSound; }
    public Object particles() { return particles; }
    public Object sheet() { return sheet; }
    public float tickRate() { return animationFps; }

    /** Rotated shape boxes in voxel units. CUSTOM uses the boxes supplied to {@link #custom}. */
    public VoxelBox[] shapeBoxes(int rotation) {
        VoxelBox[] base = shape == BlockShape.CUSTOM ? customBoxes : shape.boxes(sx, sy, sz);
        if (base == null) return new VoxelBox[0];
        int q = rotationMode == RotationMode.NONE ? 0 : rotation & 3;
        if (q == 0) return base;
        VoxelBox[] out = new VoxelBox[base.length];
        for (int i = 0; i < base.length; i++) out[i] = base[i].rotated(q, sx, sz);
        return out;
    }

    public void notifyPlace(PlacedBlock b) { if (onPlace != null) onPlace.accept(b); }
    public void notifyBreak(PlacedBlock b) { if (onBreak != null) onBreak.accept(b); }
    public void notifyInteract(PlacedBlock b) { if (onInteract != null) onInteract.accept(b); }
    public void notifyNeighborChange(PlacedBlock b) { if (onNeighborChange != null) onNeighborChange.accept(b); }
    public void notifyTick(PlacedBlock b) { if (onTick != null) onTick.accept(b); }

    public int variantFor(PlacedBlock b) {
        if (variantFn != null) {
            Integer v = variantFn.apply(b);
            return v == null ? 0 : Math.floorMod(v, variants);
        }
        return randomVariant ? Math.floorMod((b.vx * 73856093 ^ b.vy * 19349663 ^ b.vz * 83492791), variants) : 0;
    }

    @Override public String toString() { return name + "(id=" + id + ")"; }
}
