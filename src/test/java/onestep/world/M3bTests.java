package onestep.world;

import onestep.core.GameException;
import onestep.math.Aabb;
import onestep.math.Vec3;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.CRC32;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.*;

/** Headless M3b coverage for editing, undo, structures, generation, mazes and persistence. */
final class M3bTests {
    private static final long SEED = 0x4d3362L;
    private static final AtomicInteger PLACE_CALLS = new AtomicInteger();
    private static final AtomicInteger BREAK_CALLS = new AtomicInteger();

    private static final BlockType STONE = type("m3b_stone", b -> b.size(1f, 1f, 1f).solid(true).opaque(true));
    private static final BlockType MARK = type("m3b_mark", b -> b.size(1f, 1f, 1f).solid(true).opaque(true));
    private static final BlockType DIRT = type("m3b_dirt", b -> b.size(1f, 1f, 1f).solid(true).opaque(true));
    private static final BlockType GRASS = type("m3b_grass", b -> b.size(1f, 1f, 1f).solid(true).opaque(true));
    private static final BlockType SAND = type("m3b_sand", b -> b.size(1f, 1f, 1f).solid(true).opaque(true));
    private static final BlockType ORE = type("m3b_ore", b -> b.size(1f, 1f, 1f).solid(true).opaque(true));
    private static final BlockType WATER = type("m3b_water", b -> b.size(1f, 1f, 1f)
            .solid(false).opaque(false).transparent(true).liquid(true));
    private static final BlockType VOXEL = type("m3b_voxel", b -> b.size(
            1f / Grid.VOXELS_PER_UNIT, 1f / Grid.VOXELS_PER_UNIT, 1f / Grid.VOXELS_PER_UNIT)
            .solid(true).opaque(true));
    private static final BlockType EVENT = type("m3b_event", b -> b.size(1f, 1f, 1f)
            .onPlace(x -> PLACE_CALLS.incrementAndGet())
            .onBreak(x -> BREAK_CALLS.incrementAndGet()));

    private static World ambient;

    @BeforeAll static void setUp() {
        ambient = World.create(32 * 64, 16 * 64, 32 * 64);
    }

    @AfterAll static void tearDown() {
        if (ambient != null) ambient.shutdownMesher();
    }

    @Test void shapeCountsFloodHollowMirrorAndDirtyOnceMatchBruteForce() {
        World w = World.create(8 * 64, 8 * 64, 8 * 64);
        try {
            w.place(STONE, 0, 0, 0);
            w.clear();
            Chunk c = w.chunk(0, 0, 0);
            long gen = c.generation();
            // Legacy fill is max-inclusive and strides by the 64-voxel footprint.
            assertEquals(16, w.fill(STONE, 0, 0, 0, 3 * 64, 0, 3 * 64));
            assertEquals(gen + 1, c.generation(), "one fill must dirty a chunk once");

            w.clear();
            Vec3 center = new Vec3(4 * 64, 4 * 64, 4 * 64);
            int r = 8;
            int ellipsoid = 0;
            for (int y = -r; y <= r; y++) for (int z = -r; z <= r; z++) for (int x = -r; x <= r; x++) {
                float d = (float) x * x / (r * r) + (float) y * y / (r * r) + (float) z * z / (r * r);
                if (d <= 1f) ellipsoid++;
            }
            assertEquals(ellipsoid, w.fillEllipsoid(VOXEL, center, r, r, r));

            w.clear();
            int h = 12;
            int cone = 0;
            for (int y = 0; y <= h; y++) {
                float rr = r * (1f - (float) y / Math.max(1, h));
                for (int z = -r; z <= r; z++) for (int x = -r; x <= r; x++)
                    if (x * x + z * z <= rr * rr) cone++;
            }
            Vec3 base = new Vec3(4 * 64, 0, 4 * 64);
            assertEquals(cone, w.fillCone(VOXEL, base, r, h));

            w.clear();
            w.fillWalls(STONE, 0, 0, 0, 4 * 64, 0, 4 * 64);
            assertEquals(64, w.floodFill(new Vec3(64, 0, 64), VOXEL, 64));

            w.clear();
            w.fill(STONE, 0, 0, 0, 4 * 64, 4 * 64, 4 * 64);
            int before = w.count();
            assertTrue(w.hollow(new Aabb(0, 0, 0, 4 * 64, 4 * 64, 4 * 64)) > 0);
            assertTrue(w.count() < before);
            assertNull(w.at(2 * 64, 2 * 64, 2 * 64));
            assertNotNull(w.at(0, 0, 0));

            w.clear();
            w.place(STONE, 0, 0, 0);
            w.place(MARK, 3 * 64, 0, 0);
            assertEquals(2, w.mirror(new Aabb(0, 0, 0, 4 * 64, 64, 64), 0));
            assertNotNull(w.at(3 * 64, 0, 0));
            assertNotNull(w.at(0, 0, 0));
        } finally {
            w.shutdownMesher();
            World.current = ambient;
        }
    }

