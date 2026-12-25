package onestep.core;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FixedAccumulatorTests {
    @Test void steps() {
        FixedAccumulator acc = new FixedAccumulator(60, 5);
        acc.add(0.05f);
        int[] count = {0};
        int steps = acc.consume(dt -> count[0]++);
        assertEquals(3, steps); // 0.05/ (1/60)=3
        assertTrue(acc.alpha() >= 0);
    }
    @Test void spiralGuard() {
        FixedAccumulator acc = new FixedAccumulator(60, 5);
        acc.add(10f);
        int steps = acc.consume(dt -> {});
        assertTrue(steps <= 5);
    }
}