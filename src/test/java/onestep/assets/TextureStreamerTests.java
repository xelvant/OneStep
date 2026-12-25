package onestep.assets;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;

class TextureStreamerTests {
    @Test void downscaleAveragesWholeSourceBlocks() {
        ByteBuffer src = ByteBuffer.allocate(2 * 2 * 4);
        pixel(src, 0, 0, 0, 255);
        pixel(src, 100, 200, 50, 255);
        pixel(src, 200, 100, 150, 255);
        pixel(src, 44, 44, 44, 255);
        src.flip();

        ByteBuffer out = TextureStreamer.downscale(src, 2, 2, 1, 1);

        assertEquals(4, out.remaining());
        assertEquals(86, out.get(0) & 255);
        assertEquals(86, out.get(1) & 255);
        assertEquals(61, out.get(2) & 255);
        assertEquals(255, out.get(3) & 255);
    }

    @Test void upgradeRequiresReadyStateAndNearDistance() {
        Texture texture = new Texture("stream-test.png", new TextureOptions());
        texture.beginStream("stream-test.png", 1024, 2048, new CompletableFuture<>());
        texture.applyStreamed(1, 1, ByteBuffer.allocate(4), 8192, 8192);
        texture.finishStream(TextureStreamer.STATE_READY, null);

        assertTrue(texture.streaming());
        assertEquals(8192, texture.streamSourceWidth());
        assertEquals(2048, texture.streamTargetMax());
        assertTrue(texture.shouldStreamUpgrade(9.9f));
        assertFalse(texture.shouldStreamUpgrade(10f), "distance limit is exclusive");
        assertFalse(texture.shouldStreamUpgrade(20f));

        texture.streamDistance(20f);
        assertTrue(texture.shouldStreamUpgrade(19f));
    }

    @Test void sourceAtOrBelowTargetCompletesImmediately() {
        Texture texture = new Texture("small-test.png", new TextureOptions());
        texture.beginStream("small-test.png", 1024, 2048, new CompletableFuture<>());
        texture.applyStreamed(64, 64, ByteBuffer.allocate(64 * 64 * 4), 64, 64);
        texture.finishStream(TextureStreamer.STATE_COMPLETE, null);

        assertEquals(64, texture.streamTargetMax());
        assertFalse(texture.shouldStreamUpgrade(0f));
    }

    private static void pixel(ByteBuffer buffer, int r, int g, int b, int a) {
        buffer.put((byte) r).put((byte) g).put((byte) b).put((byte) a);
    }
}
