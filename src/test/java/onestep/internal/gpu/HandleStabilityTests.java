package onestep.internal.gpu;

import onestep.assets.Texture;
import onestep.assets.TextureOptions;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;

import static org.junit.jupiter.api.Assertions.*;

class HandleStabilityTests {
    @Test void textureHandleSurvivesPixelUpdatesAndNewBindings() {
        Texture t = new Texture("stable.png", new TextureOptions());
        int handle = t.handle();
        t.setPixels(16, 16, ByteBuffer.allocate(16 * 16 * 4));
        assertEquals(handle, t.handle());

        TextureBinding first = new TextureBinding(null, null, 64, 64, 16, 16,
                0.1f, 0.1f, 0.2f, 0.2f, 3);
        t.setBinding(first);
        assertSame(first, t.binding());
        assertEquals(handle, t.handle());

        // Hot reload keeps the same slot and image; only dimensions/UVs may change.
        TextureBinding reloaded = first.withSize(16, 16, 0.11f, 0.11f, 0.21f, 0.21f, 3);
        t.setBinding(reloaded);
        assertSame(first.page(), reloaded.page());
        assertSame(first.image(), reloaded.image());
        assertEquals(first.x(), reloaded.x());
        assertEquals(first.y(), reloaded.y());
        assertEquals(handle, t.handle());
        assertEquals(0.11f, t.binding().u0(), 1e-6f);
    }

    @Test void pixelsAreCopiedSoDecoderMemoryCanBeFreed() {
        ByteBuffer source = ByteBuffer.allocate(8);
        for (int i = 0; i < 8; i++) source.put((byte) i);
        source.flip();
        Texture t = new Texture("copy.png", new TextureOptions());
        t.setPixels(2, 1, source);
        source.put(0, (byte) 99);
        assertEquals(7, t.pixels().get(7));
    }
}
