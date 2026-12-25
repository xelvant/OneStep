package onestep.io;

import onestep.core.GameException;
import onestep.math.Aabb;
import onestep.world.BlockType;
import onestep.world.Structure;
import onestep.world.World;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Readers/writers for MagicaVoxel {@code .vox}, Qubicle {@code .qb} and {@code binvox}.
 *
 * <p><b>Deviation:</b> this build has no top-level {@code Voxels} type, so a minimal
 * {@link Voxels} value object is nested here. {@code importVox(path)} returns it with raw
 * palette indices; overloads taking a caller-supplied {@code Map<Integer,BlockType>} return a
 * {@link Structure}. No default game palette is embedded and no block types are registered:
 * all types must already exist (and be registered by the game) before the first {@link World}
 * freezes the registry.</p>
 *
 * <p>Format-level empty voxels (index 0 / colour 0) are simply left empty. Truncated,
 * oversized or hostile files raise {@link GameException} and never allocate beyond
 * {@link IoLimits}.</p>
 */
public final class VoxIO {
    private VoxIO() { }

    /** Registers voxel loaders/exporters with the central {@link IO} registry. */
    public static void registerIO() {
        IO.<Voxels>registerLoader("vox", (in, name) -> parseVox(readBounded(in, name), name));
        IO.<Voxels>registerLoader("qb", (in, name) -> parseQb(readBounded(in, name), name));
        IO.<Voxels>registerLoader("binvox", (in, name) -> parseBinvox(readBounded(in, name), name));
        IO.<Object>registerExporter("vox", (value, out, name) -> {
            byte[] bytes = toVox(value, name);
            out.write(bytes);
        });
        IO.<Object>registerExporter("qb", (value, out, name) -> {
            byte[] bytes = toQb(value, name);
            out.write(bytes);
        });
    }

    // -------------------------------------------------------------- Voxels type

    /** Minimal dense voxel grid. {@code data[x + z*w + y*w*d]} stores colour index + 1. */
    public static final class Voxels {
        private final int w, h, d;
        private final int[] data;
        private final int[] palette; // ARGB, length 256; 0 means "no colour supplied"

        Voxels(int w, int h, int d, int[] data, int[] palette) {
            this.w = w; this.h = h; this.d = d; this.data = data;
            this.palette = palette == null ? new int[256] : palette.clone();
        }

        public int width() { return w; }
        public int height() { return h; }
        public int depth() { return d; }
        public int length() { return data.length; }

        public boolean inside(int x, int y, int z) {
            return x >= 0 && y >= 0 && z >= 0 && x < w && y < h && z < d;
        }

        private int index(int x, int y, int z) {
            if (!inside(x, y, z)) throw new GameException("Voxels: position " + x + "," + y + "," + z
                    + " outside " + w + "x" + h + "x" + d);
            return x + z * w + y * w * d;
        }

        /** Colour index in [0,255], or -1 for empty. */
        public int colorIndex(int x, int y, int z) {
            int v = data[index(x, y, z)];
            return v == 0 ? -1 : v - 1;
        }

        public boolean isEmpty(int x, int y, int z) { return data[index(x, y, z)] == 0; }

        /** Palette ARGB colour for a voxel, or 0 when the file supplied no palette entry. */
        public int color(int x, int y, int z) {
            int ci = colorIndex(x, y, z);
            return ci < 0 ? 0 : palette[ci & 0xFF];
        }

        /** Copy of the 256-entry ARGB palette; unsupplied entries are 0. */
        public int[] palette() { return palette.clone(); }

        /** Copy of the raw data array (0 = empty, otherwise colour index + 1). */
        public int[] data() { return data.clone(); }

        /** Converts to a Structure using only caller-provided index-to-type mappings. */
        public Structure toStructure(Map<Integer, BlockType> paletteMap, String name) {
            if (paletteMap == null) {
                throw new GameException("VoxIO: null palette map; supply index -> BlockType explicitly");
            }
            Structure s = Structure.create(name == null ? "vox" : name);
            for (int y = 0; y < h; y++) {
                for (int z = 0; z < d; z++) {
                    for (int x = 0; x < w; x++) {
                        int ci = colorIndex(x, y, z);
                        if (ci < 0) continue;
                        BlockType type = paletteMap.get(ci);
                        if (type == null) {
                            throw new GameException("VoxIO: no palette mapping for colour index " + ci);
                        }
                        if (type != BlockType.AIR) s.block(type, x, y, z);
                    }
                }
            }
            return s;
        }
    }

