package onestep.world;

import core.Json;
import onestep.core.GameException;
import onestep.core.Log;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.zip.CRC32;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/**
 * M3b world persistence. {@code world.json} holds format metadata and a palette; 8x8x8
 * chunk regions hold deflated palette boxes plus a sparse state side table. Every region
 * and every chunk frame is CRC-checked, and file replacement is write-temp + atomic move
 * with a single {@code .bak} kept. All methods here run on worker threads.
 */
public final class WorldSaveFormat {
    public static final int VERSION = 1;
    static final int MAGIC = 0x4F4E4553; // "ONES"
    private static final int REGION = 8;
    private static final int SLOTS = REGION * REGION * REGION;
    private static final int HEADER = 24 + SLOTS * 12;
    private static final String REGION_PREFIX = "r_";

    private static final Set<String> WARNED_UNKNOWN = ConcurrentHashMap.newKeySet();
    private static final Map<Integer, Function<String, String>> MIGRATIONS = new ConcurrentHashMap<>();

    private WorldSaveFormat() { }

    public static void registerMigration(int fromVersion, Function<String, String> fn) {
        if (fn != null) MIGRATIONS.put(fromVersion, fn);
    }

    // ------------------------------------------------------------- metadata

    public static final class Meta {
        public final int version;
        public final long createdEpochMs;
        public final long seed;
        public final int sizeX, sizeY, sizeZ;
        public final World.OverlapRule overlapRule;
        public final World.LightingMode lighting;
        public final Map<String, Integer> palette;

        public Meta(int version, long createdEpochMs, long seed, int sizeX, int sizeY, int sizeZ,
                    World.OverlapRule overlapRule, World.LightingMode lighting,
                    Map<String, Integer> palette) {
            this.version = version;
            this.createdEpochMs = createdEpochMs;
            this.seed = seed;
            this.sizeX = sizeX; this.sizeY = sizeY; this.sizeZ = sizeZ;
            this.overlapRule = overlapRule;
            this.lighting = lighting;
            this.palette = palette;
        }
    }

    public static final class Loaded {
        public final Meta meta;
        public final List<ChunkData> chunks;
        Loaded(Meta meta, List<ChunkData> chunks) { this.meta = meta; this.chunks = chunks; }
        public Meta meta() { return meta; }
        public List<ChunkData> chunks() { return chunks; }
    }

    static Meta defaultMeta(int sizeX, int sizeY, int sizeZ, World.OverlapRule rule,
                            World.LightingMode lighting) {
        Map<String, Integer> palette = new LinkedHashMap<>();
        palette.put(BlockType.AIR.name, (int) BlockType.AIR.id);
        for (BlockType t : BlockType.all()) palette.put(t.name, (int) t.id);
        return new Meta(VERSION, System.currentTimeMillis(), 0L, sizeX, sizeY, sizeZ,
                rule, lighting, palette);
    }

    // ------------------------------------------------------------- save/load

    public static void save(Path dir, Meta meta, List<ChunkData> chunks) throws IOException {
        Files.createDirectories(dir);
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("version", VERSION);
        json.put("createdEpochMs", meta.createdEpochMs);
        json.put("created", java.time.Instant.ofEpochMilli(meta.createdEpochMs).toString());
        json.put("seed", meta.seed);
        Map<String, Object> grid = new LinkedHashMap<>();
        grid.put("voxelsPerUnit", Grid.VOXELS_PER_UNIT);
        grid.put("chunkVoxels", Grid.CHUNK_VOXELS);
        json.put("grid", grid);
        Map<String, Object> size = new LinkedHashMap<>();
        size.put("x", meta.sizeX); size.put("y", meta.sizeY); size.put("z", meta.sizeZ);
        json.put("size", size);
        json.put("overlapRule", meta.overlapRule.name());
        json.put("lighting", meta.lighting.name());
        json.put("palette", meta.palette);
        safeWrite(dir.resolve("world.json"), Json.stringify(json).getBytes(StandardCharsets.UTF_8));

        for (ChunkData data : chunks) saveChunk(dir, data);
    }

