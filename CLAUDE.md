# CLAUDE.md

## Project identity

This repository is a Spring Boot 3.3 / Java 21 demo for an adaptive traffic router with resilience controls scoped by vendor.

It is a routing and protection demo, not a CRUD service. The non-negotiable ideas are:

- fail-fast admission before downstream work
- vendor-scoped resilience with only `v1` and `v2`
- routing outcomes returned in the response body
- external vendor emulators used for fault injection and load testing

## What ClaudeCode must preserve

### 1) Routing ownership

The request path is:

1. `RouterController`
2. `DownstreamService`
3. `RateLimiterService`
4. `DownstreamClientRouter`
5. `Vendor1Client` or `Vendor2Client`
6. `DownstreamClientSupport.execute(...)`
7. outbound HTTP via `WebClient`

Do not move routing or resilience logic into the controller.

### 2) Vendor-only resilience partitioning

Resilience instances are keyed by vendor only:

- `v1`
- `v2`

These keys must stay aligned across:

- `VendorType.resilienceKey()`
- `application.yml`
- circuit breaker instances
- bulkhead instances
- time limiter instances
- metrics, tests, and dashboard queries that refer to instance names

Traffic classes `A` and `B` are visible at the API and metrics layers, but they do not have separate resilience instances.

### 3) Public API contract

The current API contract is:

- routing outcomes are returned with HTTP `200`
- routing status is expressed in `RoutingResponse.outcome`
- malformed JSON / enum parse failures return HTTP `400`
- unexpected exceptions return HTTP `500`

If this contract changes, update tests, docs, and dashboard descriptions together.

### 4) Admission control semantics

Admission control happens before downstream execution.

- `FixedRateLimiterService` is the default implementation.
- `AdaptiveRateLimiterService` is optional behind `router.adaptive-rate-limiter.enabled=true`.
- There is no shadow mode when adaptive limiting is disabled.

Do not move admission control after downstream execution.

### 5) Current resilience semantics

- traffic classes `A` and `B` do not have separate circuit breakers, bulkheads, or time limiters
- the main isolation boundary is the vendor
- `v1` and `v2` both use `120ms` time limiters
- `v1` bulkhead is `30` threads with queue `0`
- `v2` bulkhead is `60` threads with queue `0`

### 6) Adaptive decision semantics

The adaptive limiter exposes these observable decision states in metrics/logs:

- `INCREASE`
- `CLAMP_MAX`
- `STABLE`
- `DECREASE`
- `FLOOR`
- `ZERO`
- `CB_OPEN`
- `CB_HALF_OPEN`
- `RECOVERY_RESET`

Treat these as part of the observable control behavior. If they change, update tests and dashboards together.

### 7) Observable metrics contract

Metrics are part of the demo contract. Preserve or improve them deliberately.

Important router/emulator metrics include:

- `router_request_total`
- `endpoint_request_duration`
- `vendor_call_success_total`
- `vendor_call_error_total`
- `vendor_call_latency_ms`
- `token_allowed_total`
- `token_denied_total`
- `admission_limit_current`
- `bulkhead_rejected_total`
- `emulator_request_total`
- `emulator_error_injected_total`
- `emulator_configured_latency_ms`
- `emulator_configured_error_rate`

If metric names, tags, or registration change, update tests, docs, and dashboard text together.

## Codebase map

### `com.example.router.api`

- `RouterController` exposes `/api/route/a` and `/api/route/b`
- `GlobalExceptionHandler` handles malformed input and unexpected failures

### `com.example.router.service.downstream`

- `DownstreamService` owns orchestration and outcome recording
- `DownstreamClientRouter` dispatches by vendor
- `Vendor1Client` / `Vendor2Client` are vendor adapters
- `DownstreamClientSupport` owns shared downstream execution and exception-to-outcome mapping
- `DownstreamMetricsRegistry` owns downstream metrics
- `VendorConnectivityHealthIndicator` gates readiness against the external emulators

### `com.example.router.ratelimit`

- `FixedRateLimiterService` is the default admission implementation
- `AdaptiveRateLimiterService` is the optional AIMD admission implementation
- `VendorHealthAggregator`, `LatencyTracker`, and `ErrorRateTracker` provide adaptive inputs

### `vendor-emulator`

- separate Spring Boot module for downstream emulation
- exposes vendor API on `POST /`
- exposes control endpoints on `/control/config`, `/control/reset`, and `GET /control/config`

## Testing guidance

Prefer targeted tests near the layer that owns the behavior:

- `DownstreamServiceTest` for routing/admission orchestration
- `FixedRateLimiterServiceTest` / `AdaptiveRateLimiterServiceTest` for admission-control behavior
- `DownstreamClientSupportTest` for timeout / circuit breaker / bulkhead / HTTP-result mapping
- `RouterControllerTest` for HTTP-layer request/response behavior

When behavior changes, validate:

- `RoutingResult`
- vendor selection
- timeout/error classification
- response body contract
- metrics side effects where relevant

Do not add broad integration tests when a focused test proves the behavior more clearly.

## High-risk change areas

- `DownstreamClientSupport.execute(...)`
- timeout classification
- bulkhead behavior
- rate-limiter selection or placement
- metric naming or tagging
- request/response contract changes for `/api/route/*`

## Safe change rules

Before making significant changes:

1. Identify which layer owns the change.
2. Check whether vendor-scoped resilience keys still match config and tests.
3. Check whether metrics and routing outcomes still match the intended contract.
4. Prefer one behavioral change per step when possible.

## Repo quirks

- This repo is a demo, but changes should still be senior-level and coherent.
- The repo contains macOS artifact files like `._*`; treat them as noise.
- Do not duplicate secrets from local tooling config such as `.cursor/config.json`.
- There is no Maven wrapper; do not assume `./mvnw` exists.

## External emulator topology

Docker Compose runs:

- `routing-service`
- `vendor-emulator-v1`
- `vendor-emulator-v2`
- `prometheus`
- `grafana`

Local runs use the router profile that points to emulator instances on `localhost:8081` and `localhost:8082`.

## Canonical references

- [`README.md`](README.md) -> human-facing project overview, API contract, run/test instructions, metrics
- [`docs/resilience_design.md`](docs/resilience_design.md) -> deep resilience behavior and configuration reference
- [`docs/testing.md`](docs/testing.md) -> test coverage, Gatling, and signal interpretation
- [`docs/vendor-emulator-design.md`](docs/vendor-emulator-design.md) -> emulator module and control plane