    // --------------------------------------------------------------- .vox input

    /** Parses a MagicaVoxel file and returns raw voxels with no block mapping. */
    public static Voxels importVox(String path) { return importVox(Path.of(path)); }

    /** @see #importVox(String) */
    public static Voxels importVox(Path path) {
        byte[] bytes = readFile(path);
        return parseVox(bytes, path.toString());
    }

    /** Imports a MagicaVoxel file into a Structure using a caller-supplied palette. */
    public static Structure importVox(String path, Map<Integer, BlockType> paletteMap) {
        return importVox(Path.of(path), paletteMap);
    }

    /** @see #importVox(String, Map) */
    public static Structure importVox(Path path, Map<Integer, BlockType> paletteMap) {
        return importVox(path).toStructure(paletteMap, baseName(path));
    }

    /** Alias for {@link #importVox(Path, Map)} with a clearer return type. */
    public static Structure importVoxStructure(Path path, Map<Integer, BlockType> paletteMap) {
        return importVox(path, paletteMap);
    }

    private static Voxels parseVox(byte[] bytes, String file) {
        ByteReader r = ByteReader.of(bytes, file);
        byte[] magic = r.readBytes(4);
        if (!new String(magic, StandardCharsets.US_ASCII).equals("VOX ")) {
            throw fail(file, "not a MagicaVoxel .vox file (bad magic)");
        }
        int version = r.readInt();
        if (version < 100 || version > 1000) throw fail(file, "unsupported .vox version " + version);
        VoxParse state = new VoxParse(file);
        readChunk(r, state, 0);
        if (state.w <= 0 || state.h <= 0 || state.d <= 0) throw fail(file, "missing or invalid SIZE chunk");
        long total = (long) state.w * state.h * state.d;
        if (total > IoLimits.maxElements) {
            throw fail(file, "voxel volume " + total + " exceeds limit " + IoLimits.maxElements);
        }
        int[] data = state.data == null ? new int[(int) total] : state.data;
        int[] palette = state.palette == null ? new int[256] : state.palette;
        return new Voxels(state.w, state.h, state.d, data, palette);
    }

    private static final class VoxParse {
        final String file;
        int w, h, d;
        int[] data;
        int[] palette;
        VoxParse(String file) { this.file = file; }
    }

    /** Reads one RIFF-style chunk: 4-byte id, content size, children size, then children. */
    private static void readChunk(ByteReader r, VoxParse state, int depth) {
        if (depth > IoLimits.maxNestingDepth) throw fail(state.file, "chunk nesting too deep");
        String id = new String(r.readBytes(4), StandardCharsets.US_ASCII);
        int contentSize = r.readInt();
        int childrenSize = r.readInt();
        checkChunkSize(contentSize, state.file, id);
        checkChunkSize(childrenSize, state.file, id);
        ByteReader content = r.slice(contentSize);
        switch (id) {
            case "SIZE" -> readSize(content, state);
            case "XYZI" -> readXyzi(content, state);
            case "RGBA" -> readRgba(content, state);
            default -> { /* PACK, nTRN, nGRP, nSHP, LAYR, MATL, rOBJ, IMAP are ignored. */ }
        }
        ByteReader children = r.slice(childrenSize);
        while (children.remaining() > 0) readChunk(children, state, depth + 1);
    }

    private static void checkChunkSize(int size, String file, String id) {
        if (size < 0 || size > IoLimits.maxDecodedBytes) {
            throw fail(file, "chunk " + id + " has invalid size " + size);
        }
    }

    private static void readSize(ByteReader r, VoxParse state) {
        if (r.remaining() < 12) throw fail(state.file, "truncated SIZE chunk");
        int w = r.readInt(), h = r.readInt(), d = r.readInt();
        if (w <= 0 || h <= 0 || d <= 0) throw fail(state.file, "invalid SIZE " + w + "x" + h + "x" + d);
        if (w > 256 || h > 256 || d > 256) throw fail(state.file, ".vox axis exceeds 256 voxels");
        long total = (long) w * h * d;
        if (total > IoLimits.maxElements) {
            throw fail(state.file, "voxel volume " + total + " exceeds limit " + IoLimits.maxElements);
        }
        IoLimits.checkDimension(Math.max(w, d), h, state.file);
        if (state.data != null && (state.w != w || state.h != h || state.d != d)) {
            throw fail(state.file, "multiple models with different SIZE chunks are not supported");
        }
        state.w = w; state.h = h; state.d = d;
        if (state.data == null) state.data = new int[(int) total];
    }

