package onestep.internal.gpu;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class UploadBudgetTests {
    @Test void perFrameBudgetAndAlignment() {
        UploadBudget b = new UploadBudget(1024);
        assertEquals(8, UploadBudget.aligned(5));
        assertEquals(0, b.reserve(300));
        assertTrue(b.fits(724));
        assertFalse(b.fits(725));
        assertEquals(300, b.reserve(724)); // reserve returns the offset before the write
        assertEquals(1024, b.used());
        assertEquals(0, b.remaining());
        assertFalse(b.fits(4));
        assertEquals(1024, b.peak());
        b.reset();
        assertEquals(0, b.used());
        assertEquals(1024, b.peak(), "reset keeps the peak until resetPeak()");
        b.resetPeak();
        assertEquals(0, b.peak());
    }

    @Test void queueIsFifoAndTracksBytes() {
        FrameBudgetQueue<Long> q = new FrameBudgetQueue<>(v -> v);
        q.add(3L); q.add(6L); q.add(10L);
        assertEquals(3, q.size());
        assertEquals(19, q.bytes());
        assertTrue(q.headFits(8));
        assertEquals(3L, q.poll());
        assertEquals(16, q.bytes());
        assertFalse(q.headFits(5), "6 bytes do not fit a 5-byte remainder");
        // StagingRing drains oversized items first, then uploads what fits.
        FrameBudgetQueue<Long> staging = new FrameBudgetQueue<>(v -> v);
        staging.add(10L); staging.add(6L); staging.add(2L);
        assertEquals(10L, staging.peek() > 8L ? staging.poll() : 0L);
        assertTrue(staging.headFits(8));
        assertEquals(6L, staging.poll());
        assertTrue(staging.headFits(2));
        assertEquals(2L, staging.poll());
        assertTrue(staging.isEmpty());
        assertEquals(0, staging.bytes());
    }
}
