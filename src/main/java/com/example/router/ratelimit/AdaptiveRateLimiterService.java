package com.example.router.ratelimit;

import com.example.router.metrics.MetricTags;
import com.example.router.model.VendorType;
import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * AIMD-based adaptive rate limiter keyed per vendor.
 *
 * <p>A scheduled feedback loop runs every {@code feedbackIntervalMs} and adjusts
 * per-vendor token-bucket rates based on the vendor health signal from
 * {@link VendorHealthAggregator}:
 * <ul>
 *   <li>HEALTHY  (health &ge; healthyThreshold): additive increase.
 *   <li>STRESSED (stressedThreshold &le; health &lt; healthyThreshold): multiplicative decrease.
 *   <li>CRITICAL (health &lt; stressedThreshold): zero rate immediately.
 * </ul>
 *
 * <p>Circuit-breaker OPEN events bypass the control loop and zero the rate
 * immediately. HALF_OPEN allows only a small, CB-controlled probe rate with no
 * adaptive ramp-up. CB CLOSED events start the additive ramp from
 * {@code recoveryFloorRps}.
 *
 * <p>Active only when {@code router.adaptive-rate-limiter.enabled=true}.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "router.adaptive-rate-limiter.enabled", havingValue = "true")
@RequiredArgsConstructor
public class AdaptiveRateLimiterService implements RateLimiterService {

    public static final String METRIC_TOKEN_ALLOWED = "token_allowed_total";
    public static final String METRIC_TOKEN_DENIED  = "token_denied_total";
    public static final String METRIC_CURRENT_RATE  = "adaptive_rate_limit_current";
    public static final String METRIC_DECISION      = "adaptive_rate_limit_decision";

    static final int DECISION_RECOVERY_RESET = 4;
    static final int DECISION_CB_HALF_OPEN = 3;
    static final int DECISION_CLAMP_MAX    = 2;
    static final int DECISION_INCREASE     = 1;
    static final int DECISION_STABLE       = 0;
    static final int DECISION_DECREASE     = -1;
    static final int DECISION_ZERO         = -2;
    static final int DECISION_FLOOR        = -3;
    static final int DECISION_CB_OPEN      = -4;

    private final MeterRegistry meterRegistry;
    private final VendorHealthAggregator healthAggregator;
    private final CircuitBreakerRegistry circuitBreakerRegistry;
    private final AdaptiveRateLimiterProperties props;

    private final Map<VendorType, AtomicInteger> currentRates  = new EnumMap<>(VendorType.class);
    private final Map<VendorType, Bucket>        buckets       = new EnumMap<>(VendorType.class);
    private final Map<VendorType, Counter>       allowedCounters = new EnumMap<>(VendorType.class);
    private final Map<VendorType, Counter>       deniedCounters  = new EnumMap<>(VendorType.class);
    private final Map<VendorType, AtomicInteger> lastDecisions = new EnumMap<>(VendorType.class);

    private ScheduledExecutorService feedbackExecutor;

    @PostConstruct
    void init() {
        for (VendorType vendor : VendorType.values()) {
            int initialRate = props.recoveryFloorRps();
            AtomicInteger rate     = new AtomicInteger(initialRate);
            AtomicInteger decision = new AtomicInteger(DECISION_STABLE);
            currentRates.put(vendor, rate);
            lastDecisions.put(vendor, decision);
            buckets.put(vendor, buildBucket(initialRate));

            allowedCounters.put(vendor, Counter.builder(METRIC_TOKEN_ALLOWED)
                .tag(MetricTags.VENDOR, vendor.name())
                .register(meterRegistry));
            deniedCounters.put(vendor, Counter.builder(METRIC_TOKEN_DENIED)
                .tag(MetricTags.VENDOR, vendor.name())
                .register(meterRegistry));

            AtomicInteger rateRef = rate;
            AtomicInteger decRef  = decision;
            Gauge.builder(METRIC_CURRENT_RATE, rateRef, AtomicInteger::get)
                .tag(MetricTags.VENDOR, vendor.name())
                .description("Current adaptive rate limit (RPS)")
                .register(meterRegistry);
            Gauge.builder(RateLimiterService.METRIC_ADMISSION_LIMIT_CURRENT, rateRef, AtomicInteger::get)
                .tag(MetricTags.VENDOR, vendor.name())
                .description("Current admission-control ceiling (RPS)")
                .register(meterRegistry);
            Gauge.builder(METRIC_DECISION, decRef, AtomicInteger::get)
                .tag(MetricTags.VENDOR, vendor.name())
                .description("Last adaptive decision: 4=RECOVERY_RESET 3=CB_HALF_OPEN 2=CLAMP_MAX 1=INCREASE 0=STABLE -1=DECREASE -2=ZERO -3=FLOOR -4=CB_OPEN")
                .register(meterRegistry);

            // Register CB state transition listeners for immediate zero-on-open.
            circuitBreakerRegistry.circuitBreaker(vendor.resilienceKey())
                .getEventPublisher()
                .onStateTransition(event -> {
                    switch (event.getStateTransition()) {
                        case CLOSED_TO_OPEN, HALF_OPEN_TO_OPEN -> onCbOpen(vendor);
                        case OPEN_TO_HALF_OPEN -> onCbHalfOpen(vendor);
                        case HALF_OPEN_TO_CLOSED -> onCbClosed(vendor);
                        default -> { /* ignore */ }
                    }
                });
        }

        feedbackExecutor = Executors.newSingleThreadScheduledExecutor(
            r -> Thread.ofVirtual().name("adaptive-rl-feedback").unstarted(r));
        feedbackExecutor.scheduleAtFixedRate(
            this::runFeedbackLoop,
            props.feedbackIntervalMs(),
            props.feedbackIntervalMs(),
            TimeUnit.MILLISECONDS
        );
    }

