package onestep.world;

import onestep.core.GameException;
import onestep.core.Log;
import onestep.math.Aabb;
import onestep.math.Random;
import onestep.math.Vec3;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.CRC32;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Reusable, transformable collection of blocks in integer voxel coordinates (1/64 unit).
 *
 * <h2>Transforms</h2>
 * Rotation {@code r} is a count of +90 degree quarter turns about Y and uses the exact
 * integer mapping {@code (x,y,z) -> (z,y,-x)} for min corners (footprints swap X/Z).
 * Mirror axes are {@code 0=X, 1=Y, 2=Z}; a mirror maps a min corner to {@code -v-size}.
 * Block rotation, per-face remap bits and connector facings are transformed with the position.
 * All math stays on whole voxels, so a rotated structure never lands off the 1/64 grid.
 *
 * <h2>.struct format (version 1, gzip)</h2>
 * {@code "OSTEPSTR"} (8 ASCII bytes), int version, UTF-8 name, UTF-8 palette of block type
 * names, packed records (int vx/vy/vz, int palette index, int rotation, int variant,
 * int faceRemap, int sx/sy/sz, int dataCount, UTF-8 key/value pairs), connectors
 * (UTF-8 name, int x/y/z, int facing), then a big-endian long CRC32 of every preceding byte.
 * No texture or asset data is loaded. Unknown block names are logged once per name with
 * {@link Log#warn} and the referring block is <em>skipped</em> (not mapped to AIR), so a
 * missing type can never silently punch a hole in a structure.
 */
public final class Structure {
    private static final byte[] MAGIC = {'O', 'S', 'T', 'E', 'P', 'S', 'T', 'R'};
    private static final int VERSION = 1;

    private final String name;
    private final LinkedHashMap<Long, StructureBlock> blockMap = new LinkedHashMap<>();
    private final List<Connector> connectors = new ArrayList<>();

    private Structure(String name) {
        if (name == null || name.isBlank()) throw new GameException("Structure name must not be blank");
        this.name = name;
    }

    public static Structure create(String name) { return new Structure(name); }

    public String name() { return name; }

    // ---------------------------------------------------------------- building

    public Structure block(BlockType type, Vec3 rel) {
        return block(BlockState.of(type), rel);
    }

    public Structure block(BlockState state, Vec3 rel) {
        return add(new StructureBlock(state, iv(rel, 0), iv(rel, 1), iv(rel, 2)));
    }

    /** Integer-coordinate convenience overload. */
    public Structure block(BlockType type, int vx, int vy, int vz) {
        return block(BlockState.of(type), vx, vy, vz);
    }

    public Structure block(BlockState state, int vx, int vy, int vz) {
        return add(new StructureBlock(state, vx, vy, vz));
    }

    /** Adds an exact block including its footprint and packed face remap. */
    public Structure block(StructureBlock block) {
        if (block == null) throw new GameException("Structure block must not be null");
        return add(block);
    }

    private Structure add(StructureBlock b) {
        blockMap.put(key(b.vx, b.vy, b.vz), b);
        return this;
    }

    private void addBlock(StructureBlock b) { add(b); }

    /** Fills an inclusive voxel range, stepping by the block footprint (like World.fill). */
    public Structure fill(BlockType type, Vec3 minRel, Vec3 maxRel) {
        return fill(BlockState.of(type), minRel, maxRel);
    }

    /** State-aware overload of {@link #fill(BlockType, Vec3, Vec3)}. */
    public Structure fill(BlockState state, Vec3 minRel, Vec3 maxRel) {
        if (state == null || minRel == null || maxRel == null) {
            throw new GameException("Structure.fill requires a state and both bounds");
        }
        BlockType type = state.type();
        int sx = Math.max(1, type.sizeX()), sy = Math.max(1, type.sizeY()), sz = Math.max(1, type.sizeZ());
        int loX = Math.min(iv(minRel, 0), iv(maxRel, 0));
        int loY = Math.min(iv(minRel, 1), iv(maxRel, 1));
        int loZ = Math.min(iv(minRel, 2), iv(maxRel, 2));
        int hiX = Math.max(iv(minRel, 0), iv(maxRel, 0));
        int hiY = Math.max(iv(minRel, 1), iv(maxRel, 1));
        int hiZ = Math.max(iv(minRel, 2), iv(maxRel, 2));
        for (int y = loY; y <= hiY; y += sy)
            for (int z = loZ; z <= hiZ; z += sz)
                for (int x = loX; x <= hiX; x += sx)
                    add(new StructureBlock(state, x, y, z));
        return this;
    }

    /** Adds a door block rotated to {@code facing} plus a connector named "door". */
    public Structure door(Vec3 rel, int facing, BlockType doorType) {
        return door(rel, facing, BlockState.of(doorType));
    }

    public Structure door(Vec3 rel, int facing, BlockState doorState) {
        if (doorState == null || rel == null) throw new GameException("Structure.door requires a state and position");
        int f = Math.floorMod(facing, 6);
        BlockState state = doorState.copy().rotation(f).data("onestep.facing", Integer.toString(f));
        block(state, rel);
        connector("door", rel, f);
        return this;
    }

    public Connector connector(String name, Vec3 rel, int facing) {
        Connector c = new Connector(name, rel, facing);
        connectors.add(c);
        return c;
    }

    // ---------------------------------------------------------------- queries

    /** Unmodifiable, live view of the blocks in insertion order. */
    public List<StructureBlock> blocks() { return Collections.unmodifiableList(new ArrayList<>(blockMap.values())); }

    /** Unmodifiable, live view of the connectors in insertion order. */
    public List<Connector> connectors() { return Collections.unmodifiableList(connectors); }

    public int blockCount() { return blockMap.size(); }

    /** Voxel-space Aabb covering every block footprint; empty structures return a zero box. */
    public Aabb bounds() {
        if (blockMap.isEmpty()) return new Aabb();
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        for (StructureBlock b : blockMap.values()) {
            minX = Math.min(minX, b.vx); minY = Math.min(minY, b.vy); minZ = Math.min(minZ, b.vz);
            maxX = Math.max(maxX, b.maxVx()); maxY = Math.max(maxY, b.maxVy()); maxZ = Math.max(maxZ, b.maxVz());
        }
        return new Aabb(minX, minY, minZ, maxX, maxY, maxZ);
    }

    /** Deterministic variant in [0,count) derived only from position and seed. */
    public int randomVariant(int x, int y, int z, int count, long seed) {
        if (count <= 0) throw new GameException("Variant count must be positive");
        return Math.floorMod(Random.hash(x, y, z, seed), count);
    }

    // ---------------------------------------------------------------- transforms

    public Structure rotate(int r) {
        int q = Math.floorMod(r, 4);
        if (q == 0) return this;
        int[] faceMap = Connector.yFaceInverse(q);
        int[] forwardFace = Connector.yFaceInverse(4 - q);
        LinkedHashMap<Long, StructureBlock> rotated = new LinkedHashMap<>();
        for (StructureBlock b : blockMap.values()) {
            int x = b.vx, y = b.vy, z = b.vz, sx = b.sx, sz = b.sz;
            for (int i = 0; i < q; i++) {
                int nx = z, nz = -x - sx;
                int nsx = sz, nsz = sx;
                x = nx; z = nz; sx = nsx; sz = nsz;
            }
            int rot = transformedRotation(b.state.rotation(), b.type().rotationMode(), q, forwardFace, -1, false);
            int remap = StructureBlock.composeFaceRemap(b.faceRemap, faceMap);
            StructureBlock t = b.transformed(x, y, z, sx, b.sy, sz, rot, remap);
            rotated.put(key(x, y, z), t);
        }
        blockMap.clear();
        blockMap.putAll(rotated);
        for (int i = 0; i < connectors.size(); i++) connectors.set(i, connectors.get(i).rotated(q));
        return this;
    }

    public Structure mirror(int axis) {
        Connector.checkAxis(axis);
        int[] faceMap = Connector.mirrorFaceInverse(axis);
        LinkedHashMap<Long, StructureBlock> mirrored = new LinkedHashMap<>();
        for (StructureBlock b : blockMap.values()) {
            int x = axis == 0 ? -b.vx - b.sx : b.vx;
            int y = axis == 1 ? -b.vy - b.sy : b.vy;
            int z = axis == 2 ? -b.vz - b.sz : b.vz;
            int rot = transformedRotation(b.state.rotation(), b.type().rotationMode(), 0, null, axis, true);
            int remap = StructureBlock.composeFaceRemap(b.faceRemap, faceMap);
            StructureBlock t = b.transformed(x, y, z, b.sx, b.sy, b.sz, rot, remap);
            mirrored.put(key(x, y, z), t);
        }
        blockMap.clear();
        blockMap.putAll(mirrored);
        for (int i = 0; i < connectors.size(); i++) connectors.set(i, connectors.get(i).mirrored(axis));
        return this;
    }

    private static int transformedRotation(int rotation, RotationMode mode, int q,
                                           int[] forwardFace, int mirrorAxis, boolean mirror) {
        if (mode == RotationMode.NONE) return rotation;
        if (mirror) {
            if (mode == RotationMode.YAW4) return mirrorAxis == 1 ? rotation : (4 - rotation) & 3;
            if (mode == RotationMode.FACING6) return Connector.mirrorFaceInverse(mirrorAxis)[Math.floorMod(rotation, 6)];
            return Math.floorMod(12 - rotation, 24);
        }
        if (mode == RotationMode.YAW4) return (rotation + q) & 3;
        if (mode == RotationMode.FACING6) return forwardFace[Math.floorMod(rotation, 6)];
        return Math.floorMod(rotation + 6 * q, 24);
    }

    // ---------------------------------------------------------------- world / IO

    /**
     * Copies blocks overlapping {@code voxelBounds} (voxel-space Aabb, max exclusive) into a
     * structure with coordinates relative to the bounds' minimum corner.
     */
    public static Structure fromWorld(World world, Aabb voxelBounds) {
        if (world == null || voxelBounds == null) throw new GameException("fromWorld requires a world and voxel bounds");
        int minX = (int) Math.floor(voxelBounds.minX), minY = (int) Math.floor(voxelBounds.minY),
                minZ = (int) Math.floor(voxelBounds.minZ);
        int maxX = (int) Math.ceil(voxelBounds.maxX), maxY = (int) Math.ceil(voxelBounds.maxY),
                maxZ = (int) Math.ceil(voxelBounds.maxZ);
        Structure out = create("world-copy");
        // Iterate blocks directly: the caller's Aabb is voxel-space, while World.overlap has
        // historically taken unit-space Aabbs. This keeps fromWorld independent of that detail.
        world.forEachBlock(b -> {
            if (b.type == BlockType.AIR || b.maxVx() <= minX || b.vx >= maxX
                    || b.maxVy() <= minY || b.vy >= maxY || b.maxVz() <= minZ || b.vz >= maxZ) return;
            BlockState state = b.state == null ? BlockState.of(b.type) : b.state;
            out.addBlock(new StructureBlock(state, b.vx - minX, b.vy - minY, b.vz - minZ));
        });
        return out;
    }

    public void save(Path path) {
        if (path == null) throw new GameException("Structure save path must not be null");
        try {
            ByteArrayOutputStream payload = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(payload);
            List<StructureBlock> blocks = blocks();
            LinkedHashMap<String, Integer> palette = new LinkedHashMap<>();
            for (StructureBlock b : blocks) palette.putIfAbsent(b.type().name, palette.size());
            writeUtf8(out, name);
            out.writeInt(palette.size());
            for (Map.Entry<String, Integer> e : palette.entrySet()) writeUtf8(out, e.getKey());
            out.writeInt(blocks.size());
            for (StructureBlock b : blocks) {
                out.writeInt(b.vx); out.writeInt(b.vy); out.writeInt(b.vz);
                out.writeInt(palette.get(b.type().name));
                out.writeInt(b.state.rotation()); out.writeInt(b.state.variant());
                out.writeInt(b.faceRemap);
                out.writeInt(b.sx); out.writeInt(b.sy); out.writeInt(b.sz);
                Map<String, String> data = b.state.data();
                out.writeInt(data.size());
                for (Map.Entry<String, String> e : data.entrySet()) {
                    writeUtf8(out, e.getKey());
                    writeUtf8(out, e.getValue() == null ? "" : e.getValue());
                }
            }
            out.writeInt(connectors.size());
            for (Connector c : connectors) {
                writeUtf8(out, c.name);
                out.writeInt((int) c.rel.x); out.writeInt((int) c.rel.y); out.writeInt((int) c.rel.z);
                out.writeInt(c.facing);
            }
            out.flush();
            byte[] bytes = payload.toByteArray();
            CRC32 crc = new CRC32();
            crc.update(bytes, 0, bytes.length);
            Path parent = path.toAbsolutePath().getParent();
            if (parent != null) Files.createDirectories(parent);
            try (DataOutputStream file = new DataOutputStream(new GZIPOutputStream(Files.newOutputStream(path)))) {
                file.write(MAGIC);
                file.writeInt(VERSION);
                file.write(bytes);
                file.writeLong(crc.getValue());
            }
        } catch (IOException e) {
            throw new GameException("Failed to save structure '" + path + "': " + e.getMessage(), e);
        }
    }

    public static Structure load(Path path) {
        if (path == null) throw new GameException("Structure load path must not be null");
        String where = "'" + path + "'";
        try {
            byte[] all;
            try (InputStream in = new GZIPInputStream(Files.newInputStream(path))) {
                all = in.readAllBytes();
            }
            if (all.length < MAGIC.length + 4 + 8) throw corrupt(where, "truncated header");
            for (int i = 0; i < MAGIC.length; i++) {
                if (all[i] != MAGIC[i]) throw corrupt(where, "bad magic");
            }
            ByteBuffer head = ByteBuffer.wrap(all, MAGIC.length, 4);
            int version = head.getInt();
            if (version != VERSION) throw corrupt(where, "unsupported version " + version);
            int payloadStart = MAGIC.length + 4;
            int payloadEnd = all.length - 8;
            CRC32 crc = new CRC32();
            crc.update(all, payloadStart, payloadEnd - payloadStart);
            long expected = ByteBuffer.wrap(all, payloadEnd, 8).getLong();
            if (crc.getValue() != expected) throw corrupt(where, "CRC32 mismatch");
            ByteBuffer in = ByteBuffer.wrap(all, payloadStart, payloadEnd - payloadStart);
            Structure out = create(readUtf8(in, where));
            int paletteCount = getInt(in, where);
            if (paletteCount < 0 || paletteCount > 1_000_000) throw corrupt(where, "bad palette size");
            BlockType[] palette = new BlockType[paletteCount];
            Set<String> warned = new HashSet<>();
            for (int i = 0; i < paletteCount; i++) {
                String blockName = readUtf8(in, where);
                palette[i] = BlockType.byName(blockName);
                if (palette[i] == null && warned.add(blockName)) {
                    Log.warn("Structure %s: unknown block type '%s' (blocks using it are skipped)", where, blockName);
                }
            }
            int blockCount = getInt(in, where);
            if (blockCount < 0 || blockCount > 20_000_000) throw corrupt(where, "bad block count");
            for (int i = 0; i < blockCount; i++) {
                int vx = getInt(in, where), vy = getInt(in, where), vz = getInt(in, where);
                int pi = getInt(in, where);
                if (pi < 0 || pi >= palette.length) throw corrupt(where, "palette index out of range");
                int rotation = getInt(in, where), variant = getInt(in, where);
                int faceRemap = getInt(in, where);
                int sx = getInt(in, where), sy = getInt(in, where), sz = getInt(in, where);
                int dataCount = getInt(in, where);
                if (dataCount < 0 || dataCount > 10_000) throw corrupt(where, "bad state data count");
                if (palette[pi] == null) {
                    for (int d = 0; d < dataCount; d++) { readUtf8(in, where); readUtf8(in, where); }
                    continue; // documented policy: skip, never substitute AIR
                }
                BlockState state = BlockState.of(palette[pi]).rotation(rotation).variant(variant);
                for (int d = 0; d < dataCount; d++) state.data(readUtf8(in, where), readUtf8(in, where));
                if (sx <= 0 || sy <= 0 || sz <= 0) throw corrupt(where, "non-positive block footprint");
                out.add(new StructureBlock(state, vx, vy, vz, sx, sy, sz, faceRemap));
            }
            int connectorCount = getInt(in, where);
            if (connectorCount < 0 || connectorCount > 1_000_000) throw corrupt(where, "bad connector count");
            for (int i = 0; i < connectorCount; i++) {
                String cname = readUtf8(in, where);
                out.connector(cname, new Vec3(getInt(in, where), getInt(in, where), getInt(in, where)),
                        getInt(in, where));
            }
            if (in.hasRemaining()) throw corrupt(where, "trailing bytes");
            return out;
        } catch (GameException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            throw new GameException("Failed to load structure " + where + ": " + e.getMessage(), e);
        }
    }

    private static GameException corrupt(String where, String reason) {
        return new GameException("Corrupt .struct file " + where + ": " + reason);
    }

    private static void writeUtf8(DataOutputStream out, String value) throws IOException {
        byte[] bytes = (value == null ? "" : value).getBytes(StandardCharsets.UTF_8);
        out.writeInt(bytes.length);
        out.write(bytes);
    }

    private static String readUtf8(ByteBuffer in, String where) {
        int len = getInt(in, where);
        if (len < 0 || len > in.remaining()) throw corrupt(where, "truncated UTF-8 string");
        byte[] bytes = new byte[len];
        in.get(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static int getInt(ByteBuffer in, String where) {
        if (in.remaining() < 4) throw corrupt(where, "truncated integer");
        return in.getInt();
    }

    private static int iv(Vec3 v, int component) {
        if (v == null) throw new GameException("Voxel position must not be null");
        return Math.round(component == 0 ? v.x : component == 1 ? v.y : v.z);
    }

    private static long key(int x, int y, int z) {
        return (((long) x & 0x1FFFFFL) << 42) | (((long) y & 0x1FFFFFL) << 21) | ((long) z & 0x1FFFFFL);
    }
}
