package com.example.router.ratelimit;

import com.example.router.metrics.MetricTags;
import com.example.router.model.ServiceType;
import com.example.router.model.VendorType;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.Refill;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class FixedRateLimiterServiceTest {

    // RPS fixture values — must match the values set on rateLimiterProperties in setUp()
    private static final int V1_A_RPS = 80;
    private static final int V2_A_RPS = 160;
    private static final int V1_B_RPS = 20;
    private static final int V2_B_RPS = 40;

    private FixedRateLimiterService rateLimiterService;
    private SimpleMeterRegistry meterRegistry;

    @BeforeEach
    void setUp() {
        meterRegistry = new SimpleMeterRegistry();

        RateLimiterProperties props = new RateLimiterProperties();
        props.setRps(Map.of(
            VendorType.V1, Map.of(ServiceType.A, V1_A_RPS, ServiceType.B, V1_B_RPS),
            VendorType.V2, Map.of(ServiceType.A, V2_A_RPS, ServiceType.B, V2_B_RPS)
        ));

        rateLimiterService = new FixedRateLimiterService(meterRegistry, props);
        rateLimiterService.init();
    }

    @Test
    void tryConsume_allowsWithinLimit() {
        for (int i = 0; i < V1_A_RPS; i++) {
            assertThat(rateLimiterService.tryConsume(VendorType.V1, ServiceType.A))
                .as("Consume %d should be allowed", i + 1)
                .isTrue();
        }
    }

    @Test
    void tryConsume_deniesOverLimit() {
        for (int i = 0; i < V1_A_RPS; i++) {
            rateLimiterService.tryConsume(VendorType.V1, ServiceType.A);
        }
        assertThat(rateLimiterService.tryConsume(VendorType.V1, ServiceType.A)).isFalse();
    }

    @Test
    void tryConsume_perVendorTrafficClass() {
        // V1-A
        for (int i = 0; i < V1_A_RPS; i++) {
            assertThat(rateLimiterService.tryConsume(VendorType.V1, ServiceType.A)).isTrue();
        }
        assertThat(rateLimiterService.tryConsume(VendorType.V1, ServiceType.A)).isFalse();

        // V2-A
        for (int i = 0; i < V2_A_RPS; i++) {
            assertThat(rateLimiterService.tryConsume(VendorType.V2, ServiceType.A)).isTrue();
        }
        assertThat(rateLimiterService.tryConsume(VendorType.V2, ServiceType.A)).isFalse();

        // V1-B
        for (int i = 0; i < V1_B_RPS; i++) {
            assertThat(rateLimiterService.tryConsume(VendorType.V1, ServiceType.B)).isTrue();
        }
        assertThat(rateLimiterService.tryConsume(VendorType.V1, ServiceType.B)).isFalse();

        // V2-B
        for (int i = 0; i < V2_B_RPS; i++) {
            assertThat(rateLimiterService.tryConsume(VendorType.V2, ServiceType.B)).isTrue();
        }
        assertThat(rateLimiterService.tryConsume(VendorType.V2, ServiceType.B)).isFalse();
    }

    @Test
    void tryConsume_incrementsMetrics() {
        rateLimiterService.tryConsume(VendorType.V1, ServiceType.A);
        rateLimiterService.tryConsume(VendorType.V1, ServiceType.A);
        rateLimiterService.tryConsume(VendorType.V1, ServiceType.A);

        Counter allowed = meterRegistry.find(FixedRateLimiterService.METRIC_TOKEN_ALLOWED)
            .tag(MetricTags.VENDOR, VendorType.V1.name())
            .tag(MetricTags.TRAFFIC_CLASS, ServiceType.A.name())
            .counter();
        assertThat(allowed).isNotNull();
        assertThat(allowed.count()).isEqualTo(3.0);

        // Exhaust limit and trigger denial
        for (int i = 0; i < V1_A_RPS - 3; i++) {
            rateLimiterService.tryConsume(VendorType.V1, ServiceType.A);
        }
        rateLimiterService.tryConsume(VendorType.V1, ServiceType.A); // denied

        Counter denied = meterRegistry.find(FixedRateLimiterService.METRIC_TOKEN_DENIED)
            .tag(MetricTags.VENDOR, VendorType.V1.name())
            .tag(MetricTags.TRAFFIC_CLASS, ServiceType.A.name())
            .counter();
        assertThat(denied).isNotNull();
        assertThat(denied.count()).isEqualTo(1.0);
    }

    @Test
    void tryConsume_aClassStartsFullAtColdStart() {
        assertThat(rateLimiterService.tryConsume(VendorType.V1, ServiceType.A)).isTrue();
        for (int i = 0; i < V1_A_RPS - 1; i++) {
            assertThat(rateLimiterService.tryConsume(VendorType.V1, ServiceType.A)).isTrue();
        }
        assertThat(rateLimiterService.tryConsume(VendorType.V1, ServiceType.A)).isFalse();
    }

    @Test
    void tryConsume_aClassRefillsContinuouslyNotInBatch() throws InterruptedException {
        // A uses refillGreedy (continuous drip). After draining and waiting a fraction of the
        // refill period, some tokens must already be available — the bucket does not wait for
        // the full second to pass before releasing tokens.
        Bucket aClass = FixedRateLimiterService.buildBucket(10, ServiceType.A);
        for (int i = 0; i < 10; i++) {
            aClass.tryConsume(1);
        }
        assertThat(aClass.tryConsume(1)).isFalse();

        // Wait 120ms — greedy refill at 10 rps drips 1 token per 100ms, so at least 1 token
        // should be available after 120ms.
        Thread.sleep(120);

        assertThat(aClass.tryConsume(1))
            .as("A-class greedy refill should make tokens available continuously, not only after a full second")
            .isTrue();
    }

    @Test
    void tryConsume_bClassRefillsInBatchNotContinuously() throws InterruptedException {
        // B uses refillIntervally (batch). After draining and waiting a fraction of the refill
        // period, no tokens should be available yet — the full second must elapse before the
        // batch is added.
        Bucket bClass = FixedRateLimiterService.buildBucket(10, ServiceType.B);
        for (int i = 0; i < 10; i++) {
            bClass.tryConsume(1);
        }
        assertThat(bClass.tryConsume(1)).isFalse();

        // Wait 120ms — intervally refill at 10 rps does not release any tokens until the full
        // 1-second period elapses, so the bucket must still be empty.
        Thread.sleep(120);

        assertThat(bClass.tryConsume(1))
            .as("B-class intervally refill should not release tokens mid-period")
            .isFalse();
    }

    @Test
    void tryConsume_bClassAllowsBurstAfterRefill() throws InterruptedException {
        for (int i = 0; i < V1_B_RPS; i++) {
            rateLimiterService.tryConsume(VendorType.V1, ServiceType.B);
        }
        assertThat(rateLimiterService.tryConsume(VendorType.V1, ServiceType.B)).isFalse();

        Thread.sleep(1100);

        for (int i = 0; i < V1_B_RPS; i++) {
            assertThat(rateLimiterService.tryConsume(VendorType.V1, ServiceType.B))
                .as("burst %d after refill window", i + 1)
                .isTrue();
        }
        assertThat(rateLimiterService.tryConsume(VendorType.V1, ServiceType.B)).isFalse();
    }
}