    private static void readXyzi(ByteReader r, VoxParse state) {
        if (state.data == null) throw fail(state.file, "XYZI chunk before SIZE chunk");
        int count = r.readInt();
        if (count < 0 || count > IoLimits.maxElements || (long) count * 4 > r.remaining()) {
            throw fail(state.file, "invalid XYZI voxel count " + count);
        }
        for (int i = 0; i < count; i++) {
            int x = r.readU8(), y = r.readU8(), z = r.readU8(), c = r.readU8();
            if (x >= state.w || y >= state.h || z >= state.d) {
                throw fail(state.file, "voxel " + x + "," + y + "," + z + " outside SIZE");
            }
            // Format-level empty entries (colour 0) are simply skipped.
            if (c != 0) state.data[x + z * state.w + y * state.w * state.d] = c + 1;
        }
    }

    private static void readRgba(ByteReader r, VoxParse state) {
        if (r.remaining() < 1024) throw fail(state.file, "truncated RGBA palette chunk");
        int[] palette = new int[256];
        for (int i = 0; i < 256; i++) {
            int red = r.readU8(), green = r.readU8(), blue = r.readU8(), alpha = r.readU8();
            palette[i] = (alpha << 24) | (red << 16) | (green << 8) | blue;
        }
        state.palette = palette;
    }

    // -------------------------------------------------------------- .vox output

    /** Writes raw voxels as a MagicaVoxel file with SIZE, XYZI and (when known) RGBA chunks. */
    public static void exportVox(Voxels voxels, String path) { exportVox(voxels, Path.of(path)); }

    /** @see #exportVox(Voxels, String) */
    public static void exportVox(Voxels voxels, Path path) {
        try { write(path, toVox(voxels, path == null ? "voxels" : path.toString())); }
        catch (IOException e) { throw writeFail(path, e); }
    }

    /** Writes a Structure as a .vox file, assigning colour indices by first appearance. */
    public static void exportVox(Structure structure, String path) { exportVox(structure, Path.of(path), null); }

    /** @see #exportVox(Structure, String) */
    public static void exportVox(Structure structure, Path path) { exportVox(structure, path, null); }

    /** Writes a Structure with an explicit BlockType-to-colour-index map (no default palette). */
    public static void exportVox(Structure structure, Path path, Map<BlockType, Integer> colors) {
        try { write(path, toVox(structure, path == null ? "structure" : path.toString(), colors)); }
        catch (IOException e) { throw writeFail(path, e); }
    }

    /** Exports the part of the current world overlapping a voxel-space Aabb as .vox. */
    public static void exportVox(World world, Aabb voxelBounds, Path path) {
        if (world == null || voxelBounds == null) throw new GameException("VoxIO: world and bounds required");
        toVoxelBounds(voxelBounds, path == null ? "vox" : path.toString());
        // Structure.fromWorld already returns coordinates relative to the bounds' minimum.
        exportVox(Structure.fromWorld(world, voxelBounds), path);
    }

    private static byte[] toVox(Object value, String file) {
        if (value instanceof Voxels voxels) return toVoxBytes(voxels, null, null, file);
        if (value instanceof Structure structure) return toVox(structure, file, null);
        throw new GameException(file + ": VOX export expects Voxels or Structure, got "
                + (value == null ? "null" : value.getClass().getName()));
    }

