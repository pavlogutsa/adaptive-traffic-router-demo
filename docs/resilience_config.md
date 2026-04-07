# Resilience Configuration

This document summarizes the current resilience settings in the router.

## Partitioning Model

All resilience instances are keyed by vendor only:

- `v1`
- `v2`

Traffic classes `A` and `B` are still visible at the endpoint and metrics layers, but they share the same per-vendor circuit breaker, bulkhead, and time limiter.

## Admission Control

The router has two admission-control implementations:

- `FixedRateLimiterService` -> active by default
- `AdaptiveRateLimiterService` -> active only when `router.adaptive-rate-limiter.enabled=true`

There is **no shadow mode** when adaptive limiting is disabled.

### Default fixed limits

| Vendor | RPS |
|--------|-----|
| V1     | 100 |
| V2     | 200 |

Implementation notes:

- one token bucket per vendor
- `refillGreedy`
- buckets pre-filled at startup

### Adaptive limiter settings

Adaptive limiting is optional and currently disabled by default.

Current tunables in `application.yml`:

| Setting | Value |
|---------|-------|
| `enabled` | `false` |
| `feedback-interval-ms` | `500` |
| `additive-increment-rps` | `2` |
| `decrease-factor` | `0.6` |
| `healthy-threshold` | `0.85` |
| `stressed-threshold` | `0.50` |
| `recovery-floor-rps` | `5` |
| `min-rps` | `5` |
| `max-rps-v1` | `500` |
| `max-rps-v2` | `500` |
| `latency-threshold-ms` | `200` |

Current adaptive control semantics:

- CB `OPEN` -> strict zero admission
- CB `HALF_OPEN` -> probe traffic only, no adaptive ramp
- CB `CLOSED` -> recovery starts from `recovery-floor-rps`, then normal AIMD resumes

## Configuration hierarchy

Resilience behavior is governed in this order:

1. Circuit breaker configuration
   - controls `OPEN`, `HALF_OPEN`, and `CLOSED`
   - determines the permitted half-open probe behavior
2. Rate-limiter configuration
   - fixed limiter sets static vendor ceilings when adaptive limiting is disabled
   - adaptive limiter sets min/max RPS, thresholds, and recovery-floor behavior when enabled
3. Timeout configuration
   - enforced through the Resilience4j `TimeLimiter`
   - timeout outcomes are classified as `VENDOR_TIMEOUT`

Circuit-breaker state always overrides adaptive rate-limiter behavior.

## Configuration pitfalls

- Setting `recovery-floor-rps` too high can put too much load on a vendor immediately after circuit-breaker recovery.
- Setting `min-rps` too high reduces the adaptive limiter's ability to shed load during degradation.
- The circuit breaker's permitted half-open calls directly determine probe traffic volume and should be tuned carefully.

## Bulkheads

Resilience4j `ThreadPoolBulkhead` instances:

| Instance | Threads | Queue |
|----------|---------|-------|
| `v1` | `30` | `0` |
| `v2` | `60` | `0` |

Queue `0` means fail-fast rejection when the pool is full.

Tomcat max threads: `200`

This is intentionally larger than total bulkhead thread count because each in-flight downstream call holds both:

1. one Tomcat request thread
2. one bulkhead worker thread

## Time Limits

Resilience4j `TimeLimiter` instances:

| Instance | Timeout |
|----------|---------|
| `v1` | `120ms` |
| `v2` | `120ms` |

Current runtime behavior:

- the TimeLimiter is the semantic timeout boundary for vendor calls
- Netty response timeout is configured slightly shorter as a cleanup/backstop mechanism

## Circuit Breakers

Resilience4j `CircuitBreaker` instances:

| Setting | Value |
|---------|-------|
| `slidingWindowSize` | `50` |
| `failureRateThreshold` | `50%` |
| `slowCallDurationThreshold` | `80ms` |
| `slowCallRateThreshold` | `50%` |
| `waitDurationInOpenState` | `10s` |
| `automaticTransitionFromOpenToHalfOpenEnabled` | `true` |
| `permittedNumberOfCallsInHalfOpenState` | `5` |

Recorded exceptions:

- `com.example.router.service.downstream.VendorHttpException`

## Downstream vendor endpoints

Configured under `router.downstream.vendors`:

### Docker / default profile

- V1 -> `http://vendor-emulator-v1:8080`
- V2 -> `http://vendor-emulator-v2:8080`

### Local profile

- V1 -> `http://localhost:8081`
- V2 -> `http://localhost:8082`

## Metrics most relevant to resilience

Router:

- `router_request_total{endpoint, outcome}`
- `endpoint_request_duration{endpoint}`
- `vendor_call_success_total{vendor}`
- `vendor_call_error_total{vendor}`
- `vendor_call_latency_ms{vendor}`
- `token_allowed_total{vendor}`
- `token_denied_total{vendor}`
- `bulkhead_rejected_total{vendor, group}`

Adaptive-specific when enabled:

- `adaptive_rate_limit_current{vendor}`
- `adaptive_rate_limit_decision{vendor}`

Always available:

- `adaptive_rate_limit_signal{vendor}`
