package com.example.router.model;

/**
 * Outcome of a route request, returned to the caller in RouteResponse for observability and client handling.
 */
public enum RoutingResult {
    /** Vendor returned data successfully */
    OK,

    /** Request to vendor timed out */
    VENDOR_TIMEOUT,

    /** Vendor returned 4xx/5xx or connection/network error */
    VENDOR_ERROR,

    /** Fail-fast: our rate limiter rejected the request */
    RATE_LIMITED,

    /** Circuit breaker is open, call was not permitted */
    CIRCUIT_BREAKER_OPEN,

    /** Bulkhead/thread pool full, queue overloaded */
    BULKHEAD_FULL,

    /** Resilience4j rate limiter rejected (if used in addition to adaptive limiter) */
    RATE_LIMITER_REJECTED
}