    public static Loaded load(Path dir) throws IOException {
        Path metaFile = dir.resolve("world.json");
        if (!Files.isRegularFile(metaFile)) throw new GameException("Missing world file: " + metaFile);
        String json;
        try {
            json = Files.readString(metaFile, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new GameException("Corrupt world file: " + metaFile, e);
        }
        int version = extractVersion(json);
        while (version > VERSION) {
            Function<String, String> fn = MIGRATIONS.get(version);
            if (fn == null) throw new GameException("No migration registered for world version " + version
                    + " in " + metaFile);
            String migrated;
            try { migrated = fn.apply(json); } catch (RuntimeException e) {
                throw new GameException("Migration failed for world file: " + metaFile, e);
            }
            int next = extractVersion(migrated);
            if (next >= version) throw new GameException("Migration did not lower version for " + metaFile);
            json = migrated;
            version = next;
        }
        Meta meta;
        try {
            Map<String, Object> root = Json.parseObject(json);
            Map<String, Object> size = (Map<String, Object>) root.get("size");
            Map<String, Object> palette = (Map<String, Object>) root.get("palette");
            Map<String, Integer> pal = new LinkedHashMap<>();
            if (palette != null) for (Map.Entry<String, Object> e : palette.entrySet()) {
                pal.put(e.getKey(), ((Number) e.getValue()).intValue());
            }
            String rule = String.valueOf(root.getOrDefault("overlapRule", "REJECT"));
            String light = String.valueOf(root.getOrDefault("lighting", "FLAT"));
            meta = new Meta(version,
                    root.containsKey("createdEpochMs") ? ((Number) root.get("createdEpochMs")).longValue() : 0L,
                    root.containsKey("seed") ? ((Number) root.get("seed")).longValue() : 0L,
                    size == null ? 4096 : ((Number) size.get("x")).intValue(),
                    size == null ? 4096 : ((Number) size.get("y")).intValue(),
                    size == null ? 4096 : ((Number) size.get("z")).intValue(),
                    parseEnum(World.OverlapRule.values(), rule, World.OverlapRule.REJECT),
                    parseEnum(World.LightingMode.values(), light, World.LightingMode.FLAT),
                    pal);
        } catch (RuntimeException e) {
            throw new GameException("Corrupt world file: " + metaFile, e);
        }

        ArrayList<ChunkData> chunks = new ArrayList<>();
        List<Path> regions;
        try (var stream = Files.list(dir)) {
            regions = stream.filter(p -> p.getFileName().toString().startsWith(REGION_PREFIX)
                            && p.getFileName().toString().endsWith(".bin"))
                    .sorted(Comparator.comparing(Path::toString)).toList();
        } catch (IOException e) {
            throw new GameException("Cannot list world directory: " + dir, e);
        }
        for (Path region : regions) {
            for (int slot = 0; slot < SLOTS; slot++) {
                ArrayList<ChunkData.Block> blocks = new ArrayList<>();
                try {
                    readSlot(region, slot, blocks, meta.palette.keySet());
                } catch (GameException e) {
                    throw e;
                } catch (Exception e) {
                    throw new GameException("Corrupt region file: " + region, e);
                }
                if (blocks.isEmpty()) continue;
                int[] rc = regionCoords(region);
                int cx = rc[0] * REGION + slot / (REGION * REGION);
                int cy = rc[1] * REGION + (slot / REGION) % REGION;
                int cz = rc[2] * REGION + slot % REGION;
                chunks.add(new ChunkData(cx, cy, cz, blocks));
            }
        }
        return new Loaded(meta, chunks);
    }

    private static <E extends Enum<E>> E parseEnum(E[] values, String name, E fallback) {
        for (E e : values) if (e.name().equalsIgnoreCase(name)) return e;
        return fallback;
    }

    private static int extractVersion(String json) {
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("\"version\"\\s*:\\s*(\\d+)").matcher(json);
        if (!m.find()) throw new GameException("World metadata has no version: " + json);
        return Integer.parseInt(m.group(1));
    }

    /** Reads one region chunk into a sink of live blocks (used by streaming). */
    public static boolean readChunk(Path dir, int cx, int cy, int cz, Consumer<PlacedBlock> sink) {
        Path region = dir.resolve(regionName(cx, cy, cz));
        if (!Files.isRegularFile(region)) return false;
        ArrayList<ChunkData.Block> blocks = new ArrayList<>();
        try {
            readSlot(region, slotOf(cx, cy, cz), blocks);
        } catch (GameException e) {
            throw e;
        } catch (Exception e) {
            throw new GameException("Corrupt region file: " + region, e);
        }
        if (blocks.isEmpty()) return false;
        for (ChunkData.Block b : blocks) {
            PlacedBlock p = new PlacedBlock(b.state.type(), b.vx, b.vy, b.vz,
                    b.state.rotation(), b.state.variant(), 0L);
            b.state.copyInto(p.state);
            p.sx = b.sx; p.sy = b.sy; p.sz = b.sz;
            sink.accept(p);
        }
        return true;
    }

    /** Writes an arbitrary set of blocks to a standalone file (used by World.saveRegion). */
    public static void saveRegionFile(List<ChunkData.Block> blocks, Path file) throws IOException {
        ChunkData data = new ChunkData(0, 0, 0, blocks);
        safeWrite(file, encodeChunk(data));
    }

    public static void saveChunk(Path dir, ChunkData data) throws IOException {
        Files.createDirectories(dir);
        Path region = dir.resolve(regionName(data.cx(), data.cy(), data.cz()));
        int slot = slotOf(data.cx(), data.cy(), data.cz());
        byte[] framed = encodeChunk(data);
        byte[][] payloads = new byte[SLOTS][];
        if (Files.isRegularFile(region)) {
            try (DataInputStream in = new DataInputStream(Files.newInputStream(region))) {
                readHeader(in);
                for (int i = 0; i < SLOTS; i++) {
                    int off = in.readInt(), len = in.readInt();
                    in.readInt(); // crc
                    if (len > 0) {
                        if (off < HEADER || len < 0 || off + len > Files.size(region)) {
                            throw new GameException("Corrupt region file: " + region);
                        }
                    }
                    payloads[i] = len > 0 ? new byte[len] : null;
                }
                for (int i = 0; i < SLOTS; i++) {
                    if (payloads[i] != null) {
                        int skipped = 0;
                        while (skipped < payloads[i].length) {
                            int n = in.read(payloads[i], skipped, payloads[i].length - skipped);
                            if (n < 0) throw new GameException("Truncated region file: " + region);
                            skipped += n;
                        }
                    }
                }
            } catch (GameException e) {
                throw e;
            } catch (Exception e) {
                throw new GameException("Corrupt region file: " + region, e);
            }
        }
        payloads[slot] = framed;
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bos);
        out.writeInt(MAGIC); out.writeInt(VERSION);
        int[] rc = {Math.floorDiv(data.cx(), REGION), Math.floorDiv(data.cy(), REGION),
                Math.floorDiv(data.cz(), REGION)};
        out.writeInt(rc[0]); out.writeInt(rc[1]); out.writeInt(rc[2]); out.writeInt(SLOTS);
        int offset = HEADER;
        for (int i = 0; i < SLOTS; i++) {
            out.writeInt(payloads[i] == null ? 0 : offset);
            out.writeInt(payloads[i] == null ? 0 : payloads[i].length);
            CRC32 crc = new CRC32();
            crc.update(payloads[i] == null ? new byte[0] : payloads[i]);
            out.writeInt((int) crc.getValue());
            if (payloads[i] != null) offset += payloads[i].length;
        }
        for (byte[] payload : payloads) if (payload != null) out.write(payload);
        out.flush();
        safeWrite(region, bos.toByteArray());
    }

