package onestep.world;

import onestep.assets.Texture;
import onestep.assets.TextureOptions;
import onestep.internal.gpu.BlockTextureTable;
import onestep.math.Vec3;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

/** Small M3c regressions for streamer event order and texture-table layer reuse. */
final class M3cRegressionTests {
    private static final BlockType STONE = BlockType.create("m3c_regression_stone")
            .size(1f, 1f, 1f).solid(true).opaque(true).register();

    @Test
    void streamerLoadsBeforeUnloadAndSavesModifiedChunkAfterUnloadEvent() throws Exception {
        World w = World.create(16 * 64, 4 * 64, 16 * 64);
        World[] self = { w };
        try {
            List<String> events = new ArrayList<>();
            List<Boolean> chunkAlreadyRemoved = new ArrayList<>();
            AtomicReference<ChunkData> saved = new AtomicReference<>();
            w.onChunkLoaded(c -> events.add("load:" + c.cx() + "," + c.cy() + "," + c.cz()));
            w.onChunkUnloaded(c -> {
                events.add("unload:" + c.cx() + "," + c.cy() + "," + c.cz());
                chunkAlreadyRemoved.add(self[0].chunk(c.cx(), c.cy(), c.cz()) == null);
            });
            w.setChunkLoadRadius(0);
            w.setStreamer(new ChunkStreamer() {
                @Override public void load(int cx, int cy, int cz, Consumer<PlacedBlock> sink) {
                    if (cx == 0 && cy == 0 && cz == 0)
                        sink.accept(new PlacedBlock(STONE, 0, 0, 0, 0, 0, 1));
                }
                @Override public void save(ChunkData data) { saved.set(data); }
            });

            w.setStreamCenter(new Vec3(0f, 0f, 0f));
            long timeout = System.nanoTime() + 5_000_000_000L;
            while (w.chunk(0, 0, 0) == null && System.nanoTime() < timeout) {
                w.applyPending();
                Thread.sleep(10);
            }
            assertNotNull(w.chunk(0, 0, 0), "streamed chunk must be installed");
            assertEquals("load:0,0,0", events.get(0));

            w.place(STONE, 64, 0, 0); // mark the chunk user-modified
            w.setStreamCenter(new Vec3(2 * 64 * 64, 0, 0));
            w.applyPending();
            w.unloadFar(64f);

            assertEquals("unload:0,0,0", events.get(events.size() - 1),
                    "unload event must follow the load event");
            assertFalse(chunkAlreadyRemoved.isEmpty());
            assertTrue(chunkAlreadyRemoved.get(0), "event listener sees the chunk already removed");
            assertNull(w.chunk(0, 0, 0));

            timeout = System.nanoTime() + 5_000_000_000L;
            while (saved.get() == null && System.nanoTime() < timeout) Thread.sleep(10);
            assertNotNull(saved.get(), "modified chunk must be saved after unload");
            assertEquals(0, saved.get().cx());
            assertTrue(saved.get().size() >= 2);
        } finally {
            w.shutdownMesher();
        }
    }

    @Test
    void blockTextureTableReusesLayersAndPixelCache() {
        Texture a = new Texture("m3c_reuse_a.png", new TextureOptions());
        Texture b = new Texture("m3c_reuse_b.png", new TextureOptions());
        ByteBuffer pixels = ByteBuffer.allocate(2 * 2 * 4);
        a.setPixels(2, 2, pixels);
        b.setPixels(2, 2, pixels.duplicate());

        BlockTextureTable table = BlockTextureTable.INSTANCE;
        int before = table.layerCount();
        int layerA = table.register(a);
        int layerB = table.register(b);
        assertTrue(layerA > 0 && layerB > 0);
        assertNotEquals(layerA, layerB);
        assertEquals(layerA, table.register(a), "same texture handle must reuse its layer");
        assertEquals(layerA, table.layer(a));
        assertEquals(layerB, table.layer(b));
        assertEquals(before + 2, table.layerCount());
        assertEquals(0, table.register(null), "null texture uses the white fallback layer");

        ByteBuffer cached = table.pixels(layerA, 4);
        assertNotNull(cached);
        assertSame(cached, table.pixels(layerA, 4), "pixel buffer is cached until inputs change");
        assertEquals(4 * 4 * 4, cached.capacity());
    }
}
