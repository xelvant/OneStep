package onestep.util;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SchedulerTests {
    @Test void afterAndEvery() {
        Scheduler.clear();
        int[] c = {0};
        Scheduler.after(0.1f, () -> c[0]++);
        Scheduler.update(0.2f);
        assertEquals(1, c[0]);
        int[] e = {0};
        Scheduler.every(0.1f, () -> e[0]++);
        Scheduler.update(0.25f);
        assertTrue(e[0] >= 2);
        Scheduler.clear();
    }
}