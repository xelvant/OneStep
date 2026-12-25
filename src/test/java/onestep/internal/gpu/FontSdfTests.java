package onestep.internal.gpu;

import onestep.assets.Assets;
import onestep.assets.Font;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class FontSdfTests {
    private static final String SYSTEM_FONT = "C:/Windows/Fonts/verdana.ttf";

    @Test void sdfBakerProducesBrighterInterior() {
        int w = 16, h = 16;
        byte[] mask = new byte[w * h];
        for (int y = 4; y < 12; y++) for (int x = 4; x < 12; x++) mask[y * w + x] = (byte) 255;
        byte[] sdf = SdfBaker.bake(mask, w, h, 8f);
        assertEquals(w * h * 4, sdf.length);
        int center = sdf[(8 * w + 8) * 4] & 0xFF;
        int corner = sdf[0] & 0xFF;
        assertTrue(center > corner, "inside must be brighter than outside");
        assertTrue(center > 128 && corner < 128);
    }

    @Test void sdfFontUsesDifferentBakingThanBitmapFont() {
        Assumptions.assumeTrue(Files.exists(Path.of(SYSTEM_FONT)), "no system TTF on this machine");
        Font bitmap = Assets.font(SYSTEM_FONT, 24f);
        Font sdf = Font.sdf(SYSTEM_FONT, 24f);
        assertFalse(bitmap.isSdf());
        assertTrue(sdf.isSdf());
        assertTrue(bitmap.glyph('A').xadvance > 0f);
        assertTrue(sdf.glyph('A').xadvance > 0f);
        bitmap.close();
        sdf.close();
    }
}
