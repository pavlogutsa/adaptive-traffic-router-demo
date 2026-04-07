# Testing guide

## Unit and integration tests

Run the full JVM test suite:

```bash
mvn test
```

Focused examples:

```bash
mvn test -Dtest=DownstreamClientSupportTest
mvn test -Dtest=FixedRateLimiterServiceTest
mvn test -Dtest=AdaptiveRateLimiterServiceTest
mvn test -Dtest=RouterControllerTest
```

### What is covered

| Area | Notes |
|------|-------|
| `DownstreamClientSupport` | WireMock HTTP stubs, circuit-breaker accounting for HTTP errors, timeout classification, bulkhead vs vendor error accounting, and `CallNotPermittedException` unwrapping. |
| `FixedRateLimiterService` | Per-vendor fixed token-bucket behavior and allow/deny metrics. |
| `AdaptiveRateLimiterService` | CB-open override, half-open probe semantics, closed-state recovery, decision metrics, and vendor-scoped AIMD behavior. |
| `DownstreamService`, `RoutingResponse` | Mockito-based orchestration, admission behavior, and DTO mapping. |
| `RouterController` | `@WebMvcTest` with mocked `DownstreamService`; verifies HTTP `200` for routing outcomes and HTTP `400` for malformed request bodies. |
| `Vendor1Client` / `Vendor2Client` | WireMock verifies JSON request shape and vendor-scoped resilience key usage. |
| `DownstreamClientRouter` | Vendor dispatch. |
| `GlobalExceptionHandler` | Current malformed-request and unexpected-error handling. |

## Circuit breaker state testing

Focused tests validate behavior across circuit-breaker states:

- `OPEN`
  - expected: rate forced to `0`
  - expected: no adaptive recovery while the breaker remains open
- `HALF_OPEN`
  - expected: probe-rate admission derived from circuit-breaker config
  - expected: no adaptive ramp-up in this state
- `CLOSED`
  - expected: adaptive control resumes
  - expected: recovery starts from the configured recovery floor

Where applicable, tests should assert both numeric rate behavior and decision metrics.

## Load tests (Gatling)

Run Gatling:

```bash
mvn gatling:test
```

Prerequisites:

- routing service reachable at `http://localhost:8080`
- vendor emulators reachable at the endpoints used by the active profile or Docker Compose

All scenarios assert:

- HTTP `200` on `/api/route/a` and `/api/route/b`
- presence of `$.outcome` in the JSON response

That is intentional: routing failures are domain outcomes, not transport-level failures in the current contract.

Reports are written to `target/gatling/`.

Stack startup commands live in [`README.md`](../README.md). This document focuses on test execution, emulator control, and result interpretation.

## Current Gatling scenarios

- `Scenario1HappyPathSimulation` -> healthy baseline
- `Scenario2RateLimitOverloadSimulation` -> overload handled by admission control
- `Scenario3LatencyDegradationSimulation` -> latency-driven timeout and circuit-breaker lifecycle
- `Scenario4ErrorRateSpikeSimulation` -> error-driven circuit-breaker lifecycle
- `Scenario5VendorIsolationSimulation` -> one vendor fails while the other stays healthy

## Emulator control endpoints

The Gatling phase managers configure the external emulator services, not an embedded mock server.

Per emulator:

- `GET /control/config` -> current live config
- `POST /control/config` -> update latency / error rate / error status / payload validity
- `POST /control/reset` -> restore defaults

Example update:

```bash
curl -X POST http://localhost:8081/control/config \
  -H "Content-Type: application/json" \
  -d '{"latencyMs":150,"errorRate":0.0,"errorStatusCode":500,"payloadValid":true}'
```

## Interpreting load test results

This service uses a blocking-over-async execution model. Each in-flight downstream call holds:

1. one Tomcat request thread
2. one bulkhead worker thread

When analyzing Gatling runs or Prometheus data, inspect these signals together:

| Signal | What it tells you |
|--------|-------------------|
| `tomcat_threads_current_busy` | inbound request-thread pressure |
| `resilience4j_bulkhead_active_thread_count` | per-vendor downstream capacity consumption |
| `bulkhead_rejected_total` | local capacity exhaustion, not vendor health by itself |
| `vendor_call_latency_ms` | downstream slowness that increases hold time |
| `token_denied_total` | admission-control pressure |
| `router_request_total{endpoint, vendor, outcome}` | caller-visible routing result mix |
| `admission_limit_current{vendor}` | current effective admission ceiling per vendor |

Important interpretation rule:

- `BULKHEAD_FULL` means local pool saturation
- `CIRCUIT_BREAKER_OPEN` means vendor-level fail-fast protection

Those are different signals and should not be conflated.

## What to expect during injected faults

### Vendor slowdown

- vendor p95 latency rises
- bulkhead active-thread count rises toward pool max
- endpoint latency may rise
- bulkhead rejections may appear if hold time x request rate exceeds available pool capacity
- circuit breaker may eventually open if failures/slow calls breach thresholds

### Error-rate spike

- vendor error percentage rises
- circuit breaker may open once the sliding window crosses threshold
- outbound RPS to the degraded vendor collapses while the breaker is open
- unaffected vendor traffic remains steady

### Admission-control overload

- incoming traffic rises above the configured vendor admission ceiling
- `RATE_LIMITED` dominates shed traffic while `CIRCUIT_BREAKER_OPEN` and `BULKHEAD_FULL` stay near zero
- bulkhead active threads remain healthy because rejected traffic never reaches downstream execution
- `admission_limit_current{vendor}` approximates the current throughput ceiling under the active limiter

## Non-goals

The automated tests in this repo do not attempt to validate:

- Resilience4j internals themselves
- lower-level network behavior below the router's classification layer
- external-system availability guarantees beyond the local demo environment

The test suite is focused on router-owned behavior, routing outcomes, and control-layer semantics.

## Command summary

| Command | Purpose |
|---------|---------|
| `mvn test` | all JVM tests |
| `mvn gatling:test` | load tests (requires running services) |

There is no Maven wrapper in this repo; use a local Maven installation.