    @PreDestroy
    void shutdown() {
        if (feedbackExecutor != null) {
            feedbackExecutor.shutdownNow();
        }
    }

    @Override
    public boolean tryConsume(VendorType vendor) {
        boolean allowed = buckets.get(vendor).tryConsume(1);
        if (allowed) {
            allowedCounters.get(vendor).increment();
        } else {
            deniedCounters.get(vendor).increment();
        }
        return allowed;
    }

    // --- AIMD feedback loop ---

    void runFeedbackLoop() {
        try {
            for (VendorType vendor : VendorType.values()) {
                CircuitBreaker circuitBreaker = circuitBreakerRegistry.circuitBreaker(vendor.resilienceKey());
                switch (circuitBreaker.getState()) {
                    case OPEN, FORCED_OPEN -> {
                        setRate(vendor, 0, DECISION_CB_OPEN);
                        continue;
                    }
                    case HALF_OPEN -> {
                        setRate(vendor, halfOpenProbeRate(circuitBreaker, vendor), DECISION_CB_HALF_OPEN);
                        continue;
                    }
                    default -> {
                        // CLOSED / DISABLED / METRICS_ONLY continue with health-based control.
                    }
                }

                double health = healthAggregator.getVendorHealth(vendor);

                if (health >= props.healthyThreshold()) {
                    int currentRate = currentRates.get(vendor).get();
                    int nextRate = clamp(vendor, currentRate + props.additiveIncrementRps());
                    setRate(vendor, nextRate, nextRate > currentRate ? DECISION_INCREASE : DECISION_CLAMP_MAX);
                } else if (health >= props.stressedThreshold()) {
                    int currentRate = currentRates.get(vendor).get();
                    int nextRate = clamp(vendor, (int) Math.floor(currentRate * props.decreaseFactor()));
                    setRate(vendor, nextRate, nextRate < currentRate ? DECISION_DECREASE : DECISION_FLOOR);
                } else {
                    setRate(vendor, 0, DECISION_ZERO);
                }
            }
        } catch (Exception ex) {
            log.error("Adaptive rate-limiter feedback loop error", ex);
        }
    }

    // --- CB event handlers ---

    private void onCbOpen(VendorType vendor) {
        log.info("CB OPEN for vendor={}: zeroing adaptive rate immediately", vendor);
        setRate(vendor, 0, DECISION_CB_OPEN);
    }

    private void onCbHalfOpen(VendorType vendor) {
        CircuitBreaker circuitBreaker = circuitBreakerRegistry.circuitBreaker(vendor.resilienceKey());
        int probeRate = halfOpenProbeRate(circuitBreaker, vendor);
        log.info("CB HALF_OPEN for vendor={}: allowing probe rate={} rps without ramp", vendor, probeRate);
        setRate(vendor, probeRate, DECISION_CB_HALF_OPEN);
    }

    private void onCbClosed(VendorType vendor) {
        int recoveryRate = clamp(vendor, props.recoveryFloorRps());
        if (currentRates.get(vendor).get() != recoveryRate) {
            log.info("CB CLOSED for vendor={}: resuming from recovery floor {} rps", vendor, props.recoveryFloorRps());
        }
        setRate(vendor, recoveryRate, DECISION_RECOVERY_RESET);
    }

    // --- Rate change and bucket rebuild ---

    private void setRate(VendorType vendor, int newRate, int decision) {
        int current = currentRates.get(vendor).get();
        lastDecisions.get(vendor).set(decision);
        if (current == newRate) return;
        currentRates.get(vendor).set(newRate);
        buckets.put(vendor, buildBucket(newRate));
        log.debug("Adaptive rate change vendor={} {} -> {} rps decision={}",
            vendor, current, newRate, decisionName(decision));
    }

    static Bucket buildBucket(int tokensPerSecond) {
        if (tokensPerSecond <= 0) {
            // Empty bucket that refills only after 24 hours — effectively zero rate.
            return Bucket.builder()
                .addLimit(Bandwidth.builder()
                    .capacity(1)
                    .refillIntervally(1, Duration.ofHours(24))
                    .initialTokens(0)
                    .build())
                .build();
        }
        return Bucket.builder()
            .addLimit(Bandwidth.builder()
                .capacity(tokensPerSecond)
                .refillGreedy(tokensPerSecond, Duration.ofSeconds(1))
                .initialTokens(tokensPerSecond)
                .build())
            .build();
    }

    // --- Helpers ---

    private int clamp(VendorType vendor, int rate) {
        return Math.max(props.minRps(), Math.min(maxRate(vendor), rate));
    }

    private int halfOpenProbeRate(CircuitBreaker circuitBreaker, VendorType vendor) {
        int permitted = Math.max(1, circuitBreaker.getCircuitBreakerConfig().getPermittedNumberOfCallsInHalfOpenState());
        return Math.min(maxRate(vendor), permitted);
    }

    private int maxRate(VendorType vendor) {
        return vendor == VendorType.V1 ? props.maxRpsV1() : props.maxRpsV2();
    }

    private static String decisionName(int d) {
        return switch (d) {
            case DECISION_RECOVERY_RESET -> "RECOVERY_RESET";
            case DECISION_CB_HALF_OPEN -> "CB_HALF_OPEN";
            case DECISION_CLAMP_MAX    -> "CLAMP_MAX";
            case DECISION_INCREASE     -> "INCREASE";
            case DECISION_STABLE       -> "STABLE";
            case DECISION_DECREASE     -> "DECREASE";
            case DECISION_ZERO         -> "ZERO";
            case DECISION_FLOOR        -> "FLOOR";
            case DECISION_CB_OPEN      -> "CB_OPEN";
            default                    -> "UNKNOWN";
        };
    }
}
