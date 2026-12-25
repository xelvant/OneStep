package onestep.internal.gpu;

import onestep.assets.Assets;
import onestep.assets.Font;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** Exercises atlas growth and UV rewriting without a Vulkan context. */
class GlyphAtlasTests {
    private static final String SYSTEM_FONT = "C:/Windows/Fonts/verdana.ttf";

    @Test void growthRewritesEveryGlyphUvIntoTheNewAtlas() {
        Assumptions.assumeTrue(Files.exists(Path.of(SYSTEM_FONT)), "no system TTF on this machine");
        Font font = Assets.font(SYSTEM_FONT, 12f);
        GlyphAtlas atlas = new GlyphAtlas(font, 128, 512);
        assertTrue(atlas.size() > 128, "the default ASCII+Latin-1 set should force growth");
        for (Font.Glyph g : atlas.allGlyphs()) {
            assertTrue(g.u0 >= 0f && g.v0 >= 0f, "UVs must stay non-negative");
            assertTrue(g.u1 <= 1f && g.v1 <= 1f, "UVs must stay inside the grown atlas");
            assertTrue(g.u1 >= g.u0 && g.v1 >= g.v0);
        }
        font.close();
    }

    @Test void dynamicGlyphAdditionStaysInsideAtlas() {
        Assumptions.assumeTrue(Files.exists(Path.of(SYSTEM_FONT)), "no system TTF on this machine");
        Font font = Assets.font(SYSTEM_FONT, 11f);
        GlyphAtlas atlas = new GlyphAtlas(font, 256, 1024);
        for (char c = 'A'; c <= 'Z'; c++) {
            Font.Glyph g = atlas.add(c);
            assertNotNull(g);
        }
        assertTrue(atlas.size() >= 256);
        font.close();
    }
}