    @Test void undoRedoCapsCheckpointsEventsAndGameplayCallbacks() {
        World w = World.create(8 * 64, 4 * 64, 8 * 64);
        try {
            AtomicInteger changes = new AtomicInteger();
            w.onBlockChanged(c -> changes.incrementAndGet());
            PLACE_CALLS.set(0);
            BREAK_CALLS.set(0);

            long empty = w.contentHash();
            w.beginEdit();
            for (int i = 0; i < 6; i++) w.place(EVENT, i * 64, 0, 0);
            w.commitEdit();
            long edited = w.contentHash();
            assertNotEquals(empty, edited);
            assertEquals(6, PLACE_CALLS.get());
            assertTrue(changes.get() >= 6);

            assertTrue(w.undo());
            assertEquals(empty, w.contentHash(), "undo must restore the pre-edit hash");
            assertTrue(w.redo());
            assertEquals(edited, w.contentHash(), "redo must restore the edited hash");

            w.checkpoint("six");
            long beforeExtra = w.contentHash();
            w.place(EVENT, 6 * 64, 0, 0);
            long afterExtra = w.contentHash();
            assertTrue(w.revert("six"));
            assertEquals(beforeExtra, w.contentHash());
            assertEquals(7, PLACE_CALLS.get(), "revert must not call gameplay onPlace");
            assertTrue(w.redo());
            assertEquals(afterExtra, w.contentHash());

            assertTrue(w.undo());
            int changesAfterUndo = changes.get();
            assertTrue(w.undo());
            assertEquals(0, BREAK_CALLS.get(), "undo must not call gameplay onBreak");
            assertTrue(changes.get() > changesAfterUndo, "undo fires onBlockChanged");
            w.place(MARK, 7 * 64, 0, 0);
            assertFalse(w.redo(), "editing after undo clears redo");

            w.clearHistory();
            w.setHistoryLimits(2, 1_000_000L);
            for (int i = 0; i < 8; i++) w.place(STONE, i * 64, 64, 0);
            assertTrue(w.history(100).size() <= 2);
            assertTrue(w.historyBytes() <= 1_000_000L);
        } finally {
            w.shutdownMesher();
            World.current = ambient;
        }
    }

