# CLAUDE.md

## Project identity

This repository is a **Spring Boot 3.3 / Java 21 demo** for an **adaptive traffic router** with resilience controls scoped by **vendor**.

The router exposes two inbound endpoints:

- `POST /api/route/a`
- `POST /api/route/b`

Both endpoints accept the same request envelope and route to one of two downstream vendors:

- `VendorType.V1`
- `VendorType.V2`

This is not a CRUD service. It is a routing + protection demo. The important contract is:

- fail-fast admission before downstream work
- vendor-scoped resilience (`v1`, `v2`)
- observable routing outcomes and downstream metrics
- external vendor emulators used for fault injection and load testing

## What matters most

### 1) Preserve the routing model

The main request path is:

1. `RouterController`
2. `DownstreamService`
3. `RateLimiterService`
4. `DownstreamClientRouter`
5. `Vendor1Client` or `Vendor2Client`
6. `DownstreamClientSupport.execute(...)`
7. outbound HTTP via `WebClient`

Do not move routing or resilience logic into the controller.

### 2) Preserve the resilience partitioning

Resilience instances are keyed by vendor only:

- `v1`
- `v2`

These keys must stay aligned across:

- `VendorType.resilienceKey()`
- `application.yml`
- circuit breaker instances
- bulkhead instances
- time limiter instances
- any tests or dashboards that reference instance names

### 3) Preserve the current public API contract

The current API contract is:

- routing outcomes are returned with HTTP `200`
- routing status is expressed in `RoutingResponse.outcome`
- malformed JSON / enum parse failures return HTTP `400`
- unexpected exceptions return HTTP `500`

If that contract changes, update tests, docs, and dashboard descriptions together.

### 4) Rate limiting is admission control

`FixedRateLimiterService` is the first protection layer when adaptive limiting is disabled.

Current characteristics:

- in-memory
- fixed-rate
- per vendor
- instrumented with allow/deny counters

Do not move admission control after downstream execution.

## Codebase structure

### `com.example.router.api`

Inbound HTTP API:

- `RouterController` exposes `/api/route/a` and `/api/route/b`
- `GlobalExceptionHandler` handles malformed input and unexpected failures

### `com.example.router.service.downstream`

Core routing and downstream invocation:

- `DownstreamService` = orchestration entry point
- `DownstreamClientRouter` = vendor dispatch
- `Vendor1Client` / `Vendor2Client` = vendor adapters
- `DownstreamClientSupport` = shared resilience and HTTP execution
- `DownstreamMetricsRegistry` = downstream metrics
- `DownstreamProperties` = downstream base URLs and client settings
- `VendorConnectivityHealthIndicator` = startup/readiness gating against the external vendor emulators

### `com.example.router.ratelimit`

Admission control:

- `FixedRateLimiterService` = default implementation
- `AdaptiveRateLimiterService` = optional implementation when enabled
- `VendorHealthAggregator`, `LatencyTracker`, `ErrorRateTracker` = adaptive inputs

### `vendor-emulator`

Separate Spring Boot module for the downstream vendor emulator:

- `VendorController` exposes the simulated vendor API on `POST /`
- `ControlController` exposes `/control/config`, `/control/reset`, and `GET /control/config`
- `EmulatorState` holds live config
- `EmulatorMetricsRegistry` exports emulator metrics

Do not document or implement this as an embedded in-router emulator. The current repo uses an external emulator module and separate emulator services.

## Current resilience semantics

### Traffic classes

Traffic classes `A` and `B` are still visible at the API and metrics layers, but they do **not** have separate circuit breakers, bulkheads, or time limiters.

### Vendor isolation

The main isolation boundary is the vendor:

- `v1` protects Vendor 1
- `v2` protects Vendor 2

### Timeouts and bulkheads

Current implementation:

- `v1` TimeLimiter: `120ms`
- `v2` TimeLimiter: `120ms`
- `v1` bulkhead: `30` threads, queue `0`
- `v2` bulkhead: `60` threads, queue `0`

