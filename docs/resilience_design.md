# Adaptive Traffic Router - Resilience Design v2

## 0. Scope

This document describes the resilience design that the repository currently implements.

## Status

This document reflects the implemented resilience model in the current repository state. It is intended as a description of the active design, not as a migration plan or speculative proposal.

This document is the authoritative reference for resilience behavior in this repository. Implementation and supporting documentation should remain aligned with this model.

It covers:

- the router request path
- the vendor-scoped resilience model
- the separate vendor-emulator module used for failure injection
- the blocking execution model and its capacity implications
- the optional adaptive rate limiter that can replace the fixed limiter

## 1. System overview

The router exposes two endpoints:

- `POST /api/route/a`
- `POST /api/route/b`

Each request selects a downstream vendor in the request body:

- `V1`
- `V2`

The router does not fail over between vendors. It routes to the selected vendor, applies resilience controls, and returns a domain outcome.

Current routing outcomes:

- `OK`
- `RATE_LIMITED`
- `VENDOR_TIMEOUT`
- `VENDOR_ERROR`
- `CIRCUIT_BREAKER_OPEN`
- `BULKHEAD_FULL`

Routing outcomes are currently returned with HTTP `200`.

## 2. Runtime topology

### 2.1 Router

The main module runs the routing service.

### 2.2 Vendor emulator

The `vendor-emulator` module is a separate Spring Boot application. In Docker there are two emulator containers:

- `vendor-emulator-v1`
- `vendor-emulator-v2`

Each emulator represents one downstream vendor instance.

### 2.3 Observability

Prometheus scrapes:

- the router
- vendor emulator V1
- vendor emulator V2

Grafana visualizes both router-side and emulator-side signals.

## 3. Request path

```text
RouterController
  -> DownstreamService
    -> RateLimiterService
    -> DownstreamClientRouter
      -> Vendor1Client / Vendor2Client
        -> DownstreamClientSupport.execute(...)
          -> CircuitBreaker
          -> TimeLimiter
          -> ThreadPoolBulkhead
          -> WebClient
```

Responsibilities:

- `RouterController` keeps the HTTP layer thin
- `DownstreamService` owns orchestration and outcome recording
- `RateLimiterService` performs fail-fast admission control
- `DownstreamClientRouter` dispatches by vendor
- `Vendor1Client` / `Vendor2Client` build vendor-specific payloads
- `DownstreamClientSupport` owns the shared downstream execution and exception-to-outcome mapping

## 4. Resilience partitioning

The canonical partitioning in this repo is **vendor only**.

Resilience keys:

- `v1`
- `v2`

These keys are reused consistently across:

- circuit breakers
- bulkheads
- time limiters
- vendor client lookup
- downstream configuration

Traffic classes `A` and `B` are still relevant at the API and metrics layers, but they do not have separate resilience instances.

## 5. Protection layers

### 5.1 Admission control

The first protection layer is admission control.

Two implementations exist:

- `FixedRateLimiterService`
- `AdaptiveRateLimiterService`

Both implement `RateLimiterService`.

#### Default behavior

By default, the fixed limiter is active:

- `V1 = 100 RPS`
- `V2 = 200 RPS`

It uses in-memory Bucket4j token buckets with greedy refill and emits allow/deny metrics.

#### Optional adaptive behavior

Adaptive limiting is available behind `router.adaptive-rate-limiter.enabled=true`.

It uses:

- `LatencyTracker`
- `ErrorRateTracker`
- `VendorHealthAggregator`
- circuit-breaker state

to drive an AIMD control loop per vendor.

Important current semantics:

- CB `OPEN` is a strict zero-admission override
- CB `HALF_OPEN` allows only limited probe traffic; adaptive logic does not ramp there
- recovery starts after transition back to `CLOSED`

### 5.2 Bulkheads

The router uses Resilience4j `ThreadPoolBulkhead` instances keyed by vendor:

- `v1 = 30 threads, queue 0`
- `v2 = 60 threads, queue 0`

Queue `0` is deliberate fail-fast behavior. It avoids spending part of the latency budget waiting in a local queue.

### 5.3 Circuit breakers

The router uses one Resilience4j `CircuitBreaker` per vendor.

Configured values:

- sliding window size: `50`
- failure rate threshold: `50%`
- slow call duration threshold: `80ms`
- slow call rate threshold: `50%`
- wait duration in open state: `10s`
- automatic transition to half-open: `true`
- permitted half-open calls: `5`

The circuit breaker is the hard fail-fast backstop when a vendor becomes unhealthy.

### 5.4 Time limiters

The router uses one Resilience4j `TimeLimiter` per vendor:

- `v1 = 120ms`
- `v2 = 120ms`

Vendor calls that exceed that deadline are classified as `VENDOR_TIMEOUT`.

Netty response timeout is kept slightly shorter than the TimeLimiter to act as a lower-level cleanup safeguard.

## 6. Execution model

The downstream HTTP client is asynchronous, but the request path is effectively blocking end-to-end.

Each admitted downstream call holds:

1. one Tomcat request thread
2. one bulkhead worker thread

That makes the effective concurrency ceiling approximately:

```text
min(tomcat_threads, total_bulkhead_threads_in_use)
```

With the default values:

- Tomcat max threads: `200`
- total bulkhead threads: `90`

This is why bulkhead saturation and Tomcat saturation must be interpreted together during testing.

## 7. External vendor emulators

The emulators are separate applications, not embedded endpoints inside the router.

Each emulator exposes:

- vendor API: `POST /`
- read config: `GET /control/config`
- update config: `POST /control/config`
- reset config: `POST /control/reset`

Each emulator keeps live state in memory and applies it to every request.

Config fields:

- `latencyMs`
- `errorRate`
- `errorStatusCode`
- `payloadValid`

