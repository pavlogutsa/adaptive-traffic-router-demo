package com.example.router.service.downstream;

import com.example.router.metrics.MetricTags;
import com.example.router.model.ServiceType;
import com.example.router.model.VendorType;
import com.example.router.ratelimit.ErrorRateTracker;
import com.example.router.ratelimit.LatencyTracker;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.distribution.HistogramSnapshot;
import io.micrometer.core.instrument.distribution.ValueAtPercentile;
import java.time.Duration;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class DownstreamMetricsRegistry {

    public static final String METRIC_VENDOR_SUCCESS    = "vendor_call_success_total";
    public static final String METRIC_VENDOR_ERROR      = "vendor_call_error_total";
    public static final String METRIC_VENDOR_LATENCY    = "vendor_call_latency_ms";
    public static final String METRIC_BULKHEAD_REJECTED = "bulkhead_rejected_total";

    private final MeterRegistry meterRegistry;
    private final Map<VendorType, Counter>        successCounters = new EnumMap<>(VendorType.class);
    private final Map<VendorType, Counter>        errorCounters   = new EnumMap<>(VendorType.class);
    private final Map<VendorType, Timer>          latencyTimers   = new EnumMap<>(VendorType.class);
    private final Map<VendorType, Map<ServiceType, Counter>> bulkheadRejectedCounters = new EnumMap<>(VendorType.class);
    // Per-vendor sliding-window trackers for the adaptive feedback loop.
    private final Map<VendorType, LatencyTracker>   latencyTrackers = new EnumMap<>(VendorType.class);
    private final Map<VendorType, ErrorRateTracker> errorTrackers   = new EnumMap<>(VendorType.class);

    @PostConstruct
    void init() {
        for (VendorType vendor : VendorType.values()) {
            successCounters.put(vendor, Counter.builder(METRIC_VENDOR_SUCCESS)
                .tag(MetricTags.VENDOR, vendor.name())
                .register(meterRegistry));
            errorCounters.put(vendor, Counter.builder(METRIC_VENDOR_ERROR)
                .tag(MetricTags.VENDOR, vendor.name())
                .register(meterRegistry));
            latencyTimers.put(vendor, Timer.builder(METRIC_VENDOR_LATENCY)
                .tag(MetricTags.VENDOR, vendor.name())
                .publishPercentiles(0.5, 0.95, 0.99)
                .register(meterRegistry));
            Map<ServiceType, Counter> perTrafficClass = new EnumMap<>(ServiceType.class);
            for (ServiceType trafficClass : ServiceType.values()) {
                perTrafficClass.put(trafficClass, Counter.builder(METRIC_BULKHEAD_REJECTED)
                    .tag(MetricTags.VENDOR, vendor.name())
                    .tag(MetricTags.GROUP, trafficClass.name())
                    .register(meterRegistry));
            }
            bulkheadRejectedCounters.put(vendor, perTrafficClass);
            latencyTrackers.put(vendor, new LatencyTracker());
            errorTrackers.put(vendor, new ErrorRateTracker());
        }
    }

    public void recordSuccess(VendorType vendor, long latencyMs) {
        successCounters.get(vendor).increment();
        latencyTimers.get(vendor).record(Duration.ofMillis(latencyMs));
        latencyTrackers.get(vendor).record(latencyMs);
        errorTrackers.get(vendor).record(false);
    }

    public void recordError(VendorType vendor, long latencyMs) {
        errorCounters.get(vendor).increment();
        latencyTimers.get(vendor).record(Duration.ofMillis(latencyMs));
        latencyTrackers.get(vendor).record(latencyMs);
        errorTrackers.get(vendor).record(true);
    }

    public void recordBulkheadRejected(VendorType vendor, ServiceType trafficClass) {
        bulkheadRejectedCounters.get(vendor).get(trafficClass).increment();
    }

    public LatencyTracker getLatencyTracker(VendorType vendor) {
        return latencyTrackers.get(vendor);
    }

    public ErrorRateTracker getErrorTracker(VendorType vendor) {
        return errorTrackers.get(vendor);
    }

    public Snapshot snapshot(VendorType vendor) {
        Timer timer = latencyTimers.get(vendor);
        HistogramSnapshot snapshot = timer.takeSnapshot();
        double p95 = 0;
        for (ValueAtPercentile p : snapshot.percentileValues()) {
            if (p.percentile() >= 0.95) {
                p95 = p.value(TimeUnit.MILLISECONDS);
                break;
            }
        }
        return new Snapshot(
            (long) successCounters.get(vendor).count(),
            (long) errorCounters.get(vendor).count(),
            p95
        );
    }

    @lombok.Value
    public static class Snapshot {
        long successCount;
        long errorCount;
        double p95LatencyMs;
    }
}
