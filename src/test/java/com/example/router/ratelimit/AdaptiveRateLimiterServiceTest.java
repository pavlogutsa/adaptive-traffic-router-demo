package com.example.router.ratelimit;

import com.example.router.model.VendorType;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AdaptiveRateLimiterServiceTest {

    private SimpleMeterRegistry meterRegistry;
    private VendorHealthAggregator healthAggregator;
    private CircuitBreakerRegistry cbRegistry;
    private AdaptiveRateLimiterProperties props;
    private AdaptiveRateLimiterService service;

    @BeforeEach
    void setUp() {
        meterRegistry    = new SimpleMeterRegistry();
        healthAggregator = mock(VendorHealthAggregator.class);
        props            = new AdaptiveRateLimiterProperties(
            true,
            500,
            5,
            0.5,
            0.85,
            0.50,
            5,
            5,
            100,
            200,
            200
        );

        CircuitBreakerConfig cbConfig = CircuitBreakerConfig.custom()
            .slidingWindowSize(10)
            .failureRateThreshold(50)
            .build();
        cbRegistry = CircuitBreakerRegistry.of(cbConfig);
        for (VendorType v : VendorType.values()) {
            cbRegistry.circuitBreaker(v.resilienceKey());
        }

        service = new AdaptiveRateLimiterService(meterRegistry, healthAggregator, cbRegistry, props);
        service.init();
    }

    @Test
    void feedbackLoop_healthy_increasesRateAdditively() {
        when(healthAggregator.getVendorHealth(VendorType.V1)).thenReturn(0.95);
        when(healthAggregator.getVendorHealth(VendorType.V2)).thenReturn(0.95);

        int before = currentRate(VendorType.V1);
        service.runFeedbackLoop();
        assertThat(currentRate(VendorType.V1)).isEqualTo(before + props.additiveIncrementRps());
    }

    @Test
    void feedbackLoop_healthy_doesNotExceedMaxRps() {
        when(healthAggregator.getVendorHealth(VendorType.V1)).thenReturn(0.95);
        when(healthAggregator.getVendorHealth(VendorType.V2)).thenReturn(0.95);

        for (int i = 0; i < 50; i++) service.runFeedbackLoop();

        assertThat(currentRate(VendorType.V1)).isLessThanOrEqualTo(props.maxRpsV1());
        assertThat(currentRate(VendorType.V2)).isLessThanOrEqualTo(props.maxRpsV2());
    }

    @Test
    void feedbackLoop_stressed_decreasesRate() {
        when(healthAggregator.getVendorHealth(VendorType.V1)).thenReturn(0.95);
        when(healthAggregator.getVendorHealth(VendorType.V2)).thenReturn(0.95);
        for (int i = 0; i < 10; i++) service.runFeedbackLoop();

        int before = currentRate(VendorType.V1);

        when(healthAggregator.getVendorHealth(VendorType.V1)).thenReturn(0.65);
        service.runFeedbackLoop();

        assertThat(currentRate(VendorType.V1)).isLessThan(before);
    }

    @Test
    void feedbackLoop_stressed_neverDropsBelowMinRps() {
        when(healthAggregator.getVendorHealth(VendorType.V1)).thenReturn(0.65);
        when(healthAggregator.getVendorHealth(VendorType.V2)).thenReturn(0.65);

        for (int i = 0; i < 100; i++) service.runFeedbackLoop();

        assertThat(currentRate(VendorType.V1)).isGreaterThanOrEqualTo(props.minRps());
        assertThat(currentRate(VendorType.V2)).isGreaterThanOrEqualTo(props.minRps());
    }

    @Test
    void feedbackLoop_critical_zerosRate() {
        when(healthAggregator.getVendorHealth(VendorType.V1)).thenReturn(0.1);
        when(healthAggregator.getVendorHealth(VendorType.V2)).thenReturn(0.95);

        service.runFeedbackLoop();

        assertThat(currentRate(VendorType.V1)).isZero();
        assertThat(currentRate(VendorType.V2)).isGreaterThan(0);
    }

    @Test
    void feedbackLoop_critical_doesNotAffectOtherVendor() {
        when(healthAggregator.getVendorHealth(VendorType.V1)).thenReturn(0.1);
        when(healthAggregator.getVendorHealth(VendorType.V2)).thenReturn(0.95);

        int v2Before = currentRate(VendorType.V2);
        service.runFeedbackLoop();

        assertThat(currentRate(VendorType.V2)).isGreaterThanOrEqualTo(v2Before);
    }

    @Test
    void cbOpen_zerosRateImmediately() {
        when(healthAggregator.getVendorHealth(VendorType.V1)).thenReturn(0.95);
        when(healthAggregator.getVendorHealth(VendorType.V2)).thenReturn(0.95);
        for (int i = 0; i < 5; i++) service.runFeedbackLoop();
        assertThat(currentRate(VendorType.V1)).isGreaterThan(0);

        cbRegistry.circuitBreaker(VendorType.V1.resilienceKey()).transitionToOpenState();

        assertThat(currentRate(VendorType.V1)).isZero();
        assertThat(decision(VendorType.V1)).isEqualTo(AdaptiveRateLimiterService.DECISION_CB_OPEN);
    }

    @Test
    void cbOpen_doesNotAffectOtherVendor() {
        when(healthAggregator.getVendorHealth(VendorType.V1)).thenReturn(0.95);
        when(healthAggregator.getVendorHealth(VendorType.V2)).thenReturn(0.95);
        for (int i = 0; i < 5; i++) service.runFeedbackLoop();

        int v2Before = currentRate(VendorType.V2);
        cbRegistry.circuitBreaker(VendorType.V1.resilienceKey()).transitionToOpenState();

        assertThat(currentRate(VendorType.V2)).isEqualTo(v2Before);
    }

    @Test
    void cbClosed_reportsCircuitBreakerRecoveryDecision() {
        cbRegistry.circuitBreaker(VendorType.V1.resilienceKey()).transitionToOpenState();
        assertThat(currentRate(VendorType.V1)).isZero();

        cbRegistry.circuitBreaker(VendorType.V1.resilienceKey()).transitionToHalfOpenState();
        assertThat(currentRate(VendorType.V1)).isEqualTo(halfOpenProbeRate(VendorType.V1));
        cbRegistry.circuitBreaker(VendorType.V1.resilienceKey()).transitionToClosedState();

        assertThat(currentRate(VendorType.V1)).isGreaterThanOrEqualTo(props.recoveryFloorRps());
        assertThat(decision(VendorType.V1)).isEqualTo(AdaptiveRateLimiterService.DECISION_RECOVERY_RESET);
    }

    @Test
    void feedbackLoop_openCircuitBreaker_staysAtZeroEvenWhenHealthy() {
        when(healthAggregator.getVendorHealth(VendorType.V1)).thenReturn(0.95);
        when(healthAggregator.getVendorHealth(VendorType.V2)).thenReturn(0.95);

        cbRegistry.circuitBreaker(VendorType.V1.resilienceKey()).transitionToOpenState();
        service.runFeedbackLoop();

        assertThat(currentRate(VendorType.V1)).isZero();
        assertThat(decision(VendorType.V1)).isEqualTo(AdaptiveRateLimiterService.DECISION_CB_OPEN);
    }

    @Test
    void feedbackLoop_halfOpen_allowsOnlyProbeRateWithoutRamp() {
        when(healthAggregator.getVendorHealth(VendorType.V1)).thenReturn(0.95);
        when(healthAggregator.getVendorHealth(VendorType.V2)).thenReturn(0.95);

        cbRegistry.circuitBreaker(VendorType.V1.resilienceKey()).transitionToOpenState();
        cbRegistry.circuitBreaker(VendorType.V1.resilienceKey()).transitionToHalfOpenState();

        int halfOpenRate = currentRate(VendorType.V1);
        service.runFeedbackLoop();

        assertThat(halfOpenRate).isEqualTo(halfOpenProbeRate(VendorType.V1));
        assertThat(currentRate(VendorType.V1)).isEqualTo(halfOpenRate);
        assertThat(decision(VendorType.V1)).isEqualTo(AdaptiveRateLimiterService.DECISION_CB_HALF_OPEN);
    }

    @Test
    void feedbackLoop_halfOpen_doesNotAffectOtherVendor() {
        when(healthAggregator.getVendorHealth(VendorType.V1)).thenReturn(0.95);
        when(healthAggregator.getVendorHealth(VendorType.V2)).thenReturn(0.95);
        service.runFeedbackLoop();

        int v2Before = currentRate(VendorType.V2);
        cbRegistry.circuitBreaker(VendorType.V1.resilienceKey()).transitionToOpenState();
        cbRegistry.circuitBreaker(VendorType.V1.resilienceKey()).transitionToHalfOpenState();
        service.runFeedbackLoop();

        assertThat(currentRate(VendorType.V2)).isGreaterThan(v2Before);
    }

    @Test
    void feedbackLoop_closedCircuitBreaker_canResumeHealthyRamp() {
        when(healthAggregator.getVendorHealth(VendorType.V1)).thenReturn(0.95);
        when(healthAggregator.getVendorHealth(VendorType.V2)).thenReturn(0.95);

        cbRegistry.circuitBreaker(VendorType.V1.resilienceKey()).transitionToOpenState();
        cbRegistry.circuitBreaker(VendorType.V1.resilienceKey()).transitionToHalfOpenState();
        cbRegistry.circuitBreaker(VendorType.V1.resilienceKey()).transitionToClosedState();

        int afterClosed = currentRate(VendorType.V1);
        service.runFeedbackLoop();

        assertThat(afterClosed).isEqualTo(props.recoveryFloorRps());
        assertThat(currentRate(VendorType.V1)).isEqualTo(afterClosed + props.additiveIncrementRps());
    }

    @Test
    void feedbackLoop_healthyAtMax_reportsClampDecision() {
        when(healthAggregator.getVendorHealth(VendorType.V1)).thenReturn(0.95);
        when(healthAggregator.getVendorHealth(VendorType.V2)).thenReturn(0.95);

        for (int i = 0; i < 50; i++) service.runFeedbackLoop();

        assertThat(currentRate(VendorType.V1)).isEqualTo(props.maxRpsV1());
        assertThat(decision(VendorType.V1)).isEqualTo(AdaptiveRateLimiterService.DECISION_CLAMP_MAX);
    }

    @Test
    void feedbackLoop_stressedAtMin_reportsFloorDecision() {
        when(healthAggregator.getVendorHealth(VendorType.V1)).thenReturn(0.65);
        when(healthAggregator.getVendorHealth(VendorType.V2)).thenReturn(0.65);

        for (int i = 0; i < 20; i++) {
            service.runFeedbackLoop();
        }

        assertThat(currentRate(VendorType.V1)).isEqualTo(props.minRps());
        assertThat(decision(VendorType.V1)).isEqualTo(AdaptiveRateLimiterService.DECISION_FLOOR);
    }

    @Test
    void tryConsume_allowsWithinRate() {
        when(healthAggregator.getVendorHealth(VendorType.V1)).thenReturn(0.95);
        when(healthAggregator.getVendorHealth(VendorType.V2)).thenReturn(0.95);
        for (int i = 0; i < 5; i++) service.runFeedbackLoop();

        int rate = currentRate(VendorType.V1);
        assertThat(rate).isGreaterThan(0);

        for (int i = 0; i < rate; i++) {
            assertThat(service.tryConsume(VendorType.V1)).as("consume %d/%d", i + 1, rate).isTrue();
        }
    }

    @Test
    void tryConsume_deniesWhenRateIsZero() {
        when(healthAggregator.getVendorHealth(VendorType.V1)).thenReturn(0.1);
        when(healthAggregator.getVendorHealth(VendorType.V2)).thenReturn(0.1);
        service.runFeedbackLoop();

        assertThat(currentRate(VendorType.V1)).isZero();
        assertThat(service.tryConsume(VendorType.V1)).isFalse();
    }

    @Test
    void tryConsume_incrementsAllowedMetric() {
        when(healthAggregator.getVendorHealth(VendorType.V1)).thenReturn(0.95);
        when(healthAggregator.getVendorHealth(VendorType.V2)).thenReturn(0.95);
        for (int i = 0; i < 5; i++) service.runFeedbackLoop();

        service.tryConsume(VendorType.V1);
        service.tryConsume(VendorType.V1);

        var counter = meterRegistry.find(AdaptiveRateLimiterService.METRIC_TOKEN_ALLOWED)
            .tag("vendor", VendorType.V1.name()).counter();
        assertThat(counter).isNotNull();
        assertThat(counter.count()).isEqualTo(2.0);
    }

    @Test
    void tryConsume_incrementsDeniedMetric() {
        when(healthAggregator.getVendorHealth(VendorType.V1)).thenReturn(0.1);
        when(healthAggregator.getVendorHealth(VendorType.V2)).thenReturn(0.1);
        service.runFeedbackLoop();

        service.tryConsume(VendorType.V1);

        var counter = meterRegistry.find(AdaptiveRateLimiterService.METRIC_TOKEN_DENIED)
            .tag("vendor", VendorType.V1.name()).counter();
        assertThat(counter).isNotNull();
        assertThat(counter.count()).isEqualTo(1.0);
    }

    @Test
    void currentRateGauge_reflectsLiveRate() {
        when(healthAggregator.getVendorHealth(VendorType.V1)).thenReturn(0.95);
        when(healthAggregator.getVendorHealth(VendorType.V2)).thenReturn(0.95);
        service.runFeedbackLoop();

        Gauge gauge = meterRegistry.find(AdaptiveRateLimiterService.METRIC_CURRENT_RATE)
            .tag("vendor", VendorType.V1.name()).gauge();
        assertThat(gauge).isNotNull();
        assertThat(gauge.value()).isEqualTo(currentRate(VendorType.V1));
    }

    @Test
    void admissionLimitGauge_reflectsLiveAdaptiveRate() {
        when(healthAggregator.getVendorHealth(VendorType.V1)).thenReturn(0.95);
        when(healthAggregator.getVendorHealth(VendorType.V2)).thenReturn(0.95);
        service.runFeedbackLoop();

        Gauge gauge = meterRegistry.find(RateLimiterService.METRIC_ADMISSION_LIMIT_CURRENT)
            .tag("vendor", VendorType.V1.name()).gauge();
        assertThat(gauge).isNotNull();
        assertThat(gauge.value()).isEqualTo(currentRate(VendorType.V1));
    }

    // --- Helper ---

    private int currentRate(VendorType vendor) {
        Gauge gauge = meterRegistry.find(AdaptiveRateLimiterService.METRIC_CURRENT_RATE)
            .tag("vendor", vendor.name()).gauge();
        assertThat(gauge).as("current rate gauge for %s", vendor).isNotNull();
        return (int) gauge.value();
    }

    private int decision(VendorType vendor) {
        Gauge gauge = meterRegistry.find(AdaptiveRateLimiterService.METRIC_DECISION)
            .tag("vendor", vendor.name()).gauge();
        assertThat(gauge).as("decision gauge for %s", vendor).isNotNull();
        return (int) gauge.value();
    }

    private int halfOpenProbeRate(VendorType vendor) {
        return cbRegistry.circuitBreaker(vendor.resilienceKey())
            .getCircuitBreakerConfig()
            .getPermittedNumberOfCallsInHalfOpenState();
    }
}