    @Test void clipboardAndStampsRotateMirrorAndRoundTripThroughStruct(@TempDir Path temp) throws Exception {
        World w = World.create(16 * 64, 8 * 64, 16 * 64);
        try {
            w.place(STONE, 0, 0, 0);
            w.place(MARK, 64, 0, 0);
            Clipboard clip = w.copy(new Aabb(0, 0, 0, 2 * 64, 64, 64));
            assertEquals(2, clip.size());
            assertEquals(2 * 64, clip.widthVoxels());

            assertEquals(2, w.paste(clip, new Vec3(4 * 64, 0, 0)));
            assertNotNull(w.at(4 * 64, 0, 0));
            assertNotNull(w.at(5 * 64, 0, 0));

            assertEquals(2, w.paste(clip, new Vec3(8 * 64, 0, 0), 1, false));
            assertNotNull(w.at(8 * 64, 0, 0), "single 64-voxel block must stay on the voxel grid after rotation");
            assertNotNull(w.at(8 * 64, 0, 64));

            assertEquals(2, w.paste(clip, new Vec3(12 * 64, 0, 0), 0, 0, true));
            assertNotNull(w.at(13 * 64, 0, 0));

            Structure transform = Structure.create("transform")
                    .block(STONE, new Vec3(0, 0, 0))
                    .block(MARK, new Vec3(64, 0, 0));
            transform.rotate(1).mirror(0);
            assertEquals(2, transform.blocks().size());
            assertTrue(transform.blocks().stream().anyMatch(b -> b.state.type() == MARK));

            Structure s = Structure.create("round_trip")
                    .block(STONE, new Vec3(0, 0, 0))
                    .block(MARK, new Vec3(64, 0, 0))
                    .door(new Vec3(0, 64, 0), 4, MARK);
            s.connector("front", new Vec3(64, 0, 0), 4);
            int n = s.blocks().size();
            Path file = temp.resolve("round.struct");
            s.save(file);
            Structure loaded = Structure.load(file);
            assertEquals(n, loaded.blocks().size());
            assertEquals(2, loaded.connectors().size());

            World stamped = World.create(16 * 64, 8 * 64, 16 * 64);
            try {
                assertEquals(n, stamped.stamp(loaded, new Vec3(0, 0, 0)));
                long a = stamped.contentHash();
                assertTrue(stamped.undo());
                assertEquals(0L, stamped.count() == 0 ? 0L : 1L);
                assertNotEquals(a, stamped.contentHash());
                assertTrue(stamped.redo());
                assertEquals(a, stamped.contentHash());
            } finally {
                stamped.shutdownMesher();
                World.current = w;
            }
        } finally {
            w.shutdownMesher();
            World.current = ambient;
        }
    }

    @Test void structUnknownNamesSkipAndCorruptFileNamesPath(@TempDir Path temp) throws Exception {
        Structure s = Structure.create("unknown_test")
                .block(STONE, new Vec3(0, 0, 0))
                .block(MARK, new Vec3(64, 0, 0));
        Path good = temp.resolve("good.struct");
        s.save(good);
        byte[] raw = Files.readAllBytes(good);
        byte[] plain = inflate(raw);
        String text = new String(plain, StandardCharsets.ISO_8859_1);
        assertTrue(text.contains("m3b_stone"));
        byte[] changed = text.replace("m3b_stone", "m3b_unkxx").getBytes(StandardCharsets.ISO_8859_1);
        // Keep the CRC valid so the test exercises the unknown-name path, not CRC rejection.
        CRC32 crc = new CRC32();
        int payloadStart = 8 + 4;
        int payloadEnd = changed.length - 8;
        crc.update(changed, payloadStart, payloadEnd - payloadStart);
        ByteBuffer.wrap(changed, payloadEnd, 8).putLong(crc.getValue());
        Path unknown = temp.resolve("unknown.struct");
        Files.write(unknown, gzip(changed));
        Structure loaded = Structure.load(unknown);
        assertEquals(1, loaded.blocks().size());

        Path truncated = temp.resolve("truncated.struct");
        Files.write(truncated, Arrays.copyOf(raw, raw.length / 2));
        GameException ex = assertThrows(GameException.class, () -> Structure.load(truncated));
        assertTrue(ex.getMessage().contains(truncated.toString()));
    }

    @Test void worldGenIsDeterministicAcrossChunkOrderAndIncludesBorderStructures() {
        Structure hut = Structure.create("gen_hut")
                .fill(STONE, new Vec3(0, 0, 0), new Vec3(2 * 64, 64, 2 * 64))
                .block(MARK, new Vec3(0, 0, 0))
                .block(MARK, new Vec3(64, 64, 64));
        Biome meadow = Biome.create("m3b_meadow").blocks(GRASS, DIRT, STONE)
                .heightScale(64f).heightOffset(320f).noiseScale(1f / 512f);
        Biome dunes = Biome.create("m3b_dunes").blocks(SAND, SAND, STONE)
                .heightScale(48f).heightOffset(288f).noiseScale(1f / 512f);

        WorldGen a = WorldGen.create(SEED).biome(meadow).biome(dunes)
                .caves(WorldGen.CavesOptions.create().scale(1f / 96f).density(0.25f))
                .ores(WorldGen.OreOptions.create().type(ORE).frequency(0.02f).clusterSize(2))
                .water(5 * 64, WATER)
                .structure(hut, 0.75f);
        WorldGen b = WorldGen.create(SEED).biome(meadow).biome(dunes)
                .caves(WorldGen.CavesOptions.create().scale(1f / 96f).density(0.25f))
                .ores(WorldGen.OreOptions.create().type(ORE).frequency(0.02f).clusterSize(2))
                .water(5 * 64, WATER)
                .structure(hut, 0.75f);

        List<PlacedBlock> a0 = a.generateChunk(0, 0, 0);
        List<PlacedBlock> a1 = a.generateChunk(1, 0, 0);
        List<PlacedBlock> b1 = b.generateChunk(1, 0, 0);
        List<PlacedBlock> b0 = b.generateChunk(0, 0, 0);
        assertEquals(blockListHash(a0), blockListHash(b0));
        assertEquals(blockListHash(a1), blockListHash(b1));
        assertEquals(blockListHash(concat(a0, a1)), blockListHash(concat(b1, b0)));

        boolean hasStructure = false;
        for (PlacedBlock p : concat(a0, a1)) if (p.type == MARK) hasStructure = true;
        assertTrue(hasStructure, "a seeded structure must appear in the two-chunk region");
    }

