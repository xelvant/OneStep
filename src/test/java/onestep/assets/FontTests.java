package onestep.assets;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FontTests {
    @Test void metricsNoCrash() {
        Font f = new Font("missing.ttf", 16f);
        assertTrue(f.lineHeight() >= 0);
        assertTrue(f.measure("abc") >= 0);
        assertEquals(0f, f.kerning('a','b'), 1e-6f);
    }
}