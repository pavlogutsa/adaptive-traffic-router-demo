# Adaptive Traffic Router Demo

Spring Boot 3.3 / Java 21 demo of a request-routing service that applies vendor-scoped resilience controls in front of two external vendor emulators.

This repository is a routing and protection demo, not a CRUD service. The important ideas are:

- fail-fast admission control before downstream work
- vendor-scoped circuit breakers, bulkheads, and time limits
- optional adaptive rate limiting behind a feature flag
- observable routing outcomes and dashboard-driven load/failure analysis

## What This Project Models

- `POST /api/route/a` and `POST /api/route/b` are two traffic classes handled by the same application.
- Both traffic classes route to either `V1` or `V2` based on the request body.
- The resilience boundary is vendor only: `v1` and `v2`.
- There is no failover between vendors.
- Requests are routed synchronously and classified into domain outcomes returned in HTTP `200` responses.

## Request Flow

```text
RouterController
  -> DownstreamService
    -> RateLimiterService
    -> DownstreamClientRouter
      -> Vendor1Client or Vendor2Client
        -> DownstreamClientSupport.execute(...)
          -> CircuitBreaker
          -> TimeLimiter
          -> ThreadPoolBulkhead
          -> WebClient
```

Routing and resilience logic intentionally lives below the controller layer. The controller stays thin and returns the routing result.

## Public API Contract

Endpoints:

- `POST /api/route/a`
- `POST /api/route/b`

Request body:

```json
{
  "vendor": "V1",
  "payload": { "user": "a1", "amount": 10 },
  "headers": { "source": "client" }
}
```

Successful routing responses always return HTTP `200` with a domain outcome:

```json
{
  "outcome": "OK",
  "body": { "message": "vendor-v1", "valid": true }
}
```

Routing outcomes:

- `OK`
- `RATE_LIMITED`
- `VENDOR_TIMEOUT`
- `VENDOR_ERROR`
- `CIRCUIT_BREAKER_OPEN`
- `BULKHEAD_FULL`

Non-domain API errors:

- malformed JSON / invalid enum values -> HTTP `400` with `errorCode=ROUTER_INVALID_REQUEST`
- validation failures such as missing `vendor`, `payload=null`, or `headers=null` -> HTTP `400` with `errorCode=ROUTER_VALIDATION_FAILED`
- unexpected internal failures -> HTTP `500` with `errorCode=ROUTER_INTERNAL_ERROR`

`payload` is treated as opaque request data at the API boundary. The router checks that it is present but does not enforce an internal schema.

## Current Resilience Model

The canonical model in this repo is vendor-only:

- resilience keys: `v1`, `v2`
- fixed rate limits: `V1=100 RPS`, `V2=200 RPS`
- bulkheads: `v1=30 threads`, `v2=60 threads`, queue `0`
- time limiters: `v1=120ms`, `v2=120ms`
- circuit breakers: one per vendor

Traffic classes `A` and `B` remain visible at the API and metrics layers, but they do not have separate circuit breakers, bulkheads, or time limiters.

### Protection Ordering

The routing system applies resilience controls in a strict hierarchy:

1. Circuit breaker
2. Admission control
3. Health-driven adaptive feedback when adaptive limiting is enabled
4. Time limit and bulkhead around the downstream call

Important semantics:

- `FixedRateLimiterService` is the default admission layer.
- `AdaptiveRateLimiterService` is active only when `router.adaptive-rate-limiter.enabled=true`.
- There is no shadow mode when adaptive limiting is disabled.
- Circuit breaker `OPEN` overrides adaptive logic and forces zero admission.
- Circuit breaker `HALF_OPEN` allows only limited probe traffic.

### Resilience Control Model

The control model is intentionally layered:

- admission control sheds excess traffic before downstream work starts
- bulkheads cap local concurrency per vendor
- time limits bound per-call latency
- circuit breakers fail fast when a vendor is clearly unhealthy
- adaptive limiting can reduce pressure before full breaker opening when it is enabled

The adaptive limiter never overrides circuit-breaker state. Recovery begins only after the breaker transitions back to `CLOSED`.

### HALF_OPEN behavior

When a circuit breaker transitions to `HALF_OPEN`:

- the breaker, not the adaptive health loop, controls how much traffic is allowed
- only a limited number of probe requests are allowed
- the probe rate is derived from the circuit breaker half-open configuration
- no adaptive ramp-up occurs in this state

This keeps recovery conservative while the vendor is still proving it can handle traffic again.

### Example Failure Flow

1. Vendor latency increases or vendor errors rise.
2. If adaptive limiting is enabled and the breaker is not overriding it, the adaptive limiter reduces the request rate.
3. If degradation persists, the circuit breaker opens.
4. While the breaker is `OPEN`, traffic to that vendor stops.
5. After the open-state wait period, the breaker transitions to `HALF_OPEN`.
6. Limited probe traffic is allowed.
7. If the probes succeed, the breaker closes and recovery begins from the configured recovery floor.

### Execution Model

