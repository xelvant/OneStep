package onestep.world;

import core.Json;
import onestep.core.GameException;
import onestep.math.Vec3;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * JSON authoring source for {@link Structure}, compiled into the existing gzip {@code .struct}
 * runtime cache. JSON is intentionally compact-but-readable: palette indices and short arrays
 * keep large builds small, while hand-authored files can use named palette entries and
 * {@code fill}/{@code block}/{@code door} operations.
 *
 * <p>Schema version 1:
 * <pre>
 * {
 *   "format": "onestep.structure.source",
 *   "version": 1,
 *   "name": "hut",
 *   "region": [0,0,0,192,64,128],
 *   "palette": ["stone", "marker"],
 *   "ops": [ ["fill",0, 0,0,0, 192,64,128], ["door",1, 64,64,0, 4] ],
 *   "blocks": [ [128,128,64, 1, 0, 0, 0x0002c688, 64,64,64] ],
 *   "connectors": [ ["front",64,64,0,4] ]
 * }
 * </pre>
 * Hex numbers are accepted by the parser through {@link Integer#decode(String)} only when the
 * value is a JSON string; plain decimal integers are preferred for tool-generated files.
 */
public final class StructureSource {
    public static final String FORMAT = "onestep.structure.source";
    public static final int VERSION = 1;

    private StructureSource() { }

    /** Parses a source document into an expanded runtime structure. */
    public static Structure fromJson(String json, String sourceName) {
        String where = sourceName == null ? "structure source" : "'" + sourceName + "'";
        Map<String, Object> root;
        try {
            root = Json.parseObject(json);
        } catch (RuntimeException e) {
            throw new GameException("Invalid structure JSON in " + where + ": " + e.getMessage(), e);
        }
        if (!FORMAT.equals(root.get("format"))) {
            throw new GameException("Invalid structure JSON in " + where + ": expected format '" + FORMAT + "'");
        }
        if (intOf(root.get("version"), where) != VERSION) {
            throw new GameException("Unsupported structure source version in " + where
                    + ": expected " + VERSION);
        }
        String name = root.get("name") instanceof String s && !s.isBlank() ? s : "structure";
        Structure out = Structure.create(name);

        List<String> palette = parsePalette(root.get("palette"), where);
        parseOps(root.get("ops"), out, palette, where);
        parseBlocks(root.get("blocks"), out, palette, where);
        parseConnectors(root.get("connectors"), out, where);
        return out;
    }

    /** Reads the editable region bounds from a source document, or null when absent. */
    public static int[] region(String json) {
        Map<String, Object> root = Json.parseObject(json);
        Object value = root.get("region");
        if (!(value instanceof List<?> list) || list.size() < 6) return null;
        String where = "region";
        return new int[]{intOf(list.get(0), where), intOf(list.get(1), where), intOf(list.get(2), where),
                intOf(list.get(3), where), intOf(list.get(4), where), intOf(list.get(5), where)};
    }

    /** Reads a JSON source file and expands it without touching the cache. */
    public static Structure fromFile(Path source) {
        requirePath(source);
        try {
            return fromJson(Files.readString(source, StandardCharsets.UTF_8), source.toString());
        } catch (IOException e) {
            throw new GameException("Failed to read structure source '" + source + "': " + e.getMessage(), e);
        }
    }

    /** Serializes a structure to the compact authoring source format. */
    public static String toJson(Structure structure, int[] region) {
        if (structure == null) throw new GameException("Structure source requires a structure");
        List<StructureBlock> blocks = structure.blocks();
        LinkedHashMap<String, Integer> palette = new LinkedHashMap<>();
        for (StructureBlock b : blocks) palette.putIfAbsent(b.type().name, palette.size());

        StringBuilder sb = new StringBuilder(1024 + blocks.size() * 48);
        sb.append("{\n  \"format\": ").append(Json.stringify(FORMAT)).append(",\n");
        sb.append("  \"version\": ").append(VERSION).append(",\n");
        sb.append("  \"name\": ").append(Json.stringify(structure.name())).append(",\n");
        if (region != null && region.length >= 6) {
            sb.append("  \"region\": [").append(region[0]).append(',').append(region[1]).append(',')
                    .append(region[2]).append(',').append(region[3]).append(',')
                    .append(region[4]).append(',').append(region[5]).append("],\n");
        }
        sb.append("  \"palette\": [");
        int p = 0;
        for (String n : palette.keySet()) sb.append(p++ == 0 ? "" : ",").append(Json.stringify(n));
        sb.append("],\n  \"ops\": [],\n  \"blocks\": [");
        for (int i = 0; i < blocks.size(); i++) {
            StructureBlock b = blocks.get(i);
            sb.append(i == 0 ? "\n    " : ",\n    ");
            sb.append('[').append(b.vx).append(',').append(b.vy).append(',').append(b.vz).append(',')
                    .append(palette.get(b.type().name)).append(',')
                    .append(b.state.rotation()).append(',').append(b.state.variant()).append(',')
                    .append(b.faceRemap).append(',')
                    .append(b.sx).append(',').append(b.sy).append(',').append(b.sz).append(']');
        }
        if (!blocks.isEmpty()) sb.append("\n  ");
        sb.append("],\n  \"connectors\": [");
        List<Connector> connectors = structure.connectors();
        for (int i = 0; i < connectors.size(); i++) {
            Connector c = connectors.get(i);
            sb.append(i == 0 ? "\n    " : ",\n    ");
            sb.append('[').append(Json.stringify(c.name)).append(',').append((int) c.rel.x).append(',')
                    .append((int) c.rel.y).append(',').append((int) c.rel.z).append(',')
                    .append(c.facing).append(']');
        }
        if (!connectors.isEmpty()) sb.append("\n  ");
        sb.append("]\n}\n");
        return sb.toString();
    }

    /** Writes a JSON authoring source, replacing the target atomically. */
    public static void saveJson(Path target, Structure structure, int[] region) {
        requirePath(target);
        saveJson(target, toJson(structure, region));
    }

    /** Writes an already-built JSON authoring source, replacing the target atomically. */
    public static void saveJson(Path target, String json) {
        requirePath(target);
        if (json == null) throw new GameException("Structure source JSON must not be null");
        try {
            byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
            Path parent = target.toAbsolutePath().getParent();
            if (parent != null) Files.createDirectories(parent);
            Path temp = Files.createTempFile(parent, target.getFileName().toString(), ".tmp");
            try {
                Files.write(temp, bytes);
                atomicMove(temp, target);
            } finally {
                Files.deleteIfExists(temp);
            }
        } catch (IOException e) {
            throw new GameException("Failed to save structure source '" + target + "': " + e.getMessage(), e);
        }
    }

    /** Compiles a JSON source into the gzip {@code .struct} runtime cache. */
    public static Structure compile(Path source, Path cache) {
        requirePath(source);
        requirePath(cache);
        try {
            return compile(Files.readString(source, StandardCharsets.UTF_8), cache, source.toString());
        } catch (IOException e) {
            throw new GameException("Failed to read structure source '" + source + "': " + e.getMessage(), e);
        }
    }

    /** Compiles an in-memory JSON source without reading a file on the calling thread. */
    public static Structure compile(String json, Path cache, String sourceName) {
        requirePath(cache);
        Structure structure = fromJson(json, sourceName);
        try {
            Path parent = cache.toAbsolutePath().getParent();
            if (parent != null) Files.createDirectories(parent);
            Path temp = Files.createTempFile(parent, cache.getFileName().toString(), ".tmp");
            try {
                structure.save(temp);
                atomicMove(temp, cache);
            } finally {
                Files.deleteIfExists(temp);
            }
        } catch (IOException | RuntimeException e) {
            throw new GameException("Failed to compile structure cache '" + cache + "': " + e.getMessage(), e);
        }
        return structure;
    }

    /**
     * Loads the compiled cache when it is at least as new as the source, otherwise recompiles.
     * A failed cache load always recompiles instead of surfacing a stale corruption.
     */
    public static Structure loadOrCompile(Path source, Path cache) {
        requirePath(source);
        requirePath(cache);
        if (Files.exists(cache) && Files.exists(source)) {
            try {
                if (Files.getLastModifiedTime(source).compareTo(Files.getLastModifiedTime(cache)) <= 0) {
                    return Structure.load(cache);
                }
            } catch (IOException | RuntimeException ignored) {
                // Recompile below; a bad or stale cache is never authoritative.
            }
        }
        return compile(source, cache);
    }

    private static void parseOps(Object value, Structure out, List<String> palette, String where) {
        if (value == null) return;
        if (!(value instanceof List<?> ops)) throw invalid(where, "'ops' must be an array");
        for (int i = 0; i < ops.size(); i++) {
            if (!(ops.get(i) instanceof List<?> op) || op.isEmpty()) {
                throw invalid(where, "ops[" + i + "] must be a non-empty array");
            }
            String kind = String.valueOf(op.get(0));
            switch (kind) {
                case "fill" -> {
                    require(op.size() >= 8, where, "fill needs type and six bounds");
                    BlockType type = typeOf(op.get(1), palette, where);
                    out.fill(type, new Vec3(intOf(op.get(2), where), intOf(op.get(3), where), intOf(op.get(4), where)),
                            new Vec3(intOf(op.get(5), where), intOf(op.get(6), where), intOf(op.get(7), where)));
                }
                case "block" -> {
                    require(op.size() >= 5, where, "block needs type and position");
                    BlockState state = state(typeOf(op.get(1), palette, where), op, 4, where);
                    out.block(state, intOf(op.get(2), where), intOf(op.get(3), where), intOf(op.get(4), where));
                }
                case "door" -> {
                    require(op.size() >= 6, where, "door needs type, position and facing");
                    BlockType type = typeOf(op.get(1), palette, where);
                    out.door(new Vec3(intOf(op.get(2), where), intOf(op.get(3), where),
                            intOf(op.get(4), where)), intOf(op.get(5), where), type);
                }
                default -> throw invalid(where, "unknown op '" + kind + "'");
            }
        }
    }

    private static void parseBlocks(Object value, Structure out, List<String> palette, String where) {
        if (value == null) return;
        if (!(value instanceof List<?> blocks)) throw invalid(where, "'blocks' must be an array");
        for (int i = 0; i < blocks.size(); i++) {
            if (!(blocks.get(i) instanceof List<?> b) || b.size() < 4) {
                throw invalid(where, "blocks[" + i + "] needs at least x,y,z,type");
            }
            BlockState state = state(typeOf(b.get(3), palette, where), b, 4, where);
            int faceRemap = b.size() > 6 ? intOf(b.get(6), where) : 0x0002C688;
            int sx = b.size() > 7 ? intOf(b.get(7), where) : state.type().sizeX();
            int sy = b.size() > 8 ? intOf(b.get(8), where) : state.type().sizeY();
            int sz = b.size() > 9 ? intOf(b.get(9), where) : state.type().sizeZ();
            out.block(new StructureBlock(state, intOf(b.get(0), where), intOf(b.get(1), where),
                    intOf(b.get(2), where), sx, sy, sz, faceRemap));
        }
    }

    private static BlockState state(BlockType type, List<?> row, int start, String where) {
        BlockState state = BlockState.of(type);
        if (row.size() > start) state.rotation(intOf(row.get(start), where));
        if (row.size() > start + 1) state.variant(intOf(row.get(start + 1), where));
        return state;
    }

    private static void parseConnectors(Object value, Structure out, String where) {
        if (value == null) return;
        if (!(value instanceof List<?> list)) throw invalid(where, "'connectors' must be an array");
        for (int i = 0; i < list.size(); i++) {
            if (!(list.get(i) instanceof List<?> c) || c.size() < 5) {
                throw invalid(where, "connectors[" + i + "] needs name,x,y,z,facing");
            }
            out.connector(String.valueOf(c.get(0)),
                    new Vec3(intOf(c.get(1), where), intOf(c.get(2), where), intOf(c.get(3), where)),
                    intOf(c.get(4), where));
        }
    }

    private static List<String> parsePalette(Object value, String where) {
        List<String> palette = new ArrayList<>();
        if (value == null) return palette;
        if (!(value instanceof List<?> list)) throw invalid(where, "'palette' must be an array");
        for (int i = 0; i < list.size(); i++) {
            Object entry = list.get(i);
            if (entry instanceof String s) palette.add(s);
            else if (entry instanceof Map<?, ?> m && m.get("name") != null) palette.add(String.valueOf(m.get("name")));
            else throw invalid(where, "palette[" + i + "] must be a block name");
        }
        return palette;
    }

    private static BlockType typeOf(Object ref, List<String> palette, String where) {
        if (ref instanceof Number n) {
            int index = n.intValue();
            if (index < 0 || index >= palette.size()) throw invalid(where, "palette index out of range: " + index);
            return resolve(palette.get(index), palette, where);
        }
        return resolve(String.valueOf(ref), palette, where);
    }

    private static BlockType resolve(String name, List<String> palette, String where) {
        BlockType type = BlockType.byName(name);
        if (type == null) {
            throw new GameException("Unknown block type '" + name + "' in " + where
                    + "; register it before loading this structure source");
        }
        return type;
    }

    private static int intOf(Object value, String where) {
        if (value instanceof Number n) return n.intValue();
        if (value instanceof String s) {
            try { return Integer.decode(s); } catch (NumberFormatException ignored) { }
        }
        throw invalid(where, "expected integer, got " + value);
    }

    private static void require(boolean condition, String where, String message) {
        if (!condition) throw invalid(where, message);
    }

    private static GameException invalid(String where, String message) {
        return new GameException("Invalid structure JSON in " + where + ": " + message);
    }

    private static void requirePath(Path path) {
        if (path == null) throw new GameException("Structure source path must not be null");
    }

    private static void atomicMove(Path temp, Path target) throws IOException {
        try {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException unsupported) {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
