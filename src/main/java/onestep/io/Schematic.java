package onestep.io;

import onestep.core.GameException;
import onestep.math.Aabb;
import onestep.world.BlockType;
import onestep.world.Structure;
import onestep.world.World;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Sponge {@code .schem} and Minecraft structure {@code .nbt} import/export.
 *
 * <p><b>No foreign block table and no default palette:</b> callers must provide
 * {@code Map<String,BlockType>} through {@link #blockMap(Map)} or the explicit overloads.
 * Missing mappings are errors, never silent substitutions. The only names treated as empty
 * are the formats' own air/void markers ({@code air}, {@code cave_air}, {@code void_air},
 * {@code structure_void} and their {@code minecraft:} namespaced forms) — this is a
 * format rule, not a game palette. No block type is registered here; all types must already
 * exist before the first {@link World} freezes the registry.</p>
 *
 * <p>NBT parsing is depth-limited with hard elements/string/array limits and is bounds-safe
 * for truncated or hostile input. {@code importLitematic} is deliberately NOT DONE.</p>
 */
public final class Schematic {
    private static final Set<String> EMPTY_NAMES = Set.of(
            "air", "cave_air", "void_air", "structure_void",
            "minecraft:air", "minecraft:cave_air", "minecraft:void_air", "minecraft:structure_void");

    private static volatile Map<String, BlockType> configuredMap;

    private Schematic() { }

    /** Registers schematic loaders/exporters with the central {@link IO} registry. */
    public static void registerIO() {
        IO.<Structure>registerLoader("schem", (in, name) -> {
            byte[] bytes = readBounded(in, name);
            return importSpongeBytes(bytes, name, blockMap());
        });
        IO.<Structure>registerLoader("nbt", (in, name) -> {
            byte[] bytes = readBounded(in, name);
            return importNbtBytes(bytes, name, blockMap());
        });
        IO.<Object>registerExporter("schem", (value, out, name) -> {
            if (!(value instanceof Aabb box)) {
                throw new GameException(name + ": Sponge export expects Aabb voxel bounds");
            }
            out.write(spongeBytes(box, World.current(), name));
        });
        IO.<Object>registerExporter("nbt", (value, out, name) -> {
            if (!(value instanceof Aabb box)) {
                throw new GameException(name + ": Minecraft export expects Aabb voxel bounds");
            }
            out.write(nbtBytes(box, World.current(), name));
        });
    }

    /** Supplies the caller-owned foreign-name to BlockType mapping used by path-only imports. */
    public static void blockMap(Map<String, BlockType> map) {
        configuredMap = map == null ? null : Collections.unmodifiableMap(new LinkedHashMap<>(map));
    }

    /** Returns the configured map, or throws with a clear message when none was supplied. */
    public static Map<String, BlockType> blockMap() {
        Map<String, BlockType> map = configuredMap;
        if (map == null) {
            throw new GameException("Schematic: no block map; call Schematic.blockMap(Map) first");
        }
        return map;
    }

    // ------------------------------------------------------------ Sponge input

    /** Imports a Sponge v2/v3 .schem using the map supplied to {@link #blockMap(Map)}. */
    public static Structure importSponge(String path) { return importSponge(Path.of(path), blockMap()); }

    /** @see #importSponge(String) */
    public static Structure importSponge(Path path) { return importSponge(path, blockMap()); }

    /** Imports a .schem with an explicit foreign-name mapping (never a default palette). */
    public static Structure importSponge(String path, Map<String, BlockType> map) {
        return importSponge(Path.of(path), map);
    }

    /** @see #importSponge(String, Map) */
    public static Structure importSponge(Path path, Map<String, BlockType> map) {
        if (path == null) throw new GameException("Schematic: null path");
        Map<String, BlockType> blocks = requireMap(map);
        try {
            byte[] file = readFileBytes(path);
            byte[] decoded = decompressIfNeeded(file, path.toString());
            return importSpongeBytes(decoded, path.toString(), blocks);
        } catch (GameException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new GameException(path + ": cannot import Sponge schematic: " + e.getMessage(), e);
        }
    }