    private static byte[] toVox(Structure structure, String file, Map<BlockType, Integer> colors) {
        if (structure == null) throw new GameException(file + ": null structure");
        Aabb b = structure.bounds();
        int minX = (int) Math.floor(b.minX), minY = (int) Math.floor(b.minY), minZ = (int) Math.floor(b.minZ);
        int maxX = (int) Math.ceil(b.maxX), maxY = (int) Math.ceil(b.maxY), maxZ = (int) Math.ceil(b.maxZ);
        int w = Math.max(1, maxX - minX), h = Math.max(1, maxY - minY), d = Math.max(1, maxZ - minZ);
        long total = (long) w * h * d;
        if (total > IoLimits.maxElements) throw fail(file, "voxel volume " + total + " exceeds limit");
        if (w > 256 || h > 256 || d > 256) throw fail(file, ".vox export axis exceeds 256 voxels");
        LinkedHashMap<BlockType, Integer> palette = new LinkedHashMap<>();
        if (colors != null) palette.putAll(colors);
        List<int[]> voxels = new ArrayList<>();
        for (var block : structure.blocks()) {
            BlockType type = block.type();
            if (type == null || type == BlockType.AIR) continue;
            int index = palette.computeIfAbsent(type, t -> palette.size());
            if (index < 0 || index > 255) throw fail(file, "more than 256 block colours");
            int x = block.vx - minX, y = block.vy - minY, z = block.vz - minZ;
            if (x < 0 || y < 0 || z < 0 || x >= w || y >= h || z >= d) continue;
            voxels.add(new int[]{x, y, z, index});
        }
        int[] data = new int[(int) total];
        for (int[] v : voxels) data[v[0] + v[2] * w + v[1] * w * d] = v[3] + 1;
        return toVoxBytes(new Voxels(w, h, d, data, null), voxels, palette, file);
    }

    private static byte[] toVoxBytes(Voxels voxels, List<int[]> override, Map<BlockType, Integer> palette,
                                     String file) {
        if (voxels == null) throw new GameException(file + ": null voxels");
        int w = voxels.width(), h = voxels.height(), d = voxels.depth();
        if (w <= 0 || h <= 0 || d <= 0 || w > 256 || h > 256 || d > 256) {
            throw fail(file, "invalid .vox dimensions " + w + "x" + h + "x" + d);
        }
        List<int[]> entries = override;
        if (entries == null) {
            entries = new ArrayList<>();
            for (int y = 0; y < h; y++) for (int z = 0; z < d; z++) for (int x = 0; x < w; x++) {
                int ci = voxels.colorIndex(x, y, z);
                if (ci >= 0) entries.add(new int[]{x, y, z, ci});
            }
        }
        if (entries.size() > IoLimits.maxElements) throw fail(file, "too many voxels " + entries.size());
        int[] argb = voxels.palette();
        boolean hasPalette = false;
        for (int c : argb) if (c != 0) { hasPalette = true; break; }
        // SIZE chunk = 12 header + 12 content; XYZI = 12 header + 4 count + 4 per voxel.
        long children = 24L + 16L + 4L * entries.size() + (hasPalette ? 12L + 1024L : 0L);
        long bytes = 20L + children;
        IoLimits.checkBytes(bytes, file);

        ByteWriter out = ByteWriter.create((int) bytes);
        out.writeBytes("VOX ".getBytes(StandardCharsets.US_ASCII)).writeInt(150);
        out.writeBytes("MAIN".getBytes(StandardCharsets.US_ASCII)).writeInt(0).writeInt((int) children);
        out.writeBytes("SIZE".getBytes(StandardCharsets.US_ASCII)).writeInt(12).writeInt(0);
        out.writeInt(w).writeInt(h).writeInt(d);
        out.writeBytes("XYZI".getBytes(StandardCharsets.US_ASCII)).writeInt(4 + 4 * entries.size()).writeInt(0);
        out.writeInt(entries.size());
        for (int[] v : entries) {
            out.writeU8(v[0]).writeU8(v[1]).writeU8(v[2]).writeU8(v[3]);
        }
        if (hasPalette) {
            out.writeBytes("RGBA".getBytes(StandardCharsets.US_ASCII)).writeInt(1024).writeInt(0);
            for (int c : argb) {
                out.writeU8((c >>> 16) & 0xFF).writeU8((c >>> 8) & 0xFF).writeU8(c & 0xFF)
                        .writeU8((c >>> 24) & 0xFF);
            }
        }
        return out.toBytes();
    }

    // ---------------------------------------------------------------- .qb input

    /** Parses a Qubicle .qb file (compressed version 0 and uncompressed versions 1+). */
    public static Voxels importQb(String path) { return importQb(Path.of(path)); }

    /** @see #importQb(String) */
    public static Voxels importQb(Path path) {
        byte[] bytes = readFile(path);
        return parseQb(bytes, path.toString());
    }

    /** Imports a .qb file into a Structure using a caller-supplied ARGB-to-type palette. */
    public static Structure importQb(String path, Map<Integer, BlockType> palette) {
        return importQb(Path.of(path), palette);
    }

