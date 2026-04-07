package com.example.router.ratelimit;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Tuning parameters for the AIMD adaptive rate limiter.
 * Bound from {@code router.adaptive-rate-limiter.*} in application.yml.
 */
@Validated
@ConfigurationProperties(prefix = "router.adaptive-rate-limiter")
public record AdaptiveRateLimiterProperties(
    /** If true, AdaptiveRateLimiterService enforces admission. If false, FixedRateLimiterService enforces. */
    @DefaultValue("false") boolean enabled,

    /** How often the AIMD control loop runs (ms). */
    @DefaultValue("500") @Min(1) int feedbackIntervalMs,

    /** RPS added to the current rate on each healthy tick (additive increase). */
    @DefaultValue("2") @Min(1) int additiveIncrementRps,

    /** Multiplicative decrease factor applied when vendor is stressed. */
    @DefaultValue("0.6") @DecimalMin(value = "0.0", inclusive = false) @DecimalMax(value = "1.0", inclusive = false) double decreaseFactor,

    /** Health signal above which rates increase. Range: 0.0–1.0. */
    @DefaultValue("0.85") @DecimalMin("0.0") @DecimalMax("1.0") double healthyThreshold,

    /** Health signal below which rates decrease. Range: 0.0–1.0. */
    @DefaultValue("0.50") @DecimalMin("0.0") @DecimalMax("1.0") double stressedThreshold,

    /** After CB closes, ramp up from this floor (RPS). */
    @DefaultValue("5") @Min(1) int recoveryFloorRps,

    /** Minimum rate per vendor (RPS). CB OPEN overrides this and zeros the rate. */
    @DefaultValue("5") @Min(1) int minRps,

    /** Maximum rate for V1 (RPS). Ceiling matches the maximum inbound load per endpoint (500 RPS). */
    @DefaultValue("500") @Min(1) int maxRpsV1,

    /** Maximum rate for V2 (RPS). Ceiling matches the maximum inbound load per endpoint (500 RPS). */
    @DefaultValue("500") @Min(1) int maxRpsV2,

    /** p95 latency at or above this contributes 0 to the latency health score (ms). */
    @DefaultValue("200") @Min(1) int latencyThresholdMs
) {
    @AssertTrue(message = "router.adaptive-rate-limiter.stressed-threshold must be less than healthy-threshold")
    public boolean isThresholdOrderingValid() {
        return stressedThreshold < healthyThreshold;
    }

    @AssertTrue(message = "router.adaptive-rate-limiter.max-rps-v1 must be greater than or equal to min-rps")
    public boolean isV1RangeValid() {
        return maxRpsV1 >= minRps;
    }

    @AssertTrue(message = "router.adaptive-rate-limiter.max-rps-v2 must be greater than or equal to min-rps")
    public boolean isV2RangeValid() {
        return maxRpsV2 >= minRps;
    }

    @AssertTrue(message = "router.adaptive-rate-limiter.recovery-floor-rps must be between min-rps and each vendor max")
    public boolean isRecoveryFloorValid() {
        return recoveryFloorRps >= minRps
            && recoveryFloorRps <= maxRpsV1
            && recoveryFloorRps <= maxRpsV2;
    }
}
