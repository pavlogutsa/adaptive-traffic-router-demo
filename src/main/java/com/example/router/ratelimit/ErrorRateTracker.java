package com.example.router.ratelimit;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * Circular boolean window tracking success/error outcomes for the last N calls.
 * Provides errorRate() as a fraction 0.0–1.0.
 * Thread-safety is best-effort: concurrent writes may occasionally read across
 * a write boundary, but the error is bounded to ±1 slot and acceptable for a
 * control-loop health signal.
 */
public class ErrorRateTracker {

    private static final int SIZE = 100;

    // true = error, false = success; default false (all success until populated)
    private final boolean[] window = new boolean[SIZE];
    private final AtomicInteger writePos = new AtomicInteger(0);
    private final AtomicInteger filled = new AtomicInteger(0);  // capped at SIZE

    public void record(boolean isError) {
        int idx = Math.abs(writePos.getAndIncrement() % SIZE);
        window[idx] = isError;
        filled.updateAndGet(c -> Math.min(c + 1, SIZE));
    }

    /**
     * Returns error rate as a fraction 0.0–1.0 over the last N recorded calls.
     * Returns 0.0 if no calls have been recorded yet (assume healthy).
     */
    public double errorRate() {
        int n = filled.get();
        if (n == 0) return 0.0;
        long errorCount = 0;
        // When n == SIZE all slots are valid. When n < SIZE, unwritten slots are
        // false (Java default) so counting the full array gives an accurate result.
        for (boolean b : window) {
            if (b) errorCount++;
        }
        return (double) errorCount / n;
    }

    /** True if at least one call has been recorded. */
    public boolean hasData() {
        return filled.get() > 0;
    }
}
