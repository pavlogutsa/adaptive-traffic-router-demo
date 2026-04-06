package com.example.router.service.downstream;

import com.example.router.metrics.MetricTags;
import com.example.router.model.ServiceType;
import com.example.router.model.VendorType;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.distribution.HistogramSnapshot;
import io.micrometer.core.instrument.distribution.ValueAtPercentile;
import java.time.Duration;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;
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
    private final Map<VendorType, Counter> successCounters = new EnumMap<>(VendorType.class);
    private final Map<VendorType, Counter> errorCounters = new EnumMap<>(VendorType.class);
    private final Map<VendorType, Timer> latencyTimers = new EnumMap<>(VendorType.class);
    private final Map<VendorType, LongAdder> successCounts = new EnumMap<>(VendorType.class);
    private final Map<VendorType, LongAdder> errorCounts = new EnumMap<>(VendorType.class);

    @PostConstruct
    void init() {
        for (VendorType vendor : VendorType.values()) {
            Counter success = Counter.builder(METRIC_VENDOR_SUCCESS)
                .tag(MetricTags.VENDOR, vendor.name())
                .register(meterRegistry);
            Counter error = Counter.builder(METRIC_VENDOR_ERROR)
                .tag(MetricTags.VENDOR, vendor.name())
                .register(meterRegistry);
            Timer timer = Timer.builder(METRIC_VENDOR_LATENCY)
                .tag(MetricTags.VENDOR, vendor.name())
                .publishPercentiles(0.5, 0.95, 0.99)
                .register(meterRegistry);
            successCounters.put(vendor, success);
            errorCounters.put(vendor, error);
            latencyTimers.put(vendor, timer);
            successCounts.put(vendor, new LongAdder());
            errorCounts.put(vendor, new LongAdder());
        }
    }

    public void recordSuccess(VendorType vendor, long latencyMs) {
        successCounters.get(vendor).increment();
        successCounts.get(vendor).increment();
        latencyTimers.get(vendor).record(Duration.ofMillis(latencyMs));
    }

    public void recordError(VendorType vendor, long latencyMs) {
        errorCounters.get(vendor).increment();
        errorCounts.get(vendor).increment();
        latencyTimers.get(vendor).record(Duration.ofMillis(latencyMs));
    }

    public void recordBulkheadRejected(VendorType vendor, ServiceType trafficClass) {
        Counter.builder(METRIC_BULKHEAD_REJECTED)
            .tag(MetricTags.VENDOR, vendor.name())
            .tag(MetricTags.GROUP, trafficClass.name())
            .register(meterRegistry)
            .increment();
    }

    public Snapshot snapshot(VendorType vendor) {
        Timer timer = latencyTimers.get(vendor);
        HistogramSnapshot snapshot = timer.takeSnapshot();
        double p95 = 0;
        ValueAtPercentile[] percentiles = snapshot.percentileValues();
        for (ValueAtPercentile percentile : percentiles) {
            if (percentile.percentile() >= 0.95) {
                p95 = percentile.value(TimeUnit.MILLISECONDS);
                break;
            }
        }
        return new Snapshot(
            successCounts.get(vendor).sum(),
            errorCounts.get(vendor).sum(),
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
