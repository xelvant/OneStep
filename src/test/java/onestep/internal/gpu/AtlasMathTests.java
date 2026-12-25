package onestep.internal.gpu;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class AtlasMathTests {
    @Test void paddingExpandsSlotBy32TexelsOnEverySide() {
        AtlasMath.Rect r = AtlasMath.padded(100, 120, 64, 48);
        assertEquals(68, r.x());
        assertEquals(88, r.y());
        assertEquals(128, r.width());
        assertEquals(112, r.height());
        assertEquals(196, r.right());
        assertEquals(200, r.bottom());
    }

    @Test void pageFitChecksPaddedBounds() {
        assertTrue(AtlasMath.fitsPage(2000, 2000, 16, 16, 2048, 2048));
        assertFalse(AtlasMath.fitsPage(2017, 2000, 16, 16, 2048, 2048));
        assertEquals(256, AtlasMath.ATLAS_THRESHOLD);
    }

    @Test void fourMipLevelsFitInside32TexelBorder() {
        assertEquals(4, AtlasMath.bilinearFootprint(1));
        assertEquals(16, AtlasMath.bilinearFootprint(3));
        assertTrue(AtlasMath.bleedFree(AtlasMath.PADDING, AtlasMath.ATLAS_MIP_LEVELS));
        assertFalse(AtlasMath.bleedFree(8, AtlasMath.ATLAS_MIP_LEVELS));
    }

    @Test void safeUvNeverLeavesTheOriginalTexture() {
        float[] uv0 = AtlasMath.safeUv(0, 0, 64, 64, 2048, 2048, 0);
        assertTrue(uv0[0] > 0f, "half-texel inset at mip 0");
        assertEquals((64f - 0.5f) / 2048, uv0[2], 1e-6f);
        float[] uv3 = AtlasMath.safeUv(0, 0, 64, 64, 2048, 2048, 3);
        assertTrue(uv3[0] > uv0[0]);
        assertTrue(uv3[2] < uv0[2]);
        assertTrue(uv3[2] <= (64f - 4f) / 2048f + 1e-6f);
    }
}
