package onestep.world;

import onestep.internal.world.ChunkMesh;
import onestep.internal.world.ChunkMesher;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.*;

/** Headlight-free lighting checks: two channels, incremental equality, AO and FLAT bytes. */
final class M3cLightingTests {
    private static final BlockType STONE = BlockType.create("m3c_light_stone")
            .size(1f, 1f, 1f).solid(true).opaque(true).lightLevel(0).register();
    private static final BlockType LAMP = BlockType.create("m3c_light_lamp")
            .size(1f, 1f, 1f).solid(false).opaque(false).lightLevel(15).register();

    @Test
    void incrementalLightingEqualsFullRecompute() {
        World w = World.create(8 * 64, 4 * 64, 8 * 64);
        try {
            w.batch(() -> {
                w.fillFloor(STONE, 0, 0, 7 * 64, 7 * 64, 0);
                w.place(LAMP, 3 * 64, 64, 3 * 64);
            });
            LightingField before = solve(w, null);
            w.place(LAMP, 4 * 64, 64, 4 * 64);
            LightingField afterFull = solve(w, null);

            List<Integer> dirtyList = new ArrayList<>();
            for (int y = 0; y <= 3; y++)
                for (int z = 0; z <= 7; z++)
                    for (int x = 0; x <= 7; x++)
                        dirtyList.add(LightingSolver.index(x, y, z, 8, 4, 8));
            int[] dirty = dirtyList.stream().mapToInt(Integer::intValue).toArray();
            LightingField incremental = LightingSolver.solve(LightingSolver.Sources.capture(
                    blocks(w), before, dirty, w.sizeVx(), w.sizeVy(), w.sizeVz()));
            assertFieldEquals(afterFull, incremental);
        } finally {
            w.shutdownMesher();
        }
    }

    @Test
    void manualEmittersPropagateAndSkipDiagonalCorners() {
        World w = World.create(8 * 64, 4 * 64, 8 * 64);
        try {
            w.batch(() -> {
                w.fillFloor(STONE, 0, 0, 7 * 64, 7 * 64, 0);
                for (int y = 0; y < 4; y++)
                    for (int z = 0; z < 8; z++) w.place(STONE, 4 * 64, y * 64, z * 64);
            });
            w.setBlockLight(2 * 64 + 32, 64 + 32, 2 * 64 + 32, 15);
            long first = w.relight();
            waitApplied(w, first);
            assertTrue(w.blockLight(2, 1, 2) >= 13, "manual block light must seed its cell");
            assertTrue(w.blockLight(3, 1, 2) >= 12, "block light must propagate sideways");
            assertEquals(0, w.blockLight(5, 1, 2), "a full opaque wall must stop block light");

            w.setBlockLight(2 * 64 + 32, 64 + 32, 2 * 64 + 32, 0);
            w.clear();
            long second = w.relight();
            waitApplied(w, second);
            assertEquals(0, w.blockLight(2, 1, 2), "derived lighting is not saved");
        } finally {
            w.shutdownMesher();
        }
    }

    @Test
    void cornerAoUsesVertexAlphaAndFlatStaysOne() {
        PlacedBlock[] blocks = {
                new PlacedBlock(STONE, 0, 0, 0, 0, 0, 1),
                new PlacedBlock(STONE, 64, 64, 0, 0, 0, 1),
                new PlacedBlock(STONE, 0, 64, 64, 0, 0, 1)
        };
        ExecutorService worker = Executors.newSingleThreadExecutor();
        try {
            ChunkMesher mesher = new ChunkMesher(worker);
            byte[] sky = new byte[ChunkMesh.HALO_CELLS * ChunkMesh.HALO_CELLS * ChunkMesh.HALO_CELLS];
            byte[] block = sky.clone();
            ChunkMesh ao = mesher.buildNow(new ChunkMesh(0, 0, 0, 1, World.LightingMode.AO,
                    blocks, blocks, sky, block, 2.2f, 1f, 1f, 0.72f, 0.42f,
                    null, null, 0, 0, 0));
            float min = Float.MAX_VALUE, max = Float.MIN_VALUE;
            // alpha is float 11 in the 16-float chunk vertex layout
            for (int i = 11; i < ao.opaque.vertices.length; i += ChunkMesh.VERTEX_FLOATS) {
                float alpha = ao.opaque.vertices[i];
                min = Math.min(min, alpha); max = Math.max(max, alpha);
            }
            assertTrue(ao.opaque.vertices.length > 0);
            assertTrue(min < 1f, "AO must darken at least one corner");
            assertTrue(max > min, "AO must differ per corner rather than averaging per face");

            ChunkMesh flat = mesher.buildNow(new ChunkMesh(0, 0, 0, 1, World.LightingMode.FLAT,
                    blocks, null, null, null, 2.2f, 1f, 1f, 0.72f, 0.42f,
                    null, null, 0, 0, 0));
            for (int i = 11; i < flat.opaque.vertices.length; i += ChunkMesh.VERTEX_FLOATS)
                assertEquals(1f, flat.opaque.vertices[i], 0f, "FLAT alpha must stay byte-identical");
        } finally {
            worker.shutdownNow();
        }
    }

    private static void assertFieldEquals(LightingField expected, LightingField actual) {
        for (int y = 0; y < 4; y++)
            for (int z = 0; z < 8; z++)
                for (int x = 0; x < 8; x++)
                    assertEquals(expected.packed(x, y, z), actual.packed(x, y, z),
                            "light differs at " + x + "," + y + "," + z);
    }

    private static LightingField solve(World w, int[] dirty) {
        return LightingSolver.solve(LightingSolver.Sources.capture(
                blocks(w), w.lightSnapshot(), dirty, w.sizeVx(), w.sizeVy(), w.sizeVz()));
    }

    private static PlacedBlock[] blocks(World w) {
        List<PlacedBlock> list = new ArrayList<>();
        w.forEachBlock(b -> {
            PlacedBlock copy = new PlacedBlock();
            copy.copyFrom(b);
            list.add(copy);
        });
        return list.toArray(new PlacedBlock[0]);
    }

    private static void waitApplied(World w, long generation) {
        for (int i = 0; i < 2000; i++) {
            w.applyLighting();
            if (w.lightingAppliedGeneration() >= generation) return;
            try { Thread.sleep(1); } catch (InterruptedException e) { Thread.currentThread().interrupt(); fail(e); }
        }
        fail("lighting worker did not publish generation " + generation);
    }
}