    private static Structure importSpongeBytes(byte[] bytes, String file, Map<String, BlockType> map) {
        Object rootObj = Nbt.parse(bytes, file);
        Map<String, Object> root = compound(rootObj, file, "root");
        int w = intValue(root.get("Width"), file, "Width");
        int h = intValue(root.get("Height"), file, "Height");
        int len = intValue(root.get("Length"), file, "Length");
        checkVolume(w, h, len, file);
        int version = root.containsKey("Version") ? intValue(root.get("Version"), file, "Version") : 1;
        byte[] raw = null;
        byte[] meta = null;
        Map<Integer, String> names = new LinkedHashMap<>();
        if (version <= 1) {
            raw = byteArray(root.get("Blocks"), file, "Blocks");
            meta = root.containsKey("Data") ? byteArray(root.get("Data"), file, "Data") : null;
        } else {
            Object palette = root.get("Palette");
            if (palette instanceof Map<?, ?> pm) {
                int auto = 0;
                for (Map.Entry<?, ?> e : pm.entrySet()) {
                    String key = String.valueOf(e.getKey());
                    Object value = e.getValue();
                    String name = key;
                    int id = auto;
                    if (value instanceof String s) name = s;
                    else if (value instanceof Map<?, ?> state) {
                        if (state.get("Name") instanceof String s) name = s;
                        if (state.get("StateId") instanceof Number n) id = n.intValue();
                    } else if (value instanceof Number n) {
                        id = n.intValue();
                    }
                    names.put(id, name);
                    auto = Math.max(auto, id + 1);
                }
            }
            Object blocks = root.get("Blocks");
            if (blocks instanceof Map<?, ?> bm && bm.get("Data") instanceof byte[] data) raw = data;
            else if (blocks instanceof byte[] legacy) raw = legacy;
            else throw new GameException(file + ": Sponge v" + version + " has no Blocks.Data array");
        }
        int volume = w * h * len;
        if (raw.length < volume || (meta != null && meta.length < volume)) {
            throw new GameException(file + ": Sponge block/data arrays shorter than schematic volume " + volume);
        }
        ByteReader stream = ByteReader.wrap(raw, 0, raw.length, file).littleEndian();
        Structure out = Structure.create(baseName(file));
        for (int i = 0; i < volume; i++) {
            int id;
            int data = meta == null ? 0 : meta[i] & 0xF;
            if (version <= 1) {
                id = raw[i] & 0xFF;
            } else {
                long v = stream.readVarint();
                if (v < 0 || v > Integer.MAX_VALUE) throw new GameException(file + ": bad palette index " + v);
                id = (int) v;
            }
            String name;
            if (version <= 1) {
                name = Integer.toString(id);
                if (map.containsKey(id + ":" + data)) name = id + ":" + data;
            } else {
                name = names.get(id);
            }
            if (name == null) throw new GameException(file + ": palette index " + id + " has no block name");
            if (isEmptyName(name)) continue;
            BlockType type = lookup(map, name);
            if (type == null) throw new GameException(file + ": no BlockType mapping for '" + name + "'");
            int x = i % w;
            int z = (i / w) % len;
            int y = i / (w * len);
            if (type != BlockType.AIR) out.block(type, x, y, z);
        }
        return out;
    }

    // ------------------------------------------------------- Minecraft input

    /** Imports a gzip Minecraft structure NBT using the map supplied to {@link #blockMap(Map)}. */
    public static Structure importNbt(String path) { return importNbt(Path.of(path), blockMap()); }

    /** @see #importNbt(String) */
    public static Structure importNbt(Path path) { return importNbt(path, blockMap()); }

    /** Imports a Minecraft structure NBT with an explicit foreign-name mapping. */
    public static Structure importNbt(String path, Map<String, BlockType> map) {
        return importNbt(Path.of(path), map);
    }

    /** @see #importNbt(String, Map) */
    public static Structure importNbt(Path path, Map<String, BlockType> map) {
        if (path == null) throw new GameException("Schematic: null path");
        Map<String, BlockType> blocks = requireMap(map);
        try {
            byte[] decoded = decompressIfNeeded(readFileBytes(path), path.toString());
            return importNbtBytes(decoded, path.toString(), blocks);
        } catch (GameException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new GameException(path + ": cannot import structure NBT: " + e.getMessage(), e);
        }
    }

