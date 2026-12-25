package onestep.internal.gpu;

import onestep.assets.Assets;
import onestep.assets.Font;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** Verdana has a legacy kern table, which is what stb_truetype reads. */
class FontMetricsTests {
    private static final String SYSTEM_FONT = "C:/Windows/Fonts/verdana.ttf";

    @Test void realMetricsKerningAndGlyphQuads() {
        Assumptions.assumeTrue(Files.exists(Path.of(SYSTEM_FONT)), "no system TTF on this machine");
        Font font = Assets.font(SYSTEM_FONT, 32f);
        assertTrue(font.valid());
        assertTrue(font.measure("Hello, Vulkan") > 0f);
        assertTrue(font.lineHeight() > font.size * 0.5f);
        assertTrue(font.ascent() > 0f && font.descent() < 0f);
        assertTrue(font.kerning('A', 'V') < 0f, "AV should have negative kerning in Verdana");

        Font.Glyph a = font.glyph('A');
        assertNotNull(a);
        assertTrue(a.xadvance > 0f);
        assertTrue(a.x1 > a.x0 && a.y1 > a.y0);
        assertTrue(a.u1 > a.u0 && a.v1 > a.v0);

        font.charset("→✓");
        assertNotNull(font.glyph('✓'));
        assertTrue(font.measure("AV") < font.measure("A") + font.measure("V"),
                "kerning must reduce the measured width");
        font.close();
    }
}
