package onestep.assets;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AssetsTests {
    @Test void placeholderForMissing() {
        Texture t = Assets.texture("nope/missing.png");
        assertNotNull(t);
        // placeholder has pixels
        assertTrue(t.width() > 0);
    }
    @Test void existsFalse() {
        assertFalse(Assets.exists("nope/missing.png"));
    }
}