    private static Structure importNbtBytes(byte[] bytes, String file, Map<String, BlockType> map) {
        Map<String, Object> root = compound(Nbt.parse(bytes, file), file, "root");
        int[] size = intArray(root.get("size"), file, "size");
        if (size.length != 3) throw new GameException(file + ": structure 'size' must have 3 values");
        int w = size[0], h = size[1], d = size[2];
        checkVolume(w, h, d, file);
        List<Object> palette = list(root.get("palette"), file, "palette");
        if (palette.size() > IoLimits.maxElements) {
            throw new GameException(file + ": too many palette entries " + palette.size());
        }
        List<String> names = new ArrayList<>(palette.size());
        for (int i = 0; i < palette.size(); i++) {
            Map<String, Object> state = compound(palette.get(i), file, "palette[" + i + "]");
            Object name = state.get("Name");
            if (!(name instanceof String s)) throw new GameException(file + ": palette entry " + i + " has no Name");
            names.add(s);
        }
        Structure out = Structure.create(baseName(file));
        List<Object> blocks = list(root.get("blocks"), file, "blocks");
        if (blocks.size() > IoLimits.maxElements) {
            throw new GameException(file + ": too many blocks " + blocks.size());
        }
        for (int i = 0; i < blocks.size(); i++) {
            Map<String, Object> block = compound(blocks.get(i), file, "blocks[" + i + "]");
            int[] pos = intArray(block.get("pos"), file, "blocks[" + i + "].pos");
            if (pos.length != 3) throw new GameException(file + ": block pos must have 3 values");
            int state = intValue(block.get("state"), file, "blocks[" + i + "].state");
            if (state < 0 || state >= names.size()) {
                throw new GameException(file + ": block state index " + state + " outside palette");
            }
            String name = names.get(state);
            if (isEmptyName(name)) continue;
            BlockType type = lookup(map, name);
            if (type == null) throw new GameException(file + ": no BlockType mapping for '" + name + "'");
            if (pos[0] < 0 || pos[1] < 0 || pos[2] < 0 || pos[0] >= w || pos[1] >= h || pos[2] >= d) {
                throw new GameException(file + ": block position outside structure size");
            }
            if (type != BlockType.AIR) out.block(type, pos[0], pos[1], pos[2]);
        }
        return out;
    }

    /** NOT DONE: Litematic (LiteLib) NBT with named regions is not implemented. */
    public static Structure importLitematic(String path) {
        throw new GameException("Schematic: importLitematic NOT DONE for " + path
                + " (use importSponge or importNbt; no placeholder file is written)");
    }

    /** NOT DONE: Litematic (LiteLib) NBT with named regions is not implemented. */
    public static Structure importLitematic(Path path, Map<String, BlockType> map) {
        throw new GameException("Schematic: importLitematic NOT DONE for " + path
                + " (use importSponge or importNbt; no placeholder file is written)");
    }

    // ----------------------------------------------------------- Sponge output

    /** Exports the current world region as Sponge v2 .schem (gzip NBT). */
    public static void exportSponge(Aabb voxelBounds, Path path) {
        exportSponge(voxelBounds, World.current(), path);
    }

    /** @see #exportSponge(Aabb, Path) */
    public static void exportSponge(Aabb voxelBounds, String path) {
        exportSponge(voxelBounds, Path.of(path));
    }

    /** Exports a region of an explicit world as Sponge v2 .schem. */
    public static void exportSponge(Aabb voxelBounds, World world, Path path) {
        writeFile(path, spongeBytes(voxelBounds, world, path == null ? "schem" : path.toString()));
    }

    /** @see #exportSponge(Aabb, World, Path) */
    public static void exportSponge(Aabb voxelBounds, World world, String path) {
        exportSponge(voxelBounds, world, Path.of(path));
    }

