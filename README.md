# Adaptive Traffic Router Demo

Spring Boot 3.x / Java 21 demo of a request-routing service with vendor-scoped resilience controls.

The router accepts traffic on two REST endpoints, routes each request to one of two downstream vendors selected by the request body, and applies:

- fail-fast admission control
- vendor-scoped circuit breakers
- vendor-scoped thread-pool bulkheads
- vendor-scoped time limits
- metrics for outcomes, latency, denials, and emulator behavior

## What This Demo Models

- `POST /api/route/a` and `POST /api/route/b` are two traffic classes handled by the same application.
- Both traffic classes currently share the same per-vendor resilience instances.
- Vendor selection is explicit in the request body: `V1` or `V2`.
- There is no failover between vendors.
- Requests are routed synchronously to the selected vendor and classified into domain outcomes.

This is a routing/protection demo, not a CRUD application.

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

## Current Resilience Model

The canonical model in this repo is **vendor-only**:

- resilience keys: `v1`, `v2`
- fixed rate limits: `V1=100 RPS`, `V2=200 RPS`
- bulkheads: `v1=30 threads`, `v2=60 threads`, queue `0`
- time limiters: `v1=120ms`, `v2=120ms`
- circuit breakers: one per vendor

Traffic classes `A` and `B` remain visible in endpoint metrics and routing outcomes, but they do not have separate circuit breakers, bulkheads, or time limiters.

## Resilience Control Model

The routing system applies resilience controls in a strict hierarchy:

1. Circuit breaker
   - `OPEN` blocks traffic for that vendor immediately
   - `HALF_OPEN` allows only limited probe traffic
   - `CLOSED` allows normal admission control behavior
2. Rate limiter
   - fixed limiter when adaptive limiting is disabled
   - adaptive limiter when `router.adaptive-rate-limiter.enabled=true`
3. Health feedback loop
   - drives adaptive rate changes only when the breaker is not forcing stricter behavior

The adaptive limiter never overrides circuit-breaker state. Recovery begins only after the breaker transitions back to `CLOSED`.

### HALF_OPEN behavior

When a circuit breaker transitions to `HALF_OPEN`:

- the breaker, not the adaptive health loop, controls how much traffic is allowed
- only a limited number of probe requests are allowed
- the probe rate is derived from the circuit breaker half-open configuration
- no adaptive ramp-up occurs in this state

This keeps recovery conservative while the vendor is still proving it can handle traffic again.

## Example Failure Flow

1. Vendor latency increases or vendor errors rise.
2. The vendor health signal drops.
3. If adaptive limiting is enabled and the breaker is not overriding it, the adaptive limiter reduces the request rate.
4. If degradation persists, the circuit breaker opens.
5. While the breaker is `OPEN`, traffic to that vendor stops.
6. After the open-state wait period, the breaker transitions to `HALF_OPEN`.
7. Limited probe traffic is allowed.
8. If the probes succeed, the breaker closes and recovery begins from the configured recovery floor.
9. The adaptive limiter resumes normal control only after the breaker is back in `CLOSED`.

## Inbound API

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

Successful routing responses always return HTTP `200` with a domain outcome in the body:

```json
{
  "outcome": "OK",
  "body": { "message": "vendor-v1", "valid": true }
}
```

Current routing outcomes:

- `OK`
- `RATE_LIMITED`
- `VENDOR_TIMEOUT`
- `VENDOR_ERROR`
- `CIRCUIT_BREAKER_OPEN`
- `BULKHEAD_FULL`

Current non-domain API errors:

- parse failures such as malformed JSON or invalid enum values -> HTTP `400` `ProblemDetail` with `errorCode=ROUTER_INVALID_REQUEST`
- validation failures after successful parsing such as missing `vendor`, `payload=null`, or `headers=null` -> HTTP `400` `ProblemDetail` with `errorCode=ROUTER_VALIDATION_FAILED`
- unexpected internal failures -> HTTP `500` `ProblemDetail` with `errorCode=ROUTER_INTERNAL_ERROR`

`payload` is intentionally treated as opaque request data at the API boundary. The controller validates that it is present, but does not enforce a schema for its internal fields.

Request validation also does not verify runtime vendor configuration. A request with an unknown vendor string fails at parse time, but a separate rule for "known enum value that is not configured in runtime properties" is not implemented at the request layer.

## Vendor Emulator Topology

This repo includes a separate `vendor-emulator` module. In normal Docker execution there are two emulator services:

- `vendor-emulator-v1`
- `vendor-emulator-v2`

Each emulator:

- exposes the vendor API on `POST /`
- exposes control endpoints on `/control/config`, `/control/reset`, and `/control/config` `GET`
- can inject latency and HTTP errors dynamically
- exports its own Prometheus metrics

The routing service calls the emulators at:

- Docker: `http://vendor-emulator-v1:8080`, `http://vendor-emulator-v2:8080`
- Local profile: `http://localhost:8081`, `http://localhost:8082`

## Execution Model

The downstream HTTP client is asynchronous (`WebClient` / Reactor Netty), but the end-to-end request path is intentionally blocking.

Each admitted downstream call holds:

1. one Tomcat request thread
2. one vendor bulkhead worker thread

This makes the effective downstream concurrency roughly:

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

That means the downstream path behaves like a bounded blocking system, not a fully non-blocking reactive pipeline.

## Running The Demo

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

### Local Routing Service + Local Emulators

Start the emulators in separate terminals:

```bash
mvn spring-boot:run -pl vendor-emulator -Dspring-boot.run.jvmArguments="-DVENDOR_NAME=V1"
mvn spring-boot:run -pl vendor-emulator -Dspring-boot.run.jvmArguments="-DVENDOR_NAME=V2 -Dserver.port=8082"
```

Then start the router with the local profile:

```bash
mvn spring-boot:run -Dspring-boot.run.profiles=local
```

## Testing

Run all JVM tests:

```bash
mvn test
```

Run Gatling scenarios:

```bash
mvn gatling:test
```

See [TESTING.md](TESTING.md) for more detail on focused tests, load scenarios, and interpretation.

## Metrics

Important router metrics:

- `router_request_total{endpoint, outcome}`
- `endpoint_request_duration{endpoint}`
- `vendor_call_success_total{vendor}`
- `vendor_call_error_total{vendor}`
- `vendor_call_latency_ms{vendor}`
- `token_allowed_total{vendor}`
- `token_denied_total{vendor}`
- `bulkhead_rejected_total{vendor, group}`

For overload analysis, `router_request_total{outcome=...}` is the source of truth for traffic accounting:

- incoming traffic = all router outcomes
- forwarded traffic = `OK`, `VENDOR_TIMEOUT`, `VENDOR_ERROR`
- shed traffic = `RATE_LIMITED`, `CIRCUIT_BREAKER_OPEN`, `BULKHEAD_FULL`
- `token_denied_total` is only an internal limiter signal, not total shed traffic

Important emulator metrics:

- `emulator_request_total{vendor}`
- `emulator_error_injected_total{vendor}`
- `emulator_configured_latency_ms{vendor}`
- `emulator_configured_error_rate{vendor}`

## Notes

- Adaptive rate limiting exists in code but is optional and disabled by default.
- When adaptive admission control is disabled, the fixed limiter remains active.
- There is no Maven wrapper in this repo; use a local Maven installation.
