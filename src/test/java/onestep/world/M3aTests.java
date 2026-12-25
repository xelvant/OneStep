package onestep.world;

import onestep.internal.world.ChunkMesh;
import onestep.internal.world.ChunkMesher;
import onestep.math.Aabb;
import onestep.math.Vec2;
import onestep.math.Vec3;
import onestep.physics.CharacterController;
import onestep.physics.Collider;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Random;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;

import static org.junit.jupiter.api.Assertions.*;

/** Headless M3a coverage: block model, meshing, queries, dirty chunks and controller. */
final class M3aTests {
    private static final BlockType STONE = BlockType.create("test_stone")
            .size(1f, 1f, 1f).solid(true).opaque(true).register();
    private static final BlockType GLASS = BlockType.create("test_glass")
            .size(1f, 1f, 1f).solid(true).opaque(false).transparent(true).register();
    private static final BlockType SLAB = BlockType.create("test_slab")
            .size(1f, 1f, 1f).shape(BlockShape.SLAB).register();
    private static final BlockType ROT = BlockType.create("test_rot")
            .size(1f, 1f, 1f).rotatable(RotationMode.YAW4)
            .custom(new VoxelBox(0, 0, 0, 16, 64, 64)).register();
    private static World world;

    @BeforeAll static void setUp() {
        world = World.create(32 * Grid.VOXELS_PER_UNIT, 16 * Grid.VOXELS_PER_UNIT,
                32 * Grid.VOXELS_PER_UNIT);
    }

    @AfterAll static void tearDown() {
        if (world != null) world.shutdownMesher();
    }

    @Test void blockModelCoversSizesShapesStateAndFrozenRegistry() {
        assertEquals(64, STONE.sizeX());
        assertEquals(1, SLAB.shapeBoxes(0).length);
        assertEquals(32, SLAB.shapeBoxes(0)[0].sy);
        assertTrue(STONE.id > BlockType.AIR.id);
        assertEquals("test_stone", BlockType.byName("test_stone").name);

        BlockState a = BlockState.of(ROT).rotation(3).variant(5).data("k", "v");
        BlockState b = a.copy();
        assertEquals(3, b.rotation());
        assertEquals(5, b.variant());
        assertEquals("v", b.data("k"));
        b.rotation(1).data("k", "other");
        assertEquals(3, a.rotation());
        assertEquals("v", a.data("k"));

        PlacedBlock p = new PlacedBlock(STONE, 64, 128, 192, 0, 0, 9);
        Aabb bounds = p.bounds();
        assertEquals(1f, bounds.minX, 0.0001f);
        assertEquals(2f, bounds.minY, 0.0001f);
        assertEquals(3f, bounds.minZ, 0.0001f);
        assertEquals(2f, bounds.maxX, 0.0001f);

        VoxelBox[] unrotated = ROT.shapeBoxes(0);
        VoxelBox[] rotated = ROT.shapeBoxes(1);
        assertNotEquals(unrotated[0].sx, rotated[0].sx);

        assertThrows(onestep.core.GameException.class, () -> BlockType.create("too_late").register());
    }

    @Test void mesherCullsSharedOpaqueFacesAndKeepsTransparentGeometry() {
        ExecutorService workers = Executors.newSingleThreadExecutor();
        try {
            ChunkMesher mesher = new ChunkMesher(workers);
            PlacedBlock[] adjacent = {
                    new PlacedBlock(STONE, 0, 0, 0, 0, 0, 1),
                    new PlacedBlock(STONE, 64, 0, 0, 0, 0, 2)
            };
            ChunkMesh job = new ChunkMesh(0, 0, 0, 1, World.LightingMode.FLAT,
                    adjacent, null, null, 0, 0, 0);
            ChunkMesh mesh = mesher.buildNow(job);
            assertEquals(10, mesh.faces, "two adjacent cubes should hide exactly their shared faces");
            assertEquals(20, mesh.triangles);
            assertTrue(mesh.bytes > 0);
            assertEquals(1, mesh.opaque.parts.length);

            PlacedBlock[] mixed = {
                    new PlacedBlock(STONE, 0, 0, 0, 0, 0, 1),
                    new PlacedBlock(GLASS, 64, 0, 0, 0, 0, 2)
            };
            ChunkMesh mixedJob = new ChunkMesh(0, 0, 0, 1, World.LightingMode.AO,
                    mixed, null, null, 0, 0, 0);
            ChunkMesh mixedMesh = mesher.buildNow(mixedJob);
            assertTrue(mixedMesh.transparent.parts.length > 0);
            assertTrue(mixedMesh.faces > 0);
        } finally {
            workers.shutdownNow();
        }
    }

