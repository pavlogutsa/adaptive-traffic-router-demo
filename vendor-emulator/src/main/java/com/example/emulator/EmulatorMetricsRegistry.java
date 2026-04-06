package com.example.emulator;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

/**
 * Micrometer instrumentation for the vendor emulator.
 *
 * <p>All metrics are tagged with {@code vendor=<VENDOR_NAME>} so Prometheus can
 * distinguish V1 from V2 when both are scraped into the same data source.
 *
 * <p>Counters (use {@code rate(...[1m])} for per-second values):
 * <ul>
 *   <li>{@code emulator_request_total} — every inbound POST received</li>
 *   <li>{@code emulator_error_injected_total} — requests where the error rate fired</li>
 * </ul>
 *
 * <p>Gauges (instantaneous, polled on each Prometheus scrape):
 * <ul>
 *   <li>{@code emulator_configured_latency_ms} — current latencyMs setting</li>
 *   <li>{@code emulator_configured_error_rate} — current errorRate (0.0–1.0)</li>
 * </ul>
 */
@Component
public class EmulatorMetricsRegistry {

    private final Counter requestCounter;
    private final Counter errorInjectedCounter;

    public EmulatorMetricsRegistry(MeterRegistry registry, EmulatorState state, EmulatorProperties properties) {
        String vendor = properties.vendorName();

        requestCounter = Counter.builder("emulator_request_total")
                .tag("vendor", vendor)
                .description("Total requests received by the vendor emulator")
                .register(registry);

        errorInjectedCounter = Counter.builder("emulator_error_injected_total")
                .tag("vendor", vendor)
                .description("Total requests for which an error was injected by the emulator")
                .register(registry);

        Gauge.builder("emulator_configured_latency_ms", state, s -> s.get().latencyMs())
                .tag("vendor", vendor)
                .description("Currently configured artificial latency in ms")
                .register(registry);

        Gauge.builder("emulator_configured_error_rate", state, s -> s.get().errorRate())
                .tag("vendor", vendor)
                .description("Currently configured error injection rate (0.0–1.0)")
                .register(registry);
    }

    public void recordRequest() {
        requestCounter.increment();
    }

    public void recordInjectedError() {
        errorInjectedCounter.increment();
    }
}