    /** @see #importQb(String, Map) */
    public static Structure importQb(Path path, Map<Integer, BlockType> palette) {
        Voxels voxels = importQb(path);
        LinkedHashMap<Integer, BlockType> byIndex = new LinkedHashMap<>();
        int[] colors = voxels.palette();
        for (int i = 0; i < colors.length; i++) if (colors[i] != 0 && palette.containsKey(colors[i])) {
            byIndex.put(i, palette.get(colors[i]));
        }
        if (palette.containsKey(0)) byIndex.put(0, palette.get(0));
        Structure s = Structure.create(baseName(path));
        for (int y = 0; y < voxels.height(); y++) for (int z = 0; z < voxels.depth(); z++) {
            for (int x = 0; x < voxels.width(); x++) {
                int ci = voxels.colorIndex(x, y, z);
                if (ci < 0) continue;
                BlockType type = byIndex.get(ci);
                if (type == null) throw fail(path.toString(), "no palette mapping for qb colour " + ci);
                if (type != BlockType.AIR) s.block(type, x, y, z);
            }
        }
        return s;
    }

    private static Voxels parseQb(byte[] bytes, String file) {
        ByteReader r = ByteReader.of(bytes, file);
        int version = r.readInt();
        int w = r.readInt(), h = r.readInt(), d = r.readInt();
        if (w <= 0 || h <= 0 || d <= 0) throw fail(file, "invalid QB size " + w + "x" + h + "x" + d);
        long total = (long) w * h * d;
        if (total > IoLimits.maxElements) throw fail(file, "QB voxel volume " + total + " exceeds limit");
        IoLimits.checkDimension(Math.max(w, d), h, file);
        int[] data = new int[(int) total];
        int[] palette = new int[256];
        Map<Integer, Integer> colorIndex = new LinkedHashMap<>();
        // QB order is x, then y, then z; Voxels order is x, then z, then y.
        if (version == 0) {
            int q = 0;
            while (q < total) {
                int color = r.readInt();
                if (color == 0) {
                    int run = r.readU8() + 1;
                    if ((long) q + run > total) throw fail(file, "QB empty run overflows voxel grid");
                    q += run; // data is zero-initialised; empty run needs no writes
                } else {
                    data[voxIndexFromQb(q++, w, h, d)] = internQbColor(qbArgb(color), palette, colorIndex, file);
                }
            }
        } else {
            for (int q = 0; q < total; q++) {
                data[voxIndexFromQb(q, w, h, d)] = internQbColor(qbArgb(r.readInt()), palette, colorIndex, file);
            }
        }
        return new Voxels(w, h, d, data, palette);
    }

    /** Converts a sequential QB index (x + y*w + z*w*h) into the dense Voxels layout. */
    private static int voxIndexFromQb(int q, int w, int h, int d) {
        int x = q % w;
        int y = (q / w) % h;
        int z = q / (w * h);
        return x + z * w + y * w * d;
    }

    /** Stores a QB ARGB colour in the 256-entry palette and returns its 1-based voxel code. */
    private static int internQbColor(int argb, int[] palette,
                                     Map<Integer, Integer> colorIndex, String file) {
        if (argb == 0) return 0;
        Integer found = colorIndex.get(argb);
        if (found != null) return found + 1;
        if (colorIndex.size() >= 256) throw fail(file, "QB palette exceeds 256 colours");
        int next = colorIndex.size();
        colorIndex.put(argb, next);
        palette[next] = argb;
        return next + 1;
    }

    /** QB stores little-endian 0xAABBGGRR; Voxels uses 0xAARRGGBB with 0 = empty. */
    private static int qbArgb(int raw) {
        int a = (raw >>> 24) & 0xFF, b = (raw >>> 16) & 0xFF, g = (raw >>> 8) & 0xFF, rr = raw & 0xFF;
        return (a << 24) | (rr << 16) | (g << 8) | b;
    }

    private static int toQbColor(int argb) {
        int a = (argb >>> 24) & 0xFF, r = (argb >>> 16) & 0xFF, g = (argb >>> 8) & 0xFF, b = argb & 0xFF;
        return (a << 24) | (b << 16) | (g << 8) | r;
    }

    // --------------------------------------------------------------- .qb output

    /** Writes raw voxels to an uncompressed QB file. */
    public static void exportQb(Voxels voxels, String path) { exportQb(voxels, Path.of(path)); }