    private static byte[] spongeBytes(Aabb box, World world, String file) {
        if (world == null) throw new GameException("Schematic: no current World for " + file);
        Aabb v = IoLimitsBounds.voxel(box, file);
        int w = (int) (v.maxX - v.minX), h = (int) (v.maxY - v.minY), d = (int) (v.maxZ - v.minZ);
        checkVolume(w, h, d, file);
        List<onestep.world.PlacedBlock> found = new ArrayList<>();
        world.forEachBlock(b -> {
            if (b.type == BlockType.AIR || b.maxVx() <= v.minX || b.vx >= v.maxX
                    || b.maxVy() <= v.minY || b.vy >= v.maxY || b.maxVz() <= v.minZ || b.vz >= v.maxZ) return;
            found.add(snapshot(b));
        });
        if (found.size() > IoLimits.maxElements) throw new GameException(file + ": too many blocks " + found.size());
        LinkedHashMap<String, Integer> palette = new LinkedHashMap<>();
        for (var b : found) palette.putIfAbsent(b.type.name, palette.size());
        int volume = w * h * d;
        ByteWriter data = ByteWriter.create(Math.min(1 << 20, Math.max(64, volume)));
        for (int y = 0; y < h; y++) for (int z = 0; z < d; z++) for (int x = 0; x < w; x++) {
            int id = 0;
            for (var b : found) {
                if (b.vx == v.minX + x && b.vy == v.minY + y && b.vz == v.minZ + z) {
                    id = palette.get(b.type.name);
                    break;
                }
            }
            data.writeVarint(id);
        }
        NbtWriter nbt = new NbtWriter(ByteWriter.create().bigEndian());
        nbt.writeU8(10).name("");
        nbt.writeU8(3).name("Version").writeInt(2);
        nbt.writeU8(3).name("DataVersion").writeInt(0);
        nbt.writeU8(2).name("Width").writeShort(w);
        nbt.writeU8(2).name("Height").writeShort(h);
        nbt.writeU8(2).name("Length").writeShort(d);
        nbt.writeU8(10).name("Palette");
        for (Map.Entry<String, Integer> e : palette.entrySet()) nbt.writeU8(3).name(e.getKey()).writeInt(e.getValue());
        nbt.writeU8(0);
        nbt.writeU8(10).name("Blocks");
        nbt.writeU8(7).name("Data").writeInt(data.position()).writeBytes(data.toBytes());
        nbt.writeU8(0);
        nbt.writeU8(9).name("Entities").writeU8(1).writeInt(0);
        nbt.writeU8(0); // end root
        return gzip(nbt.toBytes(), file);
    }

    // ------------------------------------------------------ Minecraft output

    /** Exports the current world region as a gzip Minecraft structure NBT. */
    public static void exportNbt(Aabb voxelBounds, Path path) { exportNbt(voxelBounds, World.current(), path); }

    /** @see #exportNbt(Aabb, Path) */
    public static void exportNbt(Aabb voxelBounds, String path) { exportNbt(voxelBounds, Path.of(path)); }

    /** Exports a region of an explicit world as a Minecraft structure NBT. */
    public static void exportNbt(Aabb voxelBounds, World world, Path path) {
        writeFile(path, nbtBytes(voxelBounds, world, path == null ? "nbt" : path.toString()));
    }

    /** @see #exportNbt(Aabb, World, Path) */
    public static void exportNbt(Aabb voxelBounds, World world, String path) {
        exportNbt(voxelBounds, world, Path.of(path));
    }