    @Test void mazeAndDungeonLayoutsAreConnected() {
        Maze maze = Maze.generate(9, 9, SEED).loops(0.05f).removeDeadEnds(0.1f);
        Set<Long> seen = new HashSet<>();
        ArrayDeque<int[]> q = new ArrayDeque<>();
        q.add(new int[]{0, 0});
        seen.add(cellKey(0, 0));
        int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        while (!q.isEmpty()) {
            int[] p = q.poll();
            for (int[] d : dirs) {
                int nx = p[0] + d[0], ny = p[1] + d[1];
                if (!maze.open(nx, ny) || !seen.add(cellKey(nx, ny))) continue;
                q.add(new int[]{nx, ny});
            }
        }
        assertEquals(9 * 9, seen.size(), "perfect maze plus loops must stay connected");

        Dungeon dungeon = Dungeon.generate(6, 5, 5, SEED);
        Set<Long> dfloor = new HashSet<>();
        ArrayDeque<int[]> dq = new ArrayDeque<>();
        int sx = (int) dungeon.start().x, sz = (int) dungeon.start().z;
        int gx = (int) dungeon.goal().x, gz = (int) dungeon.goal().z;
        dq.add(new int[]{sx, sz});
        dfloor.add(cellKey(sx, sz));
        while (!dq.isEmpty()) {
            int[] p = dq.poll();
            for (int[] d : dirs) {
                int nx = p[0] + d[0], ny = p[1] + d[1];
                if (!dungeon.floorAt(nx, ny) || !dfloor.add(cellKey(nx, ny))) continue;
                dq.add(new int[]{nx, ny});
            }
        }
        assertTrue(dfloor.contains(cellKey(gx, gz)), "dungeon goal must be reachable from start");
        assertFalse(dungeon.doors().isEmpty());
    }

    @Test void persistenceRoundTripsHashSavesModifiedOnlyAndDetectsCorruption(@TempDir Path temp) throws Exception {
        // Region files group 8x8x8 chunks; the second region starts at chunk 8.
        World w = World.create(9 * Grid.CHUNK_VOXELS, 8 * 64, 24 * 64);
        Path dir = temp.resolve("save");
        try {
            w.place(STONE, 0, 0, 0);
            w.place(MARK, 64, 0, 0);
            long expected = w.contentHash();
            w.save(dir);
            waitFor(() -> Files.isRegularFile(dir.resolve("world.json"))
                    && Files.isRegularFile(dir.resolve("r_0_0_0.bin")));

            assertEquals(1, regionCount(dir));
            World loaded = World.load(dir);
            try {
                assertEquals(expected, loaded.contentHash());
            } finally {
                loaded.shutdownMesher();
                World.current = w;
            }

            w.place(ORE, 8 * Grid.CHUNK_VOXELS, 0, 0);
            w.save(dir);
            waitFor(() -> regionCount(dir) >= 2);
            assertEquals(2, regionCount(dir), "unmodified chunks should not be rewritten");

            Path region = dir.resolve("r_0_0_0.bin");
            byte[] original = Files.readAllBytes(region);
            byte[] bytes = original.clone();
            bytes[bytes.length - 12] ^= 0x40;
            Files.write(region, bytes);
            GameException ex = assertThrows(GameException.class, () -> World.load(dir));
            assertTrue(ex.getMessage().contains("r_0_0_0.bin"));
            Files.write(region, original);

            Path json = dir.resolve("world.json");
            String text = Files.readString(json, StandardCharsets.UTF_8);
            Files.writeString(json, text.replace("\"m3b_stone\"", "\"m3b_unknown\""));
            World unknown = World.load(dir);
            try {
                assertTrue(unknown.count() < w.count(),
                        "unknown palette names must be skipped, not converted to AIR");
            } finally {
                unknown.shutdownMesher();
                World.current = w;
            }
        } finally {
            w.shutdownMesher();
            World.current = ambient;
        }
    }

