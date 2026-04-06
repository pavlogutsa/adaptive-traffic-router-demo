# Vendor Emulator Design

## Overview

The vendor emulators are embedded Spring MVC endpoints that simulate downstream vendor behavior.
They replace the previously used external MockServer Docker container.
Configuration is held in memory and applied on every request, so behavior changes take effect
immediately without restarting the application.

The design follows the same pattern as the `att-emulator` in `cnam-router`:
in-memory state is updated via a control endpoint and read directly in the request handler.

---

## Architecture

```
POST /api/route/{a,b}
        │
        ▼
RouterController
        │
        ▼
DownstreamService
        │
        ▼
DownstreamClientRouter
        │
        ├── Vendor1Client  ──► POST http://localhost:8080/emulator/v1
        │                                    │
        └── Vendor2Client  ──► POST http://localhost:8080/emulator/v2
                                             │
                                             ▼
                                  VendorEmulatorController
                                  (reads MockServerConfigState)
                                             │
                                   applies latency (Thread.sleep)
                                   rolls dice for error rate
                                             │
                                   returns 200 success  OR
                                   returns HTTP error status
```

The emulator lives in the same JVM as the routing service. Vendor clients call it via
`WebClient` over loopback, so all resilience controls (circuit breaker, time limiter,
bulkhead) fire normally when latency or errors are injected.

---

## Components

### `VendorEmulatorController`
`com.example.router.mockserver.VendorEmulatorController`

Serves `POST /emulator/v1` and `POST /emulator/v2`.

On every request:
1. Reads the live `MockServerConfigState` for the relevant vendor.
2. Applies `latencyMs` via `Thread.sleep`.
3. Rolls `ThreadLocalRandom` against `errorRate`; if triggered, returns `errorStatusCode`.
4. Otherwise returns a JSON success body with `{ "message": "vendor-v{n}", "valid": true/false }`.

### `MockServerConfigState`
`com.example.router.mockserver.MockServerConfigState`

Thread-safe (`ConcurrentHashMap`) store of per-vendor configuration.
Initialized to safe defaults on startup. Updated atomically per vendor.

### `MockServerConfigRequest`
`com.example.router.mockserver.MockServerConfigRequest`

Per-vendor configuration DTO:

| Field           | Type    | Default | Description                                              |
|-----------------|---------|---------|----------------------------------------------------------|
| `vendor`        | enum    | —       | `V1` or `V2`                                             |
| `latencyMs`     | int     | `0`     | Milliseconds to delay every response                     |
| `errorRate`     | double  | `0.0`   | Fraction of requests that return an error (0.0 – 1.0)   |
| `errorStatusCode` | int   | `500`   | HTTP status returned when the error rate triggers        |
| `payloadValid`  | boolean | `true`  | When `false`, success body contains `"valid": false`     |

### `MockServerConfigController`
`com.example.router.mockserver.MockServerConfigController`

REST control plane for the emulator.

| Endpoint                    | Method | Description                                      |
|-----------------------------|--------|--------------------------------------------------|
| `GET  /mockserver/config`   | GET    | Returns current config snapshot for all vendors  |
| `POST /mockserver/config`   | POST   | Updates config for one vendor                    |
| `POST /mockserver/config/reset` | POST | Resets all vendors to defaults                 |

Validation on `POST /mockserver/config`:
- `vendor` must be present
- `errorRate` must be in `[0.0, 1.0]`
- `latencyMs` must be `>= 0`

---

## Control API Usage

### Set latency and error rate for V1
```bash
curl -X POST http://localhost:8080/mockserver/config \
  -H "Content-Type: application/json" \
  -d '{
    "vendor": "V1",
    "latencyMs": 200,
    "errorRate": 0.3,
    "errorStatusCode": 503,
    "payloadValid": true
  }'
```

### Set 100% errors for V2
```bash
curl -X POST http://localhost:8080/mockserver/config \
  -H "Content-Type: application/json" \
  -d '{
    "vendor": "V2",
    "latencyMs": 0,
    "errorRate": 1.0,
    "errorStatusCode": 500,
    "payloadValid": true
  }'
```

### Inspect current config
```bash
curl http://localhost:8080/mockserver/config
```

### Reset all vendors to defaults
```bash
curl -X POST http://localhost:8080/mockserver/config/reset
```

---

## Behavior Details

### Latency injection
`Thread.sleep(latencyMs)` blocks the Tomcat thread serving the emulator response.
The upstream `WebClient` call observes the full delay. If `latencyMs` exceeds the
`TimeLimiter` threshold configured in `resilience4j.timelimiter` (120 ms for class A,
300 ms for class B), the time limiter fires and the request is classified as a timeout.

