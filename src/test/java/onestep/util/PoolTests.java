package onestep.util;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PoolTests {
    @Test void acquireRelease() {
        Pool<StringBuilder> p = Pool.of(() -> new StringBuilder(), sb -> sb.setLength(0), 4);
        StringBuilder a = p.acquire();
        a.append("x");
        p.release(a);
        StringBuilder b = p.acquire();
        assertEquals(0, b.length());
    }
}