    private static byte[] nbtBytes(Aabb box, World world, String file) {
        if (world == null) throw new GameException("Schematic: no current World for " + file);
        Aabb v = IoLimitsBounds.voxel(box, file);
        int w = (int) (v.maxX - v.minX), h = (int) (v.maxY - v.minY), d = (int) (v.maxZ - v.minZ);
        checkVolume(w, h, d, file);
        List<onestep.world.PlacedBlock> found = new ArrayList<>();
        world.forEachBlock(b -> {
            if (b.type == BlockType.AIR || b.maxVx() <= v.minX || b.vx >= v.maxX
                    || b.maxVy() <= v.minY || b.vy >= v.maxY || b.maxVz() <= v.minZ || b.vz >= v.maxZ) return;
            found.add(snapshot(b));
        });
        if (found.size() > IoLimits.maxElements) throw new GameException(file + ": too many blocks " + found.size());
        LinkedHashMap<String, Integer> palette = new LinkedHashMap<>();
        for (var b : found) palette.putIfAbsent(b.type.name, palette.size());

        NbtWriter nbt = new NbtWriter(ByteWriter.create().bigEndian());
        nbt.writeU8(10).name("");
        nbt.writeU8(3).name("DataVersion").writeInt(0);
        nbt.writeU8(11).name("size").writeInt(3).writeInt(w).writeInt(h).writeInt(d);
        nbt.writeU8(9).name("palette").writeU8(10).writeInt(palette.size());
        for (Map.Entry<String, Integer> e : palette.entrySet()) {
            nbt.writeU8(8).name("Name").name(e.getKey());
            nbt.writeU8(0);
        }
        nbt.writeU8(9).name("blocks").writeU8(10).writeInt(found.size());
        for (var b : found) {
            nbt.writeU8(11).name("pos").writeInt(3)
                    .writeInt(b.vx - (int) v.minX).writeInt(b.vy - (int) v.minY).writeInt(b.vz - (int) v.minZ);
            nbt.writeU8(3).name("state").writeInt(palette.get(b.type.name));
            nbt.writeU8(0);
        }
        nbt.writeU8(0); // end root
        return gzip(nbt.toBytes(), file);
    }

    private static onestep.world.PlacedBlock snapshot(onestep.world.PlacedBlock source) {
        onestep.world.PlacedBlock b = new onestep.world.PlacedBlock();
        b.copyFrom(source);
        return b;
    }

    // --------------------------------------------------------------- NBT model

    /** Minimal bounds-safe NBT reader; every container is size/depth checked. */
    private static final class Nbt {
        static Object parse(byte[] bytes, String file) {
            ByteReader r = ByteReader.of(bytes, file).bigEndian();
            int type = r.readU8();
            if (type != 10) throw new GameException(file + ": NBT root is not a compound (type " + type + ")");
            String name = readName(r, file);
            Object root = payload(r, type, name.isEmpty() ? "root" : name, 0, file);
            if (r.remaining() != 0) throw new GameException(file + ": trailing bytes after NBT root");
            return root;
        }

        private static String readName(ByteReader r, String file) {
            int len = (r.readU8() << 8) | r.readU8();
            if (len > IoLimits.maxStringBytes || len > r.remaining()) {
                throw new GameException(file + ": invalid NBT name length " + len);
            }
            return new String(r.readBytes(len), StandardCharsets.UTF_8);
        }

        private static Object payload(ByteReader r, int type, String where, int depth, String file) {
            if (depth > IoLimits.maxNestingDepth) throw new GameException(file + ": NBT nesting too deep at " + where);
            return switch (type) {
                case 0 -> null;
                case 1 -> r.readByte();
                case 2 -> r.readShort();
                case 3 -> r.readInt();
                case 4 -> r.readLong();
                case 5 -> r.readFloat();
                case 6 -> r.readDouble();
                case 7 -> {
                    int len = r.readInt();
                    checkArray(len, 1, where, file);
                    yield r.readBytes(len);
                }
                case 8 -> {
                    int len = (r.readU8() << 8) | r.readU8();
                    if (len > IoLimits.maxStringBytes || len > r.remaining()) {
                        throw new GameException(file + ": invalid NBT string length at " + where);
                    }
                    yield new String(r.readBytes(len), StandardCharsets.UTF_8);
                }
                case 9 -> {
                    int item = r.readU8();
                    int count = r.readInt();
                    if (count < 0 || count > IoLimits.maxElements || (count > 0 && item == 0)) {
                        throw new GameException(file + ": invalid NBT list at " + where);
                    }
                    if (count > r.remaining()) throw new GameException(file + ": truncated NBT list at " + where);
                    List<Object> list = new ArrayList<>(Math.min(count, 1024));
                    for (int i = 0; i < count; i++) list.add(payload(r, item, where + "[" + i + "]", depth + 1, file));
                    yield list;
                }
                case 10 -> {
                    Map<String, Object> map = new LinkedHashMap<>();
                    while (true) {
                        int childType = r.readU8();
                        if (childType == 0) break;
                        String childName = readName(r, file);
                        if (map.size() >= IoLimits.maxElements) {
                            throw new GameException(file + ": too many NBT entries at " + where);
                        }
                        map.put(childName, payload(r, childType, where + "." + childName, depth + 1, file));
                    }
                    yield map;
                }
                case 11 -> {
                    int len = r.readInt();
                    checkArray(len, 4, where, file);
                    int[] out = new int[len];
                    for (int i = 0; i < len; i++) out[i] = r.readInt();
                    yield out;
                }
                case 12 -> {
                    int len = r.readInt();
                    checkArray(len, 8, where, file);
                    long[] out = new long[len];
                    for (int i = 0; i < len; i++) out[i] = r.readLong();
                    yield out;
                }
                default -> throw new GameException(file + ": unknown NBT tag type " + type + " at " + where);
            };
        }