    private static void readHeader(DataInputStream in) throws IOException {
        int magic = in.readInt(), version = in.readInt();
        if (magic != MAGIC || version != VERSION) throw new IOException("bad region header");
        in.readInt(); in.readInt(); in.readInt(); in.readInt(); // coords + slot count
    }

    private static void readSlot(Path region, int slot, List<ChunkData.Block> out) throws Exception {
        readSlot(region, slot, out, null);
    }

    private static void readSlot(Path region, int slot, List<ChunkData.Block> out,
                                 Set<String> allowedNames) throws Exception {
        if (!Files.isRegularFile(region)) return;
        try (DataInputStream in = new DataInputStream(Files.newInputStream(region))) {
            readHeader(in);
            int off = 0, len = 0;
            for (int i = 0; i < SLOTS; i++) {
                int o = in.readInt(), l = in.readInt();
                in.readInt();
                if (i == slot) { off = o; len = l; }
            }
            if (len <= 0) return;
            long size = Files.size(region);
            if (off < HEADER || off + len > size) throw new GameException("Truncated region file: " + region);
            in.skipBytes(off - HEADER);
            byte[] frame = new byte[len];
            in.readFully(frame);
            int[] rc = regionCoords(region);
            try {
                decode(frame, rc[0] * REGION + slot / (REGION * REGION),
                        rc[1] * REGION + (slot / REGION) % REGION,
                        rc[2] * REGION + slot % REGION, out, allowedNames);
            } catch (GameException e) {
                throw new GameException("Corrupt chunk in region " + region + ": " + e.getMessage(), e);
            }
        }
    }