    @Test void safeWriteKeepsExistingTargetWhenAtomicMoveFails(@TempDir Path temp) throws Exception {
        Path target = temp.resolve("world.json");
        Files.createDirectories(target);
        Files.writeString(target.resolve("keep.txt"), "keep");
        Path backup = temp.resolve("world.json.bak");
        Files.createDirectories(backup);
        Files.writeString(backup.resolve("old.txt"), "old");
        assertThrows(IOException.class, () -> WorldSaveFormat.safeWrite(target, new byte[]{1, 2, 3}));
        assertTrue(Files.isDirectory(target), "failed atomic write must not damage the existing target");
    }

    @Test void migrationHookCanRewriteVersionedMetadata(@TempDir Path temp) throws Exception {
        Path dir = temp.resolve("migration");
        Files.createDirectories(dir);
        String json = "{\"version\":2,\"createdEpochMs\":1,\"seed\":77,"
                + "\"grid\":{\"voxelsPerUnit\":64,\"chunkVoxels\":1024},"
                + "\"size\":{\"x\":4096,\"y\":1024,\"z\":4096},"
                + "\"overlapRule\":\"REJECT\",\"lighting\":\"FLAT\",\"palette\":{\"air\":0}}";
        Files.writeString(dir.resolve("world.json"), json, StandardCharsets.UTF_8);
        World.registerMigration(2, s -> s.replace("\"version\":2", "\"version\":1")
                .replace("\"seed\":77", "\"seed\":78"));
        World loaded = World.load(dir);
        try {
            assertEquals(0, loaded.count());
        } finally {
            loaded.shutdownMesher();
            World.current = ambient;
        }
    }

    private static BlockType type(String name, java.util.function.Consumer<BlockType> configure) {
        BlockType existing = BlockType.byName(name);
        if (existing != null) return existing;
        BlockType block = BlockType.create(name);
        configure.accept(block);
        return block.register();
    }

    private static long cellKey(int x, int y) { return (((long) x) << 32) ^ (y & 0xffffffffL); }

    private static int regionCount(Path dir) throws IOException {
        try (var s = Files.list(dir)) {
            return (int) s.filter(p -> p.getFileName().toString().startsWith("r_")
                    && p.getFileName().toString().endsWith(".bin")).count();
        }
    }

    private static void waitFor(BooleanSupplierLike condition) throws Exception {
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (!condition.get() && System.nanoTime() < deadline) Thread.sleep(10);
        assertTrue(condition.get(), "timed out waiting for async IO");
    }

    private interface BooleanSupplierLike { boolean get() throws Exception; }

    private static List<PlacedBlock> concat(List<PlacedBlock> a, List<PlacedBlock> b) {
        ArrayList<PlacedBlock> out = new ArrayList<>(a.size() + b.size());
        out.addAll(a); out.addAll(b);
        return out;
    }

    private static long blockListHash(List<PlacedBlock> list) {
        long acc = 0x9E3779B97F4A7C15L;
        for (PlacedBlock b : list) {
            long h = b.type.name.hashCode() * 31L + b.vx;
            h = h * 31L + b.vy; h = h * 31L + b.vz;
            h = h * 31L + b.state.rotation(); h = h * 31L + b.state.variant();
            acc ^= h * 0x9E3779B97F4A7C15L;
        }
        return acc ^ list.size();
    }

    private static byte[] inflate(byte[] src) throws IOException {
        try (GZIPInputStream in = new GZIPInputStream(new ByteArrayInputStream(src));
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            in.transferTo(out);
            return out.toByteArray();
        }
    }

    private static byte[] gzip(byte[] src) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(out)) { gzip.write(src); }
        return out.toByteArray();
    }
}
