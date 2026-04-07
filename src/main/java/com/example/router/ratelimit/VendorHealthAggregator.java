package com.example.router.ratelimit;

import com.example.router.metrics.MetricTags;
import com.example.router.model.VendorType;
import com.example.router.service.downstream.DownstreamMetricsRegistry;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Computes a 0.0–1.0 health signal per vendor by reading the
 * {@link LatencyTracker} and {@link ErrorRateTracker} maintained by
 * {@link DownstreamMetricsRegistry}.
 *
 * <p>Health formula:
 * <pre>
 *   errorScore   = 1.0 - errorRate
 *   latencyScore = max(0, 1 - p95 / latencyThresholdMs)
 *   health       = 0.6 * errorScore + 0.4 * latencyScore
 * </pre>
 *
 * <p>Returns 1.0 (fully healthy) when no calls have been recorded yet,
 * so the adaptive limiter opens up rather than shuts down on cold start.
 *
 * <p>Registers an {@code adaptive_rate_limit_signal} Prometheus gauge per
 * vendor for Grafana visibility before the adaptive limiter is enabled.
 */
@Component
@RequiredArgsConstructor
public class VendorHealthAggregator {

    public static final String METRIC_HEALTH_SIGNAL = "adaptive_rate_limit_signal";

    private final MeterRegistry meterRegistry;
    private final DownstreamMetricsRegistry metricsRegistry;
    private final AdaptiveRateLimiterProperties props;

    @PostConstruct
    void init() {
        for (VendorType vendor : VendorType.values()) {
            VendorType v = vendor;
            Gauge.builder(METRIC_HEALTH_SIGNAL, this, agg -> agg.getVendorHealth(v))
                .tag(MetricTags.VENDOR, vendor.name())
                .description("Vendor health signal 0.0=degraded 1.0=healthy")
                .register(meterRegistry);
        }
    }

    /**
     * Combined health signal for a vendor. Range: 0.0 (fully degraded) – 1.0 (fully healthy).
     */
    public double getVendorHealth(VendorType vendor) {
        LatencyTracker latTracker = metricsRegistry.getLatencyTracker(vendor);
        ErrorRateTracker errTracker = metricsRegistry.getErrorTracker(vendor);

        if (!latTracker.hasData() && !errTracker.hasData()) {
            return 1.0;
        }

        double errorScore   = 1.0 - errTracker.errorRate();
        double latencyScore = Math.max(0.0,
            1.0 - (latTracker.p95() / props.latencyThresholdMs()));

        return 0.6 * errorScore + 0.4 * latencyScore;
    }
}