The downstream client is asynchronous internally (`WebClient` / Reactor Netty), but the request path is intentionally blocking end to end.

Each admitted downstream call holds:

1. one Tomcat request thread
2. one vendor bulkhead worker thread

Effective concurrency is therefore approximately:

```text
min(available_tomcat_threads, sum_of_vendor_bulkhead_threads)
```

With the default config:

| Resource | Threads |
|----------|---------|
| v1 bulkhead | 30 |
| v2 bulkhead | 60 |
| total bulkhead capacity | 90 |
| Tomcat max threads | 200 |

## Vendor Emulator Topology

This repo includes a separate `vendor-emulator` module. In Docker there are two emulator services:

- `vendor-emulator-v1`
- `vendor-emulator-v2`

Each emulator:

- exposes the simulated vendor API on `POST /`
- exposes `/control/config`, `/control/reset`, and `GET /control/config`
- can inject latency and HTTP errors dynamically
- exports its own Prometheus metrics

The router talks to:

- Docker: `http://vendor-emulator-v1:8080`, `http://vendor-emulator-v2:8080`
- Local profile: `http://localhost:8081`, `http://localhost:8082`

See [`docs/vendor-emulator-design.md`](docs/vendor-emulator-design.md) for the emulator module and control surface in detail.

## Running the Demo

### Docker Compose

Start the full stack:

```bash
docker compose up -d --build
```

Services:

- routing service: `http://localhost:8080`
- vendor emulator V1: `http://localhost:8081`
- vendor emulator V2: `http://localhost:8082`
- Prometheus: `http://localhost:9090`
- Grafana: `http://localhost:3000`

### Local router + local emulators

Start the emulators in separate terminals:

```bash
mvn spring-boot:run -pl vendor-emulator -Dspring-boot.run.jvmArguments="-DVENDOR_NAME=V1"
mvn spring-boot:run -pl vendor-emulator -Dspring-boot.run.jvmArguments="-DVENDOR_NAME=V2 -Dserver.port=8082"
```

Then start the router with the local profile:

```bash
mvn spring-boot:run -Dspring-boot.run.profiles=local
```

## Testing and Validation

Run all JVM tests:

```bash
mvn test
```

Run the Gatling suite:

```bash
mvn gatling:test
```

Current curated Gatling scenarios:

- `Scenario1HappyPathSimulation` -> healthy baseline
- `Scenario2RateLimitOverloadSimulation` -> overload handled by admission control
- `Scenario3LatencyDegradationSimulation` -> latency-driven timeout and circuit-breaker lifecycle
- `Scenario4ErrorRateSpikeSimulation` -> error-driven circuit-breaker lifecycle
- `Scenario5VendorIsolationSimulation` -> one vendor fails while the other stays healthy

See [`docs/testing.md`](docs/testing.md) for test coverage, Gatling execution details, emulator control examples, and interpretation guidance.

## Metrics and Dashboard Reading

Important router metrics:

- `router_request_total{endpoint, vendor, outcome}`
- `endpoint_request_duration{endpoint}`
- `vendor_call_success_total{vendor}`
- `vendor_call_error_total{vendor}`
- `vendor_call_latency_ms{vendor}`
- `token_allowed_total{vendor}`
- `token_denied_total{vendor}`
- `admission_limit_current{vendor}`
- `bulkhead_rejected_total{vendor, group}`

Important emulator metrics:

- `emulator_request_total{vendor}`
- `emulator_error_injected_total{vendor}`
- `emulator_configured_latency_ms{vendor}`
- `emulator_configured_error_rate{vendor}`

For overload analysis, `router_request_total{outcome=...}` is the source of truth for traffic accounting:

- incoming traffic = all router outcomes
- forwarded traffic = `OK`, `VENDOR_TIMEOUT`, `VENDOR_ERROR`
- shed traffic = `RATE_LIMITED`, `CIRCUIT_BREAKER_OPEN`, `BULKHEAD_FULL`
- `token_denied_total` is only an internal limiter signal, not total shed traffic

For vendor-failure analysis, read executed outbound RPS, router outcome rates, emulator config, and circuit-breaker state together. That combination tells you whether errors/timeouts disappeared because the vendor recovered or because the breaker opened and blocked traffic.

## Documentation Map

- [`README.md`](README.md) -> project overview, API contract, run/test entry points, and metric interpretation
- [`CLAUDE.md`](CLAUDE.md) -> ClaudeCode guardrails and repo invariants
- [`docs/resilience_design.md`](docs/resilience_design.md) -> detailed resilience architecture, execution model, configuration reference, and design intent
- [`docs/testing.md`](docs/testing.md) -> tests, Gatling, emulator control endpoints, and signal interpretation
- [`docs/vendor-emulator-design.md`](docs/vendor-emulator-design.md) -> emulator module and runtime fault injection behavior

## Notes

- Adaptive rate limiting exists in code but is optional and disabled by default.
- When adaptive admission control is disabled, the fixed limiter remains active.
- There is no Maven wrapper in this repo; use a local Maven installation.