        private static void checkArray(int len, int stride, String where, String file) {
            if (len < 0 || len > IoLimits.maxElements || (long) len * stride > IoLimits.maxDecodedBytes) {
                throw new GameException(file + ": invalid NBT array length " + len + " at " + where);
            }
        }
    }

    // ----------------------------------------------------------------- helpers

    private static final class IoLimitsBounds {
        static Aabb voxel(Aabb box, String file) {
            if (box == null) throw new GameException(file + ": null voxel bounds");
            int minX = (int) Math.floor(box.minX), minY = (int) Math.floor(box.minY), minZ = (int) Math.floor(box.minZ);
            int maxX = (int) Math.ceil(box.maxX), maxY = (int) Math.ceil(box.maxY), maxZ = (int) Math.ceil(box.maxZ);
            if (maxX <= minX || maxY <= minY || maxZ <= minZ) throw new GameException(file + ": empty voxel bounds");
            return new Aabb(minX, minY, minZ, maxX, maxY, maxZ);
        }
    }

    /** Fluent big-endian NBT writer built on the bounds-safe {@link ByteWriter}. */
    private static final class NbtWriter {
        private final ByteWriter out;

        NbtWriter(ByteWriter out) { this.out = out; }

        NbtWriter writeU8(int v) { out.writeU8(v); return this; }
        NbtWriter writeInt(int v) { out.writeInt(v); return this; }
        NbtWriter writeShort(int v) { out.writeShort(v); return this; }
        NbtWriter writeBytes(byte[] bytes) { out.writeBytes(bytes); return this; }
        byte[] toBytes() { return out.toBytes(); }

        /** u16-length-prefixed UTF-8 tag name. */
        NbtWriter name(String value) {
            byte[] utf = (value == null ? "" : value).getBytes(StandardCharsets.UTF_8);
            if (utf.length > 0xFFFF || utf.length > IoLimits.maxStringBytes) {
                throw new GameException("Schematic: NBT name too long " + utf.length);
            }
            out.writeShort(utf.length).writeBytes(utf);
            return this;
        }
    }

    private static Map<String, BlockType> requireMap(Map<String, BlockType> map) {
        if (map == null) throw new GameException("Schematic: null block map; foreign names require caller mapping");
        return map;
    }

    private static BlockType lookup(Map<String, BlockType> map, String name) {
        BlockType type = map.get(name);
        if (type == null && name.startsWith("minecraft:")) type = map.get(name.substring("minecraft:".length()));
        if (type == null && !name.startsWith("minecraft:")) type = map.get("minecraft:" + name);
        return type;
    }

    private static boolean isEmptyName(String name) {
        return name != null && EMPTY_NAMES.contains(name.toLowerCase(Locale.ROOT));
    }

