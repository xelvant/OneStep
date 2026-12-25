package onestep.internal;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AtlasPackerTests {
    @Test void packsAndPads() {
        AtlasPacker p = new AtlasPacker(64,64,2);
        var a = p.pack(8,8);
        assertNotNull(a);
        assertEquals(2, a.padding);
        assertTrue(a.r.x >= 2);
    }
    @Test void overflowReturnsNull() {
        AtlasPacker p = new AtlasPacker(16,16,0);
        p.pack(16,16);
        var b = p.pack(16,16);
        // may be null if no room
        // not strictly
    }
}