    /** @see #exportQb(Voxels, String) */
    public static void exportQb(Voxels voxels, Path path) {
        try { write(path, toQb(voxels, path == null ? "voxels" : path.toString())); }
        catch (IOException e) { throw writeFail(path, e); }
    }

    /** Writes a Structure to an uncompressed QB file using synthetic colours for each block type. */
    public static void exportQb(Structure structure, String path) { exportQb(structure, Path.of(path)); }

    /** @see #exportQb(Structure, String) */
    public static void exportQb(Structure structure, Path path) {
        try { write(path, toQb(structure, path == null ? "structure" : path.toString())); }
        catch (IOException e) { throw writeFail(path, e); }
    }

    private static byte[] toQb(Object value, String file) {
        if (value instanceof Voxels v) {
            long bytes = 16L + 4L * v.length();
            IoLimits.checkBytes(bytes, file);
            ByteWriter out = ByteWriter.create((int) bytes);
            int w = v.width(), h = v.height(), d = v.depth();
            out.writeInt(1).writeInt(w).writeInt(h).writeInt(d);
            int[] raw = v.data();
            int[] palette = v.palette();
            // QB order is x, then y, then z; Voxels order is x, then z, then y.
            for (int z = 0; z < d; z++) {
                for (int y = 0; y < h; y++) {
                    for (int x = 0; x < w; x++) {
                        int ci = raw[x + z * w + y * w * d];
                        if (ci == 0) { out.writeInt(0); continue; }
                        int argb = palette[ci - 1];
                        out.writeInt(toQbColor(argb == 0 ? 0xFF000000 | ci : argb));
                    }
                }
            }
            return out.toBytes();
        }
        if (value instanceof Structure s) {
            Aabb b = s.bounds();
            int minX = (int) Math.floor(b.minX), minY = (int) Math.floor(b.minY), minZ = (int) Math.floor(b.minZ);
            int maxX = (int) Math.ceil(b.maxX), maxY = (int) Math.ceil(b.maxY), maxZ = (int) Math.ceil(b.maxZ);
            int w = Math.max(1, maxX - minX), h = Math.max(1, maxY - minY), d = Math.max(1, maxZ - minZ);
            long total = (long) w * h * d;
            if (total > IoLimits.maxElements) throw fail(file, "voxel volume " + total + " exceeds limit");
            IoLimits.checkBytes(16L + 4L * total, file);
            int[] data = new int[(int) total];
            for (var block : s.blocks()) {
                if (block.type() == null || block.type() == BlockType.AIR) continue;
                int x = block.vx - minX, y = block.vy - minY, z = block.vz - minZ;
                if (x < 0 || y < 0 || z < 0 || x >= w || y >= h || z >= d) continue;
                int index = (block.type().id & 0xFFFF) + 1;
                data[x + z * w + y * w * d] = 0xFF000000 | index;
            }
            return toQb(new Voxels(w, h, d, data, null), file);
        }
        throw new GameException(file + ": QB export expects Voxels or Structure, got "
                + (value == null ? "null" : value.getClass().getName()));
    }

    // ------------------------------------------------------------- binvox input

    /** Parses a binvox file into raw voxels (filled voxels get opaque white). */
    public static Voxels importBinvox(String path) { return importBinvox(Path.of(path)); }

    /** @see #importBinvox(String) */
    public static Voxels importBinvox(Path path) {
        return parseBinvox(readFile(path), path.toString());
    }

    /** Imports a binvox file into a Structure using a caller-supplied Boolean-to-type palette. */
    public static Structure importBinvox(String path, BlockType filled) {
        return importBinvox(Path.of(path), filled);
    }

    /** @see #importBinvox(String, BlockType) */
    public static Structure importBinvox(Path path, BlockType filled) {
        if (filled == null) throw new GameException("VoxIO: filled BlockType must not be null");
        Voxels v = importBinvox(path);
        Structure s = Structure.create(baseName(path));
        for (int y = 0; y < v.height(); y++) for (int z = 0; z < v.depth(); z++) {
            for (int x = 0; x < v.width(); x++) if (!v.isEmpty(x, y, z)) s.block(filled, x, y, z);
        }
        return s;
    }

