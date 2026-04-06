# Adaptive Traffic Router Demo

Demo of a resilience-focused traffic router built with Spring Boot 3.x (Java 21). It accepts inbound REST traffic on two endpoints (A: latency-critical, B: best-effort), routes to two vendors (V1, V2) based on request data, and applies per-vendor, per-traffic-class resilience controls: fixed rate limiting, bulkheads, circuit breakers, and timeouts.

## Problem

Services receive traffic with different latency requirements while downstream vendors have limited capacity. Without protection, vendor slowness or bursts can cause thread buildup, timeouts, and meltdown. This demo shows:

- Fail-fast admission via fixed rate limiters per (vendor, traffic class)
- Per-vendor bulkheads (thread pools) with queue=0 for A, bounded queue for B
- Circuit breakers and timeouts to bound latency
- Observable behavior via Prometheus and Grafana

## Architecture

- **Endpoint A** (`/api/route/a`): Latency-critical, 200ms budget, fail-fast, no queue
- **Endpoint B** (`/api/route/b`): Best-effort, bursty, bounded queue
- **Vendors V1, V2**: Request specifies which vendor to call
- **Resilience**: Fixed rate limiters (V1-A: 80 rps, V2-A: 160 rps, V1-B: 20 rps, V2-B: 40 rps), per-vendor bulkheads, circuit breakers, timeouts (A: 120ms, B: 300ms)

## Inbound API

`POST /api/route/a` (latency-critical) or `POST /api/route/b` (best-effort)

Request body:
```json
{
  "vendor": "V1",
  "payload": { "user": "a1", "amount": 10 },
  "headers": { "source": "client" }
}
```

Response:
```json
{
  "outcome": "OK",
  "body": { "message": "vendor-v1", "valid": true }
}
```

Outcomes: `OK`, `RATE_LIMITED`, `VENDOR_TIMEOUT`, `VENDOR_ERROR`, `CIRCUIT_BREAKER_OPEN`, `BULKHEAD_FULL`

## MockServer Control

`GET /mockserver/config` — current config per vendor

`POST /mockserver/config` — update vendor simulation:
```json
{
  "vendor": "V1",
  "latencyMs": 50,
  "errorRate": 0.0,
  "statusCode": 200,
  "payloadValid": true
}
```

## Execution Model and Capacity Interpretation

This service uses an asynchronous HTTP client (WebClient / Reactor Netty) for downstream calls, but the request handling path is **effectively blocking end-to-end**.

Each admitted downstream call occupies two threads simultaneously until the response completes or times out:

1. **One Tomcat request-processing thread** — blocked at the outer `CompletionStage.get()` in `DownstreamClientSupport`
2. **One vendor bulkhead worker thread** — blocked at the inner `CompletableFuture.get()` inside the bulkhead task

This prototype must therefore be interpreted as a **bounded blocking system**, not a fully non-blocking reactive system.

### Capacity ceiling

The effective downstream concurrency is bounded by:

```
min(available_tomcat_threads, sum_of_relevant_bulkhead_threads)
```

With the default configuration:

| Resource | Threads |
|----------|---------|
| v1-A bulkhead | 24 |
| v2-A bulkhead | 48 |
| v1-B bulkhead | 6 |
| v2-B bulkhead | 12 |
| **Total bulkhead capacity** | **90** |
| Tomcat max threads | 200 |

Downstream concurrency is effectively capped at **90** (the lower of the two pools), even though Tomcat has headroom for 200. The Tomcat sizing of 200 provides slack for the ≥2× thread spend: each in-flight downstream call occupies one Tomcat thread plus one bulkhead thread.

### Implications for tuning and testing

- Increasing bulkhead threads alone is not sufficient to increase sustainable throughput — Tomcat capacity must also be sized accordingly
- Under vendor slowness, both thread domains are held for the full timeout budget (120ms for A, 300ms for B), which multiplies thread hold time across all in-flight requests
- Bulkhead rejection (`BULKHEAD_FULL`) is a **local capacity signal**, not a vendor health signal — do not conflate the two
- Performance tests must monitor both request-thread pressure and bulkhead saturation; see [TESTING.md](TESTING.md)

## Configuration

Key settings in `application.yml`:

- `router.downstream.vendors.V1.baseUrl`, `V2.baseUrl` — vendor endpoints (default: `http://localhost:1080/v1`, `http://localhost:1080/v2`)
- `resilience4j.thread-pool-bulkhead.instances` — v1-A, v2-A, v1-B, v2-B (threads, queue)
- `resilience4j.timelimiter.instances` — 120ms for A, 300ms for B

## Testing

See [TESTING.md](TESTING.md) for Maven tests, Gatling, and the MockServer config limitation.

## Run Locally

1. Start MockServer and observability:
   ```
   docker compose up -d
   ```

2. Build and run the app:
   ```
   mvn package
   mvn spring-boot:run
   ```

3. Run Gatling load tests:
   ```
   mvn gatling:test
   ```

## Run with Docker Compose

Build the app, then start all services:
```
mvn package
docker compose up --build
```

The routing-service will be available at http://localhost:8080 and will call MockServer at http://mockserver:1080.

## Metrics

Exposed at `http://localhost:8080/actuator/prometheus`:

- `vendor_call_success_total`, `vendor_call_error_total`, `vendor_call_latency_ms` — per vendor
- `token_allowed_total`, `token_denied_total` — per (vendor, trafficClass)
- `endpoint_request_duration` — per endpoint (A, B)
# adaptive-traffic-router-demo
