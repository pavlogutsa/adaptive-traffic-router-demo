package com.example.router.ratelimit;

import com.example.router.metrics.MetricTags;
import com.example.router.model.VendorType;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class FixedRateLimiterServiceTest {

    private static final int V1_RPS = 100;
    private static final int V2_RPS = 200;

    private FixedRateLimiterService rateLimiterService;
    private SimpleMeterRegistry meterRegistry;

    @BeforeEach
    void setUp() {
        meterRegistry = new SimpleMeterRegistry();

        RateLimiterProperties props = new RateLimiterProperties(
            Map.of(VendorType.V1, V1_RPS, VendorType.V2, V2_RPS)
        );

        rateLimiterService = new FixedRateLimiterService(meterRegistry, props);
        rateLimiterService.init();
    }

    @Test
    void tryConsume_allowsWithinLimit() {
        for (int i = 0; i < V1_RPS; i++) {
            assertThat(rateLimiterService.tryConsume(VendorType.V1))
                .as("Consume %d should be allowed", i + 1)
                .isTrue();
        }
    }

    @Test
    void tryConsume_deniesOverLimit() {
        for (int i = 0; i < V1_RPS; i++) {
            rateLimiterService.tryConsume(VendorType.V1);
        }
        assertThat(rateLimiterService.tryConsume(VendorType.V1)).isFalse();
    }

    @Test
    void tryConsume_perVendorIsolation() {
        // Exhaust V1
        for (int i = 0; i < V1_RPS; i++) {
            assertThat(rateLimiterService.tryConsume(VendorType.V1)).isTrue();
        }
        assertThat(rateLimiterService.tryConsume(VendorType.V1)).isFalse();

        // V2 is independent — exhausting V1 has no effect on V2
        for (int i = 0; i < V2_RPS; i++) {
            assertThat(rateLimiterService.tryConsume(VendorType.V2)).isTrue();
        }
        assertThat(rateLimiterService.tryConsume(VendorType.V2)).isFalse();
    }

    @Test
    void tryConsume_incrementsMetrics() {
        rateLimiterService.tryConsume(VendorType.V1);
        rateLimiterService.tryConsume(VendorType.V1);
        rateLimiterService.tryConsume(VendorType.V1);

        Counter allowed = meterRegistry.find(FixedRateLimiterService.METRIC_TOKEN_ALLOWED)
            .tag(MetricTags.VENDOR, VendorType.V1.name())
            .counter();
        assertThat(allowed).isNotNull();
        assertThat(allowed.count()).isEqualTo(3.0);

        // Exhaust and trigger a denial
        for (int i = 0; i < V1_RPS - 3; i++) {
            rateLimiterService.tryConsume(VendorType.V1);
        }
        rateLimiterService.tryConsume(VendorType.V1); // denied

        Counter denied = meterRegistry.find(FixedRateLimiterService.METRIC_TOKEN_DENIED)
            .tag(MetricTags.VENDOR, VendorType.V1.name())
            .counter();
        assertThat(denied).isNotNull();
        assertThat(denied.count()).isEqualTo(1.0);
    }

    @Test
    void tryConsume_startsFullAtColdStart() {
        for (int i = 0; i < V1_RPS; i++) {
            assertThat(rateLimiterService.tryConsume(VendorType.V1)).isTrue();
        }
        assertThat(rateLimiterService.tryConsume(VendorType.V1)).isFalse();
    }

    @Test
    void currentAdmissionLimitGauge_matchesConfiguredVendorLimit() {
        Gauge v1Gauge = meterRegistry.find(RateLimiterService.METRIC_ADMISSION_LIMIT_CURRENT)
            .tag(MetricTags.VENDOR, VendorType.V1.name())
            .gauge();
        Gauge v2Gauge = meterRegistry.find(RateLimiterService.METRIC_ADMISSION_LIMIT_CURRENT)
            .tag(MetricTags.VENDOR, VendorType.V2.name())
            .gauge();

        assertThat(v1Gauge).isNotNull();
        assertThat(v2Gauge).isNotNull();
        assertThat(v1Gauge.value()).isEqualTo(V1_RPS);
        assertThat(v2Gauge.value()).isEqualTo(V2_RPS);
    }

    @Test
    void tryConsume_refillsContinuously() throws InterruptedException {
        // refillGreedy drips tokens continuously. After drain + 120ms wait (at 100 rps =
        // 1 token per 10ms) at least 10 tokens should be available.
        var bucket = FixedRateLimiterService.buildBucket(10);
        for (int i = 0; i < 10; i++) bucket.tryConsume(1);
        assertThat(bucket.tryConsume(1)).isFalse();

        Thread.sleep(120);

        assertThat(bucket.tryConsume(1))
            .as("greedy refill should drip tokens continuously, not batch")
            .isTrue();
    }
}