### Error rate injection
Each request independently draws from `ThreadLocalRandom`. At `errorRate = 0.5`,
approximately 50% of requests return an HTTP error over any sufficient sample.
The error is returned as:
```json
{ "error": "simulated error", "vendor": "vendor-v1" }
```
with the configured `errorStatusCode`. If `errorStatusCode` is not a 4xx/5xx value,
the emulator falls back to `500` to ensure the circuit breaker records the call as a failure.

### Payload validity
When `payloadValid = false`, the emulator returns HTTP 200 with `"valid": false` in the
body. This exercises downstream application-level payload validation without triggering
HTTP-level resilience controls.

---

## Infrastructure

### Local development (no Docker)
The emulator runs inside the routing service on port 8080. No external dependencies needed.

```bash
mvn spring-boot:run
# Emulator is available at http://localhost:8080/emulator/v1 and /v2
```

### Docker Compose
The external MockServer container has been removed. The `routing-service` container no
longer depends on it. Prometheus and Grafana are unchanged.

```bash
docker compose up -d
```

### Thread budget
Each in-flight routing request holds one inbound Tomcat thread plus one bulkhead thread
(documented in `application.yml`). When the emulator is called over loopback, the emulator
response also consumes one Tomcat thread. The current `server.tomcat.threads.max: 200`
provides sufficient headroom (total bulkhead threads = 90, so the 2× overhead fits within 200).

---

## Metrics

Emulator metrics are registered by `EmulatorMetricsRegistry` and exposed via
`/actuator/prometheus`, scraped by Prometheus, and displayed in the Grafana dashboard.

### Counters

| Metric | Tags | Description |
|--------|------|-------------|
| `emulator_request_total` | `vendor` | Every request received by the emulator. Use `rate(...[1m])` for RPS. |
| `emulator_error_injected_total` | `vendor` | Requests where `errorRate` fired and an error was returned. Use `rate(...[1m])` for injection rate. |

**Why separate from `vendor_call_error_total`:** The router-side counter counts all errors
including timeouts and circuit-breaker opens. The emulator-side counter counts only
errors that were deliberately injected, making it easy to verify the configured error
rate is firing at the expected volume.

### Gauges

| Metric | Tags | Description |
|--------|------|-------------|
| `emulator_configured_latency_ms` | `vendor` | Live `latencyMs` setting. Polled on each Prometheus scrape. |
| `emulator_configured_error_rate` | `vendor` | Live `errorRate` setting (0.0–1.0). Multiply by 100 in PromQL to display as %. |

Gauges read directly from `MockServerConfigState` on each scrape, so they reflect the
current knob position without any buffering.

### Grafana panels (ids 9–12)

| Panel | Query | What to look for |
|-------|-------|------------------|
| Vendor Emulator — Incoming RPS | `sum by (vendor) (rate(emulator_request_total[1m]))` | Should track "Outbound Request RPS per Vendor" closely; divergence reveals routing or network issues |
| Vendor Emulator — Error Injection Rate | `sum by (vendor) (rate(emulator_error_injected_total[1m]))` | Confirm rate matches `errorRate × incoming_rps`; compare with "Error % per Vendor" |
| Vendor Emulator — Configured Latency (ms) | `emulator_configured_latency_ms` | Step changes when `POST /mockserver/config` is called; correlate with circuit-breaker slow-call threshold (80 ms for A) |
| Vendor Emulator — Configured Error Rate (%) | `emulator_configured_error_rate * 100` | Step changes on config update; watch for circuit breaker opening as rate crosses 50% |

---

## Files

| File | Role |
|------|------|
| `src/main/java/com/example/router/mockserver/VendorEmulatorController.java` | Emulator request handlers |
| `src/main/java/com/example/router/mockserver/EmulatorMetricsRegistry.java` | Micrometer counters and gauges |
| `src/main/java/com/example/router/mockserver/MockServerConfigState.java` | Thread-safe config store |
| `src/main/java/com/example/router/mockserver/MockServerConfigRequest.java` | Per-vendor config DTO |
| `src/main/java/com/example/router/mockserver/MockServerConfigController.java` | Control REST API |
| `src/main/resources/application.yml` | Vendor base URLs point to `/emulator/v{n}` |
| `docker-compose.yml` | MockServer service removed |
| `grafana/dashboards/adaptive-traffic-router.json` | Panels 9–12 added for emulator metrics |
| `src/test/java/com/example/router/mockserver/VendorEmulatorControllerTest.java` | Emulator behaviour + metrics recording tests |
| `src/test/java/com/example/router/mockserver/MockServerConfigControllerTest.java` | Control API tests |
| `src/test/java/com/example/router/mockserver/MockServerConfigStateTest.java` | State store tests |
