package onestep.world;

import core.StructureGizmo;
import onestep.core.GameException;
import onestep.math.Vec3;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Headless coverage for JSON structure sources, cache compilation and grid-snapped wireframes. */
final class StructureSourceTests {
    private static final BlockType STONE = type("source_stone", 64, 64, 64);
    private static final BlockType MARK = type("source_mark", 64, 64, 64);

    @Test
    void jsonSourceCompilesToBinaryCacheWithoutLosingState(@TempDir Path dir) throws Exception {
        Structure original = Structure.create("hut")
                .fill(STONE, new Vec3(0, 0, 0), new Vec3(128, 64, 128))
                .block(BlockState.of(MARK).rotation(2).variant(3), 64, 128, 64);
        original.connector("front", new Vec3(64, 64, 0), 4);
        // Give one block a non-identity face remap through the exact-block API.
        StructureBlock exact = new StructureBlock(BlockState.of(STONE), 192, 0, 0,
                64, 64, 64, 0x0002C689);
        original.block(exact);

        int[] region = {0, 0, 0, 256, 192, 128};
        String json = StructureSource.toJson(original, region);
        assertTrue(json.contains("\"format\": \"onestep.structure.source\""));
        assertTrue(json.contains("\"palette\": [\"source_stone\",\"source_mark\"]"));

        Path source = dir.resolve("hut.structure.json");
        Path cache = dir.resolve("hut.struct");
        Files.writeString(source, json, StandardCharsets.UTF_8);
        Structure compiled = StructureSource.compile(source, cache);
        assertTrue(Files.exists(cache));

        Structure loaded = Structure.load(cache);
        assertStructuresEqual(original, loaded);
        assertArrayEquals(region, StructureSource.region(json));
    }

    @Test
    void handWrittenOpsExpandDeterministically() {
        String json = """
                {
                  "format": "onestep.structure.source",
                  "version": 1,
                  "name": "ops_kit",
                  "palette": ["source_stone", "source_mark"],
                  "ops": [
                    ["fill", 0, 0,0,0, 128,64,128],
                    ["block", 1, 64,128,64, 2, 3],
                    ["door", 1, 0,64,0, 4]
                  ],
                  "connectors": [["entrance", 0,64,0,4]]
                }
                """;
        Structure s = StructureSource.fromJson(json, "ops_kit.json");
        assertEquals("ops_kit", s.name());
        assertEquals(19, s.blockCount()); // 3x2x3 inclusive fill + marker; door replaces one fill block
        assertEquals(2, s.connectors().size());
        assertTrue(s.connectors().stream().anyMatch(c -> c.name.equals("entrance")));
    }

    @Test
    void unknownBlockNamesFailAtCompileTime() throws Exception {
        String json = """
                {"format":"onestep.structure.source","version":1,"name":"bad",
                 "palette":["source_stone","missing_type"],
                 "blocks":[[0,0,0,1]]}
                """;
        Path source = Files.createTempFile("bad-structure", ".json");
        Files.writeString(source, json);
        GameException e = assertThrows(GameException.class,
                () -> StructureSource.fromFile(source));
        assertTrue(e.getMessage().contains("missing_type"));
    }

    @Test
    void loadOrCompileRebuildsStaleCache(@TempDir Path dir) throws Exception {
        String json = """
                {"format":"onestep.structure.source","version":1,"name":"first",
                 "palette":["source_stone"],"blocks":[[0,0,0,0]]}
                """;
        Path source = dir.resolve("stale.structure.json");
        Path cache = dir.resolve("stale.struct");
        Files.writeString(source, json);
        StructureSource.compile(source, cache);
        assertEquals("first", Structure.load(cache).name());
        Files.setLastModifiedTime(cache, java.nio.file.attribute.FileTime.fromMillis(1000L));

        String updated = json.replace("\"first\"", "\"second\"");
        Files.writeString(source, updated);
        Files.setLastModifiedTime(source, java.nio.file.attribute.FileTime.fromMillis(2000L));
        assertEquals("second", StructureSource.loadOrCompile(source, cache).name());
        assertEquals("second", Structure.load(cache).name());
    }

    @Test
    void corruptSourceNamesTheFileInItsError() throws Exception {
        Path source = Files.createTempFile("bad-json", ".json");
        Files.writeString(source, "{\"format\":");
        GameException e = assertThrows(GameException.class, () -> StructureSource.fromFile(source));
        assertTrue(e.getMessage().contains(source.toString()));
    }

    @Test
    void editorGridDefaultsToOneVoxel() {
        assertEquals(1, Grid.snapSize());
        assertEquals(Grid.UNIT_PER_VOXEL, Grid.snapStep(), 1e-9f);
    }

    @Test
    void wireframeMovesAndResizesOneVoxelAtATime() {
        StructureGizmo g = new StructureGizmo("grid", 10, 20, 30, 100, 100, 100, STONE, null);
        assertEquals(10, g.vx());
        assertEquals(20, g.vy());
        assertEquals(30, g.vz());
        assertEquals(100, g.sx());
        assertEquals(100, g.sy());
        assertEquals(100, g.sz());

        g.moveBy(5, -5, 7);
        assertEquals(15, g.vx());
        assertEquals(15, g.vy());
        assertEquals(37, g.vz());

        // Bit 1 moves the min-X corner; the opposite max-X corner stays at 115.
        g.resizeCorner(1, Grid.toUnit(21), Grid.toUnit(15), Grid.toUnit(37));
        assertEquals(21, g.vx());
        assertEquals(115, g.vx() + g.sx());
        assertEquals(94, g.sx());
        assertEquals(15, g.vy());
        assertEquals(37, g.vz());
    }

    @Test
    void structureSourcesLiveInResourcesAndCachesArePrivate() {
        Path source = core.StructureEditor.sourcePath("demo hut");
        String normalized = source.toString().replace('\\', '/');
        assertTrue(normalized.endsWith("src/main/resources/structures/demo_hut.structure.json"));
    }

    private static void assertStructuresEqual(Structure a, Structure b) {
        assertEquals(a.name(), b.name());
        assertEquals(a.blockCount(), b.blockCount());
        assertEquals(a.connectors().size(), b.connectors().size());
        List<StructureBlock> ab = a.blocks(), bb = b.blocks();
        for (int i = 0; i < ab.size(); i++) {
            StructureBlock x = ab.get(i), y = bb.get(i);
            assertEquals(x.vx, y.vx); assertEquals(x.vy, y.vy); assertEquals(x.vz, y.vz);
            assertEquals(x.sx, y.sx); assertEquals(x.sy, y.sy); assertEquals(x.sz, y.sz);
            assertEquals(x.faceRemap, y.faceRemap);
            assertEquals(x.type().name, y.type().name);
            assertEquals(x.state.rotation(), y.state.rotation());
            assertEquals(x.state.variant(), y.state.variant());
        }
    }

    private static BlockType type(String name, int sx, int sy, int sz) {
        BlockType existing = BlockType.byName(name);
        if (existing != null) return existing;
        return BlockType.create(name).sizeVoxels(sx, sy, sz).register();
    }
}