Behavior:

- `latencyMs` sleeps before responding
- `errorRate` randomly injects HTTP errors
- `errorStatusCode` controls the returned HTTP error code
- `payloadValid=false` returns HTTP `200` with `valid=false` in the body

This lets Gatling and manual testing drive vendor degradation without changing router code.

## 8. Startup and readiness

`VendorConnectivityHealthIndicator` probes each emulator's `/actuator/health` endpoint at application startup.

Purpose:

- verify downstream reachability before the router is marked ready
- warm connections early
- keep Docker Compose readiness aligned with actual downstream availability

If a vendor probe fails, the router remains in a refusing-traffic readiness state.

## 9. Load scenarios

The load scenarios are designed to show how the router reacts to healthy, overloaded, slow, and erroring vendors.

Representative behaviors:

- overload -> `RATE_LIMITED`
- vendor latency beyond deadline -> `VENDOR_TIMEOUT`, then possibly `CIRCUIT_BREAKER_OPEN`
- vendor HTTP failures -> `VENDOR_ERROR`, then possibly `CIRCUIT_BREAKER_OPEN`
- local pool exhaustion -> `BULKHEAD_FULL`
- V1 degradation does not affect V2 protections, and vice versa

## 9.1 Failure handling model

| Failure type | Detection mechanism | System response |
|--------------|---------------------|-----------------|
| Timeout | `TimeLimiter` | `VENDOR_TIMEOUT` |
| High error rate | circuit-breaker failure metrics | breaker may transition to `OPEN` |
| Latency spike | health signal and slow-call metrics | adaptive reduction when enabled; breaker may eventually open |
| Recovery | successful half-open probes and healthy closed-state traffic | breaker returns to `CLOSED`, then adaptive recovery can resume |

## 10. Configuration reference

This section is the current runtime configuration summary for the implemented system.

### Fixed limits

- `V1 = 100 RPS`
- `V2 = 200 RPS`

### Bulkheads

- `v1 = 30 threads, queue 0`
- `v2 = 60 threads, queue 0`

### Time limiters

- `v1 = 120ms`
- `v2 = 120ms`

### Circuit breakers

- `slidingWindowSize = 50`
- `failureRateThreshold = 50%`
- `slowCallDurationThreshold = 80ms`
- `slowCallRateThreshold = 50%`
- `waitDurationInOpenState = 10s`
- `automaticTransitionFromOpenToHalfOpenEnabled = true`
- `permittedNumberOfCallsInHalfOpenState = 5`

### Adaptive limiter parameters

- `feedback-interval-ms = 500`
- `additive-increment-rps = 2`
- `decrease-factor = 0.6`
- `healthy-threshold = 0.85`
- `stressed-threshold = 0.50`
- `recovery-floor-rps = 5`
- `min-rps = 5`
- `max-rps-v1 = 500`
- `max-rps-v2 = 500`
- `latency-threshold-ms = 200`

### Adaptive decision semantics

The adaptive limiter currently records these decision states in metrics/logs:

- `INCREASE` -> additive increase during healthy conditions
- `CLAMP_MAX` -> healthy logic wanted to increase, but the vendor ceiling prevented further growth
- `STABLE` -> no rate change in steady-state `CLOSED`
- `DECREASE` -> multiplicative decrease during stressed conditions
- `FLOOR` -> stressed logic wanted to decrease, but `min-rps` prevented further reduction
- `ZERO` -> traffic fully blocked due to critical health
- `CB_OPEN` -> circuit breaker override forcing zero rate
- `CB_HALF_OPEN` -> breaker-constrained probe behavior; probe rate is controlled by the circuit breaker rather than adaptive ramp logic
- `RECOVERY_RESET` -> breaker-closed recovery reset back to `recovery-floor-rps`

These decision states are part of the observable control behavior and should stay aligned with tests and dashboards.

### Configuration hierarchy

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

### Configuration pitfalls

- Setting `recovery-floor-rps` too high can put too much load on a vendor immediately after circuit-breaker recovery.
- Setting `min-rps` too high reduces the adaptive limiter's ability to shed load during degradation.
- The circuit breaker's permitted half-open calls directly determine probe traffic volume and should be tuned carefully.

### Downstream vendor endpoints

Configured under `router.downstream.vendors`:

- Docker / default profile
  - V1 -> `http://vendor-emulator-v1:8080`
  - V2 -> `http://vendor-emulator-v2:8080`
- Local profile
  - V1 -> `http://localhost:8081`
  - V2 -> `http://localhost:8082`

## 11. Key metrics

Router metrics:

- `router_request_total{endpoint, vendor, outcome}`
- `endpoint_request_duration{endpoint}`
- `vendor_call_success_total{vendor}`
- `vendor_call_error_total{vendor}`
- `vendor_call_latency_ms{vendor}`
- `token_allowed_total{vendor}`
- `token_denied_total{vendor}`
- `bulkhead_rejected_total{vendor, group}`

Adaptive metrics:

- `adaptive_rate_limit_signal{vendor}`
- `adaptive_rate_limit_current{vendor}`
- `adaptive_rate_limit_decision{vendor}`
- `admission_limit_current{vendor}`

Emulator metrics:

- `emulator_request_total{vendor}`
- `emulator_error_injected_total{vendor}`
- `emulator_configured_latency_ms{vendor}`
- `emulator_configured_error_rate{vendor}`

## 12. Design intent

This demo is designed to show layered resilience, not to hide complexity behind a single mechanism.

The intended reading is:

- admission control sheds excess traffic early
- bulkheads bound local resource usage
- time limits cap per-call latency
- circuit breakers stop sending traffic to clearly unhealthy vendors
- adaptive limiting can optionally respond before full circuit-breaker failure
