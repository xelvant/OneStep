package onestep.internal.gfx2d;

import onestep.assets.Texture;
import onestep.assets.TextureOptions;
import onestep.assets.TextureRegion;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

class SpritePassTests {
    @Test void flippedProjectionMapsWorldUpToTopOfScreen() {
        assertEquals(0f, SpritePass.screenY(-1f, 720f), 1e-5f);
        assertEquals(720f, SpritePass.screenY(1f, 720f), 1e-5f);
    }

    @Test void billboardUvMatchesCanonicalCanvasCornerOrder() {
        float[] uv = new float[8];
        SpritePass.writeUv(uv, 0.25f, 0.1f, 0.75f, 0.9f);
        assertArrayEquals(new float[]{0.25f, 0.1f, 0.75f, 0.1f,
                0.25f, 0.9f, 0.75f, 0.9f}, uv, 1e-6f);
    }

    @Test void spriteSamplerHonorsPixelArtTextureOptions() {
        TextureOptions opts = TextureOptions.pixelArt();
        Texture texture = new Texture("pixel-art.png", opts);
        long expected = Canvas2DBatcher.samplerKey(opts.filter, opts.wrap, opts.anisotropy, opts.mipmaps);

        // SpritePass resolves the source object the same way for Texture and TextureRegion.
        assertEquals(expected, CanvasQueue.samplerKey(texture));
        assertEquals(expected, CanvasQueue.samplerKey(new TextureRegion(texture)));
    }
}