    private static Voxels parseBinvox(byte[] bytes, String file) {
        ByteReader r = ByteReader.of(bytes, file);
        if (!"binvox".equals(readToken(r, file))) throw fail(file, "not a binvox file (bad header)");
        int w = readIntToken(r, file), h = readIntToken(r, file), d = readIntToken(r, file);
        if (w <= 0 || h <= 0 || d <= 0) throw fail(file, "invalid binvox dimensions");
        long total = (long) w * h * d;
        if (total > IoLimits.maxElements) throw fail(file, "binvox volume " + total + " exceeds limit");
        IoLimits.checkDimension(Math.max(w, d), h, file);
        int[] data = new int[(int) total];
        int i = 0;
        while (i < total) {
            skipSpace(r);
            int value = r.readU8();
            int count = r.readInt();
            if (count <= 0 || (long) i + count > total) throw fail(file, "invalid binvox RLE run");
            if (value == 1) {
                java.util.Arrays.fill(data, i, i + count, 0xFFFFFFFF);
            } else if (value != 0) {
                throw fail(file, "invalid binvox RLE value " + value);
            }
            i += count;
        }
        return new Voxels(w, h, d, data, null);
    }

    private static String readToken(ByteReader r, String file) {
        skipSpace(r);
        StringBuilder b = new StringBuilder();
        while (r.remaining() > 0) {
            int c = r.readU8();
            if (Character.isWhitespace(c)) break;
            if (b.length() >= IoLimits.maxStringBytes) throw fail(file, "binvox token too long");
            b.append((char) c);
        }
        return b.toString();
    }

    private static int readIntToken(ByteReader r, String file) {
        String token = readToken(r, file);
        try { return Integer.parseInt(token); }
        catch (NumberFormatException e) { throw fail(file, "invalid binvox dimension '" + token + "'"); }
    }

    private static void skipSpace(ByteReader r) {
        while (r.remaining() > 0) {
            int c = r.readU8();
            if (Character.isWhitespace(c)) continue;
            r.seek(r.position() - 1);
            return;
        }
        throw new GameException(r.source() + ": truncated binvox RLE data");
    }

    // ------------------------------------------------------------------ helpers

    private static byte[] readFile(Path path) {
        if (path == null) throw new GameException("VoxIO: null path");
        try {
            long size = Files.size(path);
            IoLimits.checkBytes(size, path.toString());
            if (size > Integer.MAX_VALUE) throw fail(path.toString(), "file too large " + size);
            return Files.readAllBytes(path);
        } catch (IOException e) {
            throw new GameException(path + ": cannot read voxel file: " + e.getMessage(), e);
        }
    }

    private static byte[] readBounded(java.io.InputStream in, String name) {
        if (in == null) throw new GameException("VoxIO: null input stream");
        try {
            byte[] bytes = in.readNBytes((int) Math.min(Integer.MAX_VALUE, IoLimits.maxDecodedBytes + 1));
            IoLimits.checkBytes(bytes.length, name);
            return bytes;
        } catch (IOException e) {
            throw new GameException(name + ": cannot read voxel stream: " + e.getMessage(), e);
        }
    }

    private static void write(Path path, byte[] bytes) throws IOException {
        if (path == null) throw new GameException("VoxIO: null export path");
        Path parent = path.toAbsolutePath().getParent();
        if (parent != null) Files.createDirectories(parent);
        Files.write(path, bytes);
    }

    private static GameException writeFail(Path path, IOException e) {
        return new GameException(path + ": cannot write voxel file: " + e.getMessage(), e);
    }

    private static Aabb toVoxelBounds(Aabb box, String file) {
        if (box == null) throw new GameException(file + ": null bounds");
        int minX = (int) Math.floor(box.minX), minY = (int) Math.floor(box.minY), minZ = (int) Math.floor(box.minZ);
        int maxX = (int) Math.ceil(box.maxX), maxY = (int) Math.ceil(box.maxY), maxZ = (int) Math.ceil(box.maxZ);
        if (maxX <= minX || maxY <= minY || maxZ <= minZ) throw fail(file, "empty voxel bounds");
        return new Aabb(minX, minY, minZ, maxX, maxY, maxZ);
    }

    private static String baseName(Path path) {
        if (path == null) return "vox";
        Path f = path.getFileName();
        String s = f == null ? path.toString() : f.toString();
        int dot = s.lastIndexOf('.');
        return dot > 0 ? s.substring(0, dot) : s;
    }

    private static GameException fail(String file, String problem) {
        return new GameException(file + ": " + problem);
    }
}
