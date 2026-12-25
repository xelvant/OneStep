package onestep.assets;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class TextureSplitTests {
    private static Texture texture(int w, int h) {
        Texture t = new Texture("split-test", new TextureOptions());
        t.setPixels(w, h, ByteBuffer.allocate(w * h * 4));
        return t;
    }

    private static void assertRegion(TextureRegion r, float u0, float v0, float u1, float v1) {
        assertEquals(u0, r.u0, 1e-6f);
        assertEquals(v0, r.v0, 1e-6f);
        assertEquals(u1, r.u1, 1e-6f);
        assertEquals(v1, r.v1, 1e-6f);
    }

    @Test
    void splitIsRowMajorAndCoversTheWholeImage() {
        TextureRegion[] frames = texture(4, 4).split(2, 2);
        assertEquals(4, frames.length);
        assertRegion(frames[0], 0f, 0f, 0.5f, 0.5f);
        assertRegion(frames[1], 0.5f, 0f, 1f, 0.5f);
        assertRegion(frames[2], 0f, 0.5f, 0.5f, 1f);
        assertRegion(frames[3], 0.5f, 0.5f, 1f, 1f);
    }

    @Test
    void splitUsesNearEqualCellsWhenSizeIsNotDivisible() {
        TextureRegion[] frames = texture(5, 3).split(2, 2);
        assertRegion(frames[0], 0f, 0f, 2f / 5f, 1f / 3f);
        assertRegion(frames[1], 2f / 5f, 0f, 1f, 1f / 3f);
        assertRegion(frames[2], 0f, 1f / 3f, 2f / 5f, 1f);
        assertRegion(frames[3], 2f / 5f, 1f / 3f, 1f, 1f);
    }

    @Test
    void gridIsIndexedByRowThenColumn() {
        Texture t = texture(4, 2);
        TextureRegion[][] grid = t.splitGrid(2, 2);
        assertRegion(grid[0][1], 0.5f, 0f, 1f, 0.5f);
        assertRegion(grid[1][0], 0f, 0.5f, 0.5f, 1f);
    }

    @Test
    void splitTilesUsesFixedSizeAndDropsRemainder() {
        TextureRegion[] tiles = texture(5, 3).splitTiles(2, 2);
        assertEquals(2, tiles.length);
        assertRegion(tiles[0], 0f, 0f, 2f / 5f, 2f / 3f);
        assertRegion(tiles[1], 2f / 5f, 0f, 4f / 5f, 2f / 3f);
    }

    @Test
    void invalidArgumentsAreRejected() {
        Texture t = texture(4, 4);
        assertThrows(IllegalArgumentException.class, () -> t.split(0, 2));
        assertThrows(IllegalArgumentException.class, () -> t.split(5, 2));
        assertThrows(IllegalArgumentException.class, () -> t.splitTiles(0, 2));
        assertThrows(IllegalArgumentException.class, () -> t.splitTiles(5, 2));
    }
}