### Adaptive limiter

Adaptive rate limiting exists in code but is optional.

- `router.adaptive-rate-limiter.enabled=false` -> fixed limiter active
- `router.adaptive-rate-limiter.enabled=true` -> adaptive limiter active

There is no shadow mode when disabled.

## Rate limiter decisions

The adaptive limiter currently records several decision states in metrics/logs:

- `INCREASE` -> additive increase during healthy conditions
- `CLAMP_MAX` -> healthy logic wanted to increase, but the vendor ceiling prevented further growth
- `STABLE` -> no rate change in steady-state `CLOSED`
- `DECREASE` -> multiplicative decrease during stressed conditions
- `FLOOR` -> stressed logic wanted to decrease, but `min-rps` prevented further reduction
- `ZERO` -> traffic fully blocked due to critical health
- `CB_OPEN` -> circuit breaker override forcing zero rate
- `CB_HALF_OPEN` -> breaker-constrained probe behavior; probe rate is controlled by the circuit breaker rather than adaptive ramp logic
- `RECOVERY_RESET` -> breaker-closed recovery reset back to `recovery-floor-rps`

These decisions are exposed through metrics and logs and should be treated as part of the observable control behavior of the system.

## External emulator topology

Docker Compose runs:

- `routing-service`
- `vendor-emulator-v1`
- `vendor-emulator-v2`
- `prometheus`
- `grafana`

Local host profile:

- router uses `application-local.yml`
- emulators run separately on `localhost:8081` and `localhost:8082`

## Testing guidance

Prefer targeted tests near the layer that owns the behavior:

- `DownstreamServiceTest` for routing/admission orchestration
- `FixedRateLimiterServiceTest` / `AdaptiveRateLimiterServiceTest` for admission-control behavior
- `DownstreamClientSupportTest` for timeout / circuit breaker / bulkhead / HTTP-result mapping
- `RouterControllerTest` for HTTP-layer request/response behavior

When testing behavior changes, validate:

- `RoutingResult`
- vendor selection
- timeout/error classification
- response body contract
- metrics side effects where relevant

Do not add broad integration tests when a focused unit test proves the behavior more clearly.

## Observability guidance

Metrics are part of the demo contract. Preserve or improve them deliberately.

Current important metrics include:

- `router_request_total`
- `endpoint_request_duration`
- `vendor_call_success_total`
- `vendor_call_error_total`
- `vendor_call_latency_ms`
- `token_allowed_total`
- `token_denied_total`
- `bulkhead_rejected_total`
- `emulator_request_total`
- `emulator_error_injected_total`
- `emulator_configured_latency_ms`
- `emulator_configured_error_rate`

If you change names, tags, or registration, update docs/tests/dashboard text together.

## Important constraints and quirks

- This repo is a demo, but changes should still be senior-level and coherent.
- The repo contains macOS artifact files like `._*`; treat them as noise.
- There is sensitive-looking local tooling config in `.cursor/config.json`; do not duplicate secrets in docs or examples.
- The repo has no Maven wrapper; do not assume `./mvnw` exists.

## Safe change rules

Before making significant changes:

1. Identify which layer owns the change.
2. Check whether vendor-scoped resilience keys still match config and tests.
3. Check whether metrics and routing outcomes still match the intended contract.
4. Prefer one behavioral change per step when possible.

Higher-risk areas in this repo:

- `DownstreamClientSupport.execute(...)`
- timeout classification
- bulkhead behavior
- rate-limiter selection or placement
- metric naming or tagging
- request/response contract changes for `/api/route/*`

## Useful local commands

Assuming local Maven and Docker are installed:

```bash
docker compose up -d
mvn package
mvn spring-boot:run
mvn test
mvn gatling:test
```

Because this repo currently has no Maven wrapper, do not assume `./mvnw` exists.