    private static int[] regionCoords(Path region) {
        String n = region.getFileName().toString();
        String[] parts = n.substring(REGION_PREFIX.length(), n.length() - 4).split("_");
        return new int[]{Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2])};
    }

    private static String regionName(int cx, int cy, int cz) {
        return REGION_PREFIX + Math.floorDiv(cx, REGION) + "_" + Math.floorDiv(cy, REGION)
                + "_" + Math.floorDiv(cz, REGION) + ".bin";
    }

    private static int slotOf(int cx, int cy, int cz) {
        int lx = Math.floorMod(cx, REGION), ly = Math.floorMod(cy, REGION), lz = Math.floorMod(cz, REGION);
        return (lx * REGION + ly) * REGION + lz;
    }

    // ------------------------------------------------------------- chunk codec

    /** Framed, CRC-protected deflated chunk payload. No renderer types are involved. */
    public static byte[] encodeChunk(ChunkData data) {
        try {
            ByteArrayOutputStream rawBos = new ByteArrayOutputStream();
            DataOutputStream raw = new DataOutputStream(rawBos);
            LinkedHashMap<String, Integer> palette = new LinkedHashMap<>();
            ArrayList<ChunkData.Block> list = new ArrayList<>(data.blocks());
            for (ChunkData.Block b : list) if (b.state.type() != null) {
                palette.putIfAbsent(b.state.type().name, palette.size());
            }
            // writeShort is big-endian, matching DataInputStream.readUnsignedShort() in decode().
            raw.writeShort(palette.size());
            for (String name : palette.keySet()) writeString(raw, name);
            raw.writeInt(list.size());
            // Palette boxes (type + position + explicit footprint).
            for (ChunkData.Block b : list) {
                writeVar(raw, palette.getOrDefault(b.state.type().name, 0));
                writeVar(raw, b.vx - data.cx() * Grid.CHUNK_VOXELS);
                writeVar(raw, b.vy - data.cy() * Grid.CHUNK_VOXELS);
                writeVar(raw, b.vz - data.cz() * Grid.CHUNK_VOXELS);
                writeVar(raw, b.sx); writeVar(raw, b.sy); writeVar(raw, b.sz);
            }
            // Sparse state side table: written only for non-default state.
            for (ChunkData.Block b : list) {
                BlockState s = b.state;
                int flags = 0;
                if (s.rotation() != 0) flags |= 1;
                if (s.variant() != 0) flags |= 2;
                if (!s.data().isEmpty()) flags |= 4;
                if (s.hasFaceRemap()) flags |= 8;
                raw.writeByte(flags);
                if ((flags & 1) != 0) writeVar(raw, s.rotation());
                if ((flags & 2) != 0) writeVar(raw, s.variant());
                if ((flags & 4) != 0) {
                    writeVar(raw, s.data().size());
                    for (Map.Entry<String, String> e : s.data().entrySet()) {
                        writeString(raw, e.getKey()); writeString(raw, e.getValue());
                    }
                }
                if ((flags & 8) != 0) {
                    writeVar(raw, 6);
                    for (int f = 0; f < 6; f++) { writeVar(raw, f); writeVar(raw, s.face(f)); }
                }
            }
            raw.flush();
            byte[] uncompressed = rawBos.toByteArray();
            Deflater def = new Deflater(Deflater.DEFAULT_COMPRESSION);
            def.setInput(uncompressed); def.finish();
            ByteArrayOutputStream defBos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            while (!def.finished()) {
                int n = def.deflate(buf);
                if (n <= 0) break;
                defBos.write(buf, 0, n);
            }
            def.end();
            byte[] payload = defBos.toByteArray();
            CRC32 crc = new CRC32(); crc.update(uncompressed);
            ByteArrayOutputStream frameBos = new ByteArrayOutputStream();
            DataOutputStream frame = new DataOutputStream(frameBos);
            frame.writeInt(MAGIC); frame.writeInt(VERSION);
            frame.writeInt(uncompressed.length); frame.writeInt((int) crc.getValue());
            frame.writeInt(payload.length); frame.write(payload);
            frame.flush();
            return frameBos.toByteArray();
        } catch (IOException e) {
            throw new GameException("Cannot encode chunk " + data.cx() + "," + data.cy() + "," + data.cz(), e);
        }
    }

    private static void decode(byte[] frame, int cx, int cy, int cz, List<ChunkData.Block> out,
                               Set<String> allowedNames) {
        try {
            DataInputStream in = new DataInputStream(new ByteArrayInputStream(frame));
            if (in.readInt() != MAGIC || in.readInt() != VERSION) throw new IOException("bad chunk frame");
            int rawLen = in.readInt(), expectedCrc = in.readInt(), defLen = in.readInt();
            if (rawLen < 0 || defLen < 0 || in.available() < defLen) throw new IOException("truncated chunk frame");
            byte[] def = new byte[defLen];
            in.readFully(def);
            Inflater inf = new Inflater();
            inf.setInput(def);
            byte[] raw = new byte[rawLen];
            int total = 0;
            while (total < rawLen && !inf.finished()) {
                int n = inf.inflate(raw, total, rawLen - total);
                if (n <= 0) break;
                total += n;
            }
            inf.end();
            if (total != rawLen) throw new IOException("truncated chunk payload");
            CRC32 crc = new CRC32(); crc.update(raw);
            if ((int) crc.getValue() != expectedCrc) throw new IOException("chunk CRC mismatch");
            DataInputStream d = new DataInputStream(new ByteArrayInputStream(raw));
            int paletteCount = d.readUnsignedShort();
            String[] names = new String[paletteCount];
            for (int i = 0; i < paletteCount; i++) names[i] = readString(d);
            int count = d.readInt();
            if (count < 0 || count > 2_000_000) throw new IOException("bad block count");
            int[] px = new int[count], py = new int[count], pz = new int[count];
            int[] sx = new int[count], sy = new int[count], sz = new int[count];
            int[] pal = new int[count];
            for (int i = 0; i < count; i++) {
                pal[i] = readVar(d);
                px[i] = readVar(d); py[i] = readVar(d); pz[i] = readVar(d);
                sx[i] = readVar(d); sy[i] = readVar(d); sz[i] = readVar(d);
            }
            boolean[] skip = new boolean[count];
            BlockState[] states = new BlockState[count];
            for (int i = 0; i < count; i++) {
                String name = pal[i] >= 0 && pal[i] < names.length ? names[pal[i]] : null;
                BlockType type = (allowedNames == null || allowedNames.contains(name))
                        ? BlockType.byName(name) : null;
                if (type == null && "air".equalsIgnoreCase(name)
                        && (allowedNames == null || allowedNames.contains(name))) {
                    type = BlockType.AIR;
                }

                // The side table has one entry for EVERY block, including AIR and unknown
                // types. Always consume it, otherwise the stream desynchronises and later
                // entries are misread as string lengths/flags.
                int flags = d.readUnsignedByte();
                int rotation = (flags & 1) != 0 ? readVar(d) : 0;
                int variant = (flags & 2) != 0 ? readVar(d) : 0;
                String[] dataKV = null;
                if ((flags & 4) != 0) {
                    int n = readVar(d);
                    if (n < 0 || n > (1 << 16)) throw new IOException("bad data count");
                    dataKV = new String[n * 2];
                    for (int j = 0; j < n; j++) {
                        dataKV[j * 2] = readString(d);
                        dataKV[j * 2 + 1] = readString(d);
                    }
                }
                int[] faceMap = null;
                if ((flags & 8) != 0) {
                    int n = readVar(d);
                    if (n < 0 || n > 6) throw new IOException("bad face count");
                    faceMap = new int[6];
                    for (int f = 0; f < 6; f++) faceMap[f] = f;
                    for (int j = 0; j < n; j++) {
                        int face = readVar(d), mapped = readVar(d);
                        if (face < 0 || face >= 6) throw new IOException("bad face index");
                        faceMap[face] = mapped;
                    }
                }

                if (type == null || type == BlockType.AIR) {
                    skip[i] = true;
                    if (type == null) warnUnknown(name);
                    continue;
                }
                BlockState s = BlockState.of(type).rotation(rotation).variant(variant);
                if (dataKV != null)
                    for (int j = 0; j < dataKV.length; j += 2) s.data(dataKV[j], dataKV[j + 1]);
                if (faceMap != null) {
                    s.clearFaces();
                    for (int f = 0; f < 6; f++) if (faceMap[f] != f) s.face(f, faceMap[f]);
                }
                states[i] = s;
            }
            int ox = cx * Grid.CHUNK_VOXELS, oy = cy * Grid.CHUNK_VOXELS, oz = cz * Grid.CHUNK_VOXELS;
            for (int i = 0; i < count; i++) {
                if (skip[i]) continue;
                out.add(new ChunkData.Block(states[i], ox + px[i], oy + py[i], oz + pz[i],
                        sx[i], sy[i], sz[i]));
            }
        } catch (GameException e) {
            throw e;
        } catch (IOException | DataFormatException | RuntimeException e) {
            throw new GameException("Corrupt chunk frame in region " + cx + "," + cy + "," + cz, e);
        }
    }

    private static void warnUnknown(String name) {
        String safe = name == null ? "<null>" : name;
        if (WARNED_UNKNOWN.add(safe)) Log.warn("Unknown block type in world file: %s (skipped)", safe);
    }

    private static void writeVar(DataOutputStream out, int value) throws IOException {
        int v = (value << 1) ^ (value >> 31);
        while ((v & ~0x7F) != 0) { out.writeByte((v & 0x7F) | 0x80); v >>>= 7; }
        out.writeByte(v);
    }

    private static int readVar(DataInputStream in) throws IOException {
        int result = 0, shift = 0, b;
        do {
            b = in.readUnsignedByte();
            result |= (b & 0x7F) << shift;
            shift += 7;
        } while ((b & 0x80) != 0 && shift < 35);
        return (result >>> 1) ^ -(result & 1);
    }

    private static void writeString(DataOutputStream out, String s) throws IOException {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        writeVar(out, b.length);
        out.write(b);
    }

    private static String readString(DataInputStream in) throws IOException {
        int n = readVar(in);
        if (n < 0 || n > 1 << 20) throw new IOException("bad string length");
        byte[] b = new byte[n];
        in.readFully(b);
        return new String(b, StandardCharsets.UTF_8);
    }

    /** Temp file + atomic move, with a Windows-friendly fallback and one .bak. */
    static void safeWrite(Path target, byte[] bytes) throws IOException {
        Path parent = target.toAbsolutePath().getParent();
        Files.createDirectories(parent);
        Path tmp = Files.createTempFile(parent, ".onestep-", ".tmp");
        try {
            Files.write(tmp, bytes);
            if (Files.exists(target)) {
                Path bak = target.resolveSibling(target.getFileName() + ".bak");
                try {
                    Files.move(target, bak, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException ignored) {
                    Files.deleteIfExists(target);
                }
            }
            try {
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }
}
