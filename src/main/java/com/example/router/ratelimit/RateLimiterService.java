package com.example.router.ratelimit;

import com.example.router.model.VendorType;

/**
 * Admission-control interface: decides whether a request for a given vendor
 * may proceed downstream.
 *
 * <p>Implementations must be thread-safe and fail fast — tryConsume() must
 * return in under 1 ms regardless of load so it never becomes a bottleneck
 * in the inbound request path.
 *
 * <p>Two implementations exist:
 * <ul>
 *   <li>{@link FixedRateLimiterService} — static token bucket, active by default.
 *   <li>{@link AdaptiveRateLimiterService} — AIMD control loop, active when
 *       {@code router.adaptive-rate-limiter.enabled=true}.
 * </ul>
 */
public interface RateLimiterService {
    String METRIC_ADMISSION_LIMIT_CURRENT = "admission_limit_current";

    /**
     * Attempt to consume one token for the given vendor.
     *
     * @return {@code true} if the request is admitted; {@code false} if it
     *         should be rejected with RATE_LIMITED.
     */
    boolean tryConsume(VendorType vendor);
}