    private static void checkVolume(int w, int h, int d, String file) {
        if (w <= 0 || h <= 0 || d <= 0) throw new GameException(file + ": invalid schematic size " + w + "x" + h + "x" + d);
        long total = (long) w * h * d;
        if (total > IoLimits.maxElements) {
            throw new GameException(file + ": schematic volume " + total + " exceeds limit " + IoLimits.maxElements);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> compound(Object value, String file, String where) {
        if (!(value instanceof Map<?, ?> map)) throw new GameException(file + ": " + where + " is not an NBT compound");
        return (Map<String, Object>) map;
    }

    private static List<Object> list(Object value, String file, String where) {
        if (!(value instanceof List<?> list)) throw new GameException(file + ": " + where + " is not an NBT list");
        return (List<Object>) list;
    }

    private static byte[] byteArray(Object value, String file, String where) {
        if (!(value instanceof byte[] bytes)) throw new GameException(file + ": " + where + " is not a byte array");
        return bytes;
    }

    private static int[] intArray(Object value, String file, String where) {
        if (!(value instanceof int[] ints)) throw new GameException(file + ": " + where + " is not an int array");
        return ints;
    }

    private static int intValue(Object value, String file, String where) {
        if (!(value instanceof Number n)) throw new GameException(file + ": " + where + " is not a number");
        return n.intValue();
    }

    private static byte[] readFileBytes(Path path) {
        try {
            long size = Files.size(path);
            IoLimits.checkBytes(size, path.toString());
            if (size > Integer.MAX_VALUE) throw new GameException(path + ": file too large " + size);
            return Files.readAllBytes(path);
        } catch (IOException e) {
            throw new GameException(path + ": cannot read schematic: " + e.getMessage(), e);
        }
    }

    private static byte[] readBounded(InputStream in, String name) {
        try {
            byte[] bytes = in.readNBytes((int) Math.min(Integer.MAX_VALUE, IoLimits.maxDecodedBytes + 1));
            IoLimits.checkBytes(bytes.length, name);
            return bytes;
        } catch (IOException e) {
            throw new GameException(name + ": cannot read schematic stream: " + e.getMessage(), e);
        }
    }

    private static byte[] decompressIfNeeded(byte[] bytes, String file) {
        boolean gz = bytes.length >= 2 && (bytes[0] & 0xFF) == 0x1F && (bytes[1] & 0xFF) == 0x8B;
        if (!gz) return bytes;
        try (InputStream in = new GZIPInputStream(new ByteArrayInputStream(bytes))) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(bytes.length * 2, 1 << 20));
            byte[] buf = new byte[8192];
            long total = 0;
            int n;
            while ((n = in.read(buf)) >= 0) {
                total += n;
                if (total > IoLimits.maxInflateBytes) {
                    throw new GameException(file + ": inflated size exceeds limit " + IoLimits.maxInflateBytes);
                }
                out.write(buf, 0, n);
            }
            IoLimits.checkBytes(total, file);
            return out.toByteArray();
        } catch (IOException e) {
            throw new GameException(file + ": cannot inflate NBT: " + e.getMessage(), e);
        }
    }

    private static byte[] gzip(byte[] bytes, String file) {
        try {
            IoLimits.checkBytes(bytes.length, file);
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(64, bytes.length / 2));
            try (GZIPOutputStream gz = new GZIPOutputStream(out)) { gz.write(bytes); }
            return out.toByteArray();
        } catch (IOException e) {
            throw new GameException(file + ": cannot gzip NBT: " + e.getMessage(), e);
        }
    }

    private static void writeFile(Path path, byte[] bytes) {
        if (path == null) throw new GameException("Schematic: null export path");
        try {
            Path parent = path.toAbsolutePath().getParent();
            if (parent != null) Files.createDirectories(parent);
            Files.write(path, bytes);
        } catch (IOException e) {
            throw new GameException(path + ": cannot write schematic: " + e.getMessage(), e);
        }
    }

    private static String baseName(String path) {
        String clean = path.replace('\\', '/');
        int slash = clean.lastIndexOf('/');
        String s = slash >= 0 ? clean.substring(slash + 1) : clean;
        int dot = s.lastIndexOf('.');
        return dot > 0 ? s.substring(0, dot) : s;
    }
}
