package com.example.router.ratelimit;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Circular buffer tracking the last N call latencies (in ms).
 * Provides p95 and mean without requiring full-precision atomicity —
 * this is a best-effort monitoring input, not an accounting ledger.
 * At most one slot per record() call may contain a stale value during
 * concurrent writes, which is acceptable for a control-loop signal.
 */
public class LatencyTracker {

    private static final int SIZE = 100;

    private final long[] buffer = new long[SIZE];
    private final AtomicInteger writePos = new AtomicInteger(0);
    private final AtomicInteger count = new AtomicInteger(0);

    public void record(long latencyMs) {
        int idx = Math.abs(writePos.getAndIncrement() % SIZE);
        buffer[idx] = latencyMs;
        // Cap at SIZE so filled() reflects the actual window size.
        count.updateAndGet(c -> Math.min(c + 1, SIZE * 2));
    }

    public double p95() {
        int n = windowSize();
        if (n == 0) return 0.0;
        long[] snapshot = Arrays.copyOf(buffer, n);
        Arrays.sort(snapshot);
        int idx = (int) Math.ceil(n * 0.95) - 1;
        return snapshot[Math.max(0, idx)];
    }

    public double mean() {
        int n = windowSize();
        if (n == 0) return 0.0;
        long sum = 0;
        for (int i = 0; i < n; i++) {
            sum += buffer[i];
        }
        return (double) sum / n;
    }

    /** True if at least one call has been recorded. */
    public boolean hasData() {
        return count.get() > 0;
    }

    private int windowSize() {
        return Math.min(count.get(), SIZE);
    }
}