    @Test void seededQueriesAreConsistent() {
        Random random = new Random(0x4d33a);
        int floorTop = 64;
        world.fillFloor(STONE, 0, 0, 8 * 64, 8 * 64, 0);

        for (int i = 0; i < 40; i++) {
            int vx = random.nextInt(8) * 64;
            int vz = random.nextInt(8) * 64;
            Vec3 center = new Vec3(Grid.toUnit(vx) + 0.5f, 0.5f, Grid.toUnit(vz) + 0.5f);
            assertTrue(world.isSolid(center), "floor block centre must be solid");
        }

        RayHit ground = world.groundBelow(new Vec3(2.5f, 3f, 2.5f), 10f);
        assertNotNull(ground);
        assertEquals(STONE, ground.block.type);
        assertEquals(floorTop / 64f, ground.point.y, 0.001f);
        assertEquals(2, ground.face);

        SweepResult swept = world.sweepAabb(
                new Aabb(2.4f, 1.5f, 2.4f, 2.6f, 1.7f, 2.6f), new Vec3(0f, -1f, 0f));
        assertTrue(swept.hit);
        assertEquals(0.5f, swept.time, 0.01f);
        assertTrue(swept.normal.y > 0.5f);

        assertTrue(world.lineOfSight(new Vec3(1f, 2f, 1f), new Vec3(5f, 2f, 5f)));
        world.place(STONE, 3 * 64, 64, 3 * 64);
        assertFalse(world.lineOfSight(new Vec3(1f, 1.5f, 3.5f), new Vec3(6f, 1.5f, 3.5f)));

        RayHit side = world.raycast(new Vec3(1f, 1.5f, 3.5f), new Vec3(1f, 0f, 0f), 10f);
        assertNotNull(side);
        assertEquals(STONE, side.block.type);
        assertEquals(1, side.face, "entering a block from -X must report the -X face");
        assertEquals(-1f, side.normal.x, 0.0001f);
    }

    @Test void dirtyTrackingFollowsEditsAndGeneration() {
        World local = World.create(2048, 1024, 2048);
        try {
            assertTrue(local.place(STONE, 0, 0, 0) != null);
            assertEquals(1, local.chunkCount());
            assertEquals(1, local.chunksDirty());
            long firstGen = local.chunk(0, 0, 0).generation();

            local.place(STONE, Grid.CHUNK_VOXELS, 0, 0);
            assertEquals(2, local.chunksDirty());
            assertNotNull(local.chunk(1, 0, 0));
            assertTrue(local.chunk(0, 0, 0).generation() >= firstGen);

            long deadline = System.nanoTime() + 2_000_000_000L;
            while (local.chunksDirty() > 0 && System.nanoTime() < deadline) {
                local.processMeshes(4f);
                Thread.sleep(4);
            }
            assertEquals(0, local.chunksDirty(), "dirty chunks must drain on worker threads");
            assertTrue(local.meshMsAvg() >= 0f);
            assertTrue(local.bytesPerPlacedBlock() > 0f);

            local.remove(0, 0, 0);
            assertEquals(1, local.chunksDirty());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            fail(e);
        } finally {
            local.shutdownMesher();
            World.current = world;
        }
    }

    @Test void characterControllerWalksJumpsAndCollidesWithVoxels() {
        World local = World.create(2048, 1024, 2048);
        try {
            local.fillFloor(STONE, 0, 0, 8 * 64, 8 * 64, 0);
            local.place(STONE, 2 * 64, 64, 6 * 64); // wall from z=6..7, y=1..2

            int[] jumps = {0};
            CharacterController cc = CharacterController.create(Collider.capsule(0.3f, 1.6f))
                    .speed(3f).acceleration(40f).stepHeight(0.1f)
                    .onJump(c -> jumps[0]++);
            cc.setPosition(2f, 2.5f, 2f);

            for (int i = 0; i < 120; i++) cc.move(new Vec2(0f, 0f), 1f / 60f);
            assertTrue(cc.isGrounded(), "controller must settle on the voxel floor");
            assertEquals(1f, cc.position().y, 0.08f);

            float beforeZ = cc.position().z;
            for (int i = 0; i < 30; i++) cc.move(new Vec2(0f, 1f), 1f / 60f);
            assertTrue(cc.position().z > beforeZ + 0.2f, "forward input must move the controller");

            cc.jump();
            cc.move(new Vec2(0f, 0f), 1f / 60f);
            assertTrue(cc.velocity().y > 0f);
            assertEquals(1, jumps[0]);

            for (int i = 0; i < 100; i++) cc.move(new Vec2(0f, 1f), 1f / 60f);
            assertTrue(cc.position().z <= 6f - 0.3f + 0.01f,
                    "controller must stop before the voxel wall");
        } finally {
            local.shutdownMesher();
            World.current = world;
        }
    }
}
